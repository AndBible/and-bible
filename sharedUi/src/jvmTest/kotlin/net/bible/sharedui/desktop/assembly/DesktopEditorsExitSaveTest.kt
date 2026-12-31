/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */
package net.bible.sharedui.desktop.assembly

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopEditorsExitSaveTest {
    private fun onSwing(block: () -> Unit) = SwingUtilities.invokeAndWait(block)

    @Test fun theCloseGoesOnWhenThePagesHaveAnswered() {
        var answer: () -> Unit = {}
        val ends = AtomicInteger()
        val exitSave = DesktopEditorsExitSave(timeoutMs = 60_000) { answer = it }
        onSwing { exitSave.start { ends.incrementAndGet() } }
        assertEquals(0, ends.get())
        onSwing { answer() }
        assertEquals(1, ends.get())
    }

    @Test fun aPageThatNeverAnswersDoesNotStopTheClose() {
        val ended = CountDownLatch(1)
        val ends = AtomicInteger()
        var answer: () -> Unit = {}
        val exitSave = DesktopEditorsExitSave(timeoutMs = 100) { answer = it }
        onSwing { exitSave.start { ends.incrementAndGet(); ended.countDown() } }
        assertTrue(ended.await(10, TimeUnit.SECONDS))
        onSwing { answer() }
        assertEquals(1, ends.get(), "a late answer does not close a second time")
    }

    @Test fun aSaveThatThrowsDoesNotStopTheClose() {
        val ends = AtomicInteger()
        val exitSave = DesktopEditorsExitSave(timeoutMs = 60_000) { error("no engine") }
        onSwing { exitSave.start { ends.incrementAndGet() } }
        assertEquals(1, ends.get())
    }

    @Test fun anExitWithoutAWindowCloseSavesToo() {
        val saves = AtomicInteger()
        val exitSave = DesktopEditorsExitSave(timeoutMs = 60_000) { saves.incrementAndGet(); it() }
        exitSave.await()
        exitSave.await()
        assertEquals(1, saves.get(), "the pages are asked once")
    }

    @Test fun aBlockedSwingThreadDoesNotStopTheExit() {
        val release = CountDownLatch(1)
        val asked = AtomicInteger()
        SwingUtilities.invokeLater { release.await(30, TimeUnit.SECONDS) }
        try {
            val exitSave = DesktopEditorsExitSave(timeoutMs = 100) { asked.incrementAndGet() }
            val exit = Thread { exitSave.await() }.apply { start() }
            exit.join(10_000)
            assertFalse(exit.isAlive)
            assertEquals(0, asked.get())
        } finally {
            release.countDown()
        }
    }
}
