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

import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import net.bible.sharedlogic.platform.KnowledgeGraphLanguageAddon
import org.junit.Rule
import org.junit.rules.Timeout
import java.lang.management.ManagementFactory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Small files that keep to the schema but repeat rows without end. The work must grow with the number of rows, not with
 * its square, which would take minutes or all memory with these numbers.
 */
class KgHostileGraphTest {
    private val files = KgTestFiles()
    private var graphs = 0

    /** A query that grows too fast can take hours, and [page] sees its work only when it has ended. This is the time of a clock. */
    @get:Rule val timeout: Timeout = Timeout.seconds(300)

    @AfterTest fun tearDown() = files.delete()

    /**
     * What [read] gives, and how long the processor worked for it. All queries run on the thread that asks. Unlike the time
     * of a clock, this does not count the waiting for other programs on a loaded machine.
     */
    private fun <T> measureWork(read: () -> T): Pair<T, Duration> {
        val threads = ManagementFactory.getThreadMXBean()
        val before = threads.currentThreadCpuTime
        assertTrue(before >= 0, "this JVM does not measure the time of a thread")
        val result = read()
        return result to (threads.currentThreadCpuTime - before).nanoseconds
    }

    /** The page of [key], with [sql] in the file. The entities 1 to 4 are `person:e`, `f`, `g` and `h`. */
    private fun page(vararg sql: String, key: String = "person:e"): KgPage.Entity {
        val graph = graph(sql.toList())
        assertTrue(graph.refresh())
        val (page, time) = measureWork { graph.page(KgKey.Entity(key), "en") }
        assertTrue(time < LIMIT, "$time")
        return page as KgPage.Entity
    }

    private fun graph(
        sql: List<String>, indexes: List<String> = KgTestFiles.INDEXES, languages: List<KnowledgeGraphLanguageAddon> = emptyList(),
    ): KnowledgeGraphService {
        val entities = listOf("e", "f", "g", "h").mapIndexed { i, name ->
            "INSERT INTO entity VALUES (${i + 1}, 'person:$name', 'person', NULL)"
        }
        val path = files.database("graph${graphs++}.sqlite3", sql = entities + sql, indexes = indexes)
        return KnowledgeGraphService(languages = { languages }) { listOf(KnowledgeGraphAddon("Graph", path.toString())) }
    }

    /** [ROWS] rows for the columns of `relation` after the id; in them `i` is the number of the row. */
    private fun relations(firstId: Int, values: String) =
        "$NUMBERS INSERT INTO relation SELECT $firstId + i, $values, 1 FROM n"

    @Test fun repeatedRelationsWithRepeatedOtherReadings() {
        val page = page(
            relations(0, "2, 'father', 1, NULL, NULL, 'stated'"),
            relations(ROWS, "2, 'father', 3, NULL, NULL, 'alternative'"),
        )
        assertEquals(listOf<String?>("person:f"), page.section("family.children").keys())
    }

    @Test fun repeatedParentsOfSiblings() {
        val page = page(
            relations(0, "1, 'father', 3, NULL, NULL, 'stated'"),
            relations(ROWS, "2, 'father', 3, NULL, NULL, 'stated'"),
        )
        assertEquals(listOf<String?>("person:f"), page.section("family.siblings").keys())
    }

    /** `person:e` and [LINKS] others have the mother `person:f`. Their father is the same as one of the many of `person:e`. */
    @Test fun manySiblingsWithOtherFathers() {
        val fathers = "${numbers(LINKS)} INSERT INTO relation SELECT"
        val page = page(
            "${numbers(LINKS)} INSERT INTO entity SELECT 100 + i, 'person:' || i, 'person', NULL FROM n",
            "${numbers(LINKS)} INSERT INTO entity SELECT ${100 + LINKS} + i, 'person:father' || i, 'person', NULL FROM n",
            "INSERT INTO relation VALUES (1, 1, 'mother', 2, NULL, NULL, 'stated', 1)",
            "$fathers ${LINKS} + i, 100 + i, 'mother', 2, NULL, NULL, 'stated', 1 FROM n",
            "$fathers ${2 * LINKS} + i, 1, 'father', ${100 + LINKS} + i, NULL, NULL, 'stated', 1 FROM n",
            "$fathers ${3 * LINKS} + i, 100 + i, 'father', 3, NULL, NULL, 'stated', 1 FROM n",
            "INSERT INTO relation VALUES (${5 * LINKS}, 3, 'same-as', ${101 + LINKS}, NULL, NULL, 'stated', 1)",
        )
        val siblings = page.section("family.siblings")!!
        assertEquals(LINKS, siblings.total)
        assertEquals(setOf<String?>(null), siblings.items.mapTo(HashSet()) { it.role })
    }

