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

package net.bible.service.sword.mydocument

import net.bible.sharedcore.platform.MarkdownRenderer
import net.bible.sharedlogic.markdown.HtmlToXhtml
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer

/**
 * Converts Markdown content to XHTML-compatible HTML using commonmark-java.
 *
 * [HtmlToXhtml], shared with iOS and desktop, makes the output suitable for the OSIS/XML pipeline. Commonmark closes the void
 * elements it writes itself, but passes raw HTML through as it is: a `<br>` in a table cell would lose the formatting of the
 * whole page (#4427).
 *
 * L1b phase 0 decision: PORT, not a common library. This is the Android implementation of
 * [MarkdownRenderer] (bound in `CoreModule`). JetBrains `org.jetbrains:markdown` 0.7.18 (GFM flavour; it does
 * resolve for iosArm64/iosSimulatorArm64) was tried against `MarkdownToXhtmlParityTest` and differed on all
 * 12 fixtures: a `<body>` wrapper, no newlines between block elements, GFM table `align` dropped on the first
 * column plus `class="intellij-row-even"` rows, raw HTML such as `<tag-like>` escaped, and empty input
 * rendered as `<body></body>`. Matching commonmark byte for byte would mean re-implementing the renderer,
 * far beyond a small post-processing step, so commonmark-java stays and iOS supplies its own renderer.
 * Only the post-processing is common.
 */
object MarkdownToXhtml : MarkdownRenderer {
    override fun toXhtml(markdown: String): String = convert(markdown)

    private val extensions = listOf(TablesExtension.create())
    private val parser = Parser.builder().extensions(extensions).build()
    private val renderer = HtmlRenderer.builder().extensions(extensions).build()

    fun convert(markdown: String): String {
        val document = parser.parse(markdown)
        val html = renderer.render(document)
        return HtmlToXhtml.toXhtml(html)
    }
}
