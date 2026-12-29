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
 * would lose them. But a model does not always do as it is told, so the format is read from the text.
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

        private fun isMarkup(text: String): Boolean {
            // The page sanitizes what it shows, but the HTML editor gets the text as it is: what could run a script is not HTML.
            if (ACTIVE_CONTENT.containsMatchIn(text)) return false
            val withoutTags = TAG.replace(text, "")
            // A note of the HTML editor can start with a bare line: "1. Moses<div>...</div>" is not a list item.
            if (text.lineSequence().any { MARKDOWN_LINE.containsMatchIn(it) && !BLOCK_TAG.containsMatchIn(it) }) return false
            if (MARKDOWN_INLINE.any { it.containsMatchIn(withoutTags) }) return false
            // What HTML would drop: line breaks that no tag makes, and what looks like a tag but is none.
            return '<' !in withoutTags && ('\n' !in text.trim() || BLOCK_TAG.containsMatchIn(text))
        }

        /** Models like to put HTML in a code block. */
        private val CODE_BLOCK = Regex("""```(?:html|xml)?[ \t]*\n([\s\S]*?)\n?```""", RegexOption.IGNORE_CASE)
        private val TAG = Regex("""</?[a-zA-Z][a-zA-Z0-9]*(?:\s[^<>]*)?/?>|<!--[\s\S]*?-->""")
        /** Starts a new line in HTML. */
        private val BLOCK_TAG = Regex("""<(?:br|div|p|h[1-6]|ul|ol|li|blockquote|table|tr|pre|hr)\b""", RegexOption.IGNORE_CASE)
        /** Rather too much than too little: also an "on...=" after a tag, and any entity in an address but `&amp;`. */
        private val ACTIVE_CONTENT = Regex(
            """<\s*(?:script|iframe|object|embed|style|form|meta|link|base)\b|<[\s\S]*?[\s/"']on[a-z]+\s*=|javascript:|(?:href|src)\s*=\s*["']?[^"'>]*(?:&(?!amp;)[a-z#]+[0-9a-z]*;|[\t\n])""",
            RegexOption.IGNORE_CASE)
        /** A heading, list item, quote, table row, code fence or rule at the start of a line. */
        private val MARKDOWN_LINE = Regex("""^ {0,3}(?:#{1,6}\s+\S|[-*+]\s+\S|\d{1,9}[.)]\s+\S|>\s?\S|\|.*\||```|~~~|(?:-{3,}|\*{3,})\s*$)""")
        private val MARKDOWN_INLINE = listOf(
            Regex("""\*\*[^\s*][^\n]*?\*\*"""), Regex("""(?:^|\W)__[^\s_][^\n]*?__(?:\W|$)"""), Regex("""~~[^\s~][^\n]*?~~"""),
            Regex("""(?:^|[\s(])\*[^\s*][^*\n]*\*(?:\W|$)"""), Regex("""(?:^|[\s(])_[^\s_][^_\n]*_(?:\W|$)"""),
            Regex("""`[^`\n]+`"""), Regex("""\[[^\]\n]+\]\([^)\s]+\)"""),
        )
    }
}