    /** `person:e` and [ROWS] others have the father `person:f`; `person:e` has as many other fathers, and nobody a mother. */
    @Test fun manySiblingsWithManyFathers() {
        val page = page(
            "$NUMBERS INSERT INTO entity SELECT 100 + i, 'person:' || i, 'person', NULL FROM n",
            "$NUMBERS INSERT INTO entity SELECT ${100 + ROWS} + i, 'person:father' || i, 'person', NULL FROM n",
            "INSERT INTO relation VALUES (${3 * ROWS}, 1, 'father', 2, NULL, NULL, 'stated', 1)",
            relations(0, "1, 'father', ${100 + ROWS} + i, NULL, NULL, 'stated'"),
            relations(ROWS, "100 + i, 'father', 2, NULL, NULL, 'stated'"),
        )
        assertEquals(ROWS, page.section("family.siblings")?.total)
    }

    /**
     * `person:e` is the same as the first of [ROWS] persons, each the same as the next. The last of them has the father
     * of `person:e`, and so has `person:f`.
     */
    private val chain = listOf(
        "$NUMBERS INSERT INTO entity SELECT 100 + i, 'person:' || i, 'person', NULL FROM n",
        relations(0, "CASE i WHEN 1 THEN 1 ELSE 99 + i END, 'same-as', 100 + i, NULL, NULL, 'stated'"),
    ) + listOf(1, 2, 100 + ROWS).mapIndexed { i, child ->
        "INSERT INTO relation VALUES (${ROWS + 1 + i}, $child, 'father', 3, NULL, NULL, 'stated', 1)"
    }

    @Test fun aLongChainOfNames() {
        val page = page(*chain.toTypedArray())
        assertEquals(listOf<String?>("person:1"), page.section("sameAs").keys())
        assertEquals(listOf<String?>("person:f"), page.section("family.siblings").keys())
    }

    /** As [chain], but it is the father of `person:e` who has all the names, and `person:f` is a child of the last of them. */
    @Test fun aLongChainOfNamesOfAFather() {
        val page = page(
            "$NUMBERS INSERT INTO entity SELECT 100 + i, 'person:' || i, 'person', NULL FROM n",
            relations(0, "CASE i WHEN 1 THEN 3 ELSE 99 + i END, 'same-as', 100 + i, NULL, NULL, 'stated'"),
            "INSERT INTO relation VALUES (${ROWS + 1}, 1, 'father', 3, NULL, NULL, 'stated', 1)",
            "INSERT INTO relation VALUES (${ROWS + 2}, 2, 'father', ${100 + ROWS}, NULL, NULL, 'stated', 1)",
        )
        assertEquals(listOf<String?>("person:f"), page.section("family.siblings").keys())
    }

    /** [LINKS] siblings, each through another name of the one father, and every name has a source of its own. */
    @Test fun manySiblingsThroughManyNamesOfAFather() {
        val n = numbers(LINKS)
        val page = page(
            "$n INSERT INTO entity SELECT 100 + i, 'person:name' || i, 'person', NULL FROM n",
            "$n INSERT INTO entity SELECT ${100 + LINKS} + i, 'person:child' || i, 'person', NULL FROM n",
            "$n INSERT INTO source SELECT 100 + i, 's' || i, 'S', 'CC0', NULL, 'By' FROM n",
            "INSERT INTO relation VALUES (${3 * LINKS}, 1, 'father', 3, NULL, NULL, 'stated', 1)",
            "$n INSERT INTO relation SELECT i, CASE i WHEN 1 THEN 3 ELSE 99 + i END, 'same-as', 100 + i, NULL, NULL, 'stated', 100 + i FROM n",
            "$n INSERT INTO relation SELECT $LINKS + i, ${100 + LINKS} + i, 'father', 100 + i, NULL, NULL, 'stated', 1 FROM n",
        )
        assertEquals(LINKS, page.section("family.siblings")?.total)
        assertEquals(LINKS, page.sources.size)
    }

