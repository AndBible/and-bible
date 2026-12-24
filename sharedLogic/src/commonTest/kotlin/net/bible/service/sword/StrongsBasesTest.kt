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

import kotlin.test.Test
import kotlin.test.assertEquals

class StrongsBasesTest {
    private val forms = StrongsForms("G2258\tG1510\tV-IAI-1S V-IAI-3S\nG1492\tG1492\tV-RAI-1S\nG1492\tG3708\tV-2AAI-3S\n")

    private fun assertLemmas(vararg cases: Triple<String, String?, String>) {
        for ((lemma, morph, expected) in cases) assertEquals(expected, lemmaWithBases(lemma, morph, forms), "$lemma / $morph")
    }

    private fun assertUntouched(vararg cases: Pair<String, String?>) =
        assertLemmas(*cases.map { (lemma, morph) -> Triple(lemma, morph, lemma) }.toTypedArray())

    @Test fun aGreekFormGetsItsBase() = assertLemmas(
        Triple("strong:G2258", null, "strong:G2258 strong.base:G1510"),
        Triple("strong:G02258", null, "strong:G02258 strong.base:G1510"),
        Triple("Strong:G2258", null, "Strong:G2258 strong.base:G1510"),
        Triple("strong:g2258", "robinson:V-PAI-1S", "strong:g2258 strong.base:G1510"),
    )

    @Test fun theBaseDirectlyFollowsItsNumber() = assertLemmas(
        Triple("strong:G2258 lemma.TR:\u03b7\u03bd", null, "strong:G2258 strong.base:G1510 lemma.TR:\u03b7\u03bd"),
        Triple("lemma.TR:a b  strong:G2258  x:y ", null, "lemma.TR:a b  strong:G2258 strong.base:G1510  x:y "),
        Triple("strong:G2258 ", null, "strong:G2258 strong.base:G1510 "),
        Triple(
            "strong:G2258 strong.unsure:G2258 strong.alt:G26 strong.alt:G27 strong:G26", null,
            "strong:G2258 strong.base:G1510 strong.unsure:G2258 strong.alt:G26 strong.alt:G27 strong:G26",
        ),
    )

    @Test fun eachNumberGetsItsOwnBase() = assertLemmas(
        Triple("strong:G2258 strong:G26", null, "strong:G2258 strong.base:G1510 strong:G26"),
        Triple("strong:G26 strong:G2258", null, "strong:G26 strong:G2258 strong.base:G1510"),
        Triple("strong:H1961 strong:G2258", null, "strong:H1961 strong:G2258 strong.base:G1510"),
        Triple("strong:G2258 strong:G2258", null, "strong:G2258 strong.base:G1510 strong:G2258 strong.base:G1510"),
        Triple("strong:G2258 strong.base:G9 strong:G2258", null, "strong:G2258 strong.base:G9 strong:G2258 strong.base:G1510"),
    )

    @Test fun theRobinsonCodeDecidesBetweenBases() {
        assertLemmas(
            Triple("strong:G1492", "robinson:V-2AAI-3S", "strong:G1492 strong.base:G3708"),
            Triple("strong:G1492", "strongMorph:TG5627 Robinson:V-2AAI-3S ", "strong:G1492 strong.base:G3708"),
        )
        assertUntouched(
            "strong:G1492" to null,
            "strong:G1492" to "",
            "strong:H1961" to "oshm:HC/Vqw3ms",
            "strong:H1961 strong:G1492" to "oshm:HC/Vqw3ms oshm:HVqp3ms",
            "strong:G1492" to "robinson:V-RAI-1S",
            "strong:G1492" to "robinson:V-2AAI-3P",
            "strong:G1492" to "packard:V-2AAI-3S",
        )
    }

    @Test fun severalCodesArePairedByPositionOnlyWhenTheCountsMatch() {
        assertLemmas(
            Triple("strong:G3588 strong:G1492", "robinson:T-NSM robinson:V-2AAI-3S", "strong:G3588 strong:G1492 strong.base:G3708"),
            Triple("strong:G1492 lemma.TR:x strong:G1492", "robinson:V-RAI-1S robinson:V-2AAI-3S", "strong:G1492 lemma.TR:x strong:G1492 strong.base:G3708"),
            // A number with one base needs no code.
            Triple("strong:G2258 strong:G1492", "robinson:V-2AAI-3S", "strong:G2258 strong.base:G1510 strong:G1492"),
        )
        assertUntouched(
            "strong:G3588 strong:G1492" to "robinson:T-NSM robinson:V-RAI-1S",
            "strong:G3588 strong:G1492" to "robinson:V-2AAI-3S",
            "strong:G1492" to "robinson:V-2AAI-3S robinson:V-2AAI-3S",
        )
    }

    @Test fun everythingElseIsLeftByteIdentical() = assertUntouched(
        "" to null,
        "strong:G2258 strong.base:G1510" to null,
        "strong:G2258 lemma.TR:x strong.base:G1510" to null,
        "strong:G2258 strong.unsure:G2258 strong.alt:G26 strong.base:G1510" to null,
        "strong:G1492 strong.base:G1492" to "robinson:V-2AAI-3S",
        "strong:G1510" to null,
        "strong:G26  lemma.TR:x " to null,
        "strong:H1961" to null,
        "strong:H02258" to null,
        "strong:2258" to null,
        "strong:G2258a" to null,
        "strong:" to null,
        "strong: " to null,
        "lemma.TR:G2258" to null,
        "x-Strongs:G2258" to null,
        "strong.base:G1510" to null,
        "G2258" to null,
    )
}
