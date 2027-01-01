package net.bible.android.view.activity.nav.ports

import android.content.pm.ProviderInfo
import android.system.OsConstants
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.database.IdType
import net.bible.android.database.mydocument.MyDocumentContentType
import net.bible.android.database.mydocument.MyDocumentPageWithContent
import net.bible.android.platform.ShadowSync
import net.bible.android.platform.TestDocumentProvider
import net.bible.android.view.activity.base.ActivityBase
import net.bible.sharedui.app.ports.DocumentFolderExport
import net.bible.sharedui.app.ports.DocumentRef
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** A page that could not be written must not be left out of a folder export in silence (#4463). */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK], shadows = [ShadowSync::class])
class AndroidMyDocumentFilesTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val timeout: Timeout = Timeout.seconds(120)

    private lateinit var provider: TestDocumentProvider
    private lateinit var document: File
    private lateinit var files: AndroidMyDocumentFiles
    private val tree = DocumentRef(TestDocumentProvider.TREE.toString())
    private val page = MyDocumentPageWithContent(
        id = IdType(), documentId = IdType(), title = "Page", pageKey = "page",
        contentType = MyDocumentContentType.MARKDOWN, orderNumber = 0, createdAt = 0, updatedAt = 0,
        sourcePromptId = null, languageCode = null, content = "the page",
    )

    @Before fun setup() {
        provider = Robolectric.buildContentProvider(TestDocumentProvider::class.java)
            .create(ProviderInfo().also { it.authority = TestDocumentProvider.TREE_AUTHORITY }).get()
        document = provider.holds(folder.newFile(), "")
        val activity = Mockito.mock(ActivityBase::class.java)
        Mockito.`when`(activity.contentResolver).thenReturn(RuntimeEnvironment.getApplication().contentResolver)
        files = AndroidMyDocumentFiles(activity, { error("not used") }, { null })
    }

    @After fun resetSync() = ShadowSync.reset()

    private suspend fun assertFails(export: suspend () -> Boolean) {
        val result = runCatching { export() }
        assertTrue("$result", result.exceptionOrNull() is IOException)
    }

    @Test fun aPageIsWrittenIntoTheFolder() = runTest {
        assertTrue(files.exportPagesToFolder(listOf(page), tree))
        assertEquals("the page", document.readText())
    }

    @Test fun aProviderThatGivesNoStreamIsAFailedExport() = runTest {
        provider.givesNoStream = true
        assertFails { files.exportPagesToFolder(listOf(page), tree) }
    }

    @Test fun aStorageThatFailsAfterTheLastWriteIsAFailedExport() = runTest {
        ShadowSync.errno = OsConstants.EIO
        assertFails { files.exportPagesToFolder(listOf(page), tree) }
    }

    @Test fun aFileThatCannotBeCreatedIsAFailedExport() = runTest {
        provider.failingCreations = 1
        assertFails { files.exportPagesToFolder(listOf(page), tree) }
    }

    @Test fun aFolderThatCannotBeCreatedIsAFailedExport() = runTest {
        provider.failingCreations = 1
        assertFails { files.exportDocumentsToFolder(listOf(DocumentFolderExport("Notes", listOf(page))), tree) }
    }

    @Test fun aPageThatFailsDoesNotKeepTheOthersFromBeingWritten() = runTest {
        provider.failingCreations = 1
        assertFails { files.exportPagesToFolder(listOf(page.copy(content = "lost"), page), tree) }
        assertEquals("the page", document.readText())
    }

    /** Runs [export], cancels it when it asks for its first file or folder, and tells how many it asked for. */
    private fun creationsOfACancelledExport(export: suspend () -> Unit): Int = runBlocking {
        val job = launch(start = CoroutineStart.LAZY) { export() }
        provider.onCreation = { job.cancel() }
        job.join()
        assertTrue(job.isCancelled)
        provider.created
    }

    /** The first page fails as well: a cancellation seen only while a page is written would stop the loop anyway. */
    @Test fun aCancelledExportWritesNoFurtherPage() {
        provider.failingCreations = 1
        assertEquals(1, creationsOfACancelledExport { files.exportPagesToFolder(listOf(page, page), tree) })
    }

    @Test fun aCancelledExportCreatesNoFurtherFolder() {
        val export = DocumentFolderExport("Notes", emptyList())
        assertEquals(1, creationsOfACancelledExport { files.exportDocumentsToFolder(listOf(export, export), tree) })
    }

    @Test fun aFolderThatFailsDoesNotKeepTheOthersFromBeingWritten() = runTest {
        provider.failingCreations = 1
        val export = DocumentFolderExport("Notes", listOf(page))
        assertFails { files.exportDocumentsToFolder(listOf(export, export), tree) }
        assertEquals("the page", document.readText())
    }
}
