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

package net.bible.sharedlogic.knowledgegraph

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class KgStrongsTest {
    private fun check(expected: String, vararg raw: String) {
        for (text in raw) assertEquals(expected, KgStrongs.normalise(text), text)
    }

    @Test
    fun plainNumberIsKept() = check("H3110", "H3110")

    @Test
    fun leadingZerosAreDropped() = check("H430", "H0430", "H00000430")

    @Test
    fun letterSuffixIsDropped() = check("H430", "H430b", "H0430a", "H430A")

    @Test
    fun augmentedNumberWithExclamationMarkIsAccepted() {
        check("H430", "H0430!a", "H430!")
        check("G25", "G25!")
    }

    @Test
    fun lowerCaseLanguageLetterIsAccepted() {
        check("H7225", "h07225")
        check("G2258", "g2258")
    }

    @Test
    fun lemmaPrefixIsAccepted() {
        check("H7225", "strong:H7225", "Strong:H07225")
        check("G3588", "strong:g3588!a")
    }

    @Test
    fun longNumbersDoNotOverflow() = check("G123456789012345678901234567890", "G0123456789012345678901234567890")

    @Test
    fun otherTextIsNoNumber() {
        val others = listOf(
            "", "H", "G0", "H000", "430", "X430", "H-430", "H430ab", "H430 b", " H430", "H430 ", "H1732.base",
            "H430 H431", "strong:", "strong:strong:H1", "lemma:H430", "strong.base:G1510", "H\u0664\u0663", "TH8792",
        )
        for (text in others) assertNull(KgStrongs.normalise(text), text)
    }
}
