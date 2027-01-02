package net.bible.sharedui.app.mydocuments

import androidx.compose.ui.unit.IntSize
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.bible.android.database.IdType
import net.bible.android.database.mydocument.MyDocument
import net.bible.android.database.mydocument.MyDocumentContentType
import net.bible.android.database.mydocument.MyDocumentPage
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.DatabaseHost
import net.bible.sharedcore.platform.UserNotifier
import net.bible.sharedcore.platform.desktop.DesktopAppEnvironment
import net.bible.sharedcore.platform.desktop.DesktopPaths
import net.bible.sharedlogic.platform.desktop.DesktopDatabaseHost
import net.bible.sharedui.app.HostShell
import net.bible.sharedui.app.ports.DocumentPicker
import net.bible.sharedui.app.ports.DocumentRef
import net.bible.sharedui.desktop.files.DesktopMyDocumentFiles
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.desktop.assembly.DesktopWindowHandle
import net.bible.sharedui.desktop.assembly.desktopPlatformModule
import net.bible.service.cloudsync.desktop.desktopSyncModule
import org.koin.core.KoinApplication
import org.koin.dsl.koinApplication
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * #4464: how a folder export ends is told to the user. The real host, the real desktop file port, a temporary
 * database and a temporary folder; only the folder pick is a fake (the one redelivered after a host recreation).
 */
class MyDocumentsExportReportTest {
    private val strings = iosStrings("en")
    private val infos = mutableListOf<String>()
    private lateinit var root: Path
    private lateinit var picked: Path
    private var previousHost: DatabaseHost? = null
    private lateinit var app: KoinApplication
    private val window = object : DesktopWindowHandle {
        override val sizeDp = IntSize(1200, 800)
        override val density = 1f
        override fun toFront() = Unit
    }

    @BeforeTest fun setUp() {
        root = Files.createTempDirectory("mydocuments-export")
        picked = Files.createDirectory(root.resolve("picked"))
        previousHost = runCatching { DatabaseContainer.host }.getOrNull()
        closeDatabases()
        val paths = DesktopPaths({ name -> if (name.startsWith("XDG_")) root.resolve(name).toString() else null }, "Linux", root)
        app = koinApplication { modules(desktopPlatformModule(paths, window, uiLanguage = "en"), desktopSyncModule()) }
        DatabaseContainer.installHost(DesktopDatabaseHost(app.koin.get<DesktopAppEnvironment>()))
        DatabaseContainer.ready = true
    }

    @AfterTest fun tearDown() {
        try {
            closeDatabases()
        } finally {
            previousHost?.let { DatabaseContainer.installHost(it) }
            app.close()
            root.toFile().deleteRecursively()
        }
    }

    private fun closeDatabases() = runBlocking {
        DatabaseContainer.ready = false
        DatabaseContainer.detachInstanceForTest()?.let { DatabaseContainer.aiLifetime.replace { token -> it.closeAllOwned(token) } }
        Unit
    }

    /** A stored document with one page per title; returns the document and page ids. */
    private fun document(name: String, vararg titles: String): Pair<String, List<String>> = runBlocking {
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        val document = MyDocument(id = IdType(), name = name, initials = "MyDoc$name", orderNumber = 0)
        dao.insert(document)
        val pageIds = titles.mapIndexed { index, title ->
            val id = IdType()
            dao.insertPageWithContent(
                MyDocumentPage(id = id, documentId = document.id, title = title, pageKey = "page_$id",
                    contentType = MyDocumentContentType.MARKDOWN, orderNumber = index),
                "text of $title",
            )
            id.toString()
        }
        document.id.toString() to pageIds
    }

    /** Runs the export that was waiting for its folder pick; [tree] null = the pick was cancelled. */
    private fun export(pending: MyDocumentsRecreationState, tree: Path?) = runBlocking {
        val job = Job()
        val shell = object : HostShell {
            override val hostScope = CoroutineScope(job + Dispatchers.Unconfined)
            override fun exitHost() = Unit
            override fun setWindowTitle(title: String) = Unit
            override fun recreateHost() = Unit
            override fun openReading() = Unit
            override fun setHistoryRoute(owner: Any, route: String) = Unit
            override fun clearHistoryRoute(owner: Any) = Unit
            override fun goBackInHistory() = false
            override fun navigate(route: String) = Unit
        }
        val picker = object : DocumentPicker {
            override suspend fun openDocuments(mimeTypes: List<String>, multiple: Boolean) = emptyList<DocumentRef>()
            override suspend fun createDocument(suggestedName: String, mimeType: String): DocumentRef? = null
            override suspend fun openDocumentTree(): DocumentRef? = null
            override suspend fun resumeDocumentTree() = tree?.let { DocumentRef(it.toUri().toString()) }
            override suspend fun resumeOpenDocuments() = emptyList<DocumentRef>()
        }
        MyDocumentsHost(
            shell = shell,
            strings = strings,
            documentPicker = picker,
            files = DesktopMyDocumentFiles { "page" },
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
            restored = pending,
        )
        withTimeout(30_000) { job.children.toList().joinAll() }
    }

    private fun block(path: Path) { Files.createDirectories(path) }

    @Test fun aPageThatCannotBeWrittenIsReportedAndTheOthersAreWritten() {
        val (_, pages) = document("Pages", "Blocked", "Later")
        block(picked.resolve("01-Blocked.md"))
        export(MyDocumentsRecreationState(pageIds = pages), picked)
        assertEquals("text of Later", Files.readString(picked.resolve("02-Later.md")))
        assertEquals(listOf(strings.errorOccurred), infos)
    }

    @Test fun oneDocumentWithAPageThatCannotBeWrittenIsReported() {
        val (id, _) = document("Single", "Blocked", "Later")
        block(picked.resolve("01-Blocked.md"))
        export(MyDocumentsRecreationState(documentIds = listOf(id)), picked)
        assertEquals("text of Later", Files.readString(picked.resolve("02-Later.md")))
        assertEquals(listOf(strings.errorOccurred), infos)
    }

    @Test fun aDocumentFolderThatCannotBeMadeIsReportedAndTheOthersAreWritten() {
        val (bad, _) = document("Bad", "Page")
        val (good, _) = document("Good", "Page")
        // A file of the same name: the folder cannot be made.
        Files.writeString(picked.resolve("Bad"), "in the way")
        export(MyDocumentsRecreationState(documentIds = listOf(bad, good), documentsBatch = true), picked)
        assertEquals("text of Page", Files.readString(picked.resolve("Good/01-Page.md")))
        assertEquals(listOf(strings.errorOccurred), infos)
    }

    @Test fun aPickedFolderThatCannotBeOpenedIsReportedForEveryKindOfExport() {
        val (id, pages) = document("Gone", "Page")
        val gone = root.resolve("gone")
        export(MyDocumentsRecreationState(pageIds = pages), gone)
        export(MyDocumentsRecreationState(documentIds = listOf(id)), gone)
        export(MyDocumentsRecreationState(documentIds = listOf(id), documentsBatch = true), gone)
        assertEquals(List(3) { strings.errorOccurred }, infos)
    }

    @Test fun aCompleteExportSaysSoAndACancelledPickSaysNothing() {
        val (_, pages) = document("Fine", "Page")
        export(MyDocumentsRecreationState(pageIds = pages), null)
        assertEquals(emptyList(), infos)
        export(MyDocumentsRecreationState(pageIds = pages), picked)
        assertEquals(listOf(strings.myDocumentExportSuccess), infos)
    }
}
