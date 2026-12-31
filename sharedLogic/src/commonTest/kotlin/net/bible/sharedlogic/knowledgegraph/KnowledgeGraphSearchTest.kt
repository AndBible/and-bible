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

class KnowledgeGraphSearchTest {
    private val files = KgTestFiles()
    private val graph by lazy {
        KgTestGraph().apply {
            entity("person:abel", "Abel")
            name("person:abel", "Aabel", lang = "fi")
            text("person:abel", "A shepherd")
            entity("person:smith", "Alef the smith")
            name("person:smith", "The Abler", kind = "title")
            name("person:smith", "Seppa", lang = "sv")
            entity("place:abel-maim", "Abel-maim")
            entity("place:maim", "Beth (Abel) Maim")
            entity("place:cabel", "Cabel")
            entity("person:asa", "Zoe")
            name("person:asa", "Äsa", kind = "alias")
            entity("person:saul", "Saul")
            name("person:saul", "ΣΑΟΥΛΟΣ ΤΑΡΣΟΣ", kind = "alias")
            entity("theme:unnamed", null)
            entity("relic:abel", "Abel")
        }.open(files)
    }

    @AfterTest fun tearDown() = files.delete()

    private fun search(query: String, types: Set<String> = emptySet(), lang: String = "en", limit: Int = 100) =
        graph.search(query, types, lang, limit).map { it.key }

    @Test fun theStartOfAnyWordIsAHitAndTheStartOfTheNameComesFirst() {
        assertEquals(listOf("person:abel", "place:abel-maim", "person:smith", "place:maim"), search("ab"))
        assertEquals(listOf("place:abel-maim", "place:maim"), search("maim"))
        assertEquals(listOf("person:smith"), search(" the   SM "))
        assertEquals(emptyList(), search("bel"))
        assertEquals(emptyList(), search("100%"))
    }

    @Test fun lettersBeyondAsciiAreFoundInAnyCase() {
        assertEquals(listOf("person:asa"), search("äs"))
        assertEquals(listOf("person:asa"), search("ÄS"))
        assertEquals(listOf("person:saul"), search("σαουλοσ τ"))
        assertEquals(listOf("person:saul"), search("ΤΑΡΣΟΣ"))
        assertEquals(listOf("person:saul"), search("ΣΑΟΥΛΟΣ"))
    }

    @Test fun namesOfTheLanguageAndEnglishAreFound() {
        assertEquals(listOf("person:abel"), search("aab", lang = "fi"))
        assertEquals(listOf("person:abel"), search("aab", lang = "fi-FI"))
        assertEquals(emptyList(), search("aab"))
        assertEquals(emptyList(), search("seppa", lang = "fi"))
        assertEquals(listOf("person:abel", "place:abel-maim"), search("abel", lang = "fi", limit = 2))
        assertEquals(KgRef("person:abel", "person", "Aabel", "A shepherd"), graph.search("abel", emptySet(), "fi", 1).single())
    }

    @Test fun aBlankQueryListsAllByName() {
        val all = listOf("person:abel", "place:abel-maim", "person:smith", "place:maim", "place:cabel", "person:saul", "theme:unnamed", "person:asa")
        assertEquals(all, search(""))
        assertEquals(all, search("  "))
        assertEquals(all.take(3), search("", limit = 3))
    }

    @Test fun typesAndLimitNarrowTheResult() {
        assertEquals(listOf("place:abel-maim", "place:maim"), search("ab", setOf("place")))
        assertEquals(listOf("place:abel-maim", "place:maim", "place:cabel"), search("", setOf("place", "event")))
        assertEquals(emptyList(), search("ab", setOf("relic")))
        assertEquals(listOf("person:abel"), search("ab", limit = 1))
        assertEquals(emptyList(), search("ab", limit = 0))
        assertEquals(emptyList(), search("", limit = -1))
    }

    @Test fun withoutAGraphThereIsNothing() {
        assertEquals(emptyList(), KnowledgeGraphService { emptyList() }.search("", emptySet(), "en", 10))
    }
}
