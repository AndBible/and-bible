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

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Timelines. Those of the shared fixture are in `timeline*.json`, which `KgPageJsonTest` checks. */
class KgTimelineQueryTest {
    private val files = KgTestFiles()

    @AfterTest fun tearDown() = files.delete()

    private fun graph(meta: Map<String, String?> = mapOf("features" to "times", "chronology" to "ussher"), build: KgTestGraph.() -> Unit) =
        KgTestGraph().apply(build).open(files, meta = meta)

    private fun KnowledgeGraph.timeline(scope: KgScope = KgScope.All, at: String? = null) = page(KgKey.Timeline(scope, at), "en") as KgPage.Timeline
    private fun List<KgTimelineItem>.names() = map { it.ref.name }

    @Test fun eventsAreInTheOrderOfTimeWithTheirYearsAndFirstPassages() {
        val page = graph {
            for (name in listOf("b", "a", "late", "first", "none")) entity("event:$name")
            entity("person:p"); time("person:p", 1, kind = "birth")
            time("event:b", 20); time("event:a", 20, year = -1999, certainty = "uncertain"); time("event:late", 30)
            time("event:first", 10, year = 0); time("event:first", 10, year = 5, certainty = "alternative", chronology = "other")
            passage("event:a", 2001001, 2001005); passage("event:a", 1012001, 1012003); passage("event:a", 1001001, 1001001, "reference")
        }.timeline()
        assertEquals(listOf("first", "a", "b", "late"), page.items.names())
        assertEquals(listOf(0L, -1999L, null, null), page.items.map { it.yearFrom })
        assertEquals(listOf("stated", "uncertain", "stated", "stated"), page.items.map { it.timeCertainty })
        assertEquals(setOf("stated"), page.items.mapTo(HashSet()) { it.partCertainty })
        assertEquals(listOf(null, "Gen", null, null), page.items.map { it.book })
        assertEquals("Gen.12.1-Gen.12.3", page.items[1].passage?.osis)
        assertEquals(listOf<Any?>(null, "ussher", 4, 0, null), page.run { listOf(scope, chronology, total, offset, anchor) })
    }

    @Test fun aYearWithOneEndHasBothAndATimelineWithoutYearsNamesNoChronology() {
        val graph = graph {
            entity("event:a"); entity("event:b"); entity("person:p")
            insert("time", 1, "event", 1, null, 7, null, "stated", 1)
            time("event:b", 2); relation("event:b", "participant", "person:p")
        }
        assertEquals(7L to 7L, graph.timeline().items.first().run { yearFrom to yearTo })
        assertNull(graph.timeline(KgScope.Entity("person:p")).chronology)
    }

    @Test fun aPersonHasBirthAndDeathAndTheEventsTheyAreIn() {
        val graph = graph {
            entity("person:p"); entity("person:q"); entity("place:x")
            for (name in listOf("with", "without", "doubtful", "there")) entity("event:$name")
            time("person:p", 90, kind = "death"); time("person:p", 10, kind = "birth"); time("person:q", 5, kind = "birth")
            time("event:with", 20); time("event:without", 30); time("event:doubtful", 40); time("event:there", 50)
            relation("event:with", "participant", "person:p"); relation("event:with", "participant", "person:p", "again")
            relation("event:doubtful", "participant", "person:p", certainty = "alternative")
            relation("event:there", "location", "place:x")
            passage("person:p", 1001001, 1001001)
        }
        val page = graph.timeline(KgScope.Entity("person:p"))
        assertEquals(listOf("p" to "birth", "with" to "event", "p" to "death"), page.items.map { it.ref.name to it.kind })
        assertEquals("person:p", page.scope?.key)
        assertTrue(page.items.all { it.passage == null })
        assertEquals(listOf("there"), graph.timeline(KgScope.Entity("place:x")).items.names())

        assertEquals(listOf(KgViewLink("timeline", "timeline/entity/person:p")), graph.entityPage("person:p").views)
        assertEquals(listOf(KgViewLink("timeline", "timeline/entity/place:x")), graph.entityPage("place:x").views)
        assertEquals(listOf(KgViewLink("timeline", "timeline/all@event:there")), graph.entityPage("event:there").views)
        assertEquals(listOf(KgViewLink("timeline", "timeline/all")), (graph.page(KgKey.Start, "en") as KgPage.Start).views)
    }

