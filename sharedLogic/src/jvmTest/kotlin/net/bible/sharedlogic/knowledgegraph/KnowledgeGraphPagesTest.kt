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

import androidx.sqlite.execSQL
import net.bible.service.db.openSqlite
import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The pages of the shared fixture. */
class KnowledgeGraphPagesTest {
    private val graph = KnowledgeGraphService {
        listOf(KnowledgeGraphAddon("Graph", File("src/commonTest/resources/knowledge-graph/knowledge-graph.sqlite3").path))
    }.also { it.refresh() }

    private fun entity(key: String) = graph.entityPage(key)
    private fun KgPage.Entity.items(id: String) = section(id)!!.items

    @Test fun everyTypeHasItsSectionsInOrder() {
        val expected = mapOf(
            "person:alef" to "family.father family.mother family.siblings memberOf places events time themes passages.reference mentions",
            "person:bet" to "family.father family.partners family.children passages.secondary passages.reference mentions",
            "group:reed-people" to "members mentions",
            "being:heron" to "passages.reference mentions",
            "place:holm" to "people events passages.primary locations mentions",
            "event:bell-feast" to "participants location before after time themes passages.primary passages.reference",
            "event:wandering" to "parts after passages.primary",
            "event:long-walk" to "partOf participants location after passages.primary",
            "theme:music" to "broader related words tagged passages.primary passages.secondary",
            "theme:craft" to "narrower words passages.primary passages.reference",
            "thing:bell" to "events words mentions",
        )
        assertEquals(expected, expected.mapValues { (key, _) -> entity(key).sections.joinToString(" ") { it.id } })
        for (key in expected.keys) assertEquals(key.substringBefore(':'), entity(key).entityType)
    }

    @Test fun namesAndTexts() {
        val alef = entity("person:alef")
        assertEquals("Alef", alef.name)
        assertEquals(listOf(KgName("אלף", "he", "primary", "H9001"), KgName("אלפון", "he", "alias", "H9002")), alef.originalNames)
        assertEquals(listOf(KgName("Alfon", "en", "alias", "H9002")), alef.aliases)
        assertEquals("Herdsman of Holm, son of Bet, who gave the bell.", alef.summary)
        assertTrue(alef.description!!.startsWith("Alef kept"))
        assertEquals(
            listOf(KgFact("age-at-death", "90", "stated", listOf("110")), KgFact("role", "herdsman", "stated", emptyList())), alef.facts)
        assertEquals(listOf("almanac", "kg"), alef.sources.map { it.key })
        assertEquals(listOf("kg"), entity("theme:craft").sources.map { it.key })
        assertEquals("https://example.org/almanac", alef.sources.first().url)
    }

    @Test fun uncertainRowsSaySo() {
        assertEquals("uncertain", entity("person:bet").items("family.father").single().certainty)
        assertEquals("uncertain", entity("event:autumn-flood").items("passages.primary").single().certainty)
        assertEquals("inferred", entity("person:alef").items("memberOf").single().certainty)
        val smith = entity("person:alef-smith").items("mentions").associate { it.verses!!.osis to it.certainty }
        assertEquals("uncertain", smith["Gen.1.5"])
        assertEquals("stated", smith["Gen.1.4"])
        assertEquals("uncertain", smith["Gen.1.17"])
    }

    /** The Almanac makes Gimel the mother of Zayin; the graph follows the others, who say Dalet. */
    @Test fun theOtherMotherOfZayinIsOnlyANote() {
        val note = "The Almanac makes Gimel his mother, taking \"her son\" of her."
        val mother = entity("person:zayin").section("family.mother")!!
        assertEquals(listOf("person:dalet" to note), mother.items.map { it.ref!!.key to it.note })
        assertEquals(emptyList(), mother.notes)
        assertEquals(listOf("person:zayin" to note), entity("person:dalet").items("family.children").map { it.ref!!.key to it.note })
        val children = entity("person:gimel").section("family.children")!!
        assertEquals(listOf<Pair<String, String?>>("person:alef" to null), children.items.map { it.ref!!.key to it.note })
        assertEquals(1, children.total)
        assertEquals(listOf(note), children.notes)
        // Nor does she make him a full brother of her son.
        assertEquals(listOf<Pair<String?, String?>>("person:zayin" to "half-sibling"), entity("person:alef").section("family.siblings").keysAndRoles())
        assertTrue("almanac" in entity("person:gimel").sources.map { it.key })
    }

