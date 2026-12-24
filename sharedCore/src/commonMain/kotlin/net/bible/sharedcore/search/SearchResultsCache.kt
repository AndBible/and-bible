package net.bible.sharedcore.search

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
 * gives another one. This holds however the setting changed, also when a restored backup replaced it.
 */
class SearchResultsCache(
    private val currentNumbering: () -> StrongsNumbering = { StrongsNumbering.AS_IN_BIBLE },
) {
    private var request: SearchRequest? = null
    private var results: MultiSearchResults? = null
    private var numbering: StrongsNumbering? = null

    /** The numbering in force now. A search reads it before it starts and gives it to [put]. */
    val numberingNow: StrongsNumbering get() = currentNumbering()

    /** The cached results for [forRequest], or null if the last cached request or its numbering differs. */
    fun get(forRequest: SearchRequest): MultiSearchResults? =
        if (request == forRequest && numbering == numberingNow) results else null

    /** Caches [value], found by a search that started when [searchedWith] was in force. */
    fun put(forRequest: SearchRequest, value: MultiSearchResults, searchedWith: StrongsNumbering = numberingNow) {
        request = forRequest
        results = value
        numbering = searchedWith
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
        numbering = null
    }
}
