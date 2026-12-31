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
package net.bible.sharedlogic.markdown

import net.bible.service.format.codePointText
import net.bible.service.format.htmlEntityCodePoints
import net.bible.service.format.windowsCodePoints
import net.bible.service.sword.mydocument.escapeXml11
import net.bible.sharedlogic.text.HtmlEntities

/**
 * Converts an HTML page, as imported from a file, written in the HTML editor or answered by an AI, to well-formed XHTML,
 * so that it goes through the XML pipeline as elements and gets scroll anchors in its text like a Markdown page (#4431).
 * [HtmlToXhtml] is not enough: it expects generated HTML in which only void tags are not closed.
 *
 * It accepts every input and follows an HTML parser in what real pages need: optional end tags, wrongly nested and stray
 * end tags, all forms of attributes. Only the content of the body is kept, and what is not a
 * whole tag is text.
 *
 * This does not make the page safe to show; BibleView cleans it (`cleanHtmlPage`).
 *
 * The output decides the ordinals of the anchors, and bookmarks of a page are stored as those ordinals. A later change to
 * the dropped tags, the entities or the nesting moves the bookmarks of existing pages (compare `addAnchors`).
 */
object HtmlPageToXhtml {
    fun toXhtml(html: String): String = Converter(html).convert()

    private val VOID = setOf("area", "br", "col", "embed", "hr", "img", "input", "param", "source", "track", "wbr")

    private val DROPPED_WITH_CONTENT = setOf("script", "style", "title", "template", "iframe")

    /**
     * Only the tags go. An HTML parser reads the content of some of these as plain text and would show the anchors put in it;
     * `bva` is the element of our own anchors.
     */
    private val DROPPED_TAGS = setOf(
        "html", "head", "body", "base", "link", "meta", "frame", "frameset", "form", "textarea", "select", "option", "optgroup",
        "noscript", "noembed", "noframes", "xmp", "listing", "plaintext", "bva",
    )

    private val FORMATTING = setOf("b", "big", "code", "em", "font", "i", "s", "small", "span", "strike", "strong", "tt", "u")

    private val CLOSES_PARAGRAPH = setOf(
        "address", "article", "aside", "blockquote", "center", "details", "dd", "dialog", "dir", "div", "dl", "dt", "fieldset",
        "figcaption", "figure", "footer", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hgroup", "hr", "li", "main", "menu", "nav",
        "ol", "p", "pre", "section", "summary", "table", "ul",
    )

    private val CELL = setOf("td", "th", "caption")
    private val TABLE = setOf("table")
    private val TABLE_PARTS = setOf("table", "thead", "tbody", "tfoot", "tr", "td", "th", "caption", "colgroup")
    private val ROW_LEVEL = setOf("tr", "td", "th", "caption", "colgroup")

    /** The elements that a start tag ends, and the elements outside which it does not look for them. */
    private val IMPLIED_ENDS: Map<String, Pair<Set<String>, Set<String>>> = buildMap {
        put("li", setOf("li") to setOf("ul", "ol", "menu", "dir") + CELL)
        for (name in listOf("dt", "dd")) put(name, setOf("dt", "dd") to setOf("dl") + CELL)
        for (name in listOf("td", "th")) put(name, CELL to TABLE)
        put("tr", ROW_LEVEL to TABLE)
        for (name in listOf("thead", "tbody", "tfoot")) put(name, ROW_LEVEL + setOf("thead", "tbody", "tfoot") to TABLE)
    }

    /** Deeper elements lose their tags: the XML tree is walked recursively, and a stack overflow ends the app on iOS. */
    private const val MAX_DEPTH = 200

    /** The most formatting elements that go on after an end tag in a wrong place; bounds the output of odd input. */
    private const val MAX_REOPENED = 8

    private val HEADING = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private val COMMENT_END = Regex("--!?>")
    private val REFERENCE = Regex("&(#[xX][0-9a-fA-F]+|#[0-9]+|[a-zA-Z][a-zA-Z0-9]*);")

    /** [ended]: its end tag came while a block in it was open, so it ends with that block. */
    private class OpenElement(val name: String, val startTag: String, var ended: Boolean = false)