    /**
     * Their numbers can be anything, and by them SQLite takes an index for useless or a table for tiny. The format has none.
     * SQLite reads them from a table with a name in capitals too.
     */
    @Test fun aFileWithStatisticsIsRefused() {
        val row = "INSERT INTO entity VALUES (10, 'person:x', 'person', NULL)"
        fun renamed(name: String) = listOf("PRAGMA writable_schema = ON",
            "UPDATE sqlite_master SET name = '$name', tbl_name = '$name', sql = replace(sql, 'sqlite_stat1', '$name') " +
                "WHERE name = 'sqlite_stat1'")
        assertTrue(graph(listOf(row)).refresh())
        assertFalse(graph(listOf(row, "ANALYZE")).refresh())
        for (name in listOf("SQLITE_STAT1", "Sqlite_Stat1", "sqlite_stat9")) {
            assertFalse(graph(listOf(row, "ANALYZE") + renamed(name)).refresh(), name)
        }
        // A name that only looks like one of them.
        assertTrue(graph(listOf("CREATE TABLE sqliteXstat1 (tbl, idx, stat)")).refresh())
    }

    /** The entities 100 + i, each of which is [predicate] the next one, and [sql]. */
    private fun chainOf(type: String, predicate: String, vararg sql: String) = listOf(
        "${numbers(LINKS)} INSERT INTO entity SELECT 100 + i, '$type:' || i, '$type', NULL FROM n",
        "${numbers(LINKS)} INSERT INTO relation SELECT i, 99 + i, '$predicate', 100 + i, NULL, NULL, 'stated', 1 FROM n",
        "INSERT INTO entity VALUES (100, '$type:0', '$type', NULL)",
    ) + sql

    /** Every event is a part of the next one. Those outside the chain are `event:early` and `event:late`. */
    @Test fun aLongChainOfParts() {
        val chain = chainOf("event", "part-of",
            "${numbers(LINKS)} INSERT INTO time SELECT 100 + i, 'event', i, NULL, NULL, NULL, 'stated', 1 FROM n",
            "INSERT INTO entity VALUES (10, 'event:early', 'event', NULL), (11, 'event:late', 'event', NULL)",
            "INSERT INTO time VALUES (10, 'event', -5, NULL, NULL, NULL, 'stated', 1), " +
                "(11, 'event', $LINKS + 5, NULL, NULL, NULL, 'stated', 1)")
        for (event in listOf(1, LINKS / 2, LINKS)) {
            val page = page(*chain.toTypedArray(), key = "event:$event")
            assertEquals(listOf<String?>("event:early"), page.section("before").keys(), "$event")
            assertEquals(listOf<String?>("event:late"), page.section("after").keys(), "$event")
        }
    }

    /** The way up is cut, so that it starts at a theme that is not at the top. */
    @Test fun aLongChainOfThemes() {
        val page = page(*chainOf("theme", "broader").toTypedArray(), key = "theme:0")
        assertEquals(listOf((50 downTo 1).map { "theme:$it" }), page.themePaths.map { path -> path.map { it.key } })
    }

    /** As many relations as are read at once, each between two other themes. */
    @Test fun manyEntities() {
        val count = KgSql.MAX_ROWS
        val page = page(
            "${numbers(2 * count)} INSERT INTO entity SELECT 100 + i, 'theme:' || i, 'theme', NULL FROM n",
            "${numbers(count)} INSERT INTO relation SELECT i, 100 + i, 'broader', ${100 + count} + i, NULL, NULL, 'stated', 1 FROM n",
            key = "theme:1",
        )
        assertEquals(listOf(listOf("theme:${count + 1}")), page.themePaths.map { path -> path.map { it.key } })
    }

    /** Only the last theme of the chain has no wider one. */
    @Test fun theStartPageOfALongChainOfThemes() {
        val graph = graph(chainOf("theme", "broader"))
        assertTrue(graph.refresh())
        val (page, time) = measureWork { graph.page(KgKey.Start, "en") as KgPage.Start }
        assertTrue(time < LIMIT, "$time")
        assertEquals(listOf("themes" to listOf<String?>("theme:$LINKS")), page.sections.map { it.id to it.keys() })
        assertEquals(listOf(KgTypeCount("person", 4), KgTypeCount("theme", LINKS + 1)), page.types)
    }

    /** SQLite does not use these indexes to look up a number. */
    @Test fun aLongChainWithIndexesOfAnotherCollationIsRefused() {
        val indexes = KgTestFiles.INDEXES.map {
            it.replace("relation(subject", "relation(subject COLLATE NOCASE")
                .replace("relation(object", "relation(object COLLATE NOCASE")
        }
        assertFalse(graph(chain, indexes).refresh())
    }

