package net.bible.service.sword

import net.bible.android.control.activity.ActivityTestStrings
import net.bible.android.control.event.UserMessage
import net.bible.sharedcore.platform.CoreStrings
import okio.Path.Companion.toPath
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** #4293: a module that fails to open is reported, once per discovery pass. */
class ModuleLoadFailuresTest {
    private val emitted = mutableListOf<UserMessage.ErrorNotification>()
    private val oldEmit = ModuleLoadFailures.emit

    @BeforeTest
    fun setUp() {
        stopKoin()
        startKoin { modules(module { single<CoreStrings> { ActivityTestStrings() } }) }
        ModuleLoadFailures.emit = { emitted += it }
        flushModuleLoadFailures() // drop anything a previous test left pending
        emitted.clear()
    }

    @AfterTest
    fun tearDown() {
        ModuleLoadFailures.emit = oldEmit
        stopKoin()
    }

    @Test
    fun startupFailuresAreCoalescedIntoOneBackgroundNotification() {
        val cause = RuntimeException("boom")
        reportModuleLoadFailure("/m/a.SQLite3".toPath(), cause, startupDiscovery = true)
        reportModuleLoadFailure("/m/b.mybible".toPath(), RuntimeException("later"), startupDiscovery = true)
        reportModuleLoadFailure("/m/a.SQLite3".toPath(), cause, startupDiscovery = true)
        assertTrue(emitted.isEmpty(), "nothing is shown before the pass ends")

        flushModuleLoadFailures()

        assertEquals(1, emitted.size)
        val n = emitted.single()
        assertTrue(n.background)
        assertFalse(n.showReportButton)
        assertEquals("moduleOpenFailed a.SQLite3, b.mybible", n.text)
        assertEquals(cause, n.cause)

        flushModuleLoadFailures()
        assertEquals(1, emitted.size, "a flush with nothing pending is silent")
    }

    @Test
    fun foregroundFailureIsReportedAtOnceAsForeground() {
        reportModuleLoadFailure("/m/x.SQLite3".toPath(), RuntimeException(), startupDiscovery = false)
        val n = emitted.single()
        assertFalse(n.background)
        assertEquals("moduleOpenFailed x.SQLite3", n.text)
    }

    @Test
    fun missingStringProviderNeverThrows() {
        stopKoin()
        reportModuleLoadFailure("/m/x".toPath(), RuntimeException(), startupDiscovery = false)
        assertTrue(emitted.isEmpty())
    }
}
