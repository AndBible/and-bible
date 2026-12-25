package net.bible.sharedcore.search

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import net.bible.sharedcore.settings.StrongsNumbering

/**
 * Single-entry cache of the most recent SWORD multi-translation search result (F26).
 *
 * The Compose results host is re-created from its saved intent whenever the history manager reverts
 * to it on Back (e.g. after tapping through to a verse and pressing Back), and its `onCreate` would
 * otherwise re-run the whole Lucene query even though the request is identical. Injected as a DI
 * singleton so it outlives any single controller/activity instance; a cache hit lets the results
 * reappear instantly instead of re-searching.
 *
 * Only the last request is kept — a genuinely new query has a different [SearchRequest] and misses,
 * overwriting the single slot, so it never serves stale results for a different search.
 *
 * The Greek Strong's numbering also decides what a search finds, but it is a setting and not part of the request. The
 * entry therefore keeps the numbering that was in force when its search started, and misses when [currentNumbering]
 * gives another one. This holds however the setting changed, also when a restored backup replaced it. The same goes for
 * the search indexes: [currentIndexes] tells which ones a request would be searched in now, as a value to compare.
 */
class SearchResultsCache(
    private val currentNumbering: () -> StrongsNumbering = { StrongsNumbering.AS_IN_BIBLE },
    private val currentIndexes: (SearchRequest) -> Any? = { null },
) {
    private var request: SearchRequest? = null
    private var results: MultiSearchResults? = null
    private var basis: Basis? = null

    private val _cleared = MutableStateFlow(0)

    /** Counts the calls of [clear]: each means that results found before it, also those on screen, are out of date. */
    val cleared: StateFlow<Int> = _cleared.asStateFlow()

    /** What decides the results of a request beside the request itself. */
    data class Basis internal constructor(private val numbering: StrongsNumbering, private val indexes: Any?)

    /** The basis of a search for [forRequest] now. A search reads it before it starts and gives it to [put]. */
    fun basisNow(forRequest: SearchRequest) = Basis(currentNumbering(), currentIndexes(forRequest))

    /** The cached results for [forRequest], or null if the last cached request or its basis differs. */
    fun get(forRequest: SearchRequest): MultiSearchResults? =
        if (request == forRequest && basis == basisNow(forRequest)) results else null

    /** Caches [value], found by a search that started on the basis [searchedOn]. */
    fun put(forRequest: SearchRequest, value: MultiSearchResults, searchedOn: Basis = basisNow(forRequest)) {
        request = forRequest
        results = value
        basis = searchedOn
    }

    /**
     * Empties the single slot, so the next [get] misses whatever was cached.
     *
     * Production calls it when the Greek Strong's numbering changes, to drop a result that [get] would no longer serve.
     * It is also needed for **test isolation**: this cache is a DI *singleton*, so a test that seeds it — see
     * `ReadingSearchEntryPointsTest`, which seeds a marker result to prove which `SearchRequest` the
     * host actually built — would otherwise leave a JVM-global entry behind for every later test in
     * the same JVM to hit.
     */
    fun clear() {
        request = null
        results = null
        basis = null
        _cleared.update { it + 1 }
    }
}
