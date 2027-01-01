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

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import net.bible.sharedlogic.platform.KnowledgeGraphLanguageAddon
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The expected lookups of the shared fixture, which the dataset tool's reference reader gives too. */
class KnowledgeGraphOracleTest {
    private val directory = File("src/commonTest/resources/knowledge-graph")
    private val expected = Json.parseToJsonElement(File(directory, "expected-lookups.json").readText()).jsonObject
    private val graph = KnowledgeGraphService(languages = {
        listOf(KnowledgeGraphLanguageAddon("BibleKnowledgeGraphXx", File(directory, "knowledge-graph-xx.sqlite3").path, "xx", "BibleKnowledgeGraph"))
    }) {
        listOf(KnowledgeGraphAddon("BibleKnowledgeGraph", File(directory, "knowledge-graph.sqlite3").path))
    }.also { it.refresh() }

    private fun entries(section: String): List<JsonObject> = (expected.getValue(section) as JsonArray).map { it.jsonObject }

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.texts(name: String) = getValue(name).jsonArray.map { it.jsonPrimitive.content }

    /** The code of an OSIS id such as "Gen.1.4", by the arithmetic of the format. */
    private fun code(osisId: String): Int {
        val (book, chapter, verse) = osisId.split('.')
        return (KgVerseCodes.BOOKS.indexOf(book) + 1) * 1_000_000 + chapter.toInt() * 1_000 + verse.toInt()
    }

    @Test fun theFixtureIsAvailableWithoutWhatTheFormatDoesNotDefine() {
        assertEquals(
            KgAvailability.Available(
                setOf("being", "event", "group", "person", "place", "theme", "thing"),
                setOf("locations", "routes", "times", "references"), "1.0",
            ),
            graph.availability.value,
        )
    }

    @Test fun everyWord() {
        val entries = entries("word")
        assertTrue(entries.isNotEmpty())
        val failures = entries.mapNotNull { entry ->
            val wanted = Triple(
                KgWordResult.Kind.valueOf(entry.text("kind").uppercase()), entry.texts("entities"), entry.texts("candidates"))
            val found = graph.lookupWord(listOf(code(entry.text("verse"))), entry.text("strong"),
                entry.getValue("occurrence").jsonPrimitive.intOrNull)
            if (Triple(found.kind, found.entities, found.candidates) == wanted) null else "${entry.text("why")}\n  $entry\n  found $found"
        }
        assertTrue(failures.isEmpty(), "${failures.size} of ${entries.size}:\n" + failures.joinToString("\n"))
    }

    /** What the reference reader does not say. */
    @Test fun aWordSaysWhetherItCanMeanOthersAndWhetherItIsUncertain() {
        fun word(verse: String, strong: String, occurrence: Int?) = graph.lookupWord(listOf(code(verse)), strong, occurrence)
            .let { listOf(it.kind.name, it.entities.singleOrNull(), it.hasOthers, it.isUncertain) }
        assertEquals(listOf("ENTITY", "person:gimel", true, false), word("Gen.1.7", "H9021", 1), "a verb, so without candidates")
        assertEquals(listOf("CHOICE", null, true, false), word("Gen.1.7", "H9021", null))
        assertEquals(listOf("ENTITY", "person:alef", true, false), word("Gen.1.4", "H9001", 2))
        assertEquals(listOf("ENTITY", "group:reed-people", true, false), word("Gen.1.17", "H9001", 2))
        assertEquals(listOf("CHOICE", null, true, false), word("Gen.1.17", "H9001", 1), "both are uncertain, but it is a choice")
        assertEquals(listOf("ENTITY", "person:alef", false, false), word("Gen.1.1", "H9001", null))
        assertEquals(listOf("THEMES", null, false, false), word("Gen.1.1", "H9031", null))
        assertEquals(listOf("NONE", null, false, false), word("Gen.1.1", "H1", null))
    }

    /** All rows of a section, read in small parts. */
    private fun allRows(key: KgKey, section: String): List<KgItem> = buildList {
        while (true) addAll(graph.rows(key, section, size, 2, "en").ifEmpty { return@buildList })
    }

    @Test fun everyVerse() {
        val entries = entries("verse")
        assertTrue(entries.isNotEmpty())
        for (entry in entries) {
            val key = KgKey.Verses(code(entry.text("first")), code(entry.text("last")))
            val why = entry.text("why")
            fun keys(section: String) = allRows(key, section).map { it.ref!!.key }
            fun keysAndKinds(section: String) = allRows(key, section).map { listOf(it.ref!!.key, it.role!!) }
            fun pairs(name: String) = entry.getValue(name).jsonArray.map { pair -> pair.jsonArray.map { it.jsonPrimitive.content } }
            for (section in listOf("named", "referred", "events")) assertEquals(entry.texts(section), keys(section), "$why ($section)")
            for (section in listOf("themes", "others")) assertEquals(pairs(section), keysAndKinds(section), "$why ($section)")

            val page = graph.page(key, "en") as KgPage.Verses
            val present = listOf("named", "referred", "events", "themes", "others").filter { entry.getValue(it).jsonArray.isNotEmpty() }
            assertEquals(present, page.sections.map { it.id }, why)
            for (section in page.sections) assertEquals(allRows(key, section.id), section.items, why)
        }
    }

    @Test fun everyName() {
        val entries = entries("name")
        assertTrue(entries.isNotEmpty())
        for (entry in entries) {
            assertEquals(entry.text("display"), graph.entityPage(entry.text("entity"), entry.text("lang")).name, entry.text("why"))
        }
    }

    /** What the language module of the fixture has besides the names, which the reference reader does not look at. */
    @Test fun theTextsOfTheLanguageModule() {
        assertEquals("Alefo doni bello em Holm.", graph.entityPage("event:bell-feast", "xx").summary)
        assertEquals("Nordo monto", graph.entityPage("place:holm", "xx").section("locations")!!.items.first { it.extra["lat"] == "10.5" }.label)
        val zayin = graph.entityPage("person:zayin", "xx")
        val notes = zayin.sections.flatMap { section -> section.notes + section.items.mapNotNull { it.note } }
        assertTrue("Almanako dici Gimel matro." in notes, "$notes")
        assertEquals(listOf("person:gimel"), graph.search("gimelo", emptySet(), "xx", 10).map { it.key })
        for (key in graph.search("", emptySet(), "en", 1000).map { it.key }) {
            val english = graph.entityPage(key, "en")
            val translated = graph.entityPage(key, "xx")
            val module = translated.sources.filter { it.key == "module:BibleKnowledgeGraphXx" }
            assertEquals(english.sources, translated.sources - module.toSet(), key)
            assertEquals(english != translated.copy(sources = english.sources), module.size == 1, "$key has a text of the module")
        }
    }

    @Test fun whatTheFormatDoesNotDefineIsOnNoPage() {
        val skipped = expected.getValue("skipped").jsonObject
        val words = skipped.texts("entityTypes") + skipped.texts("predicates")
        assertEquals(listOf("relic", "owes"), words)
        val entities = graph.search("", emptySet(), "en", 1000).map { KgKey.Entity(it.key) }
        assertEquals(22, entities.size)
        val verses = (1..3).map { chapter -> KgKey.Verses(1000001 + chapter * 1000, 1000031 + chapter * 1000) }
        for (key in entities + verses + KgKey.Start) {
            val json = graph.page(key, "en").toJson()
            for (word in words + "anvil") assertTrue(!json.contains(word), "$word in $json")
        }
        assertEquals(KgPage.NotFound("entity/relic:anvil"), graph.page(KgKey.Entity("relic:anvil"), "en"))
    }
}
