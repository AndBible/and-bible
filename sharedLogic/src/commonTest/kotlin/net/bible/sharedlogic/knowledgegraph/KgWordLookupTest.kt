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

import net.bible.sharedlogic.knowledgegraph.KgWordResult.Kind
import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Cases of the word lookup that the shared fixture does not have. */
class KgWordLookupTest {
    private val files = KgTestFiles()
    private val verse = 1001001
    private var graphs = 0

    @AfterTest fun tearDown() = files.delete()

    private fun graph(vararg sql: String): KnowledgeGraph {
        val entities = listOf("person:b", "person:a", "theme:c", "relic:d").mapIndexed { i, key ->
            "INSERT INTO entity VALUES (${i + 1}, '$key', '${key.substringBefore(':')}', NULL)"
        }
        val path = files.database("graph${graphs++}.sqlite3", sql = entities + sql)
        return KnowledgeGraphService { listOf(KnowledgeGraphAddon("Graph", path.toString())) }.also { it.refresh() }
    }

    private fun mention(entity: Int, kind: String = "name", occurrence: Int? = null, certainty: String = "stated") =
        "INSERT INTO mention VALUES ($verse, 'H1', $occurrence, $entity, '$kind', '$certainty', 1)"

    private fun KnowledgeGraph.word(occurrence: Int? = null) = lookupWord(listOf(verse), "H1", occurrence)

    @Test fun referringMentionsOfWhichOnlySomeHaveAPosition() {
        val graph = graph(mention(1, "subject", 1), mention(2, "pronoun", null))
        assertEquals(
            KgWordResult(Kind.ENTITY, listOf("person:b"), emptyList(), hasOthers = true, isReferring = true), graph.word(1))
        val choice = KgWordResult(Kind.CHOICE, listOf("person:a", "person:b"), emptyList(), hasOthers = true, isReferring = true)
        assertEquals(choice, graph.word(2))
        assertEquals(choice, graph.word())
    }

    @Test fun anUnknownCertaintyCounts() {
        val graph = graph(mention(1, certainty = "rumoured"))
        assertEquals(KgWordResult(Kind.ENTITY, listOf("person:b"), listOf("person:b"), isUncertain = true), graph.word())
    }

    /** Only the rows that lead to the entity count: of the picked position, and only the naming ones when there are any. */
    @Test fun aResultIsUncertainWhenAllThatLeadsToItIs() {
        val graph = graph(
            mention(1, occurrence = 1, certainty = "uncertain"), mention(1, kind = "alias", occurrence = 1, certainty = "guess"),
            mention(1, occurrence = 2), mention(1, kind = "pronoun", occurrence = 1),
            mention(2, occurrence = 3, certainty = "uncertain"), mention(2, kind = "title", occurrence = 3, certainty = "inferred"),
            mention(3, occurrence = 2),
        )
        fun result(occurrence: Int?) = graph.word(occurrence).let { Triple(it.entities.singleOrNull(), it.hasOthers, it.isUncertain) }
        assertEquals(Triple("person:b", true, true), result(1))
        assertEquals(Triple("person:a", true, false), result(3))
        assertEquals(Triple(null, true, false), result(2), "a choice is no answer that could be uncertain")
        assertEquals(Triple(null, true, false), result(null))
    }

    /** With one entity the position picks nothing, so a certain row at another position counts too. */
    @Test fun aSingleEntityIsAsCertainAsItsBestRow() {
        val graph = graph(mention(1, occurrence = 1, certainty = "uncertain"), mention(1, occurrence = 2))
        assertEquals(KgWordResult(Kind.ENTITY, listOf("person:b"), listOf("person:b")), graph.word(1))
    }

    @Test fun alternativeMentionsAndUnknownKindsAreIgnored() {
        val graph = graph(mention(1), mention(2, certainty = "alternative"), mention(2, kind = "allusion"))
        assertEquals(KgWordResult(Kind.ENTITY, listOf("person:b"), listOf("person:b")), graph.word())
    }

    @Test fun onlyIgnoredMentionsLeadToTheThemesOfTheWord() {
        val graph = graph(mention(1, certainty = "alternative"), mention(2, kind = "allusion"), mention(4),
            "INSERT INTO lexeme VALUES (3, 'H1', 1)", "INSERT INTO lexeme VALUES (4, 'H1', 1)")
        assertEquals(KgWordResult(Kind.THEMES, listOf("theme:c"), emptyList()), graph.word())
    }

    @Test fun candidatesAreAllNamedEntitiesButNotTheReferredOnes() {
        val graph = graph(
            mention(1, occurrence = 1), mention(2, occurrence = 2), mention(3, kind = "pronoun", occurrence = 1))
        assertEquals(
            KgWordResult(Kind.ENTITY, listOf("person:b"), listOf("person:a", "person:b"), hasOthers = true), graph.word(1))
        val both = listOf("person:a", "person:b")
        assertEquals(KgWordResult(Kind.CHOICE, both, both, hasOthers = true), graph.word(3))
    }

    private fun tabs(graph: KnowledgeGraph, vararg numbers: KgTappedNumber) =
        graph.wordTap(listOf(verse), numbers.toList())?.let { graph.wordTabs(it, "en", null) }.orEmpty()

