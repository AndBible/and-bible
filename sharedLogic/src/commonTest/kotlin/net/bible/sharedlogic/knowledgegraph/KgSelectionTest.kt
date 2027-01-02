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

import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.system.Versifications
import kotlin.test.Test
import kotlin.test.assertEquals

class KgSelectionTest {
    // Leningrad numbers as the Hebrew Bible does.
    private fun key(book: BibleBook, chapter: Int, verse: Int, endChapter: Int = chapter, endVerse: Int = verse) =
        keyIn("Leningrad", book, chapter, verse, endChapter, endVerse)

    private fun keyIn(
        v11nName: String, book: BibleBook, chapter: Int, verse: Int, endChapter: Int = chapter, endVerse: Int = verse,
        endBook: BibleBook = book,
    ): KgKey {
        val v11n = Versifications.instance().getVersification(v11nName)
        return KgKey.of(VerseRange(v11n, Verse(v11n, book, chapter, verse), Verse(v11n, endBook, endChapter, endVerse)))
    }

    @Test
    fun singleVerse() {
        // 1 Chr 5:35 in Hebrew is 6:9 in KJVA.
        assertEquals(KgKey.Verses(13006009, 13006009), key(BibleBook.CHR1, 5, 35))
    }

    @Test
    fun rangeInAHebrewNumberedBibleOpensTheKjvaRange() {
        // 1 Chr 6:1-66 in Hebrew is 6:16-81 in KJVA.
        assertEquals(KgKey.Verses(13006016, 13006081), key(BibleBook.CHR1, 6, 1, endVerse = 66))
        assertEquals(KgKey.Verses(13006001, 13006081), key(BibleBook.CHR1, 5, 27, endChapter = 6, endVerse = 66))
    }

    @Test
    fun psalmTitleAloneHasNoVerses() {
        assertEquals(KgKey.NoVerses, key(BibleBook.PS, 51, 1))
        assertEquals(KgKey.NoVerses, key(BibleBook.PS, 51, 1, endVerse = 2))
    }

    @Test
    fun psalmTitleWithVersesCoversTheVerses() {
        assertEquals(KgKey.Verses(19051001, 19051002), key(BibleBook.PS, 51, 1, endVerse = 4))
    }

    @Test
    fun wholeChapterFromItsIntroduction() {
        assertEquals(KgKey.Verses(19051001, 19051019), key(BibleBook.PS, 51, 0, endVerse = 21))
    }

    /**
     * Synodal Rom 14:24-26 is Rom 16:25-27 in KJVA; Rom 15 is not in the selection. Between parts of equal length the
     * first selected verse decides.
     */
    @Test
    fun versesThatKjvaHasElsewhereDoNotStretchTheRange() {
        for (v11n in listOf("Synodal", "SynodalProt")) {
            assertEquals(KgKey.Verses(45014001, 45014023), keyIn(v11n, BibleBook.ROM, 14, 1, endVerse = 26), v11n)
            assertEquals(KgKey.Verses(45014023, 45014023), keyIn(v11n, BibleBook.ROM, 14, 23, endVerse = 24), v11n)
            assertEquals(KgKey.Verses(45016025, 45016027), keyIn(v11n, BibleBook.ROM, 14, 24, endVerse = 26), v11n)
        }
    }

    @Test
    fun aSelectionGoesOnAfterVersesThatKjvaHasElsewhere() {
        // 14:23, 14:24-26 (Rom 16:25-27) and 15:1-4.
        assertEquals(KgKey.Verses(45014023, 45015004),
            keyIn("Synodal", BibleBook.ROM, 14, 23, endChapter = 15, endVerse = 4))
    }

    @Test
    fun onlyDeuterocanonicalVersesAreTheirOwnRange() {
        assertEquals(KgKey.Verses(74001001, 74001003), keyIn("Catholic", BibleBook.DAN, 3, 24, endVerse = 26))
    }

    /** Catholic Dan 3:24-90 is the Prayer of Azariah, a book of its own after Revelation in KJVA. */
    @Test
    fun deuterocanonicalAdditionsDoNotStretchTheRange() {
        for (v11n in listOf("Catholic", "Catholic2")) {
            assertEquals(KgKey.Verses(27003023, 27003023), keyIn(v11n, BibleBook.DAN, 3, 23, endVerse = 24), v11n)
            assertEquals(KgKey.Verses(27003001, 27004003), keyIn(v11n, BibleBook.DAN, 3, 1, endVerse = 100), v11n)
        }
        assertEquals(KgKey.Verses(17010003, 17010003), keyIn("Catholic2", BibleBook.ESTH, 10, 3, endVerse = 4))
    }

    @Test
    fun aRangeAcrossBooksIsOneRange() {
        assertEquals(KgKey.Verses(1050025, 2001002),
            keyIn("KJV", BibleBook.GEN, 50, 25, endBook = BibleBook.EXOD, endChapter = 1, endVerse = 2))
    }
}
