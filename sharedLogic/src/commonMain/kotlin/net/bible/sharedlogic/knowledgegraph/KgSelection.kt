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

import org.crosswire.jsword.passage.VerseRange

/**
 * The page of the verses of [range]: from the lowest to the highest KJVA verse that any of them has. Every verse is
 * converted, because the ends alone can be verses without a counterpart, such as a psalm title.
 */
fun KgKey.Companion.of(range: VerseRange): KgKey {
    val codes = range.toVerseArray().flatMap { KgVerseCodes.encode(it) }
    return if (codes.isEmpty()) KgKey.NoVerses else KgKey.Verses(codes.min(), codes.max())
}
