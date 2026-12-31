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
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/**
 * Small files that keep to the schema but repeat rows without end. The work must grow with the number of rows, not with
 * its square, which would take minutes or all memory with these numbers.
 */
class KgHostileGraphTest {
    private val files = KgTestFiles()

    @AfterTest fun tearDown() = files.delete()

    /** The page of `person:e`, with [sql] in the file. The entities 1 to 4 are `person:e`, `f`, `g` and `h`. */
    private fun page(vararg sql: String): KgPage.Entity {
        val graph = graph(sql.toList())
        assertTrue(graph.refresh())
        val (page, time) = measureTimedValue { graph.page(KgKey.Entity("person:e"), "en") }
        assertTrue(time < 15.seconds, "$time")
        return page as KgPage.Entity
    }

    private fun graph(sql: List<String>, indexes: List<String> = KgTestFiles.INDEXES): KnowledgeGraphService {
        val entities = listOf("e", "f", "g", "h").mapIndexed { i, name ->
            "INSERT INTO entity VALUES (${i + 1}, 'person:$name', 'person', NULL)"
        }
        val path = files.database("graph.sqlite3", sql = entities + sql, indexes = indexes)
        return KnowledgeGraphService { listOf(KnowledgeGraphAddon("Graph", path.toString())) }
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

    /**
     * `person:e` is the same as the first of [ROWS] persons, each the same as the next. The last of them has the father of
     * `person:e`, and so has `person:f`.
     */
    private val chain = listOf(
        "$NUMBERS INSERT INTO entity SELECT 100 + i, 'person:' || i, 'person', NULL FROM n",
        relations(0, "CASE i WHEN 1 THEN 1 ELSE 99 + i END, 'same-as', 100 + i, NULL, NULL, 'stated'"),
    ) + listOf(1, 2, 100 + ROWS).mapIndexed { i, child ->
        "INSERT INTO relation VALUES (${ROWS + 1 + i}, $child, 'father', 3, NULL, NULL, 'stated', 1)"
    }

    /** An author can run ANALYZE, so such a file is used; but its numbers can be anything. */
    @Test fun aLongChainWithFalseStatistics() {
        val page = page(*chain.toTypedArray(), "ANALYZE",
            "UPDATE sqlite_stat1 SET stat = '1000000 1000000 1000000' WHERE tbl = 'relation'")
        assertEquals(listOf<String?>("person:1"), page.section("sameAs").keys())
        assertEquals(listOf<String?>("person:f"), page.section("family.siblings").keys())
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
        const val NUMBERS = "WITH RECURSIVE n(i) AS (VALUES (1) UNION ALL SELECT i + 1 FROM n WHERE i < $ROWS)"
    }
}
