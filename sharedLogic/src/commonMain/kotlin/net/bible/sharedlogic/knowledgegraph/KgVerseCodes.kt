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
import net.bible.sharedcore.log.Log
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.VersificationsMapper

private const val TAG = "KgVerseCodes"
private const val BOOK_FACTOR = 1_000_000
private const val CHAPTER_FACTOR = 1_000

/**
 * The verse numbers of a knowledge graph module: `book * 1000000 + chapter * 1000 + verse` in KJVA, where `book` is the
 * 1-based position in [BOOKS].
 */
object KgVerseCodes {
    /** OSIS ids in the order of the module format. The order is fixed by the format, not by any library. */
    val BOOKS: List<String> = (
        "Gen Exod Lev Num Deut Josh Judg Ruth 1Sam 2Sam 1Kgs 2Kgs 1Chr 2Chr Ezra Neh Esth Job Ps Prov Eccl Song Isa " +
            "Jer Lam Ezek Dan Hos Joel Amos Obad Jonah Mic Nah Hab Zeph Hag Zech Mal Matt Mark Luke John Acts Rom " +
            "1Cor 2Cor Gal Eph Phil Col 1Thess 2Thess 1Tim 2Tim Titus Phlm Heb Jas 1Pet 2Pet 1John 2John 3John Jude " +
            "Rev Tob Jdt AddEsth Wis Sir Bar EpJer PrAzar Sus Bel PrMan 1Esd 2Esd 1Macc 2Macc"
        ).split(' ')

    /** [BOOKS] as kotlin-sword books, at the same positions. */
    private val bibleBooks: List<BibleBook?> by lazy { BOOKS.map { BibleBook.fromExactOSIS(it) } }

    /**
     * The numbers of the KJVA verses that [verse] stands for, ascending and distinct. Empty when it has no counterpart
     * there. Verse 0 (a psalm title in some versifications) is not used by the format and is left out.
     *
     * The conversion goes through KJV, so most deuterocanonical verses of a versification other than KJVA give
     * nothing (Catholic Dan 3:24-90 does give the Prayer of Azariah). Format 1 has no data for those books.
     */
    fun encode(verse: Verse): List<Int> = try {
        // Not Verse.toV11n: that makes up a similar verse when there is none.
        val mapped = VersificationsMapper.instance().mapVerse(verse, KJVA)
        mapped.asSequence()
            .filterIsInstance<Verse>()
            .mapNotNull { code(it) }
            .distinct()
            .sorted()
            .toList()
    } catch (e: Exception) {
        Log.w(TAG, "No KJVA verse for ${verse.getOsisID()} of ${verse.versification.name}", e)
        emptyList()
    }

    private fun code(verse: Verse): Int? {
        if (!KJVA.validate(verse.book, verse.chapter, verse.verse, true)) return null
        if (verse.chapter == 0 || verse.verse == 0) return null
        val book = bibleBooks.indexOf(verse.book) + 1
        if (book == 0) return null
        return book * BOOK_FACTOR + verse.chapter * CHAPTER_FACTOR + verse.verse
    }

    /** The KJVA verse with the number [code]; null when KJVA has no such verse. */
    fun decode(code: Int): Verse? {
        val parts = split(code) ?: return null
        val book = bibleBooks[parts.book - 1] ?: return null
        if (!KJVA.validate(book, parts.chapter, parts.verse, true)) return null
        return Verse(KJVA, book, parts.chapter, parts.verse)
    }

    /**
     * The OSIS id of [code], such as "Gen.22.3", by arithmetic alone, so also for books and verses that KJVA lacks.
     * Null when the code has no book in [BOOKS], or chapter or verse 0.
     */
    fun osisId(code: Int): String? = split(code)?.let { "${BOOKS[it.book - 1]}.${it.chapter}.${it.verse}" }

    private class Parts(val book: Int, val chapter: Int, val verse: Int)

    private fun split(code: Int): Parts? {
        if (code <= 0) return null
        val parts = Parts(code / BOOK_FACTOR, code % BOOK_FACTOR / CHAPTER_FACTOR, code % CHAPTER_FACTOR)
        return parts.takeIf { it.book in 1..BOOKS.size && it.chapter > 0 && it.verse > 0 }
    }
}
