package net.bible.sharedlogic.platform.desktop.misc

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PollingSystemAppearanceTest {
    @Test fun aChangeOfTheReadValueIsReportedAndStopEndsThePollerThread() {
        val dark = java.util.concurrent.atomic.AtomicBoolean(false)
        val appearance = PollingSystemAppearance(read = { dark.get() }, intervalMs = 10)
        val changed = CountDownLatch(1)
        val stop = appearance.observe { changed.countDown() }
        assertTrue(pollerAlive())
        dark.set(true)
        assertTrue(changed.await(5, TimeUnit.SECONDS), "the flip is reported")
        assertTrue(appearance.isDark())
        stop()
        val deadline = System.currentTimeMillis() + 5_000
        while (pollerAlive() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertFalse(pollerAlive(), "no poller thread is left after the last observer stopped")
    }

    @Test fun aFailingReadCountsAsLight() {
        assertEquals(false, PollingSystemAppearance(read = { error("no native") }).isDark())
    }

    @Test fun aThrowingListenerDoesNotEndTheWatchForTheOthers() {
        val dark = java.util.concurrent.atomic.AtomicBoolean(false)
        val appearance = PollingSystemAppearance(read = { dark.get() }, intervalMs = 10)
        val seen = CountDownLatch(2)
        val stopBad = appearance.observe { error("listener bug") }
        val stopGood = appearance.observe { seen.countDown() }
        try {
            dark.set(true)
            Thread.sleep(100)
            dark.set(false)
            assertTrue(seen.await(5, TimeUnit.SECONDS), "both flips reach the good listener")
        } finally {
            stopBad(); stopGood()
        }
    }

    private fun pollerAlive() = Thread.getAllStackTraces().keys.any { it.name == "andbible-system-appearance" && it.isAlive }
}
