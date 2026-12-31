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

package net.bible.android.control.search

import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.bible.android.control.navigation.DocumentBibleBooksFactory
import net.bible.android.control.page.window.WindowControl
import net.bible.android.database.IdType
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.search.SearchBibleSection
import net.bible.sharedcore.search.SearchRequest
import net.bible.sharedcore.search.SearchType
import net.bible.sharedcore.settings.StrongsNumbering
import net.bible.service.llm.agent.AgentContext
import net.bible.service.llm.tools.Tool
import net.bible.service.llm.tools.ToolResult
import net.bible.service.llm.tools.read.SearchBibleTool
import net.bible.service.llm.tools.read.SearchByStrongsNumberTool
import net.bible.service.sword.RawTextTestBible
import net.bible.sharedlogic.search.CommonSearchHighlighter
import org.crosswire.jsword.index.IndexManagerFactory
import org.crosswire.jsword.index.search.SearchType as ClassicSearchType
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

/**
 * The Greek numbering setting in search, with the embedded form table and a real index over a small on-disk Bible
 * written for the test (John 1:1-9, one invented word or two per verse).
 */
class StrongsNumberingSearchTest {

    private val verses = listOf(
        "<w lemma=\"strong:G2258\">burned</w> lamp", // 1
        "<w lemma=\"strong:G1510\">burns</w> lamp", // 2
        "<w lemma=\"strong:G1526\">burn</w>", // 3
        "<w lemma=\"strong:G26\">friend</w>", // 4
        "<w lemma=\"strong:G1492\">noticed</w>", // 5
        "<w lemma=\"strong:G3708\">notices</w>", // 6
        "<w lemma=\"strong:H1961\">burned</w>", // 7
        "<w lemma=\"strong:G26\">friend</w> <w lemma=\"strong:G02258\">burned</w>", // 8
        "<w lemma=\"strong:H07225\">early</w> <w lemma=\"strong:H0430\">maker</w>", // 9
    )

    private lateinit var bible: RawTextTestBible

    @BeforeTest fun setUp() {
        bible = RawTextTestBible(BIBLE, verses)
        IndexManagerFactory.getIndexManager().scheduleIndexCreation(bible.book)
    }

    @AfterTest fun tearDown() {
        runCatching { IndexManagerFactory.getIndexManager().deleteIndex(bible.book) }
        bible.book.resetSearcher()
        bible.close()
    }

