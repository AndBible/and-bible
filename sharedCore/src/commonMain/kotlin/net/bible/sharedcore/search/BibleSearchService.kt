package net.bible.sharedcore.search

interface BibleSearchService {
    /** True if every requested translation has a usable index. */
    fun validateIndex(request: SearchRequest): Boolean
    /** Wraps SearchControl.decorateSearchString (section terms, strong: protection, SearchType.decorate). */
    fun decorate(request: SearchRequest): String
    /** Runs the JSword Lucene search, groups + partitions main/other, builds per-row StyledText highlighting. */
    suspend fun searchMulti(request: SearchRequest): MultiSearchResults
    /** True if the current document contains non-scripture (deuterocanonical) → scripture toggle visible. */
    fun containsNonScripture(): Boolean
    /** Whether the results view starts showing scripture (parity with isCurrentlyShowingScripture). */
    fun isCurrentlyShowingScripture(): Boolean
    /** All installed Bibles as selectable options, each flagged whether it carries Strong's numbers. */
    fun candidateBibles(): List<BibleOption>
    /** Persist the results document-selector choice (selected translations + Strong's mode). */
    fun persistSelection(translationIds: List<String>, strongsSearch: Boolean)
    /** The subset of [translationIds] that lack a usable search index. */
    fun unindexedAmong(translationIds: List<String>): List<String>
    /**
     * The subset of [translationIds] that must be indexed before a Strong's search. A Bible whose usable index holds no
     * Strong's numbers is left out, unless no other Bible is given that could have hits. Opens the indexes; callers must
     * dispatch off the UI thread.
     */
    fun unindexedStrongsAmong(translationIds: List<String>): List<String> = unindexedAmong(translationIds)
}

/**
 * [BibleSearchService.unindexedAmong] for a search of the given kind. A regular-expression search scans Bibles only and
 * skips every other document, so a skipped document needs no index and is never reported. An extension, not a member:
 * a delegating `BibleSearchService` cannot bypass it.
 */
fun BibleSearchService.unindexedAmong(translationIds: List<String>, regex: Boolean): List<String> {
    if (!regex) return unindexedAmong(translationIds)
    val bibles = candidateBibles().mapTo(HashSet()) { it.id }
    return unindexedAmong(translationIds.filter { it in bibles })
}

interface SearchIndexService {
    fun hasIndex(docId: String): Boolean
    fun createIndex(docId: String)   // kickoff only; progress is shown by the shared search-index progress screen

    /**
     * True when the document was indexed by the previous search engine (its legacy index directory still exists)
     * and has no valid new index: the index prompt then explains that the search engine changed.
     */
    fun hasLegacyIndex(docId: String): Boolean = false
}
