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
package net.bible.sharedcore.util

/**
 * The language [tag] and its shorter forms, the best first: one part less at a time from the end, as in `zh-Hant-TW`, `zh-Hant`,
 * `zh`. Underscores are read as dashes; the letter case is kept. Empty for a blank tag.
 */
fun languageTagFallbacks(tag: String): List<String> =
    generateSequence(tag.trim().replace('_', '-')) { it.substringBeforeLast('-', "") }.takeWhile { it.isNotEmpty() }.toList()

/**
 * The language [tag] with dashes, and with the code of today for the languages that Java and the app's settings call by their old
 * ones: `iw-IL` is `he-IL`, `in` is `id` and `ji` is `yi`.
 */
fun modernLanguageTag(tag: String): String {
    val dashed = tag.trim().replace('_', '-')
    val code = dashed.substringBefore('-')
    val modern = when (code.lowercase()) {
        "iw" -> "he"
        "in" -> "id"
        "ji" -> "yi"
        else -> code
    }
    return modern + dashed.removePrefix(code)
}
