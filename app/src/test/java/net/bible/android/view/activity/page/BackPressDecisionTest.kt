/*
 * Copyright (c) 2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.android.view.activity.page

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackPressDecisionTest {

    @Test
    fun nullPreviousPressDoesNotFinish() {
        assertFalse(shouldFinishOnSecondBackPress(null, 10_000L))
    }

    @Test
    fun recentPressFinishes() {
        assertTrue(shouldFinishOnSecondBackPress(9_500L, 10_000L))
    }

    @Test
    fun pressAtWindowBoundaryFinishes() {
        assertTrue(shouldFinishOnSecondBackPress(9_000L, 10_000L))
    }

    @Test
    fun stalePressDoesNotFinish() {
        assertFalse(shouldFinishOnSecondBackPress(8_999L, 10_000L))
    }
}