    @Test fun manyNotesOnManyRows() {
        val page = page(
            relations(0, "1, 'member-of', 2, NULL, NULL, 'stated'"),
            "$NUMBERS INSERT INTO entity SELECT 100 + i, 'group:' || i, 'group', NULL FROM n",
            relations(ROWS, "1, 'member-of', 100 + i, NULL, NULL, 'stated'"),
            relations(2 * ROWS, "1, 'member-of', 3, NULL, NULL, 'alternative'"),
            "$NUMBERS INSERT INTO relation_note SELECT ${2 * ROWS} + i, 'en', 'note' FROM n",
        )
        assertEquals(ROWS + 1, page.section("memberOf")?.total)
        assertEquals(listOf("note"), page.section("memberOf")?.notes)
    }

    /** Everything in the language module is about `person:e` and its relatives, or about nothing. */
    @Test fun aLanguageModuleWithManyRows() {
        val language = files.languageDatabase("language.sqlite3", sql = listOf(
            "$NUMBERS INSERT INTO name SELECT 'person:e', 'primary', 'x' || i FROM n",
            "$NUMBERS INSERT INTO name SELECT 'person:e', 'alias', 'x' || i FROM n",
            "$NUMBERS INSERT INTO relation_note SELECT 'person:e', 'member-of', 'group:' || i, 'note ' || i FROM n",
            "$NUMBERS INSERT INTO text SELECT 'group:' || i, 'summary', 'text ' || i FROM n",
            "$NUMBERS INSERT INTO label SELECT 'person:e', 1, 1, 'label ' || i FROM n",
        ))
        val graph = graph(listOf(
            "$NUMBERS INSERT INTO entity SELECT 100 + i, 'group:' || i, 'group', NULL FROM n",
            relations(0, "1, 'member-of', 100 + i, NULL, NULL, 'stated'"),
            "$NUMBERS INSERT INTO location SELECT 1, 1, 1, i, NULL, 'stated', 1 FROM n",
        ), languages = listOf(KnowledgeGraphLanguageAddon("Xx", language.toString(), "xx", "Graph")))
        assertTrue(graph.refresh())
        val (page, time) = measureWork { graph.entityPage("person:e", "xx") }
        assertTrue(time < LIMIT, "$time")
        assertEquals("x1", page.name)
        assertEquals(ROWS, page.section("memberOf")?.total)
        assertEquals("note 1", page.section("memberOf")!!.items.first().note)
        assertEquals("label 1", page.section("locations")!!.items.first().label)
    }

    /**
     * The keys are different bytes, none of them valid UTF-8, and all are read as the same text. The language module has as
     * many names for that one.
     */
    @Test fun manyKeysThatAreReadAsTheSame() {
        val count = ROWS / 2
        val key = "printf('ED%02X%02XED%02X%02X', 160 + i / 64 % 32, 128 + i % 64, 160 + i / 131072 % 32, 128 + i / 2048 % 64)"
        val language = files.languageDatabase("language.sqlite3", sql = listOf(
            "${numbers(count)} INSERT INTO name SELECT char(65533, 65533), 'alias', 'x' || i FROM n"))
        val graph = graph(listOf("${numbers(count)} INSERT INTO entity SELECT 100 + i, CAST(unhex($key) AS TEXT), 'person', NULL FROM n"),
            languages = listOf(KnowledgeGraphLanguageAddon("Xx", language.toString(), "xx", "Graph")))
        assertTrue(graph.refresh())
        val (found, time) = measureWork { graph.search("x1", emptySet(), "xx", 10) }
        assertTrue(time < LIMIT, "$time")
        assertEquals(List(10) { "\uFFFD\uFFFD" }, found.map { it.key })
        val (names, timeOfNames) = measureWork { graph.names(listOf("\uFFFD\uFFFD", "person:gone"), "xx") }
        assertTrue(timeOfNames < LIMIT, "$timeOfNames")
        assertTrue(names!!.size <= 1, "$names")
    }

