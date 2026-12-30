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
        for (c in PAGE_GAP + PARAGRAPH_GAP) {
            assertTrue(!c.isWhitespace() && c.category.code[0] != 'Z', "U+" + c.code.toString(16))
        }
    }

    @Test fun halfOfAGapIsRemovedToo() {
        assertEquals("one two", ("one" + PAGE_GAP + " two").withoutPageGaps())
        assertEquals("one", ("one" + PAGE_GAP.take(1)).withoutPageGaps())
        assertEquals(" two", (PAGE_GAP.drop(1) + " two").withoutPageGaps())
    }

    @Test fun paragraphBreakLeavesOneSpaceBetweenWordsOnly() {
        val g = PARAGRAPH_GAP
        for (text in listOf("one.${g}two", "one. ${g}two", "one.  $g two", "one.$g$g two", "one.$PAGE_GAP$g${PAGE_GAP}two")) {
            assertEquals("one. two", text.withoutPageGaps())
        }
        assertEquals("one", "${g}one$g".withoutPageGaps())
        assertEquals("one “two (three", "one “${g}two (${g}three".withoutPageGaps())
        assertEquals("sagte er.“ Dann", "sagte er.“${g}Dann".withoutPageGaps())
        assertEquals("one", " $g one $g ".withoutPageGaps())
        assertEquals("one.\n\ntwo", "one.\n\n${g} two".withoutPageGaps())
        assertEquals("one\u00a0two", "one\u00a0${g}two".withoutPageGaps())
    }

    @Test fun trimmingTheEndTakesTheGapsThere() =
        assertEquals("one.", "one. $PARAGRAPH_GAP $PAGE_GAP".trimEndWithPageGaps())

    @Test fun offsetsFollowTheWordsWhenWhitespaceIsCollapsed() {
        val raw = " one.\n  ${PARAGRAPH_GAP}two  three "
        val collapsed = raw.collapseWhitespace()
        assertEquals("one. ${PARAGRAPH_GAP}two three", collapsed)
        for (word in listOf("one", "two", "three")) {
            assertEquals(collapsed.indexOf(word), raw.collapsedOffset(raw.indexOf(word)), word)
        }
        assertEquals(0, raw.collapsedOffset(-1))
        assertEquals(collapsed.length, raw.collapsedOffset(100))
    }
}
