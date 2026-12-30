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

package net.bible.service.llm

import net.bible.android.database.bookmarks.TextContentType
import net.bible.android.database.mydocument.MyDocumentContentType

/**
 * A text that the model wrote for a note, StudyPad entry or My Documents page, with the format it is in: [isMarkup] for HTML
 * (or OSIS), otherwise Markdown. The two are stored together (#4422), so that Markdown is never shown as plain text.
 *
 * The model is asked to keep the format of the note: Markdown has no underline or highlight, so turning a rich text into it
 * would lose them. But a model does not always do as it is told, so the format is read from the text. In a mix of the two,
 * HTML wins: a few Markdown marks are then shown as they are, but HTML taken for Markdown can lose all its formatting. The
 * page sanitizes HTML before it shows it, so this does not look for scripts.
 */
class AiNoteText private constructor(val text: String, val isMarkup: Boolean) {
    val contentType: TextContentType get() = if (isMarkup) TextContentType.HTML else TextContentType.MARKDOWN

    /** The type of a page that had the type [stored]: markup in an OSIS page is still OSIS. */
    fun pageType(stored: MyDocumentContentType?): MyDocumentContentType = when {
        !isMarkup -> MyDocumentContentType.MARKDOWN
        stored == null || stored == MyDocumentContentType.MARKDOWN -> MyDocumentContentType.HTML
        else -> stored
    }

    companion object {
        /** @param noteIsMarkup whether the text that the model worked on was HTML or OSIS. The answer for a Markdown note is Markdown. */
        fun of(answer: String, noteIsMarkup: Boolean): AiNoteText {
            if (!noteIsMarkup) return AiNoteText(answer, false)
            val text = CODE_BLOCK.matchEntire(answer.trim())?.groupValues?.get(1) ?: answer
            return AiNoteText(text, isMarkup(text))
        }

        private fun isMarkup(text: String): Boolean = when {
            BLOCK_TAG.containsMatchIn(text) -> true
            // Markdown has no line break for a table cell, so models write this tag there.
            LINE_BREAK.containsMatchIn(text) -> !MARKDOWN_LINE.containsMatchIn(text)
            else -> !MARKDOWN.containsMatchIn(TAG.replace(text, "").trim())
        }

        /** Models like to put HTML in a code block. */
        private val CODE_BLOCK = Regex("""```(?:html|xml)?[ \t]*\n([\s\S]*?)\n?```""", RegexOption.IGNORE_CASE)
        private val BLOCK_TAG = Regex("""<(?:div|p|h[1-6]|ul|ol|li|blockquote|table|tr|pre|hr)\b""", RegexOption.IGNORE_CASE)
        private val LINE_BREAK = Regex("""<br\b""", RegexOption.IGNORE_CASE)
        /** A line that starts as a heading, list item, quote or table row. */
        private val MARKDOWN_LINE = Regex("""^ *(?:(?:#{1,6}|[-*+>]|\d+[.)])\s|\|)""", RegexOption.MULTILINE)
        private val TAG = Regex("""</?[a-zA-Z][a-zA-Z0-9]*(?:\s[^<>]*)?/?>""")
        /** In a text without block tags: a line break, a heading, list item or quote, a pair of marks around text, or a link (`](`, `<https://...>`). */
        private val MARKDOWN = Regex("""\n|^(?:#{1,6}|[-*+>])\s|(?:^|\W)([*_~`])\S.*\1|\]\(|<\w+://[^\s<>]+>|<[^\s<>@]+@[^\s<>]+>""")
    }
}