    /**
     * `person:e` has more primary names than any query reads, in the graph and in the language module. Only the one that is
     * shown is read, and the entity after it does not lose its name.
     */
    @Test fun manyPrimaryNamesOfOneEntity() {
        val count = KgSql.MAX_ROWS + 1
        val language = files.languageDatabase("language.sqlite3", sql = listOf(
            "${numbers(count)} INSERT INTO name SELECT 'person:e', 'primary', 'x' || i FROM n",
            "INSERT INTO name VALUES ('person:f', 'primary', 'xf')"))
        val graph = graph(listOf(
            "${numbers(count)} INSERT INTO name (entity, lang, kind, name, source) SELECT 1, 'en', 'primary', 'e' || i, 1 FROM n",
            "INSERT INTO name (entity, lang, kind, name, source) VALUES (2, 'en', 'primary', 'f', 1)",
        ), languages = listOf(KnowledgeGraphLanguageAddon("Xx", language.toString(), "xx", "Graph")))
        assertTrue(graph.refresh())
        for ((lang, expected) in listOf("en" to ("e1" to "f"), "xx" to ("x1" to "xf"))) {
            val (names, bytes) = measureAllocation { timed { graph.names(listOf("person:e", "person:f"), lang)!! } }
            assertEquals(expected, names["person:e"] to names["person:f"], lang)
            assertTrue(bytes < 5_000_000, "$lang: $bytes bytes")
        }
    }

    /** What [read] gives, and how much memory it took from the heap of the JVM, also what was given back meanwhile. */
    private fun <T> measureAllocation(read: () -> T): Pair<T, Long> {
        val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val thread = Thread.currentThread().id
        val before = threads.getThreadAllocatedBytes(thread)
        assertTrue(before >= 0, "this JVM does not measure the memory of a thread")
        val result = read()
        return result to threads.getThreadAllocatedBytes(thread) - before
    }

    private val views = mapOf<String, String?>("types" to "person,place,event", "features" to "locations,routes,times")

    /** The page of [key], when it is ready in time. */
    private inline fun <reified T : KgPage> view(key: KgKey, graph: KnowledgeGraph, lang: String = "en"): T =
        timed { graph.page(key, lang) } as T

    private fun <T> timed(read: () -> T): T {
        val (result, time) = measureWork(read)
        assertTrue(time < LIMIT, "$time")
        return result
    }

    private fun viewGraph(vararg sql: String, languages: List<KnowledgeGraphLanguageAddon> = emptyList()): KnowledgeGraph {
        val path = files.database("graph${graphs++}.sqlite3", meta = views, sql = sql.toList())
        return KnowledgeGraphService(languages = { languages }) { listOf(KnowledgeGraphAddon("Graph", path.toString())) }.also { check(it.refresh()) }
    }

    private fun entities(type: String, first: Int) = "$NUMBERS INSERT INTO entity SELECT $first + i, '$type:' || i, '$type', NULL FROM n"

    /** Each of [LINKS] persons is the father and the mother of the next, and the first of them of all others too. */
    @Test fun aTreeOfManyGenerationsAndManyChildren() {
        val graph = viewGraph(*chainOf("person", "father",
            "${numbers(LINKS)} INSERT INTO relation SELECT $LINKS + i, 99 + i, 'mother', 100 + i, NULL, NULL, 'stated', 1 FROM n",
            "${numbers(LINKS)} INSERT INTO relation SELECT ${2 * LINKS} + i, 99 + i, 'father', ${100 + LINKS}, NULL, NULL, 'stated', 1 FROM n",
            "${numbers(LINKS)} INSERT INTO relation_note SELECT ${2 * LINKS} + i, 'en', 'note ' || i FROM n",
        ).toTypedArray())
        for (key in listOf("person:0", "person:$LINKS", "person:${LINKS / 2}")) {
            val tree = timed { graph.tree(key, Int.MAX_VALUE, Int.MAX_VALUE, true, "en") } as KgPage.Tree
            assertEquals(100, tree.up)
            assertTrue(tree.people.size <= 500 && tree.notes.size <= 100, "$key ${tree.people.size} ${tree.notes.size}")
        }
    }

    @Test fun aTreeWithManyEqualRelationsAndOtherReadings() {
        val graph = graph(listOf(
            relations(0, "2, 'father', 1, NULL, NULL, 'stated'"),
            relations(ROWS, "2, 'mother', 3, NULL, NULL, 'alternative'"),
            relations(2 * ROWS, "1, 'partner', 3, NULL, NULL, 'stated'"),
            relations(3 * ROWS, "1, 'relative', 4, NULL, NULL, 'stated'"),
            "$NUMBERS INSERT INTO relation_note SELECT $ROWS + i, 'en', 'note ' || i FROM n",
        ))
        assertTrue(graph.refresh())
        val tree = view<KgPage.Tree>(KgKey.Tree("person:e"), graph)
        assertEquals(listOf("parent", "partner"), tree.links.map { it.kind })
        assertEquals(100, tree.notes.size)
    }

