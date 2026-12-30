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

/**
 * Stands in verse text for the one character that the page counts for a paragraph break inside a verse (Div.vue,
 * Pb.vue), in the same way as [PAGE_GAP]. An invisible separator, not whitespace for any regex engine either.
 */
const val PARAGRAPH_GAP = "\u2063"

private val wordJoiners = Regex("\u2060+")
private val paragraphBreaks = Regex("[ \t\r\n]*\u2063[ \t\r\n\u2063]*")
private val whitespaceRuns = Regex("\\s+")

/**
 * This text, already cut with selection offsets, without the [PAGE_GAP]s and [PARAGRAPH_GAP]s that only made the
 * offsets fit. A paragraph break between two words leaves one space, whether the module has none or several there, and
 * nothing at the start or end of the text. A blank line that the app put between two verses stays.
 */
fun String.withoutPageGaps(): String {
    val text = replace(wordJoiners, "")
    return text.replace(paragraphBreaks) { match ->
        val before = text.getOrNull(match.range.first - 1)
        val after = text.getOrNull(match.range.last + 1)
        when {
            before == null || after == null -> ""
            "\n\n" in match.value -> "\n\n"
            match.value.any { it.isWhitespace() } -> " "
            before.isWhitespace() || after.isWhitespace() || text.opensAt(match.range.first - 1) -> ""
            else -> " "
        }
    }
}

/** [withoutPageGaps] of a text that more words follow: a paragraph break at its end keeps them apart. */
fun String.withoutPageGapsBeforeText(): String = (this + "x").withoutPageGaps().dropLast(1)

/** [withoutPageGaps] of a text that follows other words: a paragraph break at its start keeps them apart. */
fun String.withoutPageGapsAfterText(): String = ("x$this").withoutPageGaps().drop(1)

/** Whether an opening quotation mark or bracket is at [index]. `“` closes a quotation in some languages. */
private fun String.opensAt(index: Int): Boolean = when (this[index].category) {
    CharCategory.START_PUNCTUATION -> true
    CharCategory.INITIAL_QUOTE_PUNCTUATION -> index == 0 || this[index - 1].isWhitespace()
    else -> false
}

/** [trimEnd] that also removes the [PAGE_GAP]s and [PARAGRAPH_GAP]s at the end. Offsets into the text stay valid. */
fun String.trimEndWithPageGaps(): String = trimEnd { it.isWhitespace() || it in PAGE_GAP || it in PARAGRAPH_GAP }

/** This text with single spaces for whitespace. Selection offsets into this text need [collapsedOffset]. */
fun String.collapseWhitespace(): String = replace(whitespaceRuns, " ").trim()

/** Where [offset], a selection offset into this text, is in [collapseWhitespace] of it. */
fun String.collapsedOffset(offset: Int): Int =
    minOf(take(offset.coerceAtLeast(0)).replace(whitespaceRuns, " ").trimStart().length, collapseWhitespace().length)
