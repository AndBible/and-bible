/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */

package net.bible.service.sword.mydocument

import androidx.navigation.NavHostController
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.test.runTest
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.database.mydocument.MyDocument
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedcore.platform.UserNotifier
import net.bible.service.db.DatabaseContainer
import net.bible.sharedui.app.HostShell
import net.bible.sharedui.app.mydocuments.MyDocumentsHost
import net.bible.sharedui.app.ports.DocumentFolderExport
import net.bible.android.database.mydocument.MyDocumentContentType
import net.bible.android.database.mydocument.MyDocumentPage
import net.bible.service.cloudsync.COPY_UNTOLD_KEY
import net.bible.sharedcore.mydocuments.ContentType
import net.bible.sharedcore.mydocuments.MyDocumentPagesController
import net.bible.sharedui.app.ports.DocumentPicker
import net.bible.sharedui.app.ports.DocumentRef
import net.bible.sharedui.app.ports.ImportedFile
import net.bible.sharedui.app.ports.ImportedPage
import net.bible.sharedui.app.ports.MyDocumentFiles
import net.bible.sharedui.nav.NavResultChannel
import net.bible.sharedui.strings.AndroidStrings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #4375: after an unfinished "Copy from cloud" a registered document can lack its database row. Nothing the user does on
 * its page list may be lost without a word. Drives the real [MyDocumentsHost] pages controller.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class MyDocumentPagesMissingDocumentTest {
    private val dao get() = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private lateinit var previousDispatcher: kotlinx.coroutines.CoroutineDispatcher
    private lateinit var previousLauncher: OrderedLauncher

    /** Registered, without a row. */
    private val document = MyDocument(name = "Late document", initials = "MyDoc_Late")

    @Before
    fun setUp() = runTest {
        previousDispatcher = MyDocumentBookManager.mainDispatcher
        previousLauncher = MyDocumentBookManager.launcher
        MyDocumentBookManager.mainDispatcher = Dispatchers.Unconfined
        MyDocumentBookManager.launcher = OrderedLauncher(syncScope)
        MyDocumentBookManager.clear()
        dao.allDocuments().forEach { dao.deleteDocumentWithPages(it) }
        DatabaseContainer.instance.myDocumentDb.syncDao().setConfig(COPY_UNTOLD_KEY, 1L)
        MyDocumentBookManager.registerDocument(document)
    }

    @After
    fun tearDown() = runTest {
        try {
            hostScope.cancel()
            // A failed run may leave queued sync work; drain it while the test launcher is still installed.
            net.bible.test.DatabaseResetter.runResetBlocking { drain() }
            MyDocumentBookManager.clear()
            DatabaseContainer.instance.myDocumentDb.syncDao().removeConfig(COPY_UNTOLD_KEY)
            dao.allDocuments().forEach { dao.deleteDocumentWithPages(it) }
        } finally {
            MyDocumentBookManager.mainDispatcher = previousDispatcher
            MyDocumentBookManager.launcher = previousLauncher
            hostScope.cancel()
            syncScope.cancel()
        }
    }

    private var hostScope = CoroutineScope(Job() + Dispatchers.Unconfined)

    private val shell = object : HostShell {
        override val hostScope: CoroutineScope get() = this@MyDocumentPagesMissingDocumentTest.hostScope
        override fun exitHost() = Unit
        override fun setWindowTitle(title: String) = Unit
        override fun recreateHost() = Unit
        override fun openReading() = Unit
        override fun setHistoryRoute(owner: Any, route: String) = Unit
        override fun clearHistoryRoute(owner: Any) = Unit
        override fun goBackInHistory(): Boolean = false
        override fun navigate(route: String) = Unit
    }

    private val picker = object : DocumentPicker {
        override suspend fun openDocuments(mimeTypes: List<String>, multiple: Boolean) = picked
        override suspend fun createDocument(suggestedName: String, mimeType: String): DocumentRef? = null
        override suspend fun openDocumentTree(): DocumentRef? = null
        override suspend fun resumeDocumentTree(): DocumentRef? = null
        override suspend fun resumeOpenDocuments(): List<DocumentRef> = emptyList()
    }

    private val files = object : MyDocumentFiles {
        override suspend fun importPageFile(ref: DocumentRef): ImportedPage? = if (ref.uri == "stop") { hostScope.cancel(); awaitCancellation() } else ImportedPage(ref.uri, MyDocumentContentType.MARKDOWN, "text of ${ref.uri}")
        override suspend fun readDocumentFiles(refs: List<DocumentRef>) = emptyList<ImportedFile>()
        override suspend fun exportPage(page: net.bible.android.database.mydocument.MyDocumentPageWithContent) = Unit
        override suspend fun exportPagesToFolder(pages: List<net.bible.android.database.mydocument.MyDocumentPageWithContent>, tree: DocumentRef) = true
        override suspend fun exportDocumentsToFolder(documents: List<DocumentFolderExport>, tree: DocumentRef) = true
        override fun displayName(ref: DocumentRef): String? = null
    }

    private var picked = emptyList<DocumentRef>()
    private val infos = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val strings by lazy { AndroidStrings(ApplicationProvider.getApplicationContext()) }

    private suspend fun drain() = MyDocumentBookManager.launcher.join("mydocument-pages-${document.id}")

    /**
     * Waits for the host's work (an import queues its next page only when the one before is stored) and the queued writes;
     * they hop to Dispatchers.Main, a paused Robolectric looper that this idles.
     */
    private fun settle() = net.bible.test.DatabaseResetter.runResetBlocking {
        hostScope.coroutineContext[Job]!!.children.toList().joinAll()
        drain()
    }

    private fun pagesController(): MyDocumentPagesController {
        val host = MyDocumentsHost(
            shell = shell,
            strings = strings,
            documentPicker = picker,
            files = files,
            userNotifierProvider = {
                object : UserNotifier {
                    override fun showInfo(message: String, long: Boolean) { infos += message }
                    override fun showError(message: String, cause: Throwable?) { infos += message }
                }
            },
            restoredDocumentsSearch = { null },
            consumeRestoredDocumentsSearch = {},
            restoredPages = { null },
            consumeRestoredPages = {},
        )
        val deps = host.navDeps(
            NavHostController(ApplicationProvider.getApplicationContext()), NavResultChannel { }, NavResultChannel { }, beforeSwitchDocument = {},
        )
        return deps.myDocumentPages.controllerFor(document.id.toString(), document.initials) { }.also { settle() }
    }

    private suspend fun stored() = dao.pagesWithContentForDocument(document.id).map { it.title to it.content }

    @Test
    fun aPageAddedToADocumentWithoutARowIsRefusedWithAMessage() = runTest {
        val controller = pagesController()
        controller.createPage("My page", ContentType.MARKDOWN)
        settle()
        assertEquals(emptyList<String>(), controller.pages.value.map { it.name })
        assertEquals(1, infos.size)

        // The rest of the copy brings the document while its page list is open.
        dao.insert(document)
        controller.createPage("My page", ContentType.MARKDOWN)
        settle()
        assertEquals(listOf("My page"), controller.pages.value.map { it.name })
        assertEquals(listOf<Pair<String, String?>>("My page" to ""), stored())
        assertEquals(1, infos.size)
    }

    @Test
    fun pagesImportedToADocumentWithoutARowAreRefusedWithOneMessage() = runTest {
        picked = listOf(DocumentRef("a"), DocumentRef("b"))
        val controller = pagesController()
        controller.importPage()
        settle()
        assertEquals(emptyList<String>(), controller.pages.value.map { it.name })
        assertEquals(1, infos.size)

        dao.insert(document)
        controller.importPage()
        settle()
        assertEquals(listOf("a", "b"), controller.pages.value.map { it.name })
        assertEquals(listOf<Pair<String, String?>>("a" to "text of a", "b" to "text of b"), stored())
    }

    /** Each refresh reloads every window that shows the document: one for the whole import, also when it stops half-way. */
    @Test
    fun anImportRefreshesTheDocumentOnce() = runTest {
        dao.insert(document)
        val refreshes = java.util.concurrent.CopyOnWriteArrayList<MyDocumentChange>()
        val subscription = MyDocumentBookManager.changes.subscribe { refreshes += it }
        try {
            val controller = pagesController()
            picked = listOf(DocumentRef("a"), DocumentRef("b"), DocumentRef("c"))
            controller.importPage()
            settle()
            assertEquals(3, stored().size)
            assertEquals(listOf<MyDocumentChange>(MyDocumentChange.DocumentUpdated(document.initials)), refreshes)

            // The screen is closed while the third file is read.
            refreshes.clear()
            picked = listOf(DocumentRef("d"), DocumentRef("e"), DocumentRef("stop"))
            controller.importPage()
            settle()
            assertEquals(5, stored().size)
            assertEquals(1, refreshes.size)

            // Nothing was imported: nothing to refresh.
            refreshes.clear()
            dao.delete(document)
            picked = listOf(DocumentRef("f"))
            hostScope = CoroutineScope(Job() + Dispatchers.Unconfined)
            pagesController().importPage()
            settle()
            assertEquals(emptyList<MyDocumentChange>(), refreshes)
        } finally {
            subscription.cancel()
        }
    }

    /** The page list was open when the copy replaced the database: its rows are gone until the copy is finished. */
    @Test
    fun aRenameOfAPageWithoutARowIsReported() = runTest {
        dao.insert(document)
        dao.insertPageWithContent(MyDocumentPage(documentId = document.id, title = "Old", pageKey = "p", contentType = MyDocumentContentType.MARKDOWN, orderNumber = 0), "text")
        val controller = pagesController()
        dao.delete(document)
        controller.rename(controller.pages.value.single().id, "New")
        controller.save()
        settle()
        assertEquals(1, infos.size)
    }
}
