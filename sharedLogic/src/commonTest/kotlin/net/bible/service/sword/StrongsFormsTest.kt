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
package net.bible.service.sword

import okio.ByteString.Companion.encodeUtf8
import org.crosswire.jsword.book.study.StrongsGreekForms
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StrongsFormsTest {
    private val forms = StrongsForms("G2258\tG1510\tV-IAI-1S V-IAI-3S\nG1492\tG1492\tV-RAI-1S\nG1492\tG3708\tV-2AAI-3S\n")

    @Test fun aFormWithOneBaseHasItWithAnyCodeOrNone() {
        for (code in listOf(null, "V-IAI-3S", "V-PAI-1S")) assertEquals("G1510", forms.base("G2258", code), "$code")
    }

    @Test fun theCodeDecidesBetweenSeveralBases() {
        assertEquals("G3708", forms.base("G1492", "V-2AAI-3S"))
        assertNull(forms.base("G1492", "V-RAI-1S"), "know: G1492 is the dictionary form")
        assertNull(forms.base("G1492", null), "undecided")
        for (inexact in listOf("V-2AAI-3P", "V-2AAI", "v-2aai-3s", "")) assertNull(forms.base("G1492", inexact), inexact)
    }

    @Test fun otherNumbersHaveNoBase() {
        for (number in listOf("G1510", "G3708", "H2258", "2258", "G", "")) assertNull(forms.base(number, null), number)
    }

    @Test fun aFamilyIsTheNumberItsDictionaryFormsAndTheirOtherForms() {
        assertEquals(setOf("G2258", "G1510"), forms.family("G1510"))
        assertEquals(setOf("G2258", "G1510"), forms.family("G2258"))
        assertEquals(setOf("G1492", "G3708"), forms.family("G1492"))
        assertEquals(setOf("G1492", "G3708"), forms.family("G3708"))
        assertEquals(setOf("G26"), forms.family("G26"))
        assertEquals(setOf("H1961"), forms.family("H1961"))
    }

    @Test fun numbersMayBePaddedOrInLowerCase() {
        for (number in listOf("G02258", "g2258", "g02258")) {
            assertEquals("G1510", forms.base(number, null), number)
            assertEquals(setOf("G2258", "G1510"), forms.family(number), number)
        }
        assertEquals("G3708", forms.base("g01492", "V-2AAI-3S"))
    }

    @Test fun aBrokenTableIsRefused() {
        for (line in listOf("G2258 G1510 V-IAI-1S", "G2258\tG1510", "G2258\t1510\tV-IAI-1S", "form\tbase\tcodes")) {
            assertFailsWith<IllegalArgumentException>(line) { StrongsForms(line) }
        }
    }

    // ---- the embedded table

    @Test fun theEmbeddedTableIsTheReviewedOne() {
        assertEquals("3a5f1cd50d5516dd94b96d23d55bf16e5c80060f2641bd0ef7193dc4fa3d551b", StrongsGreekForms.tsv().encodeUtf8().sha256().hex())
    }

    @Test fun everyLineOfTheEmbeddedTableIsUsed() {
        val lines = StrongsGreekForms.tsv().trimEnd('\n').lines()
        assertEquals(59, lines.size)
        for (line in lines) {
            val (form, base, codes) = line.split('\t')
            for (code in codes.split(' ')) assertEquals(base.takeIf { it != form }, StrongsForms.shared.base(form, code), "$form $code")
            assertTrue(base in StrongsForms.shared.family(form), line)
            assertTrue(form in StrongsForms.shared.family(base), line)
        }
    }

    @Test fun commonFormsHaveTheirDictionaryForm() {
        val shared = StrongsForms.shared
        assertEquals(listOf("G1510", "G3004", "G4771"), listOf("G2258", "G2036", "G5213").map { shared.base(it, null) })
        assertTrue(shared.family("G1510").containsAll(listOf("G1510", "G2258", "G2076", "G1488", "G5607")))
        assertEquals(shared.family("G1510"), shared.family("G2258"))
    }

    /** Not symmetric: G1492 is a dictionary form of its own, so it does not take the other forms of G3708. */
    @Test fun theFamiliesOfKnowAndSeeDiffer() {
        assertEquals(setOf("G1492", "G3708"), StrongsForms.shared.family("G1492"))
        assertEquals(setOf("G3708", "G1492", "G2400", "G3700"), StrongsForms.shared.family("G3708"))
    }

    // ---- query expansion

    private val group = "(strong:g2258 strong:g1510)"

    @Test fun aTermBecomesTheGroupOfItsFamily() {
        val cases = listOf(
            "strong:g2258" to group,
            "strong:G02258" to group,
            "strong:g1510" to "(strong:g1510 strong:g2258)",
            "+strong:g2258" to "+$group",
            "-strong:g2258" to "-$group",
            "!strong:g2258" to "!$group",
            "NOT strong:g2258" to "NOT $group",
            "lamp AND strong:g2258" to "lamp AND $group",
            "+lamp +strong:g2258 -strong:g1492" to "+lamp +$group -(strong:g1492 strong:g3708)",
            "+[Mat-Rev] strong:g2258" to "+[Mat-Rev] $group",
            "(lamp OR strong:g2258)" to "(lamp OR $group)",
            "(strong:g2258)" to "($group)",
            "\"strong:g2258\"" to group,
            "+\"strong:g2258\"" to "+$group",
            "strong:\"g2258\"" to group,
            "-strong:\"g2258\"" to "-$group",
        )
        for ((query, expected) in cases) assertEquals(expected, expandStrongs(query, forms), query)
    }

    @Test fun everythingElseStaysAsItIs() {
        for (query in listOf(
            "", " ", "lamp", "strong:h1961", "strong:g26", "strong:g2258*", "strong:g225?", "strong:g0*2258", "strong:g2258~", "strong:g2258^2",
            "strong:g2258!a", "strong:", "strong:(g2258 OR g26)", "[strong:g2258]", "+[strong:g2258 TO strong:g2259]", "{strong:g2258 TO x}",
            "\"strong:g2258 lamp\"", "\"strong:g2258 strong:g1510\"", "\"strong:g2258\"~2", "content:\"strong:g2258\"", "\"strong:h1961\"",
            "\"the lamp\"", "a\\ strong:g2258", "\"open strong:g2258", "[open strong:g2258", "lamp ] strong", "}", "lamp\\", "\"lamp\\",
        )) assertEquals(query, expandStrongs(query, forms), query)
    }

    @Test fun expandingTwiceChangesNothing() {
        for (table in listOf(forms, StrongsForms.shared)) {
            for (number in listOf("g2258", "g1510", "g1492", "g3708", "g26")) {
                for (query in listOf("strong:$number", "+lamp -strong:$number", "(strong:$number OR strong:g2258)", "\"strong:$number\"", "(strong:g1510 strong:$number)")) {
                    val once = expandStrongs(query, table)
                    assertEquals(once, expandStrongs(once, table), query)
                }
            }
        }
    }
}
