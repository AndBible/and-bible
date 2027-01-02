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

import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import net.bible.android.control.page.knowledgeGraphVerseNames
import net.bible.android.database.bookmarks.KJVA
import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import org.crosswire.common.util.KLocale
import org.crosswire.jsword.internationalisation.LocaleProvider
import org.crosswire.jsword.internationalisation.LocaleProviderManager
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The example pages that the tests of bibleview-js render and `docs/knowledge-graph-page-json.md` links to are what the
 * code gives for the shared fixture. With the environment variable `KG_PAGES_UPDATE=1` this test writes them.
 */
class KgPageJsonTest {
    private val directory = File("../app/bibleview-js/src/__tests__/data/knowledge-graph")
    private val graph = KnowledgeGraphService {
        listOf(KnowledgeGraphAddon("Graph", File("src/commonTest/resources/knowledge-graph/knowledge-graph.sqlite3").path))
    }.also { it.refresh() }

    /** The names of verses would otherwise be those of the machine's language. */
    private fun <T> inEnglish(block: () -> T): T {
        val previous = LocaleProviderManager.getLocaleProvider()
        LocaleProviderManager.setLocaleProvider(object : LocaleProvider { override fun getUserLocale() = KLocale("en") })
        try {
            return block()
        } finally {
            LocaleProviderManager.setLocaleProvider(previous)
        }
    }

    private val pages = mapOf(
        "person" to KgKey.Entity("person:zayin"),
        "person-with-long-list" to KgKey.Entity("person:alef"),
        "person-with-section-note" to KgKey.Entity("person:gimel"),
        "group" to KgKey.Entity("group:reed-people"),
        "being" to KgKey.Entity("being:heron"),
        "place" to KgKey.Entity("place:holm"),
        "event" to KgKey.Entity("event:bell-feast"),
        "journey" to KgKey.Entity("event:long-walk"),
        "theme" to KgKey.Entity("theme:music"),
        "thing" to KgKey.Entity("thing:bell"),
        "verses" to KgKey.Verses(1001020, 1001025),
        "choice" to KgKey.Choice(1001005, "H9001"),
        "word" to KgKey.Word("H9032"),
        "start" to KgKey.Start,
        "no-verses" to KgKey.NoVerses,
        "tree" to KgKey.Tree("person:bet"),
        "map" to KgKey.Map(KgScope.Entity("place:holm")),
        "map-of-journey" to KgKey.Map(KgScope.Entity("event:wandering")),
        "map-of-verses" to KgKey.Map(KgScope.Verses(1002001, 1002012)),
        "timeline" to KgKey.Timeline(KgScope.All, "event:bell-feast"),
        "timeline-of-person" to KgKey.Timeline(KgScope.Entity("person:alef")),
        "not-found" to KgKey.Entity("person:nobody"),
    ).mapValues { (_, key) -> inEnglish { graph.page(key, "en", knowledgeGraphVerseNames(KJVA)) } } +
        ("unavailable" to KnowledgeGraphService { emptyList() }.page(KgKey.Entity("person:alef"), "en"))

    @OptIn(ExperimentalSerializationApi::class)
    private val pretty = Json { prettyPrint = true; prettyPrintIndent = "  " }

    private fun KgPage.pretty() = pretty.encodeToString(JsonElement.serializer(), Json.parseToJsonElement(toJson())) + "\n"

    @Test fun examplesAreWhatTheCodeGives() {
        if (System.getenv("KG_PAGES_UPDATE") == "1") {
            directory.mkdirs()
            for ((name, page) in pages) File(directory, "$name.json").writeText(page.pretty())
        }
        val hint = "run this test with KG_PAGES_UPDATE=1"
        assertEquals(pages.keys.map { "$it.json" }.sorted(), directory.list().orEmpty().sorted(), hint)
        for ((name, page) in pages) assertEquals(File(directory, "$name.json").readText().replace("\r\n", "\n"), page.pretty(), "$name: $hint")
    }

    /** Vue reads the properties without asking whether they are there. */
    @Test fun everyPropertyIsThereAlsoWhenItHasNoValue() {
        assertEquals("""{"type":"unavailable","key":"entity/person:alef"}""", pages.getValue("unavailable").toJson())
        val empty = KgPage.Entity("k", "thing", "n", emptyList(), emptyList(), null, null, emptyList(), emptyList(), emptyList(),
            listOf(KgSection("s", listOf(KgItem(null, null, null, null, "stated", null, emptyMap())), 1, emptyList())), emptyList())
        assertEquals(
            """{"type":"entity","key":"k","entityType":"thing","name":"n","originalNames":[],"aliases":[],"summary":null,""" +
                """"description":null,"facts":[],"themePaths":[],"mentionBooks":[],"sections":[{"id":"s","items":[{"ref":null,"verses":null,""" +
                """"label":null,"role":null,"certainty":"stated","note":null,"extra":{}}],"total":1,"notes":[],"otherYears":[]}],"sources":[],"views":[]}""",
            empty.toJson(),
        )
    }

    /** Both are line ends inside a string literal on WebViews older than ES2019. */
    @Test fun lineAndParagraphSeparatorsAreEscaped() {
        val text = "a\u2028b\u2029c"
        val item = KgItem(null, null, text, null, "stated", null, emptyMap())
        val event = (pages.getValue("timeline") as KgPage.Timeline).items.first().copy(bookName = text)
        for (json in listOf(KgPage.NotFound(text).toJson(), listOf(item).toJson(), listOf(event).timelineToJson(),
            listOf(KgTab("k", KgPage.NotFound(text), "H1", false, false, null, false)).toJson())) {
            assertFalse(json.any { it == '\u2028' || it == '\u2029' }, json)
            assertTrue("a\\u2028b\\u2029c" in json, json)
        }
    }

}
