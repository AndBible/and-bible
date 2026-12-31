package net.bible.android.view.activity.nav.ports

import android.app.Activity
import android.content.pm.ProviderInfo
import android.system.OsConstants
import kotlinx.coroutines.test.runTest
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.platform.ShadowSync
import net.bible.android.platform.TestDocumentProvider
import net.bible.sharedui.app.ports.DocumentRef
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK], shadows = [ShadowSync::class])
class AndroidPromptFilesTest {
    @get:Rule val folder = TemporaryFolder()

    @After fun resetSync() = ShadowSync.reset()

    /** Since Android 10 the mode "w" leaves the rest of a longer file after the new content (#4462). */
    @Test fun anExportReplacesALargerDocumentCompletely() = runTest {
        val authority = "net.bible.test.prompts"
        val provider = Robolectric.buildContentProvider(TestDocumentProvider::class.java)
            .create(ProviderInfo().also { it.authority = authority }).get()
        val document = provider.holds(folder.newFile(), "older prompts, and many more of them")
        val activity = Robolectric.buildActivity(Activity::class.java).get()

        AndroidPromptFiles(activity).write(DocumentRef("content://$authority/document/prompts.csv"), "new prompts")

        assertEquals("new prompts", document.readText())
    }

    /** Android's stream drops the errors of its `close()` (#4463). */
    @Test fun aStorageThatFailsAfterTheLastWriteIsAFailedExport() = runTest {
        val authority = "net.bible.test.prompts"
        Robolectric.buildContentProvider(TestDocumentProvider::class.java)
            .create(ProviderInfo().also { it.authority = authority }).get().holds(folder.newFile(), "")
        val activity = Robolectric.buildActivity(Activity::class.java).get()
        ShadowSync.errno = OsConstants.EIO

        val failure = runCatching {
            AndroidPromptFiles(activity).write(DocumentRef("content://$authority/document/prompts.csv"), "new prompts")
        }.exceptionOrNull()

        assertTrue("$failure", failure is IOException)
    }
}