    @Test fun theDoubtOfAPartInAnEventIsNotThatOfItsTime() {
        val graph = graph {
            entity("person:p"); entity("event:sure"); entity("event:maybe"); entity("event:when"); entity("place:x")
            time("event:sure", 1); time("event:maybe", 2); time("event:when", 3, year = 3, certainty = "uncertain")
            time("person:p", 4, kind = "death", certainty = "inferred")
            relation("event:sure", "participant", "person:p", "one", certainty = "uncertain"); relation("event:sure", "participant", "person:p", "other")
            relation("event:maybe", "participant", "person:p", certainty = "uncertain"); relation("event:when", "participant", "person:p")
            relation("event:when", "location", "place:x", certainty = "uncertain")
        }
        fun KgScope.doubts() = graph.timeline(this).items.map { Triple(it.ref.name, it.timeCertainty, it.partCertainty) }
        assertEquals(
            listOf(
                Triple("sure", "stated", "stated"), Triple("maybe", "stated", "uncertain"), Triple("when", "uncertain", "stated"),
                Triple("p", "inferred", "stated"),
            ),
            KgScope.Entity("person:p").doubts(),
        )
        assertEquals(listOf(Triple("when", "uncertain", "uncertain")), KgScope.Entity("place:x").doubts())
        assertEquals(
            listOf(Triple("sure", "stated", "stated"), Triple("maybe", "stated", "stated"), Triple("when", "uncertain", "stated")),
            KgScope.All.doubts(),
        )
    }

    @Test fun aLongTimelineOpensAroundTheAnchorAndGivesTheRestInParts() {
        val graph = graph { for (i in 1..250) { entity("event:e$i"); time("event:e$i", i) } }
        fun around(name: String) = graph.timeline(at = "event:$name").run { Triple(offset, items.size, anchor) }
        assertEquals(Triple(0, 100, null), around("nothing"))
        assertEquals(Triple(0, 100, "event:e3"), around("e3"))
        assertEquals(Triple(70, 100, "event:e121"), around("e121"))
        assertEquals(Triple(150, 100, "event:e250"), around("e250"))
        assertEquals(250, graph.timeline().total)

        fun rows(offset: Int, limit: Int) = graph.timelineRows(KgScope.All, offset, limit, "en").names()
        assertEquals((1..250).map { "e$it" }, rows(0, 100) + rows(100, 100) + rows(200, 100))
        assertEquals(graph.timeline(at = "event:e121").items, graph.timelineRows(KgScope.All, 70, 100, "en"))
        for ((offset, limit) in listOf(250 to 10, -1 to 10, 0 to 0, 0 to -5)) assertTrue(rows(offset, limit).isEmpty(), "$offset $limit")
        assertTrue(graph.timelineRows(KgScope.Entity("person:nobody"), 0, 10, "en").isEmpty())
    }

    /** 130 events at one moment, and some before and after them. They are in the file in another order than that of their keys. */
    private fun KgTestGraph.crowd() {
        for (i in (1..150).sortedBy { it * 37 % 151 }) {
            val name = "e${1000 + i}"
            entity("event:$name"); time("event:$name", if (i <= 10) 1 else if (i <= 140) 2 else 3)
        }
    }

    @Test fun itemsOfOneMomentAreNeitherLostNorRepeatedBetweenTheParts() {
        val graph = graph { crowd() }
        val all = (1001..1150).map { "e$it" }
        val first = graph.timeline().items.names()
        assertEquals(all, first + graph.timelineRows(KgScope.All, first.size, 100, "en").names())
        assertEquals(all, (0 until 150 step 7).flatMap { graph.timelineRows(KgScope.All, it, 7, "en").names() })
    }

    @Test fun theTimelineOfAPersonIsReadInPartsToo() {
        val graph = graph {
            crowd(); entity("person:p")
            time("person:p", 2, kind = "birth"); time("person:p", 3, kind = "death")
            // Two roles in one event are one item. The odd events are of nobody.
            for (i in 2..150 step 2) for (role in listOf("one", "other")) {
                relation("event:e${1000 + i}", "participant", "person:p", role, certainty = if (i == 100) "uncertain" else "stated")
            }
        }
        val scope = KgScope.Entity("person:p")
        fun rows(offset: Int, limit: Int) = graph.timelineRows(scope, offset, limit, "en")
        val page = graph.timeline(scope)
        val events = (1002..1150 step 2).map { "e$it" to "event" }
        // By key, persons come after events at the same moment.
        assertEquals(
            events.take(70) + ("p" to "birth") + events.drop(70) + ("p" to "death"), page.items.map { it.ref.name to it.kind },
        )
        assertEquals(77, page.total)
        assertEquals(page.items, (0 until 77 step 10).flatMap { rows(it, 10) })
        assertEquals("uncertain", rows(49, 1).single().partCertainty)
        assertTrue(rows(77, 10).isEmpty())
    }

    @Test fun withoutTimesTheTimelineIsEmpty() {
        val graph = graph(mapOf("features" to "")) { entity("event:a"); time("event:a", 1) }
        assertEquals(0 to emptyList(), graph.timeline().run { total to items })
        assertTrue(graph.entityPage("event:a").views.isEmpty())
        assertTrue((graph.page(KgKey.Start, "en") as KgPage.Start).views.isEmpty())
        assertTrue(graph.timelineRows(KgScope.All, 0, 10, "en").isEmpty())
        assertIs<KgPage.NotFound>(graph.page(KgKey.Timeline(KgScope.Entity("person:x")), "en"))
        assertIs<KgPage.NotFound>(graph.page(KgKey.Timeline(KgScope.Verses(1001001, 1001001)), "en"))
    }
}