    @Test fun family() {
        val bet = entity("person:bet")
        assertEquals(listOf<String?>("person:zayin", "person:alef"), bet.section("family.children").keys(), "the order of birth")
        assertEquals(listOf("person:dalet" to "concubine", "person:gimel" to null), bet.section("family.partners").keysAndRoles())
        assertEquals(listOf<Pair<String?, String?>>("person:lamed" to "legal"), entity("person:zayin").section("family.children").keysAndRoles())
        assertEquals(listOf<Pair<String?, String?>>("person:zayin" to "legal"), entity("person:lamed").section("family.father").keysAndRoles())
    }

    /** Entities that are the same person have the same parents, and nobody is their own brother. */
    @Test fun whoeverIsTheSamePersonIsNoSibling() {
        val files = KgTestFiles()
        try {
            val copy = File((files.root / "graph.sqlite3").toString())
            File("src/commonTest/resources/knowledge-graph/knowledge-graph.sqlite3").copyTo(copy)
            val names = listOf("same", "chained", "stored", "perhaps", "rejected")
            val ids = names.withIndex().associate { (index, name) -> name to 101 + index }
            openSqlite(copy.path).use { db ->
                for ((name, id) in ids) {
                    db.execSQL("INSERT INTO entity VALUES ($id, 'person:$name', 'person', NULL)")
                    if (name != "stored") for ((predicate, parent) in listOf("father" to 10, "mother" to 12)) {
                        db.execSQL("INSERT INTO relation(subject, predicate, object, certainty, source) VALUES ($id, '$predicate', $parent, 'stated', 2)")
                    }
                }
                fun relate(subject: Int, predicate: String, target: Int, certainty: String = "stated") = db.execSQL(
                    "INSERT INTO relation(subject, predicate, object, certainty, source) VALUES ($subject, '$predicate', $target, '$certainty', 2)")
                relate(ids.getValue("same"), "same-as", 8)
                relate(ids.getValue("same"), "same-as", ids.getValue("chained"), "uncertain")
                relate(8, "same-as", ids.getValue("stored"))
                relate(8, "sibling", ids.getValue("stored"))
                relate(8, "possibly-same-as", ids.getValue("perhaps"))
                relate(8, "same-as", ids.getValue("rejected"), "alternative")
            }
            val changed = KnowledgeGraphService { listOf(KnowledgeGraphAddon("Graph", copy.path)) }.also { it.refresh() }
            fun siblings(key: String) = changed.entityPage(key).section("family.siblings").keys()
            assertEquals(listOf<String?>("person:zayin", "person:perhaps", "person:rejected"), siblings("person:alef"))
            assertEquals(listOf<String?>("person:zayin", "person:perhaps", "person:rejected"), siblings("person:chained"))
            assertEquals(5, changed.entityPage("person:zayin").section("family.siblings")!!.total, "they are all his brothers")
        } finally {
            files.delete()
        }
    }

    @Test fun eventsAreInTheOrderOfTime() {
        val holm = entity("place:holm").section("events")!!
        assertEquals(listOf("event:long-walk" to "destination", "event:bell-feast" to null, "event:homeward-walk" to "origin"), holm.keysAndRoles())
        assertEquals(listOf("Gen.2.5-Gen.2.9", "Gen.1.20-Gen.1.25", "Gen.2.11-Gen.2.15"), holm.items.map { it.verses?.osis })
        assertEquals(listOf("event:long-walk" to null, "event:bell-feast" to "offerer"), entity("person:alef").section("events").keysAndRoles())
    }

    @Test fun aJourneyHasItsStopsAndPartsInOrder() {
        assertEquals(listOf("place:tarn" to "origin", "place:ford" to "waypoint", "place:holm" to "destination"),
            entity("event:long-walk").section("location").keysAndRoles())
        assertEquals(listOf<String?>("event:long-walk", "event:homeward-walk"), entity("event:wandering").section("parts").keys())
        assertEquals(listOf<String?>("event:wandering"), entity("event:homeward-walk").section("partOf").keys())
        assertEquals(listOf("thing:bell" to "offered", "person:alef" to "offerer"), entity("event:bell-feast").section("participants").keysAndRoles())
    }

    @Test fun whatIsBeforeAndAfter() {
        assertEquals(listOf<String?>("event:autumn-flood"), entity("event:long-walk").section("after").keys())
        assertNull(entity("event:long-walk").section("before"))
        assertEquals(listOf<String?>("event:long-walk"), entity("event:autumn-flood").section("before").keys())
        assertEquals(listOf<String?>("event:bell-feast"), entity("event:autumn-flood").section("after").keys())
        val feast = entity("event:bell-feast")
        assertEquals(listOf("event:autumn-flood" to "uncertain"), feast.items("before").map { it.ref!!.key to it.certainty })
        assertEquals(listOf("event:homeward-walk" to "uncertain"), feast.items("after").map { it.ref!!.key to it.certainty })
        assertEquals(listOf<String?>("event:autumn-flood"), entity("event:wandering").section("after").keys(), "not its own parts")
    }