    private class Converter(private val html: String) {
        private val out = StringBuilder(html.length + 16)
        private val open = ArrayList<OpenElement>()
        private var pos = 0

        fun convert(): String {
            while (pos < html.length) {
                val tagStart = html.indexOf('<', pos).takeIf { it >= 0 } ?: html.length
                text(unescape(html.substring(pos, tagStart)))
                pos = tagStart
                if (pos < html.length) markup()
            }
            closeTo(0)
            return out.toString()
        }

        /** Reads what starts with the `<` at [pos]. */
        private fun markup() {
            val next = html.getOrElse(pos + 1) { ' ' }
            when {
                // From pos + 2: <!--> is a whole comment.
                html.startsWith("<!--", pos) -> pos = COMMENT_END.find(html, pos + 2)?.let { it.range.last + 1 } ?: html.length
                html.startsWith("<![CDATA[", pos) -> {
                    val start = pos + 9
                    skipPast("]]>", start)
                    text(html.substring(start, pos).removeSuffix("]]>"))
                }
                next == '!' || next == '?' -> skipPast(">", pos)
                next == '/' && html.getOrElse(pos + 2) { ' ' }.isAsciiLetter() -> {
                    val name = tagName(pos + 2).lowercase()
                    skipPast(">", pos)
                    // As in a browser, </br> is a line break.
                    if (name == "br") element(name, emptyMap(), false) else endTag(name)
                }
                next.isAsciiLetter() -> startTag()
                else -> {
                    text("<")
                    pos++
                }
            }
        }

        private fun skipPast(end: String, from: Int) {
            val index = html.indexOf(end, from)
            pos = if (index < 0) html.length else index + end.length
        }

        /** Characters that XML does not allow go; `escapeXml11` would write them as references that are not allowed either. */
        private fun text(text: String) {
            out.append(escape(text))
        }

        private fun escape(text: String) = escapeXml11(text.filter { it >= ' ' || it == '\n' || it == '\t' || it == '\r' })

        /** The `;` is required. What is no reference to a character is left as it is. */
        private fun unescape(text: String) =
            if ('&' !in text) text else REFERENCE.replace(text) { decode(it.groupValues[1]) ?: it.value }

        /** Numbers 128-159 are Windows-1252 characters, as a browser reads them: old Word pages write quotes so. */
        private fun decode(reference: String): String? {
            if (!reference.startsWith('#')) {
                // HTML4 first: the other table is TagSoup's, which differs for some of its names (phi). It adds HTML5's.
                val written = "&$reference;"
                HtmlEntities.unescapeHtml4(written).let { if (it != written) return it }
            }
            val code = when {
                !reference.startsWith('#') -> htmlEntityCodePoints[reference]
                reference[1] == 'x' || reference[1] == 'X' -> reference.substring(2).toIntOrNull(16)
                else -> reference.substring(1).toIntOrNull()
            }
            if (code == null || code !in 1..0x10FFFF) return null
            return codePointText(if (code in 0x80..0x9F) windowsCodePoints[code - 0x80] else code)
        }

        private fun tagName(start: Int): String {
            var end = start
            while (end < html.length && !html[end].isHtmlSpace() && html[end] != '/' && html[end] != '>') end++
            return html.substring(start, end)
        }

