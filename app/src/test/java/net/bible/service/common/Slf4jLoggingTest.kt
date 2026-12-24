package net.bible.service.common

import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import org.crosswire.common.util.LoggerFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * kotlin-sword logs through slf4j. Without a provider that matches the resolved slf4j-api, every message is
 * silently dropped, and a failure such as a broken search index build leaves no trace in a bug report (#4347).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class Slf4jLoggingTest {
    @Test fun libraryWarningsReachLogcat() {
        LoggerFactory.getLogger("Slf4jLoggingTest").warn("marker {}", 4347, IllegalStateException("boom"))
        val logged = ShadowLog.getLogs().filter { it.msg.contains("marker 4347") }
        assertTrue("nothing in logcat", logged.isNotEmpty())
        assertTrue("the exception is missing", logged.any { it.throwable?.message == "boom" || it.msg.contains("boom") })
    }

    /** Bug reports attach logcat: the library's routine messages (one per odd module config entry) stay out of it. */
    @Test fun libraryInfoStaysOutOfLogcat() {
        val log = LoggerFactory.getLogger("org.crosswire.jsword.Slf4jLoggingTest")
        log.info("quiet marker")
        log.warn("loud marker")
        val logged = ShadowLog.getLogs().map { it.msg }
        assertTrue("info reached logcat", logged.none { "quiet marker" in it })
        assertTrue("warnings are lost", logged.any { "loud marker" in it })
    }
}
