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

import net.bible.android.database.bookmarks.KJVA
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.system.Versifications
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class KgVerseCodesTest {
    private fun verse(v11n: String, book: BibleBook, chapter: Int, verse: Int) =
        Verse(Versifications.instance().getVersification(v11n), book, chapter, verse)

    private fun encode(v11n: String, book: BibleBook, chapter: Int, verse: Int) =
        KgVerseCodes.encode(verse(v11n, book, chapter, verse))

    @Test
    fun genesisVerseGoesBothWays() {
        assertEquals(listOf(1022003), KgVerseCodes.encode(Verse(KJVA, BibleBook.GEN, 22, 3)))
        assertEquals(Verse(KJVA, BibleBook.GEN, 22, 3), KgVerseCodes.decode(1022003))
        assertEquals("Gen.22.3", KgVerseCodes.osisId(1022003))
    }

    @Test
    fun kjvVerseKeepsItsNumbers() {
        assertEquals(listOf(13006009), encode("KJV", BibleBook.CHR1, 6, 9))
    }

    @Test
    fun hebrewNumberingIsConverted() {
        assertEquals(listOf(13006009), encode("Leningrad", BibleBook.CHR1, 5, 35))
    }

    @Test
    fun verseWithoutCounterpartGivesNothing() {
        assertEquals(emptyList(), encode("Synodal", BibleBook.DAN, 3, 34))
    }

    @Test
    fun psalmTitleVerseKeepsOnlyRealVerses() {
        assertEquals(emptyList(), encode("Leningrad", BibleBook.PS, 51, 1))
        assertEquals(listOf(19018001), encode("Leningrad", BibleBook.PS, 18, 2))
        assertEquals(listOf(19051001), encode("Leningrad", BibleBook.PS, 51, 3))
    }

    @Test
    fun thirdJohnFifteenthVerseBelongsToTheFourteenth() {
        assertEquals(listOf(64001014), encode("NRSV", BibleBook.JOHN3, 1, 15))
    }

    @Test
    fun oneVerseCanMapToSeveral() {
        assertEquals(listOf(11020002, 11020003), encode("Leningrad", BibleBook.KGS1, 20, 3))
        assertEquals(listOf(23063019, 23064001), encode("Leningrad", BibleBook.ISA, 63, 19), "over a chapter boundary")
    }

    /** Leningrad Neh 7:68 is the camels and donkeys; it lacks the horses and mules of KJV 7:68 (#4471). */
    @Test
    fun hebrewVerseAfterOneThatIsMissingThere() {
        assertEquals(listOf(16007067), encode("Leningrad", BibleBook.NEH, 7, 67))
        assertEquals(listOf(16007069), encode("Leningrad", BibleBook.NEH, 7, 68))
        assertEquals(listOf(16007070), encode("Leningrad", BibleBook.NEH, 7, 69))
    }

    @Test
    fun deuterocanonicalCodeDecodes() {
        assertEquals(Verse(KJVA, BibleBook.TOB, 1, 1), KgVerseCodes.decode(67001001))
        assertEquals(listOf(67001001), KgVerseCodes.encode(Verse(KJVA, BibleBook.TOB, 1, 1)))
    }

    @Test
    fun nonsenseCodesDecodeToNothing() {
        // Negative, no book, book past the list, chapter 0, verse 0, no such chapter, no such verse, EpJer (not in KJVA)
        for (code in listOf(-1, 0, 1001, 82001001, Int.MAX_VALUE, 1000001, 1001000, 1051001, 1001032, 73001001)) {
            assertNull(KgVerseCodes.decode(code), "$code")
        }
    }

    @Test
    fun osisIdIsArithmeticOnly() {
        assertEquals("EpJer.1.1", KgVerseCodes.osisId(73001001))
        assertEquals("Gen.99.999", KgVerseCodes.osisId(1099999))
        for (code in listOf(-1, 0, 1001, 82001001, 1000001, 1001000)) assertNull(KgVerseCodes.osisId(code), "$code")
    }
}