        private fun startTag() {
            val name = tagName(pos + 1)
            val attributes = LinkedHashMap<String, String>()
            var selfClosing = false
            var i = pos + 1 + name.length
            var afterValue = i // a slash before this belongs to a value that is not quoted
            while (true) {
                while (i < html.length && (html[i].isHtmlSpace() || html[i] == '/')) i++
                if (i >= html.length) { // not a whole tag
                    text(html.substring(pos))
                    pos = html.length
                    return
                }
                if (html[i] == '>') {
                    selfClosing = i > afterValue && html[i - 1] == '/'
                    break
                }
                val nameStart = i++ // also an = here belongs to the name
                while (i < html.length && !html[i].isHtmlSpace() && html[i] !in "/>=") i++
                val attribute = html.substring(nameStart, i).lowercase()
                var valueStart = i
                while (valueStart < html.length && html[valueStart].isHtmlSpace()) valueStart++
                var value = ""
                if (valueStart < html.length && html[valueStart] == '=') {
                    i = valueStart + 1
                    while (i < html.length && html[i].isHtmlSpace()) i++
                    val quote = html.getOrNull(i)?.takeIf { it == '"' || it == '\'' }
                    val start = if (quote != null) i + 1 else i
                    if (quote != null) {
                        i = html.indexOf(quote, start).takeIf { it >= 0 } ?: html.length
                    } else {
                        while (i < html.length && !html[i].isHtmlSpace() && html[i] != '>') i++
                    }
                    value = html.substring(start, i)
                    if (quote != null) i++
                    afterValue = i
                }
                if (attribute.isXmlName() && attribute != "xmlns" && attribute !in attributes) attributes[attribute] = value
            }
            pos = i + 1
            element(name.lowercase(), attributes, selfClosing)
        }

        private fun element(name: String, attributes: Map<String, String>, selfClosing: Boolean) {
            if (name in DROPPED_WITH_CONTENT) {
                if (!selfClosing) {
                    val end = html.indexOf("</$name", pos, ignoreCase = true)
                    if (end < 0) pos = html.length else skipPast(">", end)
                }
                return
            }
            if (name in DROPPED_TAGS || !name.isXmlName()) return
            IMPLIED_ENDS[name]?.let { (ended, boundary) -> closeOutermost(ended, boundary) }
            if (name == "a") endTag(name)
            if (name in CLOSES_PARAGRAPH) closeOutermost(setOf("p"), CELL)
            val startTag = buildString {
                append('<').append(name)
                for ((key, value) in attributes) append(' ').append(key).append("=\"").append(escape(unescape(value))).append('"')
            }
            when {
                name in VOID -> out.append(startTag).append(" />")
                open.size >= MAX_DEPTH -> Unit
                else -> {
                    out.append(startTag).append('>')
                    if (selfClosing) out.append("</").append(name).append('>') else open.add(OpenElement(name, startTag))
                    if (name == "pre") { // the first line break is not part of the text
                        if (html.startsWith("\r\n", pos)) pos += 2 else if (html.startsWith("\n", pos)) pos++
                    }
                }
            }
        }

        private fun endTag(name: String) {
            val boundary = if (name in TABLE_PARTS) TABLE else CELL
            var index = open.lastIndex
            while (index >= 0 && !(open[index].name == name && !open[index].ended || name in HEADING && open[index].name in HEADING)) {
                if (open[index].name in boundary) return
                index--
            }
            if (index < 0) return
            val inline = name in FORMATTING || name == "a"
            val inside = open.subList(index + 1, open.size).toList()
            if (inline && inside.any { it.name !in FORMATTING && it.name != "a" }) { // `<b><ul><li>a</b></li><li>b</li></ul>`
                open[index].ended = true
                return
            }
            // `<b>a<i>b</b>c</i>`: the italic text goes on.
            val goOn = if (inline) inside else emptyList()
            closeTo(index)
            for (element in goOn.takeLast(MAX_REOPENED)) {
                out.append(element.startTag).append('>')
                open.add(element)
            }
        }

        private fun closeOutermost(names: Set<String>, boundary: Set<String>) {
            var outermost = -1
            for (index in open.indices.reversed()) {
                if (open[index].name in names) outermost = index
                if (open[index].name in boundary) break
            }
            if (outermost >= 0) closeTo(outermost)
        }

        private fun closeTo(size: Int) {
            while (open.size > size || open.lastOrNull()?.ended == true) {
                out.append("</").append(open.removeAt(open.lastIndex).name).append('>')
            }
        }
    }

    private fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'
    private fun Char.isHtmlSpace() = this == ' ' || this == '\n' || this == '\t' || this == '\r' || this == '\u000C'

    /** Without a colon: a prefix whose namespace is not declared is an error in XML. */
    private fun String.isXmlName() = first().isAsciiLetter() && all { it.isAsciiLetter() || it in '0'..'9' || it in "-_." }
}
