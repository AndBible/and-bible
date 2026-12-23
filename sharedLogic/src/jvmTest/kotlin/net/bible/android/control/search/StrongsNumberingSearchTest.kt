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

import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking
import net.bible.android.control.navigation.DocumentBibleBooksFactory
import net.bible.android.control.page.window.WindowControl
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.search.SearchBibleSection
import net.bible.sharedcore.search.SearchRequest
import net.bible.sharedcore.search.SearchType
import net.bible.sharedcore.settings.StrongsNumbering
import net.bible.sharedlogic.search.CommonSearchHighlighter
import okio.Path.Companion.toOkioPath
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBookPath
import org.crosswire.jsword.index.IndexManagerFactory
import org.crosswire.jsword.index.search.SearchType as ClassicSearchType
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.system.Versifications

/**
 * The Greek numbering setting in search, with the embedded form table and a real index over a small on-disk Bible
 * written for the test (John 1:1-8, one invented word or two per verse).
 */
class StrongsNumberingSearchTest {
    private val dir = Files.createTempDirectory("strongs-numbering-search").toFile()
    private var savedPath: Array<okio.Path> = emptyArray()

    private val verses = listOf(
        "<w lemma=\"strong:G2258\">burned</w> lamp", // 1
        "<w lemma=\"strong:G1510\">burns</w> lamp", // 2
        "<w lemma=\"strong:G1526\">burn</w>", // 3
        "<w lemma=\"strong:G26\">friend</w>", // 4
        "<w lemma=\"strong:G1492\">noticed</w>", // 5
        "<w lemma=\"strong:G3708\">notices</w>", // 6
        "<w lemma=\"strong:H1961\">burned</w>", // 7
        "<w lemma=\"strong:G26\">friend</w> <w lemma=\"strong:G02258\">burned</w>", // 8
    )

    @BeforeTest fun setUp() {
        writeBible()
        savedPath = SwordBookPath.getAugmentPath()
        SwordBookPath.setAugmentPath(arrayOf(dir.toOkioPath()))
        IndexManagerFactory.getIndexManager().scheduleIndexCreation(checkNotNull(Books.installed().getBook(BIBLE)))
    }

    @AfterTest fun tearDown() {
        Books.installed().getBook(BIBLE)?.let { book ->
            runCatching { IndexManagerFactory.getIndexManager().deleteIndex(book) }
            book.resetSearcher()
            Books.installed().removeBook(book)
        }
        SwordBookPath.setAugmentPath(savedPath)
        dir.deleteRecursively()
    }

    /** A RawText Bible: `nt` holds the verses, `nt.vss` one (offset, size) pair per NT ordinal. */
    private fun writeBible() {
        File(dir, "mods.d").mkdirs()
        File(dir, "mods.d/${BIBLE.lowercase()}.conf").writeText(
            "[$BIBLE]\nDataPath=./modules/texts/rawtext/$BIBLE/\nModDrv=RawText\nDescription=Test Bible\nSourceType=OSIS\n" +
                "Lang=en\nVersification=KJV\nEncoding=UTF-8\nGlobalOptionFilter=OSISStrongs\nFeature=StrongsNumbers\n",
        )
        val data = File(dir, "modules/texts/rawtext/$BIBLE").apply { mkdirs() }
        val v11n = Versifications.instance().getVersification("KJV")!!
        val text = ByteArrayOutputStream()
        val entries = verses.withIndex().associate { (i, verse) ->
            val bytes = verse.toByteArray()
            val entry = text.size() to bytes.size
            text.write(bytes)
            v11n.getTestamentOrdinal(v11n.getOrdinal(Verse(v11n, BibleBook.JOHN, 1, i + 1))) to entry
        }
        val vss = ByteBuffer.allocate(6 * (v11n.getTestamentOrdinal(v11n.maximumOrdinal()) + 1)).order(ByteOrder.LITTLE_ENDIAN)
        while (vss.hasRemaining()) {
            val (offset, size) = entries[vss.position() / 6] ?: (0 to 0)
            vss.putInt(offset).putShort(size.toShort())
        }
        File(data, "nt").writeBytes(text.toByteArray())
        File(data, "nt.vss").writeBytes(vss.array())
        File(data, "ot").writeBytes(ByteArray(0))
        File(data, "ot.vss").writeBytes(ByteArray(6))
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

    private companion object {
        const val BIBLE = "NumberingTestBible"
    }
}