    /** One event with [ROWS] stops at as many places, each with a translated name of its position. */
    @Test fun aMapOfAWayWithoutEnd() {
        val language = files.languageDatabase("language.sqlite3", sql = listOf("$NUMBERS INSERT INTO label SELECT 'place:' || i, 1, 1, 'label ' || i FROM n"))
        val graph = viewGraph(
            entities("place", 100), "INSERT INTO entity VALUES (1, 'event:e', 'event', NULL), (2, 'event:short', 'event', NULL)",
            relations(0, "1, 'location', 100 + i, NULL, i, 'stated'"), relations(ROWS, "2, 'location', 101 + i % 2, NULL, i, 'stated'"),
            "$NUMBERS INSERT INTO location SELECT 100 + i, 1, 1, 900, NULL, 'stated', 1 FROM n",
            "$NUMBERS INSERT INTO location SELECT 101, 1, 1, i, NULL, 'stated', 1 FROM n",
            languages = listOf(KnowledgeGraphLanguageAddon("Xx", language.toString(), "xx", "Graph")),
        )
        for (event in listOf("event:e", "event:short")) {
            val map = view<KgPage.Map>(KgKey.Map(KgScope.Entity(event)), graph, "xx")
            assertTrue(map.markers.size <= 1000 && map.markers.all { it.candidates.size <= 20 && it.label!!.startsWith("label") }, event)
            // A way is drawn whole or not at all.
            assertEquals(emptyList(), map.routes, event)
        }
    }

    /** [LINKS] events that are all told in one verse and all with one person, each a part of the next one and with a way of its own. */
    @Test fun aMapOfManyJourneysInEachOther() {
        val graph = viewGraph(*chainOf("event", "part-of",
            "INSERT INTO entity VALUES (1, 'person:e', 'person', NULL), (2, 'place:a', 'place', NULL), (3, 'place:b', 'place', NULL)",
            "INSERT INTO location VALUES (2, 1, 1, 900, NULL, 'stated', 1), (3, 2, 2, 900, NULL, 'stated', 1)",
            "${numbers(LINKS)} INSERT INTO relation SELECT $LINKS + i, 100 + i, 'location', 2, NULL, 1, 'stated', 1 FROM n",
            "${numbers(LINKS)} INSERT INTO relation SELECT ${2 * LINKS} + i, 100 + i, 'location', 3, NULL, 2, 'stated', 1 FROM n",
            "${numbers(LINKS)} INSERT INTO relation SELECT ${3 * LINKS} + i, 100 + i, 'participant', 1, NULL, NULL, 'stated', 1 FROM n",
            "${numbers(LINKS)} INSERT INTO passage SELECT 100 + i, 1001001, 1001001, 'primary', 'stated', 1 FROM n",
        ).toTypedArray())
        for (scope in listOf(KgScope.Entity("person:e"), KgScope.Verses(1001001, 1001031), KgScope.Entity("event:$LINKS"))) {
            val map = view<KgPage.Map>(KgKey.Map(scope), graph)
            assertEquals(2, map.markers.size)
            assertTrue(map.routes.sumOf { route -> route.legs.sumOf { it.stops.size } } in 2..1000, "$scope")
        }
        assertEquals(1, (timed { graph.page(KgKey.Verses(1001001, 1001002), "en") } as KgPage.Verses).views.count { it.label == "chapter" })
    }

