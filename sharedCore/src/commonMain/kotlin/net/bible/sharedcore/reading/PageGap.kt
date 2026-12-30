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

/**
 * Stands in verse text for the two characters that the page counts in selection offsets before a MyBible Strong's
 * number (the gap in S.vue), although they are not verse text. It is as long as the gap, so that the text can be cut
 * with those offsets; remove it with [withoutPageGaps] after cutting.
 *
 * Its characters (word joiners) must not be whitespace for any regex engine: Android's `\s` matches a non-breaking
 * space, the JVM's does not.
 */
const val PAGE_GAP = "\u2060\u2060"

/** This text, already cut with selection offsets, without the [PAGE_GAP]s that only made the offsets fit. */
fun String.withoutPageGaps(): String = replace("\u2060", "")
