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
package net.bible.sharedcore.reading

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PageGapTest {
    /**
     * Android's regex engine (ICU) matches every Unicode separator with `\s`, the JVM's does not, so a JVM test
     * cannot see a gap that whitespace normalisation breaks there (#4425).
     */
    @Test fun gapHasNoCharacterThatAnyPlatformTakesForWhitespace() {
        for (c in PAGE_GAP) {
            assertTrue(!c.isWhitespace() && c.category.code[0] != 'Z', "U+" + c.code.toString(16))
        }
    }

    @Test fun halfOfAGapIsRemovedToo() {
        assertEquals("one two", ("one" + PAGE_GAP + " two").withoutPageGaps())
        assertEquals("one", ("one" + PAGE_GAP.take(1)).withoutPageGaps())
        assertEquals(" two", (PAGE_GAP.drop(1) + " two").withoutPageGaps())
    }
}
