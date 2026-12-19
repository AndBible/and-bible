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

    @Test fun aNativeLinkageErrorInTheReadCountsAsLight() {
        assertEquals(false, PollingSystemAppearance(read = { throw UnsatisfiedLinkError("skiko") }).isDark())
        assertEquals(false, PollingSystemAppearance(read = { throw ExceptionInInitializerError("skiko") }).isDark())
    }

    @Test fun aListenerThrowingAnErrorKeepsThePollerAlive() {
        val dark = java.util.concurrent.atomic.AtomicBoolean(false)
        val appearance = PollingSystemAppearance(read = { dark.get() }, intervalMs = 10)
        val darkSeen = CountDownLatch(1)
        val lightSeen = CountDownLatch(1)
        val stopBad = appearance.observe { throw NoClassDefFoundError("listener") }
        val stopGood = appearance.observe { if (appearance.isDark()) darkSeen.countDown() else lightSeen.countDown() }
        try {
            dark.set(true)
            assertTrue(darkSeen.await(5, TimeUnit.SECONDS), "the dark flip reaches the good listener")
            dark.set(false)
            assertTrue(lightSeen.await(5, TimeUnit.SECONDS), "the poller survived the Error and reports the next flip")
        } finally {
            stopBad(); stopGood()
        }
    }

    @Test fun aThrowingListenerDoesNotEndTheWatchForTheOthers() {
        val dark = java.util.concurrent.atomic.AtomicBoolean(false)
        val appearance = PollingSystemAppearance(read = { dark.get() }, intervalMs = 10)
        val darkSeen = CountDownLatch(1)
        val lightSeen = CountDownLatch(1)
        val stopBad = appearance.observe { error("listener bug") }
        val stopGood = appearance.observe { if (appearance.isDark()) darkSeen.countDown() else lightSeen.countDown() }
        try {
            dark.set(true)
            assertTrue(darkSeen.await(5, TimeUnit.SECONDS), "the dark flip reaches the good listener")
            dark.set(false)
            assertTrue(lightSeen.await(5, TimeUnit.SECONDS), "the light flip reaches it too")
        } finally {
            stopBad(); stopGood()
        }
    }

    private fun pollerAlive() = Thread.getAllStackTraces().keys.any { it.name == "andbible-system-appearance" && it.isAlive }
}
