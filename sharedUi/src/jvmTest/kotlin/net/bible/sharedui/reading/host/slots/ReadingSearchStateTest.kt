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
package net.bible.sharedui.reading.host.slots

import kotlin.io.path.createTempDirectory
import net.bible.service.sword.epub.EpubSearch
import net.bible.service.sword.epub.EpubSearchRow
import net.bible.sharedcore.search.EpubResultRow
import net.bible.sharedcore.search.EpubSearchService
import net.bible.sharedcore.search.adjustSearchText
import okio.Path.Companion.toOkioPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.bible.sharedcore.search.SearchIndexError
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.search.EpubSearchMode
import net.bible.sharedcore.search.ReadingSearchPhase
import net.bible.sharedcore.search.ReadingSearchRequest
import net.bible.sharedcore.search.SearchDocumentCategory
import net.bible.sharedcore.search.SearchDocumentInfo
import net.bible.sharedcore.search.SearchBibleSection
import net.bible.sharedcore.search.SearchType
import net.bible.sharedcore.search.ProgressJob
import org.crosswire.jsword.index.IndexStatus

class ReadingSearchStateTest {
    private class MapSettings(val strings: MutableMap<String, String?> = mutableMapOf()) : AppSettings {
        override fun getString(key: String, default: String?) = strings[key] ?: default
        override fun getLong(key: String, default: Long) = default
        override fun getInt(key: String, default: Int) = default
        override fun getBoolean(key: String, default: Boolean) = default
        override fun getDouble(key: String, default: Double) = default
        override fun getFloat(key: String, default: Float) = default
        override fun setString(key: String, value: String?) { strings[key] = value }
        override fun setLong(key: String, value: Long?) = Unit
        override fun setInt(key: String, value: Int?) = Unit
        override fun setBoolean(key: String, value: Boolean?) = Unit
        override fun setDouble(key: String, value: Double?) = Unit
        override fun setFloat(key: String, value: Float?) = Unit
    }

    private fun state(settings: MapSettings) = SearchFixture(settings = MapSearchSettings(settings.strings)).state

    @Test
    fun persistsTranslationsUnderTheSameKey() {
        val settings = MapSettings()
        state(settings).setSearchTranslations(listOf("KJV", "ESV"))
        // The old host wrote ids.joinToString(",") under this exact key.
        assertEquals("KJV,ESV", settings.strings["search_selected_translations"])
    }

    @Test
    fun readsATranslationListWrittenByTheOldCode() {
        // Old encoding: comma-joined; load kept only initials that still resolve to a Bible.
        val settings = MapSettings(mutableMapOf("search_selected_translations" to "KJV,GONE,ESV"))
        assertEquals(listOf("KJV", "ESV"), state(settings).loadPersistedTranslations(setOf("ESV", "KJV")))
        assertEquals(emptyList(), state(MapSettings()).loadPersistedTranslations(setOf("KJV")))
        assertEquals(
            emptyList(),
            state(MapSettings(mutableMapOf("search_selected_translations" to "  "))).loadPersistedTranslations(setOf("KJV")),
        )
    }

    @Test
    fun setSearchTranslationsUpdatesTheLiveState() {
        val s = state(MapSettings())
        s.setSearchTranslations(listOf("KJV"))
        assertEquals(listOf("KJV"), s.searchTranslations.value)
    }

    @Test
    fun epubSearchModeRoundTrips() {
        val settings = MapSettings()
        for (mode in EpubSearchMode.entries) {
            state(settings).persistEpubSearchMode(mode)
            assertEquals(mode, state(settings).epubSearchMode.value, "fresh state reads back $mode")
        }
    }

    /** Nothing chosen: absent, or the "" the iOS legacy-data migration writes for an absent string setting. */
    @Test
    fun epubSearchModeDefaultsToAllWords() {
        for (stored in listOf(null, "", "NO_SUCH_MODE")) {
            val settings = MapSettings(mutableMapOf("epubSearch-SearchType" to stored))
            assertEquals(EpubSearchMode.ALL_WORDS, state(settings).epubSearchMode.value, "stored '$stored'")
        }
    }

