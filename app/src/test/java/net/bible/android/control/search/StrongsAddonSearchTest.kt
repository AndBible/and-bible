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

import kotlinx.coroutines.runBlocking
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.service.sword.SwordContentFacade
import net.bible.service.sword.SwordDocumentFacade
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.search.MultiSearchResults
import net.bible.sharedcore.search.SearchBibleSection
import net.bible.sharedcore.search.SearchRequest
import net.bible.sharedcore.search.SearchResultsCache
import net.bible.sharedcore.search.SearchType
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.strongs.StoredTags
import org.crosswire.jsword.book.strongs.StrongsOverlay
import org.crosswire.jsword.book.strongs.StrongsOverlayProvider
import org.crosswire.jsword.book.strongs.StrongsOverlays
import org.crosswire.jsword.book.strongs.StrongsTokenizer
import org.crosswire.jsword.book.strongs.verseCheck
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.index.IndexStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Strong's search in a Bible whose numbers come from an add-on, which need not cover the first verses of a testament. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class StrongsAddonSearchTest {
    /** A Bible without Strong's numbers of its own. */
    private val bible: Book get() = Books.installed().getBook("FinRK")!!
    private val kjv: Book get() = Books.installed().getBook("KJV")!!
    private val service get() = GlobalContext.get().get<BibleSearchServiceImpl>()
    private var savedProvider: StrongsOverlayProvider? = null

    @Before fun setUp() {
        savedProvider = StrongsOverlays.provider
        StrongsOverlays.provider = null
        SwordContentFacade.clearCaches()
    }

    @After fun tearDown() {
        StrongsOverlays.provider = savedProvider
        SwordContentFacade.clearCaches()
        FtsTestSupport.dropIndex(bible)
        FtsTestSupport.dropIndex(kjv) // other tests of this JVM expect it unindexed
    }

    /** Gives a number to the first word of Exodus 3:14 and to nothing else; with [tagged] false, to nothing at all. */
    private fun installAddon(tagged: Boolean = true) {
        val target = bible
        val verse = target.getKey("Exod.3.14").first()
        val osis = (target.bookMetaData as SwordBookMetaData).filter.toOSIS(target, verse, target.getRawText(verse))
        val stored = StoredTags(verseCheck(StrongsTokenizer.tokens(osis).map { it.text }), "0=H1")
        val overlay = object : StrongsOverlay {
            override val id = "Addon"
            override val version = "1.0"
            override fun tags(osisId: String) = stored.takeIf { tagged && osisId == verse.getOsisID() }
        }
        StrongsOverlays.provider = StrongsOverlayProvider { book -> overlay.takeIf { book === target } }
    }

    @Test fun anIndexedBibleIsSearchableThoughTheAddonLeavesTheFirstVersesOut() {
        installAddon()
        FtsTestSupport.ensureIndexed(bible)
        assertEquals(emptyList<String>(), service.unindexedStrongsAmong(listOf(bible.initials)))
        val results = runBlocking {
            service.searchMulti(SearchRequest(
                query = "strong:H1", searchType = SearchType.ANY_WORDS, bibleSection = SearchBibleSection.ALL,
                currentBookName = "Genesis", translationIds = listOf(bible.initials), isStrongsSearch = true,
            ))
        }
        assertEquals(1, results.total)
        val reference = results.main.single().referenceName
        assertEquals(reference, true, reference.contains("3:14"))
    }

    /** An unreadable add-on, or one that fits no verse: building the index again cannot help, so it must not be asked for. */
    @Test fun aBibleWhoseAddonGivesNoNumbersIsLeftOutOfASearchInSeveralBibles() {
        installAddon(tagged = false)
        FtsTestSupport.ensureIndexed(bible)
        FtsTestSupport.ensureIndexed(kjv)
        val both = listOf(bible.initials, kjv.initials)
        assertEquals("the other Bible can be searched", emptyList<String>(), service.unindexedStrongsAmong(both))
        assertEquals("nothing else to search", listOf(bible.initials), service.unindexedStrongsAmong(listOf(bible.initials)))
        val results = runBlocking {
            service.searchMulti(SearchRequest(
                query = "strong:H430", searchType = SearchType.ANY_WORDS, bibleSection = SearchBibleSection.ALL,
                currentBookName = "Genesis", translationIds = both, isStrongsSearch = true,
            ))
        }
        assertEquals(setOf(kjv.initials), results.main.flatMap { row -> row.matches.map { it.translationId } }.toSet())
    }

    /** The other Bible is not searchable yet: its index is asked for, and only its. */
    @Test fun aBibleWithoutNumbersDoesNotHideAnotherOneWithoutAnIndex() {
        installAddon(tagged = false)
        FtsTestSupport.ensureIndexed(bible)
        assertEquals(listOf("MISSING"), service.unindexedStrongsAmong(listOf(bible.initials, "MISSING")))
    }

    @Test fun aCachedResultEndsWithTheIndexItCameFrom() {
        FtsTestSupport.ensureIndexed(bible)
        val cache = GlobalContext.get().get<SearchResultsCache>()
        val request = SearchRequest(
            query = "strong:H1", searchType = SearchType.ANY_WORDS, bibleSection = SearchBibleSection.ALL,
            currentBookName = "Genesis", translationIds = listOf(bible.initials), isStrongsSearch = true,
        )
        try {
            cache.put(request, MultiSearchResults.EMPTY)
            assertNotNull("the same index", cache.get(request))
            bible.indexStatus = IndexStatus.UNDONE // as when its add-on has changed
            assertNull("the index is out of date", cache.get(request))
            bible.indexStatus = IndexStatus.DONE

            // As SearchIndexService.createIndex, whose SearchControl may hold the cancelled scope of an earlier test.
            SwordDocumentFacade.deleteDocumentIndex(bible)
            SwordDocumentFacade.ensureIndexCreation(bible, GlobalContext.get().get<AppCoroutineScope>())
            val end = System.nanoTime() + 120_000_000_000L
            while (bible.indexStatus != IndexStatus.DONE && System.nanoTime() < end) Thread.sleep(20)
            assertEquals(IndexStatus.DONE, bible.indexStatus)
            assertNull("a new index", cache.get(request))
        } finally {
            cache.clear()
        }
    }

    @Test fun anIndexFromBeforeTheAddonIsReportedAsMissing() {
        FtsTestSupport.ensureIndexed(bible)
        installAddon()
        // The change of the add-on resets the status in the app; the index itself must be enough to tell.
        assertEquals(IndexStatus.DONE, bible.indexStatus)
        assertEquals(listOf(bible.initials), service.unindexedStrongsAmong(listOf(bible.initials)))
    }
}
