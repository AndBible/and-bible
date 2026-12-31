/*
 * Copyright (c) 2020-2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

import kotlinx.coroutines.runBlocking
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.service.common.CommonUtils
import net.bible.service.sword.SwordContentFacade
import net.bible.sharedcore.settings.STRONGS_GREEK_NUMBERING_KEY
import net.bible.sharedcore.settings.StrongsNumbering
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.index.search.SearchType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The app's search paths over a real KJV on the FTS5 index (K6 task 16). */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class SearchControlFtsTest {
    private val kjv get() = Books.installed().getBook("KJV") as SwordBook
    private val control: SearchControl get() = GlobalContext.get().get()

    @Before fun index() { FtsTestSupport.ensureIndexed(kjv) }
    @After fun cleanUp() { FtsTestSupport.dropIndex(kjv) }

    private fun search(text: String, type: SearchType): List<String> = runBlocking {
        val decorated = control.decorateSearchString(text, type, SearchControl.SearchBibleSection.ALL, null)
        control.getMultiSearchResults(listOf("KJV"), decorated).mainSearchResults.map { it.normalizedVerse.getName() }
    }

    @Test fun allWordsFindsOnlyVersesWithEveryWord() {
        val hits = search("beginning created", SearchType.ALL_WORDS)
        assertTrue(hits.toString(), "Genesis 1:1" in hits)
        assertTrue(hits.size < search("beginning created", SearchType.ANY_WORDS).size)
    }

    @Test fun anyWordsIsTheUnionOfTheWords() {
        val any = search("reshith beginning", SearchType.ANY_WORDS)
        assertTrue("Genesis 1:1" in any)
        assertTrue(any.size >= search("beginning", SearchType.ANY_WORDS).size)
    }

    @Test fun phraseMatchesAdjacentWordsOnly() {
        assertTrue("Genesis 1:1" in search("In the beginning", SearchType.PHRASE))
        assertTrue(search("beginning the In", SearchType.PHRASE).isEmpty())
    }

    @Test fun strongsNumberSearchFindsTheVerse() {
        val hits = runBlocking { control.getMultiSearchResults(listOf("KJV"), "strong:h7225").mainSearchResults }
        assertTrue(hits.map { it.normalizedVerse.getName() }.toString(), hits.any { it.normalizedVerse.getName() == "Genesis 1:1" })
    }

    /** The KJV numbers "was" in John 1:1 by its form (G2258): the dictionary number finds it only with the setting. */
    @Test fun theNumberingSettingWidensAStrongsSearchToTheFamily() {
        val saved = CommonUtils.settings.getString(STRONGS_GREEK_NUMBERING_KEY, null)
        try {
            CommonUtils.settings.setString(STRONGS_GREEK_NUMBERING_KEY, null)
            assertTrue("John 1:1" !in search("strong:g1510", SearchType.ANY_WORDS))
            for (numbering in listOf(StrongsNumbering.DICTIONARY_FORM, StrongsNumbering.BOTH)) {
                CommonUtils.settings.setString(STRONGS_GREEK_NUMBERING_KEY, numbering.name)
                for (type in listOf(SearchType.ANY_WORDS, SearchType.ALL_WORDS, SearchType.PHRASE)) {
                    assertTrue("$numbering $type", "John 1:1" in search("strong:g1510", type))
                }
            }
        } finally {
            CommonUtils.settings.setString(STRONGS_GREEK_NUMBERING_KEY, saved)
        }
    }

    /** The probe `LinkControl` runs: a verse range plus a Strong's number must not fail and must find the verse. */
    @Test fun linkControlProbeIsNotEmpty() {
        val key = SwordContentFacade.search(kjv, "+[Gen 1:1] strong:h7225")
        assertEquals(1, key.getCardinality())
    }

    /** #4093: unsupported syntax is reported, not swallowed as 0 results, whatever the search type and section. */
    @Test fun unsupportedSyntaxIsReportedForEverySearchTypeAndSection() {
        for (type in listOf(SearchType.ALL_WORDS, SearchType.ANY_WORDS)) {
            for (section in listOf(SearchControl.SearchBibleSection.ALL, SearchControl.SearchBibleSection.NT)) {
                for ((text, syntax) in listOf("[grace TO hope]" to "[a TO b]", "{grace TO hope}" to "{a TO b}", "grace^2" to "^")) {
                    val q = control.decorateSearchString(text, type, section, null)
                    val failure = runCatching { runBlocking { control.getMultiSearchResults(listOf("KJV"), q) } }.exceptionOrNull()
                    assertEquals("$type $section '$q'", syntax, failure?.let { unsupportedSyntaxIn(it) }?.syntax)
                }
            }
        }
    }

    @Test fun sectionTermRestrictsTheSearch() {
        val nt = runBlocking {
            val q = control.decorateSearchString("beginning", SearchType.ALL_WORDS, SearchControl.SearchBibleSection.NT, null)
            control.getMultiSearchResults(listOf("KJV"), q).mainSearchResults
        }
        assertTrue(nt.isNotEmpty())
        assertTrue(nt.none { it.normalizedVerse.getName().startsWith("Genesis") })
    }
}