    @Test fun aChoicePageTellsWhetherTheWordNamesItsCandidates() {
        val graph = graph(mention(1, "subject"), mention(2, "pronoun"), mention(1).replace("'H1'", "'H2'"),
            mention(3, "subject").replace("'H1'", "'H2'"))
        fun page(strong: String) = graph.page(KgKey.Choice(verse, strong), "en") as KgPage.Choice
        assertEquals(true, page("H1").referring)
        assertEquals(false, page("H2").referring, "a naming row wins")
    }

    @Test fun aTabTellsWhetherTheWordNamesItsEntity() {
        val graph = graph(mention(1, "subject", 1), mention(2, "subject", 2), mention(3).replace("'H1'", "'H2'"))
        val (theme, person) = tabs(graph, KgTappedNumber("H1", 1), KgTappedNumber("H2"))
        assertEquals(listOf("entity/theme:c", false, "H2"), listOf(theme.key, theme.referring, theme.strong), "the name is first")
        assertEquals(listOf("entity/person:b", true, "H1"), listOf(person.key, person.referring, person.strong))
        assertEquals("choice/$verse/H1" to true, person.choiceKey to person.choiceReferring)
        val several = tabs(graph, KgTappedNumber("H1")).single()
        assertEquals(listOf("choice/$verse/H1", true), listOf(several.key, several.referring))
    }

    @Test fun tabsAreInTheOrderOfNamesReferencesAndThemes() {
        val graph = graph("INSERT INTO lexeme VALUES (3, 'H1', 1)", mention(1, "subject").replace("'H1'", "'H2'"),
            mention(2).replace("'H1'", "'H3'"))
        assertEquals(listOf("entity/person:a", "entity/person:b", "word/H1"),
            tabs(graph, KgTappedNumber("H1"), KgTappedNumber("H2"), KgTappedNumber("H3")).map { it.key })
    }

    @Test fun themesDoNotRefer() {
        val graph = graph("INSERT INTO lexeme VALUES (3, 'H1', 1)")
        assertEquals(false, tabs(graph, KgTappedNumber("H1")).single().referring)
    }

    /** "Abraham" and "said" in one word: the name decides, also about the line that leads to the others. */
    @Test fun aNameAndAVerbOfOneEntityAreATabOfTheName() {
        val verb = mention(1, "subject", 1).replace("'H1'", "'H2'")
        val otherVerb = mention(2, "subject", 2).replace("'H1'", "'H2'")
        for (numbers in listOf(listOf("H1", "H2"), listOf("H2", "H1"))) {
            val tapped = numbers.map { KgTappedNumber(it, 1) }.toTypedArray()
            val one = tabs(graph(mention(1, occurrence = 1), mention(2, occurrence = 2), verb, otherVerb), *tapped).single()
            assertEquals(listOf(false, "H1", "choice/$verse/H1", false),
                one.run { listOf(referring, strong, choiceKey, choiceReferring) })
            val onlyVerbHasOthers = tabs(graph(mention(1), verb, otherVerb), *tapped).single()
            assertEquals(listOf(false, "choice/$verse/H2", true),
                onlyVerbHasOthers.run { listOf(referring, choiceKey, choiceReferring) })
        }
    }

    @Test fun anUnsureNumberMakesItsTabUncertain() {
        val graph = graph(mention(1), mention(1).replace("'H1'", "'H2'"), "INSERT INTO lexeme VALUES (3, 'H3', 1)")
        val unsure = KgTappedNumber("H1", isUnsure = true)
        assertEquals(KgWordTap(listOf(KgWordTap.Word(verse, "H1", null, isUnsure = true))), graph.wordTap(listOf(verse), listOf(unsure)))
        assertEquals(true, tabs(graph, unsure).single().uncertain)
        assertEquals(false, tabs(graph, KgTappedNumber("H1")).single().uncertain)
        assertEquals(false, tabs(graph, unsure, KgTappedNumber("H2")).single().uncertain, "the other number is sure")
        assertEquals(true, tabs(graph, KgTappedNumber("H3", isUnsure = true)).single().uncertain, "themes too")
    }

    @Test fun withoutASingleVerseOrAValidNumberNothingIsFound() {
        val graph = graph(mention(1), "INSERT INTO lexeme VALUES (3, 'H1', 1)")
        assertEquals(Kind.ENTITY, graph.word().kind)
        assertEquals(KgWordResult.NONE, graph.lookupWord(emptyList(), "H1", null))
        assertEquals(KgWordResult.NONE, graph.lookupWord(listOf(verse, verse + 1), "H1", null))
        assertEquals(KgWordResult.NONE, graph.lookupWord(listOf(verse), "1", null))
        assertEquals(KgWordResult.NONE, graph.lookupWord(listOf(verse), "", null))
        assertEquals(KgWordResult.NONE, graph.lookupWord(listOf(verse), "H2", null))
    }

    @Test fun anOversizedKeyIsNotRead() {
        val graph = graph(
            "INSERT INTO entity VALUES (9, 'person:' || hex(zeroblob(1000000)), 'person', NULL)",
            mention(9), mention(1),
        )
        assertEquals(listOf("person:b"), graph.word().entities)
    }
}
