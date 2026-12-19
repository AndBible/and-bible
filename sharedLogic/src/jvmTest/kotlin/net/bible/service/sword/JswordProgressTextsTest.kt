package net.bible.service.sword

import net.bible.android.control.activity.ActivityTestStrings
import org.crosswire.common.progress.JobManager
import org.crosswire.common.progress.ProgressTexts
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class JswordProgressTextsTest {
    @AfterTest fun restore() = ProgressTexts.reset()

    @Test
    fun jswordJobTextsComeFromTheAppStrings() {
        configureJswordProgressTexts { ActivityTestStrings() }
        assertEquals("installingBook KJV", ProgressTexts.installingBook!!("KJV"))
        assertEquals("downloadingFiles", ProgressTexts.downloadingFiles!!())
        assertEquals("installInitializing", ProgressTexts.initializing!!())
        assertEquals("installCopyingConfig", ProgressTexts.copyingConfigFile!!())
        val job = JobManager.createJob("app-strings-done")
        job.done()
        assertEquals("progressDone", job.sectionName)
    }
}
