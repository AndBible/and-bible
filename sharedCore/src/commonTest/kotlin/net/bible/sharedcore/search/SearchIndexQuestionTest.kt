package net.bible.sharedcore.search

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * #4374: a translation without an index is chosen in the results, and the index question is then
 * answered or dismissed. Both real controllers, wired as the reading screen wires them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchIndexQuestionTest {
    private val row = SwordResultRow("Gen 1:1", emptyList(), StyledText.plain("Gen 1:1"))
    private val unindexed = mutableSetOf("ESV")

    private val service = object : BibleSearchService {
        override fun validateIndex(request: SearchRequest) = true
        override fun decorate(request: SearchRequest) = request.query
        override suspend fun searchMulti(request: SearchRequest) =
            MultiSearchResults(main = listOf(row), other = emptyList(), total = 1)
        override fun containsNonScripture() = false
        override fun isCurrentlyShowingScripture() = true
        override fun candidateBibles() = listOf(BibleOption("KJV", "KJV", false), BibleOption("ESV", "ESV", false))
        override fun persistSelection(translationIds: List<String>, strongsSearch: Boolean) {}
        override fun unindexedAmong(translationIds: List<String>) = translationIds.filter { it in unindexed }
    }

    private class Session(val results: SearchResultsController, val search: ReadingSearchController)

    /** "light" searched in KJV, then [chosen] picked in the results document selector. */
    private fun TestScope.askedForEsvIndex(chosen: List<String>): Session {
        val results = SearchResultsController(service, backgroundScope)
        var selection = listOf("KJV")
        val search = ReadingSearchController(
            resolveDoc = { SearchDocumentInfo("KJV", SearchDocumentCategory.BIBLE, false, true) },
            onUnavailable = {},
            onLeaveFullScreen = {},
            onStartIndexing = {},
            onRunSearch = { _, query, _ ->
                results.run(SearchRequest(query, SearchType.ALL_WORDS, SearchBibleSection.ALL, selection, ""))
            },
            firstUnindexedInSelection = { service.unindexedAmong(selection).firstOrNull() },
            searchFailed = { results.failed.value },
        )
        search.open("light")
        assertEquals(listOf("Gen 1:1"), results.displayed.value.map { it.referenceName }, "sanity")
        selection = chosen
        results.selectTranslations(chosen) { missing, _ -> search.promptIndexFor(missing.first()) }
        assertEquals(ReadingSearchPhase.NeedsIndex("ESV", forEpub = false), search.phase.value, "sanity")
        return Session(results, search)
    }

    @Test
    fun reopeningAfterDismissingTheQuestionAsksAgainInsteadOfShowingAnEmptyList() =
        runTest(UnconfinedTestDispatcher()) {
            for (chosen in listOf(listOf("ESV"), listOf("KJV", "ESV"))) {
                val s = askedForEsvIndex(chosen)
                s.search.closeSheet()
                s.search.open()
                assertEquals(ReadingSearchPhase.NeedsIndex("ESV", forEpub = false), s.search.phase.value, "$chosen")
            }
        }

    @Test
    fun theResultsComeOnceTheIndexIsBuilt() = runTest(UnconfinedTestDispatcher()) {
        val s = askedForEsvIndex(listOf("KJV", "ESV"))
        s.search.acceptIndexing()
        unindexed.clear()
        s.search.onIndexingFinished(indexDone = true)
        assertEquals(ReadingSearchPhase.Results("ESV", forEpub = false), s.search.phase.value)
        assertEquals(listOf("Gen 1:1"), s.results.displayed.value.map { it.referenceName })
    }

    @Test
    fun aFailedBuildAsksAgainAlsoAfterReopening() = runTest(UnconfinedTestDispatcher()) {
        val s = askedForEsvIndex(listOf("ESV"))
        s.search.acceptIndexing()
        s.search.onIndexingFinished(indexDone = false)
        assertEquals(ReadingSearchPhase.NeedsIndex("ESV", forEpub = false), s.search.phase.value)
        s.search.closeSheet()
        s.search.open()
        assertEquals(ReadingSearchPhase.NeedsIndex("ESV", forEpub = false), s.search.phase.value)
    }
}