    /**
     * [LINKS] journeys of one person that share a part with [LINKS] parts of its own, of which only the last has a way. To look
     * through them again for each journey takes too long.
     */
    @Test fun aMapOfManyJourneysThatShareManyParts() {
        val n = numbers(LINKS)
        val parts = 100 + LINKS
        val rows = arrayOf(
            "INSERT INTO entity VALUES (1, 'person:e', 'person', NULL), (2, 'place:a', 'place', NULL), (3, 'place:b', 'place', NULL), " +
                "(4, 'event:shared', 'event', NULL)",
            "INSERT INTO location VALUES (2, 1, 1, 900, NULL, 'stated', 1), (3, 2, 2, 900, NULL, 'stated', 1)",
            "$n INSERT INTO entity SELECT 100 + i, 'event:journey' || i, 'event', NULL FROM n",
            "$n INSERT INTO entity SELECT $parts + i, 'event:part' || i, 'event', NULL FROM n",
            "$n INSERT INTO relation SELECT i, 100 + i, 'participant', 1, NULL, NULL, 'stated', 1 FROM n",
            "$n INSERT INTO relation SELECT $LINKS + i, 4, 'part-of', 100 + i, NULL, NULL, 'uncertain', 1 FROM n",
            "$n INSERT INTO relation SELECT ${2 * LINKS} + i, $parts + i, 'part-of', 4, NULL, i, 'stated', 1 FROM n",
        )
        val way = "INSERT INTO relation VALUES (${3 * LINKS + 1}, ${parts + LINKS}, 'location', 2, NULL, 1, 'stated', 1), " +
            "(${3 * LINKS + 2}, ${parts + LINKS}, 'location', 3, NULL, 2, 'stated', 1)"
        val map = view<KgPage.Map>(KgKey.Map(KgScope.Entity("person:e")), viewGraph(*rows, way))
        assertEquals(500, map.routes.size)
        assertEquals(setOf(listOf<String?>("event:part$LINKS")), map.routes.mapTo(HashSet()) { route -> route.legs.map { it.event?.key } })
        assertEquals(listOf("uncertain", "uncertain"), map.markers.map { it.certainty })
        // Without any way no limit on the stops ends the search.
        assertEquals(emptyList(), view<KgPage.Map>(KgKey.Map(KgScope.Entity("person:e")), viewGraph(*rows)).routes)
    }

    /**
     * 500 journeys of one person, all told in one verse, that share a part with [LINKS] parts of its own, and these all have the
     * same single part with a way. No limit on the stops ends the search early.
     */
    @Test fun aMapOfManyJourneysThatShareManyWaysToOneLeg() {
        val (journeys, n) = numbers(500) to numbers(LINKS)
        val graph = viewGraph(
            "INSERT INTO entity VALUES (1, 'person:e', 'person', NULL), (2, 'place:a', 'place', NULL), (3, 'place:b', 'place', NULL), " +
                "(4, 'event:shared', 'event', NULL), (5, 'event:leg', 'event', NULL)",
            "INSERT INTO location VALUES (2, 1, 1, 900, NULL, 'stated', 1), (3, 2, 2, 900, NULL, 'stated', 1)",
            "$journeys INSERT INTO entity SELECT 100 + i, 'event:journey' || i, 'event', NULL FROM n",
            "$n INSERT INTO entity SELECT 1000 + i, 'event:part' || i, 'event', NULL FROM n",
            "$journeys INSERT INTO relation SELECT i, 100 + i, 'participant', 1, NULL, NULL, 'stated', 1 FROM n",
            "$journeys INSERT INTO relation SELECT 1000 + i, 4, 'part-of', 100 + i, NULL, NULL, 'stated', 1 FROM n",
            "$journeys INSERT INTO passage SELECT 100 + i, 1001001, 1001001, 'primary', 'stated', 1 FROM n",
            "$n INSERT INTO relation SELECT 10000 + i, 1000 + i, 'part-of', 4, NULL, i, 'stated', 1 FROM n",
            "$n INSERT INTO relation SELECT ${10000 + LINKS} + i, 5, 'part-of', 1000 + i, NULL, NULL, 'stated', 1 FROM n",
            "INSERT INTO relation VALUES (501, 5, 'location', 2, NULL, 1, 'stated', 1), (502, 5, 'location', 3, NULL, 2, 'stated', 1)",
        )
        for (scope in listOf(KgScope.Entity("person:e"), KgScope.Verses(1001001, 1001031))) {
            val map = view<KgPage.Map>(KgKey.Map(scope), graph)
            assertEquals(2, map.markers.size)
            // Some of the journeys are drawn, until the work that the routes may take is done.
            assertTrue(map.routes.size in 1..50, "${map.routes.size}")
            assertEquals(setOf(listOf<String?>("event:leg")), map.routes.mapTo(HashSet()) { route -> route.legs.map { it.event?.key } })
        }
        assertEquals(listOf("map"), (timed { graph.page(KgKey.Entity("person:e"), "en") } as KgPage.Entity).views.map { it.kind })
        assertEquals(1, (timed { graph.page(KgKey.Verses(1001001, 1001002), "en") } as KgPage.Verses).views.count { it.label == "chapter" })
    }

