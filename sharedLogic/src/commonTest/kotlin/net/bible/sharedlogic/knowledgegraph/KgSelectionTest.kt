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
    private val hebrew = Versifications.instance().getVersification("Leningrad")

    private fun key(book: BibleBook, chapter: Int, verse: Int, endChapter: Int = chapter, endVerse: Int = verse) =
        KgKey.of(VerseRange(hebrew, Verse(hebrew, book, chapter, verse), Verse(hebrew, book, endChapter, endVerse)))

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
}
