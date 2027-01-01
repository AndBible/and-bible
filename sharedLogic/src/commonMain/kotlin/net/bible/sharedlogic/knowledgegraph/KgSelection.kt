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
import org.crosswire.jsword.passage.VerseRange

/** Tobit, the first book after Revelation. The format has no data from here on. */
private const val FIRST_DEUTEROCANONICAL_CODE = 67_000_000

/**
 * The page of the verses of [range]. Every verse is converted, because the ends alone can be verses without a
 * counterpart, such as a psalm title.
 *
 * KJVA can have some of the verses far from the others: Synodal Rom 14:24-26 is Rom 16:25-27, and the additions to
 * Daniel are books of their own. A key is one range, so it is the longest run of neighbouring verses, not everything
 * from the lowest to the highest. Of equally long runs, the one with the first selected verse.
 */
fun KgKey.Companion.of(range: VerseRange): KgKey {
    val selected = range.toVerseArray().flatMap { KgVerseCodes.encode(it) }
    val codes = selected.filter { it < FIRST_DEUTEROCANONICAL_CODE }.ifEmpty { selected }
    if (codes.isEmpty()) return KgKey.NoVerses
    val runs = mutableListOf<MutableList<Int>>()
    for (code in codes.distinct().sorted()) {
        val run = runs.lastOrNull()
        if (run != null && areNeighbours(run.last(), code)) run.add(code) else runs.add(mutableListOf(code))
    }
    val longest = runs.maxOf { it.size }
    val candidates = runs.filter { it.size == longest }
    val run = codes.firstNotNullOf { code -> candidates.find { code in it.first()..it.last() } }
    return KgKey.Verses(run.first(), run.last())
}

/** Whether [next] is in the chapter of [code] or in the one after it, which can be in the next book. */
private fun areNeighbours(code: Int, next: Int): Boolean {
    val chapters = next / 1000 - code / 1000
    if (chapters <= 1) return true
    val verse = KgVerseCodes.decode(code) ?: return false
    val isLastChapter = verse.chapter == KJVA.getLastChapter(verse.book)
    return isLastChapter && next / 1000 == (code / 1_000_000 + 1) * 1000 + 1
}
