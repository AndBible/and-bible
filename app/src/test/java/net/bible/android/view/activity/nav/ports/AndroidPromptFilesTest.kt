package net.bible.android.view.activity.nav.ports

import android.app.Activity
import android.content.pm.ProviderInfo
import kotlinx.coroutines.test.runTest
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.platform.TestDocumentProvider
import net.bible.sharedui.app.ports.DocumentRef
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class AndroidPromptFilesTest {
    @get:Rule val folder = TemporaryFolder()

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
}
