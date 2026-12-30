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

package net.bible.sharedui.reading.session

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class LeavingPagesTest {
    private val disposed = mutableListOf<String>()
    private val logs = mutableListOf<String>()
    private val answers = mutableMapOf<String, () -> Unit>()

    private fun TestScope.leaving() = LeavingPages<String>(backgroundScope, timeoutMs = 2_000) { logs += it }
    private fun LeavingPages<String>.leave(page: String) = leave(page, { answers[page] = it }, { disposed += page })

    @Test
    fun aPageLivesUntilItsAnswerAndIsDisposedOnce() = runTest {
        val pages = leaving()
        pages.leave("a")
        pages.leave("b")
        advanceTimeBy(500)
        assertEquals(emptyList(), disposed)
        answers.getValue("b")()
        assertEquals(emptyList(), disposed, "not inside the callback of the web engine")
        runCurrent()
        assertEquals(listOf("b"), disposed, "each page waits for its own answer")
        answers.getValue("a")()
        answers.getValue("a")()
        advanceTimeBy(5_000)
        assertEquals(listOf("b", "a"), disposed)
        assertEquals(emptyList(), logs)
    }

    @Test
    fun aPageThatNeverAnswersIsDisposedAfterTheTimeout() = runTest {
        val pages = leaving()
        pages.leave("hung")
        advanceTimeBy(1_999)
        assertEquals(emptyList(), disposed)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf("hung"), disposed)
        assertEquals(1, logs.size)
        answers.getValue("hung")()
        runCurrent()
        assertEquals(listOf("hung"), disposed, "a late answer does nothing")
    }

    @Test
    fun aPageThatAnswersAtOnceOrCannotBeAskedIsDisposedAtOnce() = runTest {
        val pages = leaving()
        pages.leave("quick", { it() }, { disposed += "quick" })
        pages.leave("broken", { error("no page") }, { disposed += "broken" })
        runCurrent()
        assertEquals(setOf("quick", "broken"), disposed.toSet())
    }

    @Test
    fun disposeAllWaitsForNoAnswer() = runTest {
        val pages = leaving()
        pages.leave("a")
        pages.leave("b")
        pages.disposeAll()
        assertEquals(listOf("a", "b"), disposed)
        advanceTimeBy(5_000)
        assertEquals(listOf("a", "b"), disposed)
    }
}
