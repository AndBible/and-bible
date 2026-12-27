package net.bible.sharedcore.search

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class SearchResultsController(
    private val service: BibleSearchService,
    private val scope: CoroutineScope,
    private val cache: SearchResultsCache = SearchResultsCache(),
) {
    private val _loading = MutableStateFlow(false); val loading = _loading.asStateFlow()
    private val _results = MutableStateFlow(MultiSearchResults.EMPTY); val results = _results.asStateFlow()
    private val _scriptureShown = MutableStateFlow(true); val scriptureShown = _scriptureShown.asStateFlow()
    private val _toggleVisible = MutableStateFlow(false); val scriptureToggleVisible = _toggleVisible.asStateFlow()
    private val _error = MutableStateFlow<String?>(null); val error = _error.asStateFlow()
    private val _failed = MutableStateFlow(false)

    /**
     * The rows are not the result of a search: it ended in an error (also after [dismissError]) or a
     * cancellation, or the chosen translations still wait for an index and none was run.
     */
    val failed = _failed.asStateFlow()
    private val _selectedTranslations = MutableStateFlow<List<String>>(emptyList())
    val selectedTranslations = _selectedTranslations.asStateFlow()
    private val _candidates = MutableStateFlow<List<BibleOption>>(emptyList())
    val candidates = _candidates.asStateFlow()

    private var storedRequest: SearchRequest? = null
    private var isStrongsSearch: Boolean = false
    private var searchJob: Job? = null
    private var generation = 0L

    // Cancellation is cooperative; generation also fences a blocking service's late completion.
    private fun retireSearch(): Long {
        generation++
        _failed.value = false
        searchJob?.cancel()
        searchJob = null
        return generation
    }

    private fun search(request: SearchRequest, owner: Long) {
        _results.value = MultiSearchResults.EMPTY
        _error.value = null
        _loading.value = true
        val basis = cache.basisNow(request) // read before the search: the setting or an index may change while it runs
        searchJob = scope.launch {
            var completed = false
            try {
                val result = service.searchMulti(request)
                completed = true
                if (owner == generation) {
                    _results.value = result
                    cache.put(request, result, basis)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (owner == generation) _error.value = e.message ?: "error"
            } finally {
                if (owner == generation) {
                    _failed.value = !completed
                    _loading.value = false
                }
            }
        }
    }

    val displayed: StateFlow<List<SwordResultRow>> =
        combine(_results, _scriptureShown) { r, s -> if (s) r.main else r.other }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /**
     * Runs [request] and publishes it to the results sheet.
     *
     * [userSelection] is what the results document selector shows as checked, and therefore what a
     * confirm in that selector hands back to [selectTranslations] — which PERSISTS it. It defaults to
     * the searched list, which is right for every caller whose searched list IS the user's choice
     * (the standalone results Activity). The reading view is not one of them: since F44/B4 it appends
     * the active window's document to the persisted selection, and publishing that merged list here
     * would silently turn an auto-appended document into part of the user's SAVED selection through a
     * second channel — contradicting the spec's D4 ("the persisted selection is the user's own; the
     * active document is only added to the SEARCH"), leaving the settings sheet's picker (which reads
     * the persisted list) disagreeing with this one, and, for a commentary, checking a document that
     * is not even among the selector's candidates and so vanishes on the next confirm.
     */
    fun run(request: SearchRequest, userSelection: List<String> = request.translationIds) {
        val owner = retireSearch()
        _error.value = null
        storedRequest = request
        isStrongsSearch = request.isStrongsSearch
        _selectedTranslations.value = userSelection
        _candidates.value = candidateDocuments(request.isStrongsSearch, service.candidateBibles())
        _scriptureShown.value = service.isCurrentlyShowingScripture()
        _toggleVisible.value = service.containsNonScripture()

        // F26: a history-revert recreate re-runs onCreate with the SAME request; serve the cached
        // result instantly instead of re-executing the Lucene search.
        val cached = cache.get(request)
        if (cached != null) {
            _results.value = cached
            _loading.value = false
            return
        }
        search(request, owner)
    }

    /**
     * Apply a new translation selection from the results document selector.
     * Persists the choice; if any selected translation lacks an index, defers to
     * [onNeedIndex] (indexing must complete first), does NOT re-run the search and marks it [failed], so
     * that the emptied rows are not taken for its result when the question is dismissed.
     * Otherwise re-runs the stored request with the new translations.
     */
    fun selectTranslations(ids: List<String>, onNeedIndex: (unindexed: List<String>, ids: List<String>) -> Unit) {
        if (ids.isEmpty()) return
        val owner = retireSearch()
        _results.value = MultiSearchResults.EMPTY
        _error.value = null
        _loading.value = false
        _selectedTranslations.value = ids
        service.persistSelection(ids, isStrongsSearch)
        val unindexed = service.unindexedAmong(ids, storedRequest?.isRegex == true)
        if (unindexed.isNotEmpty()) {
            _failed.value = true
            onNeedIndex(unindexed, ids)
            return
        }
        val request = (storedRequest ?: return).copy(translationIds = ids)
        storedRequest = request
        search(request, owner)
    }

    fun toggleScripture() { _scriptureShown.value = !_scriptureShown.value }
    fun dismissError() { _error.value = null }

    /** Drop the rows: the search session has ended (spec D7). The persisted translation selection
     *  and the candidate list are NOT session state and stay. */
    fun clear() {
        retireSearch()
        storedRequest = null
        _results.value = MultiSearchResults.EMPTY
        _error.value = null
        _loading.value = false
    }
}
