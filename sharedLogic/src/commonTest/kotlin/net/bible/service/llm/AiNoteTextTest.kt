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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import net.bible.android.database.bookmarks.TextContentType
import net.bible.android.database.mydocument.MyDocumentContentType

/** #4422: the format of a model's answer is read from the answer. */
class AiNoteTextTest {
    private fun isMarkup(answer: String) = AiNoteText.of(answer, noteIsMarkup = true).isMarkup

    @Test fun anAnswerInHtmlIsHtml() {
        for (answer in listOf(
            "<div>one</div><div>two</div>",
            "Dear all<div><br></div><div>2 * 3 * 4 = 24, snake_case_name</div>",
            """See <a href="osis://?osis=John.3.16&v11n=KJV">John 3:16</a>""",
            """<span style="background-color: rgb(255, 255, 0);">seen</span> <u>twice</u>""",
            """<a href="https://example.org/a_b_c/**x**">link</a>""",
            "<ul>\n<li>one</li>\n<li>two</li>\n</ul>",
            "1. Mooseksen kirja 1:1<div>- two</div>", "one<br>\n<u>two</u>",
            "One plain line, [sic] (as it was).",
            "Faith &amp; works", "if a < b then", "2 * 3 * 4 = 24, snake_case_name",
            // A mix: the marks are shown, the formatting stays.
            "<p>He said *agape*.<br>See <a href=\"osis://?osis=John.3.16\">John</a></p>", "# Title\n<p>one</p>", "one<br>**two**", "one<br>\ntwo", "# Title<br><div>- one</div>",
            "<!DOCTYPE html>\n<html>\n<head><style>p { color: red }</style></head>\n<body><p>- one</p></body>\n</html>",
            "<p>Grace only = enough</p>",
        )) assertTrue(isMarkup(answer), answer)
    }

    @Test fun markdownIsMarkdown() {
        for (answer in listOf(
            "# Title", "intro\n\n## Title", "**bold**", "a **bold** word", "an *italic* word", "an _italic_ word", "__bold__", "~~gone~~",
            "- one\n- two", "* one\n* two", "1. one\n2. two", "| a | b |\n|---|---|", "`code`",
            "[John 3:16](osis://?osis=John.3.16)", "one\n\ntwo", "one\ntwo",
            "a\n\n<u>b</u>\n\nc", "a\n<u>b</u>",
            "**bold** and <u>underline</u>", "<b>*italic*</b>", "> quoted", "- one", "# Title\n\n<u>underline</u>",
            // A line break is the only block tag, as models write in a table cell.
            "# Study\n\n**bold**\n\n| a | b |\n|---|---|\n| love<br>grace | c |", "| a<br/>b | c |\n|---|---|", "- one<br>two\n- three",
            "intro<br>\n1. one",
            // An address between angle brackets is a link, not a tag.
            "See <https://andbible.org> ok", "See <mail@example.org> ok",
        )) assertFalse(isMarkup(answer), answer)
    }

    @Test fun aCodeBlockAroundHtmlIsRemoved() {
        for (answer in listOf("```html\n<p>one</p>\n```", "\n```\n<p>one</p>\n```\n")) {
            val text = AiNoteText.of(answer, noteIsMarkup = true)
            assertEquals("<p>one</p>", text.text)
            assertEquals(TextContentType.HTML, text.contentType)
        }
    }

    @Test fun theAnswerForAMarkdownNoteIsMarkdownAndNotTouched() {
        for (answer in listOf("plain", "<u>x</u>", "```\n<p>one</p>\n```")) {
            val text = AiNoteText.of(answer, noteIsMarkup = false)
            assertEquals(answer, text.text)
            assertEquals(TextContentType.MARKDOWN, text.contentType)
        }
    }

    @Test fun pageTypes() {
        val html = AiNoteText.of("<p>x</p>", noteIsMarkup = true)
        assertEquals(MyDocumentContentType.OSIS, html.pageType(MyDocumentContentType.OSIS))
        assertEquals(MyDocumentContentType.HTML, html.pageType(MyDocumentContentType.HTML))
        assertEquals(MyDocumentContentType.HTML, html.pageType(MyDocumentContentType.MARKDOWN))
        assertEquals(MyDocumentContentType.HTML, html.pageType(null))
        val markdown = AiNoteText.of("**x**", noteIsMarkup = true)
        for (stored in MyDocumentContentType.entries + null) assertEquals(MyDocumentContentType.MARKDOWN, markdown.pageType(stored))
    }
}