    /** #4353: the query of a user who never picked a search mode is not FTS5 syntax. */
    @Test
    fun anApostropheTypedWithNoStoredModeFindsItsHit() {
        val dir = createTempDirectory("epub-search").toFile()
        val index = EpubSearch(dir.resolve("search.db").toOkioPath())
        index.createTable()
        index.addContent(1, listOf(EpubSearchRow(0, "I don't know")))
        index.commitIndex()
        var hits: List<Int>? = null
        val service = object : EpubSearchService {
            override fun isIndexed(docId: String) = true
            override suspend fun searchEpub(docId: String, query: String, mode: EpubSearchMode): List<EpubResultRow> {
                hits = index.search(adjustSearchText(mode, query)).map { it.ordinal }
                return emptyList()
            }
        }
        val f = SearchFixture(epub = service)
        try {
            f.state.runEpubSearch("EPUB", "don't")
            assertEquals(listOf(0), hits)
        } finally {
            f.state.dispose()
            index.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun epubModeUsesTheClassicKeyAndRawIsStoredExplicitly() {
        val settings = MapSettings(mutableMapOf("epubSearch-SearchType" to "PHRASE"))
        val s = state(settings)
        assertEquals(EpubSearchMode.PHRASE, s.epubSearchMode.value)
        s.persistEpubSearchMode(EpubSearchMode.FTS)
        assertEquals("FTS", settings.strings["epubSearch-SearchType"])
        s.reloadEpubSearchMode()
        assertEquals(EpubSearchMode.FTS, s.epubSearchMode.value)
        // another surface changes it meanwhile; reload picks it up
        settings.strings["epubSearch-SearchType"] = "ANY_WORDS"
        s.reloadEpubSearchMode()
        assertEquals(EpubSearchMode.ANY_WORD, s.epubSearchMode.value)
    }

    private fun assertStrongsTargetsSelectedBible(active: SearchDocumentInfo) {
        val f = SearchFixture()
        val kjv = fakeSearchBook("KJV")
        val activeBook = fakeSearchBook(active.docId)
        f.platform.current = activeBook
        f.platform.documents[active.docId] = activeBook
        f.platform.documents["KJV"] = kjv
        f.platform.documentInfos[active.docId] = active
        f.platform.documentInfos["KJV"] = SearchDocumentInfo("KJV", SearchDocumentCategory.BIBLE, false, true)
        try {
            assertTrue(f.state.openSearchStrongs("H430", listOf("KJV")))
            assertEquals(ReadingSearchPhase.Results("KJV", forEpub = false), f.state.controller.phase.value)
            assertTrue(f.state.searchSheetVisible.value)
            assertEquals(listOf("KJV"), f.state.searchResults.selectedTranslations.value)
            val request = assertNotNull(f.state.lastSearchRequestForTest)
            assertEquals(listOf("KJV"), request.translationIds)
            assertEquals("strong:H430", request.query)
            assertEquals(SearchType.ANY_WORDS, request.searchType)
            assertEquals(SearchBibleSection.ALL, request.bibleSection)
            assertTrue(request.isStrongsSearch)
        } finally {
            f.state.dispose()
        }
    }

    @Test
    fun strongsSearchUsesSelectedBibleWhenDictionaryIsActive() =
        assertStrongsTargetsSelectedBible(SearchDocumentInfo("DICT", SearchDocumentCategory.DICTIONARY, false, true))

    @Test
    fun strongsSearchUsesSelectedBibleWhenEpubIsActive() =
        assertStrongsTargetsSelectedBible(SearchDocumentInfo("EPUB", SearchDocumentCategory.GENERAL_BOOK, true, true))

    @Test
    fun strongsSearchUsesSelectedBibleWhenAnotherUnindexedBibleIsActive() =
        assertStrongsTargetsSelectedBible(SearchDocumentInfo("ESV", SearchDocumentCategory.BIBLE, false, false))

    private fun strongsFixture(fixture: SearchFixture = SearchFixture()): SearchFixture = fixture.also { f ->
        val dictionary = fakeSearchBook("DICT")
        f.platform.current = dictionary
        f.platform.documents["DICT"] = dictionary
        f.platform.documentInfos["DICT"] = SearchDocumentInfo("DICT", SearchDocumentCategory.DICTIONARY, false, true)
        for (id in listOf("KJV", "ESV")) {
            f.platform.documents[id] = fakeSearchBook(id)
            f.platform.documentInfos[id] = SearchDocumentInfo(id, SearchDocumentCategory.BIBLE, false, true)
        }
        f.platform.bibles = listOf("KJV" to "KJV", "ESV" to "ESV")
    }

    @Test
    fun scopedStrongsHandoffRunsOldTestamentSearch() {
        val f = strongsFixture()
        try {
            f.state.openRequest(net.bible.sharedcore.search.ReadingSearchRequest(
                query = "strong:H430", documentId = "KJV", translationIds = listOf("KJV"),
                strongsOrigin = true, section = SearchBibleSection.OLD_TESTAMENT,
            ))
            assertEquals(ReadingSearchPhase.Results("KJV", forEpub = false), f.state.controller.phase.value)
            val request = assertNotNull(f.state.lastSearchRequestForTest)
            assertEquals(SearchBibleSection.OLD_TESTAMENT, request.bibleSection)
            assertTrue(request.isStrongsSearch)
        } finally {
            f.state.dispose()
        }
    }

    @Test
    fun finalFixStrongsHandoffAttachesExistingBuildAndPreservesSelectionChain() {
        for (status in listOf(IndexStatus.CREATING, IndexStatus.SCHEDULED)) {
            val f = strongsFixture()
            val target = f.platform.documents.getValue("KJV")
            target.indexStatus = status
            f.platform.documentInfos["KJV"] = SearchDocumentInfo("KJV", SearchDocumentCategory.BIBLE, false, false)
            f.bible.unindexed = setOf("KJV", "ESV")
            f.jobs.running = true
            f.jobs.jobs = listOf(ProgressJob("existing", "Existing KJV build", 42, false))
            try {
                f.state.openSearchStrongs("H430", listOf("KJV", "ESV"))
                assertEquals(ReadingSearchPhase.Indexing("KJV", false), f.state.controller.phase.value, "$status attaches")
                assertEquals(42, f.state.searchIndexProgress.jobs.value.single().percent)
                assertTrue(f.index.created.isEmpty(), "attaching must not create (and therefore delete) an index")
                assertNull(f.state.lastSearchRequestForTest)
                target.indexStatus = IndexStatus.DONE
                f.platform.documentInfos["KJV"] = SearchDocumentInfo("KJV", SearchDocumentCategory.BIBLE, false, true)
                f.bible.unindexed = setOf("ESV")
                f.jobs.running = false
                f.jobs.emit(Any(), finished = true)
                assertEquals(ReadingSearchPhase.NeedsIndex("ESV", false), f.state.controller.phase.value,
                    "completion must retain the full selected-translation chain")
                f.state.controller.acceptIndexing()
                assertEquals(listOf("ESV"), f.index.created, "only the missing non-running index may be created")
                f.bible.unindexed = emptySet()
                f.jobs.emit(Any(), finished = true)
                assertEquals(ReadingSearchPhase.Results("KJV", false), f.state.controller.phase.value)
                assertEquals(listOf("KJV", "ESV"), f.state.lastSearchRequestForTest?.translationIds)
                assertTrue(assertNotNull(f.state.lastSearchRequestForTest).isStrongsSearch)
            } finally { f.state.dispose() }
        }
    }

    @Test
    fun finalFixStrongsSelectionChainAttachesNextAlreadyRunningTranslation() {
        for (status in listOf(IndexStatus.CREATING, IndexStatus.SCHEDULED)) {
            val f = strongsFixture()
            f.bible.unindexed = setOf("KJV", "ESV")
            try {
                f.state.openSearchStrongs("H430", listOf("KJV", "ESV"))
                f.state.controller.acceptIndexing()
                f.platform.documents.getValue("ESV").indexStatus = status
                f.platform.documentInfos["ESV"] = SearchDocumentInfo("ESV", SearchDocumentCategory.BIBLE, false, false)
                f.bible.unindexed = setOf("ESV")
                f.jobs.running = true
                f.jobs.jobs = listOf(ProgressJob("existing-esv", "Existing ESV build", 55, false))
                f.jobs.emit(Any(), finished = true)
                assertEquals(ReadingSearchPhase.Indexing("ESV", false), f.state.controller.phase.value, "$status chain attaches")
                assertEquals(listOf("KJV"), f.index.created)
                assertEquals(listOf("KJV", "ESV"), f.state.searchSelectorPendingIds)
                f.platform.documents.getValue("ESV").indexStatus = IndexStatus.DONE
                f.platform.documentInfos["ESV"] = SearchDocumentInfo("ESV", SearchDocumentCategory.BIBLE, false, true)
                f.bible.unindexed = emptySet()
                f.jobs.running = false
                f.jobs.emit(Any(), finished = true)
                assertEquals(ReadingSearchPhase.Results("KJV", false), f.state.controller.phase.value)
                assertEquals(listOf("KJV", "ESV"), f.state.lastSearchRequestForTest?.translationIds)
            } finally { f.state.dispose() }
        }
    }

    @Test
    fun finalFixStrongsResultsSelectorAttachesExistingBuildWithoutRecreatingIt() {
        for (status in listOf(IndexStatus.CREATING, IndexStatus.SCHEDULED)) {
            val f = strongsFixture()
            try {
                f.state.openSearchStrongs("H430", listOf("KJV"))
                val previous = f.state.lastSearchRequestForTest
                f.platform.documents.getValue("ESV").indexStatus = status
                f.platform.documentInfos["ESV"] = SearchDocumentInfo("ESV", SearchDocumentCategory.BIBLE, false, false)
                f.bible.unindexed = setOf("ESV")
                f.jobs.running = true
                f.state.onSearchTranslationsChosen(listOf("ESV"))
                assertEquals(ReadingSearchPhase.Indexing("ESV", false), f.state.controller.phase.value, "$status selector attaches")
                assertTrue(f.index.created.isEmpty())
                assertEquals(previous, f.state.lastSearchRequestForTest, "do not search a partial index")
                f.platform.documents.getValue("ESV").indexStatus = IndexStatus.DONE
                f.platform.documentInfos["ESV"] = SearchDocumentInfo("ESV", SearchDocumentCategory.BIBLE, false, true)
                f.bible.unindexed = emptySet()
                f.jobs.running = false
                f.jobs.emit(Any(), finished = true)
                assertEquals(ReadingSearchPhase.Results("ESV", false), f.state.controller.phase.value)
                assertEquals(listOf("ESV"), f.state.lastSearchRequestForTest?.translationIds)
                assertTrue(f.index.created.isEmpty())
            } finally { f.state.dispose() }
        }
    }

    @Test
    fun strongsSelectionIndexesEachSelectedBibleBeforeRunning() {
        val f = strongsFixture()
        f.bible.unindexed = setOf("KJV", "ESV")
        try {
            assertTrue(f.state.openSearchStrongs("H430", listOf("KJV", "ESV")))
            assertEquals(ReadingSearchPhase.NeedsIndex("KJV", false), f.state.controller.phase.value)
            f.state.controller.acceptIndexing()
            assertEquals(ReadingSearchPhase.Indexing("KJV", false), f.state.controller.phase.value)
            assertEquals(listOf("KJV"), f.index.created)
            f.bible.unindexed = setOf("ESV")
            f.jobs.emit(Any(), finished = true)
            assertEquals(ReadingSearchPhase.NeedsIndex("ESV", false), f.state.controller.phase.value)
            f.state.controller.acceptIndexing()
            assertEquals(listOf("KJV", "ESV"), f.index.created)
            f.bible.unindexed = emptySet()
            f.jobs.emit(Any(), finished = true)
            assertEquals(ReadingSearchPhase.Results("KJV", false), f.state.controller.phase.value)
            assertEquals(listOf("KJV", "ESV"), f.state.lastSearchRequestForTest?.translationIds)
        } finally {
            f.state.dispose()
        }
    }

    @Test
    fun failedStrongsIndexBuildKeepsPromptInSheet() {
        val f = strongsFixture()
        f.bible.unindexed = setOf("KJV")
        f.platform.documentInfos["KJV"] = SearchDocumentInfo("KJV", SearchDocumentCategory.BIBLE, false, false)
        try {
            assertTrue(f.state.openSearchStrongs("H430", listOf("KJV")))
            assertEquals(ReadingSearchPhase.NeedsIndex("KJV", false), f.state.controller.phase.value)
            f.state.controller.acceptIndexing()
            f.jobs.emit(Any(), finished = true)
            assertEquals(ReadingSearchPhase.NeedsIndex("KJV", false), f.state.controller.phase.value)
            assertTrue(f.state.searchSheetVisible.value)
            assertEquals(SearchIndexError.FAILED, f.state.searchIndexProgress.error.value)
            assertNull(f.state.lastSearchRequestForTest)
        } finally {
            f.state.dispose()
        }
    }

    @Test
    fun completedTextOnlyIndexDoesNotRunStrongsSearch() {
        val f = strongsFixture()
        f.bible.unindexed = setOf("KJV")
        try {
            assertTrue(f.state.openSearchStrongs("H430", listOf("KJV")))
            assertEquals(ReadingSearchPhase.NeedsIndex("KJV", false), f.state.controller.phase.value)
            f.state.controller.acceptIndexing()
            f.jobs.emit(Any(), finished = true)
            assertEquals(ReadingSearchPhase.NeedsIndex("KJV", false), f.state.controller.phase.value)
            assertEquals(SearchIndexError.NO_STRONGS, f.state.searchIndexProgress.error.value)
            assertNull(f.state.lastSearchRequestForTest)
        } finally {
            f.state.dispose()
        }
    }

    @Test
    fun rebuildingTheIndexOfABibleWithoutNumbersStillSearchesTheOthers() {
        val f = strongsFixture()
        f.bible.withoutNumbers = setOf("KJV")
        try {
            assertTrue(f.state.openSearchStrongs("H430", listOf("KJV", "ESV")))
            assertEquals(ReadingSearchPhase.Results("KJV", false), f.state.controller.phase.value)
            f.state.searchBarCallbacks.onRebuildIndex()
            f.state.controller.acceptIndexing()
            assertEquals(listOf("KJV"), f.index.created)
            f.jobs.emit(Any(), finished = true)
            assertEquals(ReadingSearchPhase.Results("KJV", false), f.state.controller.phase.value)
            assertNull(f.state.searchIndexProgress.error.value)
        } finally {
            f.state.dispose()
        }
    }

    @Test
    fun cancellingStrongsIndexPromptLeavesSearchWithoutStartingBuild() {
        val f = strongsFixture()
        f.bible.unindexed = setOf("KJV")
        try {
            assertTrue(f.state.openSearchStrongs("H430", listOf("KJV")))
            assertEquals(ReadingSearchPhase.NeedsIndex("KJV", false), f.state.controller.phase.value)
            f.state.leaveSearch()
            assertEquals(ReadingSearchPhase.Closed, f.state.controller.phase.value)
            assertFalse(f.state.searchSheetVisible.value)
            assertTrue(f.index.created.isEmpty())
        } finally {
            f.state.dispose()
        }
    }

    @Test
    fun strongsSettingsRerunRetainsTargetAfterActiveWindowChanges() {
        val f = strongsFixture()
        try {
            assertTrue(f.state.openSearchStrongs("H430", listOf("KJV")))
            f.platform.current = f.platform.documents.getValue("ESV")
            f.state.controller.settingsClosed()
            assertEquals(ReadingSearchPhase.Results("KJV", false), f.state.controller.phase.value)
            assertEquals(listOf("KJV"), f.state.lastSearchRequestForTest?.translationIds)
            assertTrue(assertNotNull(f.state.lastSearchRequestForTest).isStrongsSearch)
        } finally {
            f.state.dispose()
        }
    }

    @Test
    fun ordinarySearchAfterLeavingStrongsUsesActiveBible() {
        val f = strongsFixture()
        try {
            assertTrue(f.state.openSearchStrongs("H430", listOf("KJV")))
            f.state.leaveSearch()
            f.platform.current = f.platform.documents.getValue("ESV")
            f.state.openSearch("light")
            assertEquals(ReadingSearchPhase.Results("ESV", false), f.state.controller.phase.value)
            assertFalse(assertNotNull(f.state.lastSearchRequestForTest).isStrongsSearch)
        } finally {
            f.state.dispose()
        }
    }

    @Test
    fun missingStrongsTargetDoesNotFallBackToActiveBible() {
        val f = SearchFixture()
        f.platform.documents["KJV"] = f.platform.current!!
        try {
            f.state.openSearchStrongs("H430", listOf("MISSING"))
            assertEquals(ReadingSearchPhase.Closed, f.state.controller.phase.value)
            assertNotNull(f.state.searchUnavailableDocName.value)
            assertNull(f.state.lastSearchRequestForTest)
        } finally {
            f.state.dispose()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun strongsProbeIsDeferredAndCancelledHandoffCannotReplaceNewSearch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val f = strongsFixture(SearchFixture(indexValidationDispatcher = dispatcher))
        try {
            assertTrue(f.state.openSearchStrongs("H430", listOf("KJV")))
            assertTrue(f.bible.strongsQueries.isEmpty(), "probe must not run inline")
            f.platform.current = f.platform.documents.getValue("ESV")
            f.state.openSearch("light")
            runCurrent()
            assertTrue(f.bible.strongsQueries.isEmpty(), "cancelled probe must not execute")
            assertEquals(ReadingSearchPhase.Results("ESV", false), f.state.controller.phase.value)
            assertEquals("light", f.state.lastSearchRequestForTest?.query)
        } finally {
            f.state.dispose()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun newerStrongsHandoffCancelsTheEarlierDeferredProbe() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val f = strongsFixture(SearchFixture(indexValidationDispatcher = dispatcher))
        try {
            assertTrue(f.state.openSearchStrongs("H430", listOf("KJV")))
            assertTrue(f.state.openSearchStrongs("G746", listOf("ESV")))
            assertTrue(f.bible.strongsQueries.isEmpty())
            runCurrent()
            assertEquals(listOf(listOf("ESV")), f.bible.strongsQueries)
            assertEquals(ReadingSearchPhase.Results("ESV", false), f.state.controller.phase.value)
            assertEquals("strong:G746", f.state.lastSearchRequestForTest?.query)
        } finally {
            f.state.dispose()
        }
    }

    @Test
    fun strongsSelectorChangesTheSearchedAndDisplayedTranslations() {
        val f = strongsFixture()
        try {
            assertTrue(f.state.openSearchStrongs("H430", listOf("KJV")))
            f.state.onSearchTranslationsChosen(listOf("ESV"))
            assertEquals(listOf("ESV"), f.state.searchResults.selectedTranslations.value)
            assertEquals(listOf("ESV"), f.state.searchTranslations.value)
            assertEquals(listOf("ESV"), f.bible.strongsQueries.last())
            f.state.controller.settingsClosed()
            assertEquals(listOf("ESV"), assertNotNull(f.state.lastSearchRequestForTest).translationIds)
        } finally {
            f.state.dispose()
        }
    }

    @Test
    fun editedStrongsQuerySubmittedAsOrdinarySearchUsesActiveBible() {
        val f = strongsFixture()
        try {
            assertTrue(f.state.openSearchStrongs("H430", listOf("KJV")))
            f.platform.current = f.platform.documents.getValue("ESV")
            f.state.queries.setQuery("light")
            f.state.controller.submit()
            assertEquals(ReadingSearchPhase.Results("ESV", false), f.state.controller.phase.value)
            assertFalse(assertNotNull(f.state.lastSearchRequestForTest).isStrongsSearch)
        } finally {
            f.state.dispose()
        }
    }

    @Test
    fun editedStrongsQuerySettingsRerunUsesActiveBible() {
        val f = strongsFixture()
        try {
            assertTrue(f.state.openSearchStrongs("H430", listOf("KJV")))
            f.platform.current = f.platform.documents.getValue("ESV")
            f.state.queries.setQuery("light")
            f.state.controller.settingsClosed()
            assertEquals(ReadingSearchPhase.Results("ESV", false), f.state.controller.phase.value)
            assertFalse(assertNotNull(f.state.lastSearchRequestForTest).isStrongsSearch)
        } finally {
            f.state.dispose()
        }
    }

    @Test
    fun settingsSelectionValidatesNewUnindexedBibleRatherThanOldSelection() {
        val f = strongsFixture()
        try {
            f.state.openSearchStrongs("H430", listOf("KJV"))
            f.bible.unindexed = setOf("ESV")
            f.state.setSearchTranslations(listOf("ESV"))
            f.state.controller.settingsClosed()
            assertEquals(ReadingSearchPhase.NeedsIndex("ESV", false), f.state.controller.phase.value)
            assertEquals(listOf("ESV"), f.bible.strongsQueries.last())
        } finally { f.state.dispose() }
    }

    @Test
    fun settingsSelectionDropsOldMissingBibleAndRunsOnlyNewSelection() {
        val f = strongsFixture()
        f.bible.unindexed = setOf("KJV")
        try {
            f.state.openSearchStrongs("H430", listOf("KJV"))
            f.state.setSearchTranslations(listOf("ESV"))
            f.state.controller.settingsClosed()
            assertEquals(ReadingSearchPhase.Results("ESV", false), f.state.controller.phase.value)
            assertEquals(listOf("ESV"), f.state.lastSearchRequestForTest?.translationIds)
        } finally { f.state.dispose() }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun pendingSelectorCannotOverwriteSubmittedOrdinarySearch() = runTest {
        val f = strongsFixture(SearchFixture(indexValidationDispatcher = StandardTestDispatcher(testScheduler)))
        try {
            f.state.openSearchStrongs("H430", listOf("KJV"))
            runCurrent()
            f.bible.unindexed = setOf("ESV")
            f.state.onSearchTranslationsChosen(listOf("ESV"))
            f.platform.current = f.platform.documents.getValue("KJV")
            f.state.queries.setQuery("light")
            f.state.controller.submit()
            runCurrent()
            assertEquals(ReadingSearchPhase.Results("KJV", false), f.state.controller.phase.value)
            assertEquals("light", f.state.lastSearchRequestForTest?.query)
        } finally { f.state.dispose() }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun pendingSelectorCannotOverwriteOrdinarySettingsRerun() = runTest {
        val f = strongsFixture(SearchFixture(indexValidationDispatcher = StandardTestDispatcher(testScheduler)))
        try {
            f.state.openSearchStrongs("H430", listOf("KJV"))
            runCurrent()
            f.bible.unindexed = setOf("ESV")
            f.state.onSearchTranslationsChosen(listOf("ESV"))
            f.platform.current = f.platform.documents.getValue("KJV")
            f.state.queries.setQuery("light")
            f.state.controller.settingsClosed()
            runCurrent()
            assertEquals(ReadingSearchPhase.Results("KJV", false), f.state.controller.phase.value)
            assertEquals("light", f.state.lastSearchRequestForTest?.query)
        } finally { f.state.dispose() }
    }

    @Test
    fun newStrongsHandoffRetiresOldBuildAndItsCompletion() {
        val f = strongsFixture()
        f.bible.unindexed = setOf("KJV")
        try {
            f.state.openSearchStrongs("H430", listOf("KJV"))
            f.state.controller.acceptIndexing()
            assertEquals(ReadingSearchPhase.Indexing("KJV", false), f.state.controller.phase.value)
            f.state.openSearchStrongs("G746", listOf("ESV"))
            assertEquals(ReadingSearchPhase.Results("ESV", false), f.state.controller.phase.value)
            f.bible.unindexed = emptySet()
            f.jobs.emit(Any(), finished = true)
            assertEquals(ReadingSearchPhase.Results("ESV", false), f.state.controller.phase.value)
            assertEquals("strong:G746", f.state.lastSearchRequestForTest?.query)
            assertEquals(listOf("ESV"), f.state.lastSearchRequestForTest?.translationIds)
        } finally { f.state.dispose() }
    }

    @Test
    fun hiddenStrongsIndexChainDoesNotShowSheetOrReleaseFocus() {
        val f = strongsFixture()
        f.bible.unindexed = setOf("KJV", "ESV")
        try {
            f.state.openSearchStrongs("H430", listOf("KJV", "ESV"))
            f.state.controller.acceptIndexing()
            f.state.controller.closeSheet()
            f.state.controller.imeRequestHandled()
            f.bible.unindexed = setOf("ESV")
            f.jobs.emit(Any(), finished = true)
            assertEquals(ReadingSearchPhase.NeedsIndex("ESV", false), f.state.controller.phase.value)
            assertFalse(f.state.searchSheetVisible.value)
            assertNull(f.state.controller.imeRequest.value)
        } finally { f.state.dispose() }
    }

    @Test
    fun strongsSelectorPersistsConfirmedUnindexedSelectionBeforeBuild() {
        val f = strongsFixture()
        try {
            f.state.openSearchStrongs("H430", listOf("KJV"))
            f.bible.unindexed = setOf("ESV")
            f.state.onSearchTranslationsChosen(listOf("ESV"))
            assertEquals(ReadingSearchPhase.NeedsIndex("ESV", false), f.state.controller.phase.value)
            assertEquals(listOf("ESV"), f.bible.persisted.lastOrNull())
        } finally { f.state.dispose() }
    }

    @Test
    fun emptyStrongsSettingsSelectionRetainsTargetInsteadOfActiveUnindexedBible() {
        val f = strongsFixture()
        try {
            f.state.openSearchStrongs("H430", listOf("KJV"))
            f.platform.current = f.platform.documents.getValue("ESV")
            f.platform.documentInfos["ESV"] = SearchDocumentInfo("ESV", SearchDocumentCategory.BIBLE, false, false)
            f.bible.unindexed = setOf("KJV")
            f.state.setSearchTranslations(emptyList())
            f.state.controller.settingsClosed()
            assertEquals(ReadingSearchPhase.NeedsIndex("KJV", false), f.state.controller.phase.value)
            assertEquals(listOf("KJV"), f.bible.strongsQueries.last())
        } finally { f.state.dispose() }
    }

    @Test
    fun emptyStrongsSettingsSelectionRetainsTargetInsteadOfActiveEpub() {
        val f = strongsFixture()
        try {
            f.state.openSearchStrongs("H430", listOf("KJV"))
            val epub = fakeSearchBook("EPUB")
            f.platform.current = epub
            f.platform.documents["EPUB"] = epub
            f.platform.documentInfos["EPUB"] = SearchDocumentInfo("EPUB", SearchDocumentCategory.GENERAL_BOOK, true, true)
            f.state.setSearchTranslations(emptyList())
            f.state.controller.settingsClosed()
            assertEquals(ReadingSearchPhase.Results("KJV", false), f.state.controller.phase.value)
            assertEquals(listOf("KJV"), f.state.lastSearchRequestForTest?.translationIds)
            assertEquals(listOf("KJV"), f.bible.strongsQueries.last())
        } finally { f.state.dispose() }
    }

    @Test
    fun emptyStrongsResultsSelectionKeepsTargetAndSelection() {
        val f = strongsFixture()
        try {
            f.state.openSearchStrongs("H430", listOf("KJV"))
            f.platform.current = f.platform.documents.getValue("ESV")
            f.platform.documentInfos["ESV"] = SearchDocumentInfo("ESV", SearchDocumentCategory.BIBLE, false, false)
            f.state.onSearchTranslationsChosen(emptyList())
            f.state.controller.settingsClosed()
            assertEquals(ReadingSearchPhase.Results("KJV", false), f.state.controller.phase.value)
            assertEquals(listOf("KJV"), f.state.lastSearchRequestForTest?.translationIds)
            assertEquals(listOf("KJV"), f.state.searchTranslations.value)
        } finally { f.state.dispose() }
    }

    @Test
    fun emptyStrongsResultsSelectionCannotRetargetActiveEpub() {
        val f = strongsFixture()
        try {
            f.state.openSearchStrongs("H430", listOf("KJV"))
            val epub = fakeSearchBook("EPUB")
            f.platform.current = epub
            f.platform.documents["EPUB"] = epub
            f.platform.documentInfos["EPUB"] = SearchDocumentInfo("EPUB", SearchDocumentCategory.GENERAL_BOOK, true, true)
            f.state.onSearchTranslationsChosen(emptyList())
            f.state.controller.settingsClosed()
            assertEquals(ReadingSearchPhase.Results("KJV", false), f.state.controller.phase.value)
            assertEquals(listOf("KJV"), f.state.searchTranslations.value)
        } finally { f.state.dispose() }
    }

    @Test
    fun resultTargetDefaultsFollowRequestOriginRatherThanQuerySyntax() {
        val f = strongsFixture()
        try {
            f.state.openSearchStrongs("H430", listOf("KJV"))
            assertTrue(f.state.openResultInLinksWindow.value)
            f.state.queries.setQuery("edited")
            assertTrue(f.state.openResultInLinksWindow.value, "editing must not change the displayed results' origin")
            f.platform.current = f.platform.documents.getValue("KJV")
            f.state.openSearch("strong:H430")
            assertTrue(f.state.openResultInLinksWindow.value, "reopening the same result set retains its origin")
            assertTrue(assertNotNull(f.state.lastSearchRequestForTest).isStrongsSearch)
            f.state.controller.submit()
            assertFalse(assertNotNull(f.state.lastSearchRequestForTest).isStrongsSearch)
            assertFalse(f.state.openResultInLinksWindow.value, "a newly submitted typed Strong's query uses the typed default")
        } finally { f.state.dispose() }
    }

    @Test
    fun resultTargetFollowsOriginOfEachRerun() {
        val f = strongsFixture()
        try {
            f.state.openSearchStrongs("H430", listOf("KJV"))
            f.state.controller.settingsClosed()
            assertTrue(f.state.openResultInLinksWindow.value)
            f.state.onSearchTranslationsChosen(listOf("ESV"))
            assertTrue(f.state.openResultInLinksWindow.value)
            f.platform.current = f.platform.documents.getValue("ESV")
            f.state.queries.setQuery("light")
            assertTrue(f.state.openResultInLinksWindow.value)
            f.state.controller.submit()
            assertFalse(f.state.openResultInLinksWindow.value)
        } finally { f.state.dispose() }
    }

    @Test
    fun resultTargetPreferencesPersistIndependentlyAcrossStates() {
        val settings = MapSearchSettings()
        val first = strongsFixture(SearchFixture(settings = settings))
        try {
            first.state.openSearchStrongs("H430", listOf("KJV"))
            first.state.setOpenResultInLinksWindow(false)
            first.platform.current = first.platform.documents.getValue("KJV")
            first.state.openSearch("light")
            first.state.setOpenResultInLinksWindow(true)
        } finally { first.state.dispose() }
        val second = strongsFixture(SearchFixture(settings = settings))
        try {
            second.state.openSearchStrongs("H430", listOf("KJV"))
            assertFalse(second.state.openResultInLinksWindow.value)
            second.platform.current = second.platform.documents.getValue("KJV")
            second.state.openSearch("light")
            assertTrue(second.state.openResultInLinksWindow.value)
        } finally { second.state.dispose() }
    }

    @Test
    fun defaults() {
        val s = state(MapSettings())
        assertEquals(SearchType.ALL_WORDS, s.searchType.value)
        assertEquals(SearchBibleSection.ALL, s.searchSection.value)
        assertFalse(s.searchSettingsOpen.value)
    }

    @Test
    fun theRegexSwitchSetsIsRegexOnTheRequestButNeverOnOneShotQueries() {
        val f = SearchFixture()
        try {
            assertFalse(f.state.buildSearchRequest("KJV", "said:").isRegex)
            f.state.searchRegex.value = true
            val request = f.state.buildSearchRequest("KJV", "said:")
            assertTrue(request.isRegex)
            assertEquals("said:", request.query)
            // One-shot queries are not regular expressions: Strong's stays Lucene even with the switch on.
            val kjv = fakeSearchBook("KJV")
            f.platform.current = kjv
            f.platform.documents["KJV"] = kjv
            f.platform.documentInfos["KJV"] = SearchDocumentInfo("KJV", SearchDocumentCategory.BIBLE, false, true)
            assertTrue(f.state.openSearchStrongs("H430", listOf("KJV")))
            val strongs = assertNotNull(f.state.lastSearchRequestForTest)
            assertTrue(strongs.isStrongsSearch)
            assertFalse(strongs.isRegex)
        } finally {
            f.state.dispose()
        }
    }

    @Test
    fun aPreDecoratedQueryIsNeverARegexEvenWithTheSwitchOn() {
        val f = SearchFixture()
        try {
            f.state.searchRegex.value = true
            f.state.openSearch("for God", preDecorated = true)
            val request = f.state.buildSearchRequest("KJV", "for God")
            assertFalse(request.isRegex)
            assertEquals(SearchType.ANY_WORDS, request.searchType)
        } finally {
            f.state.dispose()
        }
    }

    private fun assertFormSelectionSurvivesExecution(activeIndexed: Boolean) {
        val f = SearchFixture()
        val active = fakeSearchBook("KJV")
        f.platform.current = active
        f.platform.documents["KJV"] = active
        f.platform.documents["ESV"] = fakeSearchBook("ESV")
        f.platform.documentInfos["KJV"] = SearchDocumentInfo("KJV", SearchDocumentCategory.BIBLE, false, activeIndexed)
        f.platform.documentInfos["ESV"] = SearchDocumentInfo("ESV", SearchDocumentCategory.BIBLE, false, true)
        f.platform.bibles = listOf("KJV" to "KJV", "ESV" to "ESV")
        if (!activeIndexed) f.bible.unindexed = setOf("KJV")
        try {
            f.state.openRequest(ReadingSearchRequest(
                query = "\"love\"", documentId = "ESV", translationIds = listOf("ESV"),
                preDecorated = true, section = SearchBibleSection.ALL, type = SearchType.PHRASE,
            ))
            val executed = assertNotNull(f.state.lastSearchRequestForTest, "ESV-only request must run without prompting to index active KJV")
            assertEquals(listOf("ESV"), executed.translationIds)
            assertEquals("\"love\"", executed.query)
            assertEquals(ReadingSearchPhase.Results("ESV", forEpub = false), f.state.controller.phase.value)
            assertEquals(active, f.platform.current, "handoff must not move the reading window")
        } finally {
            f.state.dispose()
        }
    }

    @Test
    fun openRequestExcludesAnotherIndexedActiveBible() = assertFormSelectionSurvivesExecution(true)

    @Test
    fun openRequestDoesNotPromptToIndexUnselectedActiveBible() = assertFormSelectionSurvivesExecution(false)

    @Test
    fun openRequestWithoutEpubModeKeepsStoredPhraseMode() {
        val settings = MapSearchSettings(mutableMapOf("epubSearch-SearchType" to "PHRASE"))
        val f = SearchFixture(settings = settings)
        f.platform.documents["EPUB"] = fakeSearchBook("EPUB")
        f.platform.documentInfos["EPUB"] = SearchDocumentInfo("EPUB", SearchDocumentCategory.GENERAL_BOOK, true, true)
        try {
            f.state.openRequest(ReadingSearchRequest(documentId = "EPUB"))
            assertEquals("PHRASE", settings.strings["epubSearch-SearchType"])
            assertEquals(EpubSearchMode.PHRASE, f.state.epubSearchMode.value)
        } finally {
            f.state.dispose()
        }
    }
}