    @Test fun timeIsThatOfTheAdoptedChronology() {
        val feast = entity("event:bell-feast").items("time").single()
        assertEquals(mapOf("yearFrom" to "-61", "yearTo" to "-59", "chronology" to "reed-count"), feast.extra)
        assertEquals("event" to "uncertain", feast.role to feast.certainty)
        assertEquals(listOf(KgOtherYears("event", -80, -80, "almanac-count")), entity("event:bell-feast").section("time")!!.otherYears)
        assertEquals("birth", entity("person:alef").items("time").single().role)
        assertNull(entity("event:autumn-flood").section("time"))
    }

    @Test fun locationsAreBestFirst() {
        val locations = entity("place:holm").items("locations")
        assertEquals(listOf("North mound" to "inferred", "South mound" to "uncertain"), locations.map { it.label to it.certainty })
        assertEquals(mapOf("lat" to "10.5", "lon" to "20.25", "score" to "800"), locations.first().extra)
    }

    @Test fun themes() {
        val music = entity("theme:music")
        assertEquals(listOf(listOf("theme:craft")), music.themePaths.map { path -> path.map { it.key } })
        assertEquals(listOf<String?>("H9016", "H9031"), music.items("words").map { it.label })
        assertEquals(listOf<String?>("G9031", "H9032", "H9033"), entity("theme:craft").items("words").map { it.label })
        assertEquals(listOf<String?>("person:alef", "event:bell-feast"), music.section("tagged").keys())
        assertEquals(emptyList(), entity("theme:craft").themePaths)
        assertEquals(listOf<String?>("theme:forging", "theme:music"), entity("theme:craft").section("narrower").keys())
    }

    @Test fun mentions() {
        val gimel = entity("person:gimel")
        assertEquals(listOf("Gen.1.7" to "referred", "Gen.1.9" to "referred", "Gen.1.30" to null),
            gimel.items("mentions").map { it.verses?.osis to it.role })
        assertEquals(listOf(KgBookCount("Gen", 3, 0)), gimel.mentionBooks)
        val alef = entity("person:alef")
        assertEquals(13, alef.section("mentions")!!.total)
        assertEquals(10, alef.items("mentions").size)
        assertEquals(listOf("Gen.1.31", "Gen.2.5", "Gen.2.12"),
            graph.rows(KgKey.Entity("person:alef"), "mentions", 10, 10, "en").map { it.verses?.osis })
    }

    @Test fun startHasTheTypesAndTheTopThemes() {
        val start = graph.page(KgKey.Start, "en") as KgPage.Start
        assertEquals("being 1, event 5, group 1, person 8, place 3, theme 3, thing 1", start.types.joinToString { "${it.type} ${it.count}" })
        assertEquals(listOf("themes"), start.sections.map { it.id })
        assertEquals(listOf<String?>("theme:craft"), start.sections.single().keys())
    }

    @Test fun whatTheGraphDoesNotHaveIsNotFound() {
        for (key in listOf("person:nobody", "relic:anvil", "")) {
            assertEquals(KgPage.NotFound("entity/$key"), graph.page(KgKey.Entity(key), "en"))
        }
    }

    @Test fun withoutAGraphEveryPageIsUnavailable() {
        val none = KnowledgeGraphService { emptyList() }
        for (key in listOf(KgKey.Entity("person:alef"), KgKey.Verses(1001001, 1001001), KgKey.Choice(1001001, "H1"), KgKey.Word("H1"), KgKey.Start)) {
            assertEquals(KgPage.Unavailable(key.toString()), none.page(key, "en"))
            assertEquals(emptyList(), none.rows(key, "mentions", 0, 10, "en"))
        }
    }

    @Test fun aGraphWhoseFileIsGoneIsUnavailable() {
        val copy = File.createTempFile("knowledge-graph", ".sqlite3")
        File("src/commonTest/resources/knowledge-graph/knowledge-graph.sqlite3").copyTo(copy, overwrite = true)
        val service = KnowledgeGraphService { listOf(KnowledgeGraphAddon("Graph", copy.path)) }.also { it.refresh() }
        assertTrue(service.page(KgKey.Start, "en") is KgPage.Start)
        assertTrue(copy.delete())
        assertEquals(KgPage.Unavailable("start"), service.page(KgKey.Start, "en"))
        assertEquals(emptyList(), service.rows(KgKey.Start, "themes", 0, 10, "en"))
        assertEquals(emptyList(), service.search("", emptySet(), "en", 10))
    }
}
