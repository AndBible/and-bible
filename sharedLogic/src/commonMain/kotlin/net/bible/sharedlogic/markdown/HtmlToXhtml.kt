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

import net.bible.sharedlogic.text.HtmlEntities

/**
 * Post-processing of generated HTML into XHTML that is safe for the OSIS/XML pipeline, for the Markdown renderers of all
 * platforms: `MarkdownToXhtml` (Android, commonmark-java) and `HostMarkdownRenderer` (iOS and desktop, JetBrains markdown).
 *
 * Steps: strip the `<body>` wrapper the JetBrains generator adds; make void elements self-closing; keep the five XML
 * built-in entities and numeric references; replace every HTML4 named entity by its character (the common `HtmlEntities` table, a port of
 * commons-text `unescapeHtml4`). A name that is not an HTML4 entity is escaped (`&amp;name;`) so that it does
 * not fail the XML parse later.
 */
object HtmlToXhtml {
    private val xmlBuiltIn = setOf("amp", "lt", "gt", "quot", "apos")
    private val entityRegex = Regex("&([a-zA-Z][a-zA-Z0-9]*);")
    private val voidStartRegex = Regex("<(br|hr|img|input|wbr|col)\\b", RegexOption.IGNORE_CASE)
    private val endTagRegex = Regex("\\s*</([a-z]+)>", RegexOption.IGNORE_CASE)
    private val bodyRegex = Regex("^\\s*<body\\b[^>]*>(.*)</body>\\s*$", RegexOption.DOT_MATCHES_ALL)

    fun toXhtml(html: String): String {
        val unwrapped = bodyRegex.matchEntire(html)?.groupValues?.get(1) ?: html
        val selfClosed = closeVoidTags(unwrapped)
        return entityRegex.replace(selfClosed) { m ->
            val name = m.groupValues[1]
            when {
                name in xmlBuiltIn -> m.value
                else -> HtmlEntities.unescapeHtml4(m.value).takeIf { it != m.value } ?: "&amp;$name;"
            }
        }
    }

    private fun closeVoidTags(html: String): String = buildString(html.length + 16) {
        var pos = 0
        for (start in voidStartRegex.findAll(html)) {
            if (start.range.first < pos) continue // in an attribute value of the tag before
            val attributesStart = start.range.last + 1
            val end = tagEnd(html, attributesStart) ?: continue
            val name = start.groupValues[1]
            val attributes = html.substring(attributesStart, end).trimEnd().removeSuffix("/").trimEnd().replace("<", "&lt;")
            append(html, pos, start.range.first).append('<').append(name).append(attributes).append(" />")
            val endTag = endTagRegex.matchAt(html, end + 1)?.takeIf { it.groupValues[1].equals(name, ignoreCase = true) }
            pos = endTag?.let { it.range.last + 1 } ?: (end + 1)
        }
        append(html, pos, html.length)
    }

    /** The index of the `>` that ends the tag; one in a quoted value does not. Null when the tag does not end. */
    private fun tagEnd(html: String, attributesStart: Int): Int? {
        var i = attributesStart
        while (i < html.length) {
            when (val c = html[i]) {
                '>' -> return i
                '<' -> return null
                '"', '\'' -> i = html.indexOf(c, i + 1).takeIf { it >= 0 } ?: return null
            }
            i++
        }
        return null
    }
}
