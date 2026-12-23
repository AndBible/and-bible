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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.database.mydocument.MyDocument
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedcore.platform.UserNotifier
import net.bible.service.db.DatabaseContainer
import net.bible.sharedui.app.HostShell
import net.bible.sharedui.app.mydocuments.MyDocumentsHost
import net.bible.sharedui.app.ports.DocumentFolderExport
import net.bible.sharedui.app.ports.DocumentPicker
import net.bible.sharedui.app.ports.DocumentRef
import net.bible.sharedui.app.ports.ImportedFile
import net.bible.sharedui.app.ports.ImportedPage
import net.bible.sharedui.app.ports.MyDocumentFiles
import net.bible.sharedui.nav.NavResultChannel
import net.bible.sharedui.strings.AndroidStrings
import org.crosswire.jsword.book.Books
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #4258 wiring guard: saving a rename in My Documents must reach the registered book (document chooser, pages
 * title), not only the database. Drives the real [MyDocumentsHost] save handler through its controller.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class MyDocumentsHostRenameWiringTest {
    private val dao get() = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private lateinit var previousDispatcher: kotlinx.coroutines.CoroutineDispatcher
    private lateinit var previousLauncher: OrderedLauncher

    @Before
    fun setUp() = runTest {
        previousDispatcher = MyDocumentBookManager.mainDispatcher
        previousLauncher = MyDocumentBookManager.launcher
        MyDocumentBookManager.mainDispatcher = Dispatchers.Unconfined
        MyDocumentBookManager.launcher = OrderedLauncher(syncScope)
        MyDocumentBookManager.clear()
        dao.allDocuments().forEach { dao.deleteDocumentWithPages(it) }
        val document = MyDocument(name = "Test document", initials = "MyDoc_Test")
        dao.insert(document)
        MyDocumentBookManager.registerDocument(document)
    }

    @After
    fun tearDown() = runTest {
        try {
            hostScope.cancel()
            // A failed run may leave queued sync work; drain it while the test launcher is still installed.
            net.bible.test.DatabaseResetter.runResetBlocking { MyDocumentBookManager.launcher.join("mydocument-sync") }
            MyDocumentBookManager.clear()
            dao.allDocuments().forEach { dao.deleteDocumentWithPages(it) }
        } finally {
            MyDocumentBookManager.mainDispatcher = previousDispatcher
            MyDocumentBookManager.launcher = previousLauncher
            hostScope.cancel()
            syncScope.cancel()
        }
    }

    private val hostScope = CoroutineScope(Job() + Dispatchers.Unconfined)

    private val shell = object : HostShell {
        override val hostScope: CoroutineScope = this@MyDocumentsHostRenameWiringTest.hostScope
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
        override suspend fun openDocuments(mimeTypes: List<String>, multiple: Boolean) = emptyList<DocumentRef>()
        override suspend fun createDocument(suggestedName: String, mimeType: String): DocumentRef? = null
        override suspend fun openDocumentTree(): DocumentRef? = null
        override suspend fun resumeDocumentTree(): DocumentRef? = null
        override suspend fun resumeOpenDocuments(): List<DocumentRef> = emptyList()
    }

    private val files = object : MyDocumentFiles {
        override suspend fun importPageFile(ref: DocumentRef): ImportedPage? = null
        override suspend fun readDocumentFiles(refs: List<DocumentRef>) = emptyList<ImportedFile>()
        override suspend fun exportPage(page: net.bible.android.database.mydocument.MyDocumentPageWithContent) = Unit
        override suspend fun exportPagesToFolder(pages: List<net.bible.android.database.mydocument.MyDocumentPageWithContent>, tree: DocumentRef) = true
        override suspend fun exportDocumentsToFolder(documents: List<DocumentFolderExport>, tree: DocumentRef) = true
        override fun displayName(ref: DocumentRef): String? = null
    }

    @Test
    fun savingARenameInMyDocumentsRenamesTheRegisteredBook() = runTest {
        val host = MyDocumentsHost(
            shell = shell,
            strings = AndroidStrings(ApplicationProvider.getApplicationContext()),
            documentPicker = picker,
            files = files,
            userNotifierProvider = {
                object : UserNotifier {
                    override fun showInfo(message: String, long: Boolean) = Unit
                    override fun showError(message: String, cause: Throwable?) = Unit
                }
            },
            restoredDocumentsSearch = { null },
            consumeRestoredDocumentsSearch = {},
            restoredPages = { null },
            consumeRestoredPages = {},
        )
        val deps = host.navDeps(
            NavHostController(ApplicationProvider.getApplicationContext()),
            NavResultChannel { },
            NavResultChannel { },
            beforeSwitchDocument = {},
        )
        val controller = deps.myDocuments.controllerFor(null) { }
        // The first load runs asynchronously on the host scope; wait for it to publish the row.
        val row = withContext(Dispatchers.Default) {
            withTimeout(10_000) {
                while (controller.documents.value.isEmpty()) delay(20)
                controller.documents.value.single()
            }
        }
        assertEquals("Test document", Books.installed().getBook("MyDoc_Test")!!.name)

        controller.rename(row.id, "Prayer journal")
        controller.save()
        // The save hops to Dispatchers.Main (a paused Robolectric looper); runResetBlocking idles it while joining.
        net.bible.test.DatabaseResetter.runResetBlocking { MyDocumentBookManager.launcher.join("mydocument-sync") }

        assertEquals("Prayer journal", dao.allDocuments().single().name)
        assertEquals("Prayer journal", Books.installed().getBook("MyDoc_Test")!!.name)
    }
}