    /** Ten levels of events, each a part of all those above it, and nothing with a way but what is too deep to be followed. */
    @Test fun aMapOfJourneysWithVeryManyWaysDown() {
        val (width, levels) = 70 to 12
        val graph = viewGraph(
            "INSERT INTO entity VALUES (1, 'person:e', 'person', NULL), (2, 'place:a', 'place', NULL), (3, 'place:b', 'place', NULL)",
            "INSERT INTO location VALUES (2, 1, 1, 900, NULL, 'stated', 1), (3, 2, 2, 900, NULL, 'stated', 1)",
            "${numbers(width * levels)} INSERT INTO entity SELECT 99 + i, 'event:' || i, 'event', NULL FROM n",
            "${numbers(width)} INSERT INTO relation SELECT i, 99 + i, 'participant', 1, NULL, NULL, 'stated', 1 FROM n",
            "${numbers(width * width * (levels - 1))} INSERT INTO relation SELECT 1000 + i, 100 + $width + (i - 1) / $width, 'part-of', " +
                "100 + ((i - 1) / $width / $width) * $width + (i - 1) % $width, NULL, NULL, 'stated', 1 FROM n",
            "${numbers(width)} INSERT INTO relation SELECT 100000 + i, 99 + ${width * (levels - 1)} + i, 'location', 2, NULL, 1, 'stated', 1 FROM n",
            "${numbers(width)} INSERT INTO relation SELECT 200000 + i, 99 + ${width * (levels - 1)} + i, 'location', 3, NULL, 2, 'stated', 1 FROM n",
        )
        assertEquals(emptyList(), view<KgPage.Map>(KgKey.Map(KgScope.Entity("person:e")), graph).routes)
        // One level nearer, they can be reached.
        val routes = view<KgPage.Map>(KgKey.Map(KgScope.Entity("event:${width + 1}")), graph).routes
        assertEquals(width, routes.single().legs.size)
    }

    /** [ROWS] events with many times, all with one person, and the whole Bible mentions places. */
    @Test fun aTimelineAndAMapOfVeryManyRows() {
        val graph = viewGraph(
            entities("event", 100), "INSERT INTO entity VALUES (1, 'person:e', 'person', NULL), (2, 'place:a', 'place', NULL)",
            "$NUMBERS INSERT INTO time SELECT 100 + i, 'event', i, i, i, NULL, 'stated', 1 FROM n",
            "$NUMBERS INSERT INTO time SELECT 101, 'event', i, i, i, NULL, 'stated', 1 FROM n",
            "$NUMBERS INSERT INTO passage SELECT 100 + i, 1001001, 1001031, 'primary', 'stated', 1 FROM n",
            relations(0, "100 + i, 'participant', 1, NULL, NULL, 'stated'"),
            "$NUMBERS INSERT INTO mention SELECT 1001001 + i % 31, 'H1', i, 2, 'name', 'stated', 1 FROM n",
            "INSERT INTO location VALUES (2, 1, 1, 900, NULL, 'stated', 1)",
        )
        for (scope in listOf(KgScope.All, KgScope.Entity("person:e"))) {
            val page = view<KgPage.Timeline>(KgKey.Timeline(scope, "event:$ROWS"), graph)
            assertEquals(listOf(ROWS, 100, ROWS - 100), listOf(page.total, page.items.size, page.offset))
            assertEquals(10, timed { graph.timelineRows(scope, ROWS - 10, 500, "en") }.size)
        }
        assertEquals(listOf("timeline"), (timed { graph.page(KgKey.Entity("person:e"), "en") } as KgPage.Entity).views.map { it.kind })
        assertEquals(1, view<KgPage.Map>(KgKey.Map(KgScope.Verses(1001001, 66022021)), graph).markers.size)
    }

    @Test fun manyFactsWithManyAlternatives() {
        val page = page(
            "$NUMBERS INSERT INTO attribute SELECT 1, 'role', i, NULL, 'stated', 1 FROM n",
            "$NUMBERS INSERT INTO attribute SELECT 1, 'role', i, NULL, 'alternative', 1 FROM n",
        )
        assertEquals(500, page.facts.size)
        assertEquals(setOf(50), page.facts.mapTo(HashSet()) { it.alternatives.size })
    }

    private companion object {
        const val ROWS = 60_000

        /**
         * Of the work of the processor for one page. On a loaded machine the slowest took 2.6 s, and those with [LINKS] up to
         * 1 s. A lookup that reads a whole table for each of [LINKS] rows takes longer than this.
         */
        val LIMIT = 6.seconds

        /** So many that one step for each pair of them takes longer than the test allows. */
        const val LINKS = 15_000
        val NUMBERS = numbers(ROWS)

        /** The table `n` of the numbers 1 to [count]. */
        fun numbers(count: Int) = "WITH RECURSIVE n(i) AS (VALUES (1) UNION ALL SELECT i + 1 FROM n WHERE i < $count)"
    }
}