    private inline fun <reified T : Any> blank(): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(field.get(null), T::class.java) as T
    }

    private inline fun <reified T : Any> proxy(crossinline answer: (method: String, args: Array<Any?>?) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, args -> answer(m.name, args) } as T

    private fun settings(numbering: StrongsNumbering): AppSettings = proxy { method, args ->
        check(method == "getString") { "unexpected $method" }
        if (args!![0] == "strongs_greek_numbering") numbering.name else args[1]
    }

    private fun control(numbering: StrongsNumbering) =
        SearchControl(blank<DocumentBibleBooksFactory>(), blank<WindowControl>(), blank<AppCoroutineScope>(), settings(numbering))

    private fun rows(numbering: StrongsNumbering, query: String, type: SearchType, section: SearchBibleSection = SearchBibleSection.ALL) = runBlocking {
        BibleSearchServiceImpl(control(numbering), CommonSearchHighlighter, settings(numbering), proxy<CoreStrings> { method, _ -> method })
            .searchMulti(SearchRequest(query = query, searchType = type, bibleSection = section, translationIds = listOf(BIBLE), currentBookName = "John"))
            .main
    }

    /** The verse numbers in John 1 that the search finds. */
    private fun find(numbering: StrongsNumbering, query: String, type: SearchType, section: SearchBibleSection = SearchBibleSection.ALL): List<Int> =
        rows(numbering, query, type, section).map { it.referenceName.substringAfter("John 1:").toInt() }

    private val widening = listOf(StrongsNumbering.DICTIONARY_FORM, StrongsNumbering.BOTH)

    @Test fun asInTheBibleFindsTheExactNumberOnly() {
        for (type in listOf(SearchType.ANY_WORDS, SearchType.ALL_WORDS)) {
            assertEquals(listOf(2), find(StrongsNumbering.AS_IN_BIBLE, "strong:g1510", type), "$type")
            assertEquals(listOf(1, 8), find(StrongsNumbering.AS_IN_BIBLE, "strong:g2258", type), "$type")
        }
    }

    @Test fun theOtherChoicesFindTheWholeFamilyInEverySearchTypeAndSection() {
        for (numbering in widening) for (type in SearchType.entries) {
            for (query in listOf("strong:g1510", "strong:g2258", "strong:G01526")) {
                for (section in listOf(SearchBibleSection.ALL, SearchBibleSection.NEW_TESTAMENT, SearchBibleSection.CURRENT_BOOK)) {
                    assertEquals(listOf(1, 2, 3, 8), find(numbering, query, type, section), "$numbering $type $section $query")
                }
                assertEquals(emptyList(), find(numbering, query, type, SearchBibleSection.OLD_TESTAMENT), "$numbering $type $query")
            }
            assertEquals(listOf(5, 6), find(numbering, "strong:g1492", type), "$numbering $type")
        }
    }

    /** The numbers of a group are alternatives, while "All words" still requires every word of the query. */
    @Test fun aGroupMeansAnyOfItsNumbersNextToOtherWords() {
        for (numbering in widening) {
            assertEquals(listOf(8), find(numbering, "strong:g1510 strong:g26", SearchType.ALL_WORDS))
            assertEquals(listOf(1, 2, 3, 4, 8), find(numbering, "strong:g1510 strong:g26", SearchType.ANY_WORDS))
            assertEquals(listOf(1, 2), find(numbering, "lamp strong:g1526", SearchType.ALL_WORDS))
            assertEquals(listOf(8), find(numbering, "strong:g1510 AND strong:g26", SearchType.ANY_WORDS))
        }
        assertEquals(emptyList(), find(StrongsNumbering.AS_IN_BIBLE, "strong:g1510 strong:g26", SearchType.ALL_WORDS))
    }

    @Test fun anExcludedTermExcludesTheFamily() {
        assertEquals(listOf(4, 8), find(StrongsNumbering.AS_IN_BIBLE, "strong:g26 -strong:g1510", SearchType.ANY_WORDS))
        for (numbering in widening) {
            for (query in listOf("strong:g26 -strong:g1510", "strong:g26 NOT strong:g1510")) {
                assertEquals(listOf(4), find(numbering, query, SearchType.ANY_WORDS), "$numbering $query")
            }
        }
    }

    @Test fun otherQueriesFindTheSameWithEverySetting() {
        for (numbering in StrongsNumbering.entries) {
            assertEquals(listOf(7), find(numbering, "strong:h1961", SearchType.ANY_WORDS), "$numbering")
            assertEquals(listOf(2), find(numbering, "strong:g151*", SearchType.ANY_WORDS), "$numbering")
            assertEquals(listOf(1), find(numbering, "burned lamp", SearchType.PHRASE), "$numbering")
            assertEquals(emptyList(), find(numbering, "strong:g2258 lamp", SearchType.PHRASE), "$numbering: a phrase stays a phrase")
            assertFailsWith<SearchSyntaxException>("$numbering") { find(numbering, "strong:g2258~", SearchType.ANY_WORDS) }
        }
    }

    @Test fun theWordsOfTheWholeFamilyAreMarked() {
        fun marked(numbering: StrongsNumbering, query: String) =
            rows(numbering, query, SearchType.ANY_WORDS).map { row -> row.primaryPreview.runs.filter { it.bold }.joinToString(" ") { it.text.trim() } }
        assertEquals(listOf("burned", "burns", "burn", "burned"), marked(StrongsNumbering.BOTH, "strong:g2258"))
        assertEquals(listOf("friend"), marked(StrongsNumbering.BOTH, "strong:g26 -strong:g2258"))
        assertEquals(listOf("burned", "burned"), marked(StrongsNumbering.AS_IN_BIBLE, "strong:g2258"))
    }

    @Test fun aGroupTypedByTheUserMarksEveryNumberWithTheDefaultSetting() {
        val row = rows(StrongsNumbering.AS_IN_BIBLE, "(strong:h7225 OR strong:h430)", SearchType.ANY_WORDS).single()
        assertEquals(listOf("early", "maker"), row.primaryPreview.runs.filter { it.bold }.map { it.text.trim() })
    }

    @Test fun everyDecorationGivesTheSameQueryAsBeforeOrTheGroup() {
        val group = "(strong:g1492 strong:g3708)"
        val cases = listOf(
            Triple(ClassicSearchType.ANY_WORDS, "strong:g1492", group),
            Triple(ClassicSearchType.ALL_WORDS, "+strong:g1492", "+$group"),
            Triple(ClassicSearchType.PHRASE, "\"strong:g1492\"", group),
            Triple(ClassicSearchType.NOT_WORDS, "-strong:g1492", "-$group"),
            Triple(ClassicSearchType.START_WORDS, "strong:g1492*", "strong:g1492*"),
            Triple(ClassicSearchType.SPELL_WORDS, "strong:g1492~", "strong:g1492~"),
            Triple(ClassicSearchType.RANGE, "+[strong:g1492]", "+[strong:g1492]"),
        )
        for ((type, plain, expanded) in cases) for (numbering in StrongsNumbering.entries) {
            val expected = if (numbering == StrongsNumbering.AS_IN_BIBLE) plain else expanded
            val control = control(numbering)
            assertEquals(expected, control.highlightSearchString("strong:g1492", type), "$numbering $type")
            assertEquals("+[Mat-Rev] $expected", control.decorateSearchString("strong:g1492", type, SearchControl.SearchBibleSection.NT, null), "$numbering $type")
        }
    }

    /** A selected text is put decorated in the search field, which then searches it as "Any words". */
    @Test fun theSeedOfTheSearchFieldKeepsTheUsersText() {
        val control = control(StrongsNumbering.BOTH)
        val seed = control.decorateSearchString("strong:g2258", ClassicSearchType.PHRASE, SearchControl.SearchBibleSection.ALL, "", expandStrongs = false)
        assertEquals(" \"strong:g2258\"", seed)
        assertEquals(listOf(1, 2, 3, 8), find(StrongsNumbering.BOTH, seed.trim(), SearchType.ANY_WORDS))
    }

    /** The verses in John 1 that [tool] finds for the assistant. */
    private fun ask(tool: Tool, numbering: StrongsNumbering, vararg arguments: Pair<String, JsonElement>): List<Int> {
        stopKoin() // a stale Koin left by another test in this JVM would make startKoin throw
        startKoin { modules(module { single<AppSettings> { settings(numbering) } }) }
        try {
            val result = runBlocking { tool.execute(JsonObject(mapOf(*arguments)), AgentContext(promptId = IdType())) }
            return when (val data = (result as? ToolResult.Success ?: fail("$result")).data) {
                is SearchByStrongsNumberTool.Result -> data.results.map { it.verseRef }
                is SearchBibleTool.Result -> data.results.map { it.verseRef }
                else -> fail("$data")
            }.map { it.substringAfter("John.1.").toInt() }
        } finally {
            stopKoin()
        }
    }

    /** The same search is repeated with the setting changed, so an answer kept from the call before is wrong. */
    @Test fun theAssistantsSearchesFollowTheSetting() {
        fun byNumber(numbering: StrongsNumbering, number: String) =
            ask(SearchByStrongsNumberTool, numbering, "strongsNumber" to JsonPrimitive(number), "book" to JsonPrimitive(BIBLE))
        fun byQuery(numbering: StrongsNumbering, query: String) =
            ask(SearchBibleTool, numbering, "query" to JsonPrimitive(query), "books" to JsonArray(listOf(JsonPrimitive(BIBLE))))
        val family = listOf(1, 2, 3, 8)
        fun check(exact: List<Int>, widened: List<Int>, find: (StrongsNumbering) -> List<Int>) {
            for (numbering in StrongsNumbering.entries + StrongsNumbering.AS_IN_BIBLE) {
                assertEquals(if (numbering == StrongsNumbering.AS_IN_BIBLE) exact else widened, find(numbering), "$numbering")
            }
        }
        check(listOf(1, 8), family) { byNumber(it, "G02258") }
        check(listOf(7), listOf(7)) { byNumber(it, "H1961") }
        check(listOf(1, 8), family) { byQuery(it, "strong:g2258") }
        check(emptyList(), listOf(8)) { byQuery(it, "strong:g1510 AND friend") }
        check(listOf(1), listOf(1)) { byQuery(it, "\"burned lamp\"") }
    }

    private companion object {
        const val BIBLE = "NumberingTestBible"
    }
}
