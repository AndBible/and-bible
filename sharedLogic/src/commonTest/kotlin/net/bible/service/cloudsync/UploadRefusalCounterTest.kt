package net.bible.service.cloudsync

import kotlin.test.Test
import kotlin.test.assertEquals

class UploadRefusalCounterTest {
    @Test fun refusalCounterShowsTheThirdPassThenEveryIntervalAfterIt() {
        val counter = UploadRefusalCounter<String>()
        val shownAt = (1..UPLOAD_REFUSED_PASSES_BEFORE_REPORT + 2 * UPLOAD_REFUSED_PASSES_BETWEEN_REPORTS + 1).filter { counter.countRefused("a") }
        assertEquals(listOf(UPLOAD_REFUSED_PASSES_BEFORE_REPORT, UPLOAD_REFUSED_PASSES_BEFORE_REPORT + UPLOAD_REFUSED_PASSES_BETWEEN_REPORTS,
            UPLOAD_REFUSED_PASSES_BEFORE_REPORT + 2 * UPLOAD_REFUSED_PASSES_BETWEEN_REPORTS), shownAt)
    }
}
