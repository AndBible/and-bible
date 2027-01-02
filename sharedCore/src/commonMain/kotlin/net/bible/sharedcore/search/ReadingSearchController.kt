package net.bible.sharedcore.search

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.bible.sharedcore.reading.SearchFieldImeRequest

/** Which surface the reading-view search session is showing. */
sealed interface ReadingSearchPhase {
    data object Closed : ReadingSearchPhase
    data class Form(val docId: String, val forEpub: Boolean) : ReadingSearchPhase
    data class NeedsIndex(val docId: String, val forEpub: Boolean) : ReadingSearchPhase
    data class Indexing(val docId: String, val forEpub: Boolean) : ReadingSearchPhase
    data class Results(val docId: String, val forEpub: Boolean) : ReadingSearchPhase
}

/**
 * Whether the phase addresses an EPUB, or `null` for [ReadingSearchPhase.Closed], which addresses
 * nothing. Every non-Closed phase carries the flag, but on four separate data classes, so reading it
 * takes a `when` — hence one accessor rather than that `when` repeated at each call site.
 *
 * Top-level and public for the same reason [searchKindFor] is: the reading host in `:app` needs it
 * too (it derives the toolbar search bar's `forEpub` from the phase), and `internal` does not cross
 * a Gradle module boundary. It is pure and depends on nothing but [ReadingSearchPhase] itself.
 */
fun forEpubOf(p: ReadingSearchPhase): Boolean? = when (p) {
    is ReadingSearchPhase.Form -> p.forEpub
    is ReadingSearchPhase.NeedsIndex -> p.forEpub
    is ReadingSearchPhase.Indexing -> p.forEpub
    is ReadingSearchPhase.Results -> p.forEpub
    ReadingSearchPhase.Closed -> null
}

/**
 * The reading-view search session. This replaces the old state model, which was the Intent extras
 * bundle carried across a chain of Activities that each `startActivity(...); finish()`ed. A panel is not
 * an `ActivityBase`, so it loses `HistoryTraversal`/`IntentHistoryItem` — and with it back navigation,
 * the F25 scroll position and form re-open. All three are rebuilt here and in the shells.
 *
 * Deliberately free of coroutines and platform types: every effect is an injected lambda, so the whole
 * machine is host-testable and iOS-clean.
 */
class ReadingSearchController(
    private val resolveDoc: () -> SearchDocumentInfo?,
    private val onUnavailable: () -> Unit,
    private val onLeaveFullScreen: () -> Unit,
    private val onStartIndexing: (docId: String) -> Unit,
    private val onRunSearch: (docId: String, query: String, forEpub: Boolean) -> Unit,
    /**
     * F100 (fix batch 3 §2.1.3): the first translation in the user's persisted search selection that
     * has no usable index, or null. A Bible search covers that selection as well as the active
     * document, and JSword silently skips an unindexed translation — so without this gate the user
     * sees "0 verses" with no hint why. Defaults to "none" for callers with no selection.
     *
     * Called only on the submit / seeded-open / settings-closed paths, once per attempt. The host's
     * implementation has a side effect: it arms (or, when nothing is unindexed, clears) the host's
     * pending-index chain for the selection it inspected — so a prompt abandoned earlier cannot
     * leave a stale chain behind (review M1).
     */
    private val firstUnindexedInSelection: () -> String? = { null },
    /**
     * Review M1: the session moved on without the F100 selection prompt it raised earlier being
     * answered — a search ran, an implicit prompt replaced it, or search mode was (re)opened. The host
     * drops the pending-index chain it armed from [firstUnindexedInSelection], which would otherwise
     * outlive the abandoned prompt and hijack an unrelated build. NOT called by [promptIndexFor]: the
     * results selector arms its own chain just before calling it.
     */
    private val onSelectionPromptDropped: () -> Unit = {},
    /**
     * Typing a Bible reference ("1 joh 3 16") into the field and submitting jumps to that passage
     * instead of searching, as the classic search screen did. Given the trimmed query; returns true when
     * it was a reference and the host navigated (the controller then runs no search and calls
     * [onReferenceOpened]). Consulted only by [submit], and only for Bible documents — never EPUBs.
     */
    private val tryOpenReference: (query: String) -> Boolean = { false },
    /** A submitted query was opened as a reference: the host leaves search entirely. */
    private val onReferenceOpened: () -> Unit = {},
    val queries: SearchQueryController = SearchQueryController(),
    /** A build owned outside this search session (for example, after the host was recreated). */
    private val isIndexing: (docId: String) -> Boolean = { false },
    /** Reattaches progress/completion observation without starting another build. */
    private val onObserveIndexing: (docId: String) -> Unit = {},
    /** Return true when validation will resume this action asynchronously. */
    private val deferSearch: (resume: () -> Unit) -> Boolean = { false },
    /** Whether the last search of the given kind ended without a result (an error, a cancellation, or a missing index). */
    private val searchFailed: (forEpub: Boolean) -> Boolean = { false },
    /** Whether the results, when shown, cover the toolbar's query field (the full-screen list, #4434). */
    private val resultsCoverField: () -> Boolean = { false },
) {
    private val _phase = MutableStateFlow<ReadingSearchPhase>(ReadingSearchPhase.Closed)
    val phase: StateFlow<ReadingSearchPhase> = _phase.asStateFlow()

    private val _searchModeActive = MutableStateFlow(false)
    val searchModeActive: StateFlow<Boolean> = _searchModeActive.asStateFlow()

    private val _sheetVisible = MutableStateFlow(false)
    val sheetVisible: StateFlow<Boolean> = _sheetVisible.asStateFlow()

    /**
     * The pending focus/keyboard instruction for the toolbar field, or `null` when there is none.
     * Set by the transitions below and cleared by [imeRequestHandled] once the UI has acted.
     */
    private val _imeRequest = MutableStateFlow<SearchFieldImeRequest?>(null)
    val imeRequest: StateFlow<SearchFieldImeRequest?> = _imeRequest.asStateFlow()

    /** The UI has focused or released the field; the instruction is spent. */
    fun imeRequestHandled() { _imeRequest.value = null }

    /**
     * Phase transitions focus the field in [ReadingSearchPhase.Form] (the user is expected to type)
     * and under a Bible's index prompt on [open] (a reference can still be typed), and otherwise release it. [openFromShortcut] explicitly requests editing even over existing
     * results. Replacing the instruction prevents a stale opposite instruction from firing.
     */
    private fun requestFieldFocus() { _imeRequest.value = SearchFieldImeRequest.Focus }
    private fun requestFieldRelease() { _imeRequest.value = SearchFieldImeRequest.Release }

    /** Going back to the query hides results that lie over its field; the user would otherwise type blind. */
    private fun uncoverField() {
        if (_phase.value is ReadingSearchPhase.Results && resultsCoverField()) _sheetVisible.value = false
    }

    private val _searchedQuery = MutableStateFlow<String?>(null)

    /** What the rows the hosts' result controllers are currently holding were produced by. */
    private data class ResultsKey(val query: String, val docId: String, val forEpub: Boolean)

    /**
     * What the current results belong to, or null if there are none. Deliberately the query itself
     * rather than a boolean: search mode stays active after the sheet is closed, and the entry points that
     * do not go through the toolbar field (Ctrl+F, the device SEARCH key, the drawer) can call [open]
     * again after the query has been edited. A boolean would then serve the previous query's results for
     * the new query.
     *
     * The DOCUMENT is part of the key for the same reason (F44 fix round, I1): since B3 the target is
     * re-resolved on every entry, so the same query can be re-entered against a different document —
     * search a Bible, press back once (the sheet closes, search mode stays active), tap the EPUB pane
     * and trigger the same query again. Keyed on the query alone, [enterFormOrResults] would then have
     * built `Results(epubDocId, forEpub = true)` WITHOUT running a search, and the sheet would render
     * the EPUB branch over the EPUB controller's empty/stale rows while the header counted the Bible's
     * hits. The cache is served only when the query AND the resolved target both match; anything else
     * runs the search.
     */
    private var lastResults: ResultsKey? = null
        set(value) {
            field = value
            _searchedQuery.value = value?.query
        }

    /**
     * The documents in which [lastResults]' query counts as searched: the one the active window showed when the
     * search ran, the one that was searched, and those its results were opened in.
     */
    private var searchedDocIds: Set<String> = emptySet()

    /**
     * The (trimmed) query the current results belong to, or null when this session has searched nothing or the
     * active window has moved to a document that a search would now target instead. The toolbar offers its search
     * button while the field's text differs from it (#4368).
     */
    val searchedQuery: StateFlow<String?> get() = _searchedQuery.asStateFlow()

    /**
     * True while a [ReadingSearchPhase.NeedsIndex] prompt addresses a document chosen in the results
     * document selector rather than the active window's — see [promptIndexFor]. Such a prompt must
     * survive a window switch, or the user's explicit choice would be overwritten by whatever pane
     * they tapped next.
     */
    private var indexPromptIsExplicit = false

    /**
     * Review I1: the document the search would have run against had [promptForUnindexedSelection] not
     * intercepted it (the active window's indexed Bible). The automatic search after the index build
     * must use THAT document, not the prompted translation's id — the host's request builder adds the
     * document it is given to the translation set (F44/B4), so running against the prompted id would
     * drop the active document from a search the user already submitted. Null unless an F100 prompt
     * is pending; consumed by [onIndexingFinished], replaced by [runSearch], and cleared by every
     * transition that abandons or redirects the session.
     */
    private var interceptedSearchDocId: String? = null

    /**
     * F83 (fix batch 3 §2.1.1): a result row was tapped. The sheet was hidden so the verse is
     * readable, and the NEXT back press must bring the results list back — classic's results screen
     * was a history item, so BACK from the verse returned to it. One-shot: [reopenResultsOnBack]
     * spends it, and every transition that replaces or re-shows the results clears it.
     */
    private var resultTapPending = false

    /**
     * A result row was tapped: hide the sheet, keep search mode, and (from Results) arm [reopenResultsOnBack].
     * [docId] is the document the result opened in. The active window may have moved to it, which does not make the
     * searched text unsearched.
     */
    fun onResultOpened(docId: String? = null) {
        if (docId != null) resultsCover(docId)
        _sheetVisible.value = false
        // Only a Results phase has a list to come back to; any other phase just hides the sheet as
        // `closeSheet()` always did (the pre-F83 behaviour of a result tap).
        resultTapPending = _phase.value is ReadingSearchPhase.Results
    }

    /**
     * The back press after a result tap. Returns true if it consumed the press (the results list is
     * showing again); false when there was no pending result tap or the sheet is already up.
     */
    fun reopenResultsOnBack(): Boolean {
        if (!resultTapPending || _sheetVisible.value) return false
        resultTapPending = false
        return showResults()
    }

    /**
     * Opens search for the active window's document. [seedQuery] comes from the entry points that bypass
     * the form (text-selection "Search …", Strong's find-all), and runs immediately.
     */
    fun open(seedQuery: String? = null) {
        resultTapPending = false
        val kind = searchKindFor(resolveDoc())
        if (kind is SearchKind.Unavailable) {
            onUnavailable()
            return
        }
        // The toolbar hosts the input, and the toolbar is dropped in fullscreen — so search always
        // leaves it. `fullScreen = false` is idempotent host-side.
        onLeaveFullScreen()
        _searchModeActive.value = true
        if (seedQuery != null) queries.setQuery(seedQuery)
        // Re-entry must not orphan the build's completion or its pending selection search.
        if (keepIndexingInFlight()) return
        indexPromptIsExplicit = false
        dropInterceptedSearch()

        when (kind) {
            is SearchKind.NeedsIndex -> {
                _sheetVisible.value = true
                // A Bible reference needs no index ([submit] tries it first), so the field stays focused under a
                // Bible's index prompt: released, the typed keys would reach the reading view (#4089). An EPUB
                // prompt has nothing to type for, and a seeded query is already a word search.
                if (!kind.forEpub && seedQuery == null) requestFieldFocus() else requestFieldRelease()
                if (isIndexing(kind.docId)) {
                    _phase.value = ReadingSearchPhase.Indexing(kind.docId, kind.forEpub)
                    interceptedSearchDocId = kind.docId
                    // Attaching may resolve immediately; do not overwrite its sheet/IME decision.
                    onObserveIndexing(kind.docId)
                } else {
                    // The build can finish between resolveDoc() and isIndexing().
                    when (val refreshed = searchKindFor(resolveDoc())) {
                        is SearchKind.Bible -> enterFormOrResults(refreshed.docId, forEpub = false)
                        is SearchKind.Epub -> enterFormOrResults(refreshed.docId, forEpub = true)
                        else -> _phase.value = ReadingSearchPhase.NeedsIndex(kind.docId, kind.forEpub)
                    }
                }
            }
            is SearchKind.Bible -> enterFormOrResults(kind.docId, forEpub = false)
            is SearchKind.Epub -> enterFormOrResults(kind.docId, forEpub = true)
            SearchKind.Unavailable -> Unit // unreachable, handled above
        }
    }

    /** Return to the query from the results, optionally replacing it with a typed character. */
    fun editQuery(text: String? = null) {
        if (text != null) {
            queries.setQuery(text)
            queryEdited()
        }
        uncoverField()
        requestFieldFocus()
    }

    /** The hardware find shortcut edits the query rather than reopening old results. */
    fun openFromShortcut() {
        val wasActive = _searchModeActive.value
        if (!wasActive) open()
        when (_phase.value) {
            is ReadingSearchPhase.Form, is ReadingSearchPhase.Results -> {
                onLeaveFullScreen()
                resultTapPending = false
                uncoverField()
                _imeRequest.value = SearchFieldImeRequest.FocusSelectAll
            }
            // Index prompts and in-flight builds keep their normal ownership; do not open an
            // unavailable document twice on the first shortcut press.
            else -> if (wasActive) open()
        }
    }

    private fun enterFormOrResults(docId: String, forEpub: Boolean) {
        val q = queries.query.value.trim()
        when {
            q.isEmpty() -> {
                _phase.value = ReadingSearchPhase.Form(docId, forEpub)
                _sheetVisible.value = false
                requestFieldFocus()
            }
            lastResults == ResultsKey(q, docId, forEpub) && !searchFailed(forEpub) -> {
                // Reopening after a back press: serve what we already have rather than re-running.
                resultsCover(docId)
                _phase.value = ReadingSearchPhase.Results(docId, forEpub)
                _sheetVisible.value = true
                requestFieldRelease()
            }
            else -> if (forEpub || !promptForUnindexedSelection(docId)) runSearch(docId, forEpub, q)
        }
    }

    private fun runSearch(docId: String, forEpub: Boolean, query: String, touchIme: Boolean = true, raiseSheet: Boolean = true) {
        resultTapPending = false
        dropInterceptedSearch()
        searchedDocIds = setOfNotNull(docId, docIdOf(searchKindFor(resolveDoc())))
        onRunSearch(docId, query, forEpub)
        lastResults = ResultsKey(query, docId, forEpub)
        _phase.value = ReadingSearchPhase.Results(docId, forEpub)
        if (raiseSheet) _sheetVisible.value = true
        // `touchIme = false` only from the asynchronous indexing completion — see onIndexingFinished.
        if (touchIme) requestFieldRelease()
    }

    /**
     * Whether the results sheet is up and shows the results of the query now in the field (trimmed), for the document
     * the active window would be searched in right now. Enter in the field then opens a result instead of searching
     * again (#4197). The target is resolved like [submit] does: after a window switch the shown results belong to the
     * old document, so Enter must search the new one.
     */
    fun resultsShownForQuery(): Boolean {
        val phase = _phase.value as? ReadingSearchPhase.Results ?: return false
        if (!_sheetVisible.value) return false
        val q = queries.query.value.trim()
        if (q.isEmpty() || lastResults != ResultsKey(q, phase.docId, phase.forEpub)) return false
        return when (val kind = searchKindFor(resolveDoc())) {
            is SearchKind.Bible -> !phase.forEpub && kind.docId == phase.docId
            is SearchKind.Epub -> phase.forEpub && kind.docId == phase.docId
            else -> false
        }
    }

    /**
     * Enter in the toolbar query field (#4197). While the sheet shows the results of the unchanged query for the
     * current document: a no-op while they still load, and with [keyboardInput] (a hardware key; a touch user's IME
     * "Search" action must not jump to a verse) it opens result 0 through [openFirstResult] (false when there is
     * none). Otherwise a normal [submit].
     *
     * @param resultsLoading whether the results of the given kind are still loading.
     * @param openFirstResult opens result 0 of the given kind; false when the list is empty.
     */
    fun submitFromField(
        keyboardInput: Boolean,
        resultsLoading: (forEpub: Boolean) -> Boolean,
        openFirstResult: (forEpub: Boolean) -> Boolean,
    ) {
        if (resultsShownForQuery()) {
            val forEpub = (_phase.value as ReadingSearchPhase.Results).forEpub
            if (resultsLoading(forEpub)) return
            if (keyboardInput && openFirstResult(forEpub)) return
        }
        submit()
    }

    /**
     * Submit from the toolbar field (IME action or the submit button). Blank queries are ignored.
     *
     * The target is resolved HERE, not read back out of the phase: search mode outlives a window
     * switch, so the document to search is whatever the active window shows at the moment the user
     * submits (F44/B3). The phase's own docId is what a RESULT SET belongs to, which is a different
     * question and is set by [runSearch]. The one phase that is NOT retargeted is an index build in
     * flight — see [keepIndexingInFlight].
     */
    fun submit() {
        if (_phase.value == ReadingSearchPhase.Closed) return
        val q = queries.query.value.trim()
        if (q.isEmpty()) return
        val kind = searchKindFor(resolveDoc())
        val bibleSearch = kind is SearchKind.Bible || (kind is SearchKind.NeedsIndex && !kind.forEpub)
        // Before the index gates, including an index build in flight: a reference needs no index.
        if (bibleSearch && tryOpenReference(q)) {
            queries.recordRecentTerm(q)
            // A build still running is left to finish in the background (the host only detaches its
            // progress feed). The query is cleared so that, should the session still be in
            // `Indexing` when it finishes, onIndexingFinished does not text-search the reference.
            if (_phase.value is ReadingSearchPhase.Indexing) queries.setQuery("")
            onReferenceOpened()
            return
        }
        if (keepIndexingInFlight()) return
        if (deferSearch { submit() }) return
        when (kind) {
            SearchKind.Unavailable -> onUnavailable()
            is SearchKind.NeedsIndex -> {
                queries.recordRecentTerm(q)
                promptIndexImplicitly(kind.docId, kind.forEpub)
            }
            is SearchKind.Bible -> {
                queries.recordRecentTerm(q)
                if (!promptForUnindexedSelection(kind.docId)) runSearch(kind.docId, false, q)
            }
            is SearchKind.Epub -> { queries.recordRecentTerm(q); runSearch(kind.docId, true, q) }
        }
    }

    /**
     * An index build already running governs the session until it finishes (spec §9: the RECORDED
     * document, not the live target, governs a build in flight). [submit] and [settingsClosed] would
     * otherwise overwrite [ReadingSearchPhase.Indexing] with results for another document, and
     * [onIndexingFinished]'s `as? Indexing` guard would then early-return — silently dropping the
     * completed build's automatic search, with the user left looking at results they did not ask for.
     *
     * What the user sees instead: the progress panel stays exactly where it is, raised into view (the
     * sheet may have been dismissed with a back press), and the search they typed runs by itself the
     * moment the build completes — that is [onIndexingFinished]'s existing "a query is already
     * waiting" path, which reads the very query they just submitted. Returns true when it consumed
     * the call.
     *
     * The term is deliberately NOT recorded as a recent term here: nothing has been searched yet, and
     * `onIndexingFinished`'s automatic run does not record one either.
     */
    private fun keepIndexingInFlight(): Boolean {
        if (_phase.value !is ReadingSearchPhase.Indexing) return false
        _sheetVisible.value = true
        requestFieldRelease()
        return true
    }

    /**
     * An index prompt derived from the ACTIVE window's document rather than chosen in the results
     * document selector, so [indexPromptIsExplicit] must be cleared (F44 fix round, M1): the flag is
     * sticky otherwise — set by [promptIndexFor], cleared only by [open]/[closeSearchMode] — so after
     * one use of the results document selector, no prompt for the rest of the session would ever
     * follow the active window again ([activeDocumentChanged] refuses to refresh an "explicit" one).
     */
    private fun promptIndexImplicitly(docId: String, forEpub: Boolean) {
        _phase.value = ReadingSearchPhase.NeedsIndex(docId, forEpub)
        _sheetVisible.value = true
        requestFieldRelease()
        indexPromptIsExplicit = false
        dropInterceptedSearch()
        attachIfIndexing(docId, forEpub)
    }

    /**
     * F100: prompt for [firstUnindexedInSelection]'s translation instead of running a Bible search.
     * Explicit ([indexPromptIsExplicit]) for the same reason [promptIndexFor]'s is: the prompt names
     * a document the active window is not showing, and a window switch must not overwrite it.
     * Returns true when it prompted.
     */
    private fun dropInterceptedSearch() {
        interceptedSearchDocId = null
        onSelectionPromptDropped()
    }

    private fun promptForUnindexedSelection(searchDocId: String): Boolean {
        val docId = firstUnindexedInSelection() ?: return false
        interceptedSearchDocId = searchDocId
        _phase.value = ReadingSearchPhase.NeedsIndex(docId, forEpub = false)
        _sheetVisible.value = true
        requestFieldRelease()
        indexPromptIsExplicit = true
        resultTapPending = false
        attachIfIndexing(docId, forEpub = false)
        return true
    }

    /**
     * Redirects the current search session to prompt for an index of [docId] — a translation OTHER
     * than the one [resolveDoc] would report, as chosen in the results document selector (which can
     * pick any Bible, not just the one being read). Returns `false` and leaves the phase untouched
     * when the session is [ReadingSearchPhase.Closed] (there is nothing to redirect).
     *
     * This is the only place the phase's `docId` is set to something other than what [resolveDoc]
     * reports — everywhere else it flows from `resolveDoc()` via [open]. So from here on, "the
     * phase's `docId`" means "the document THIS SESSION is currently addressing", which after a
     * selector choice is the chosen translation rather than the active window's document. That is
     * exactly what [acceptIndexing] and [onIndexingFinished] already key off (both read `phase.docId`,
     * never `resolveDoc()`), and what `buildSearchRequest`'s `translationIds` fallback wants — so
     * routing through the SAME phase, rather than adding a parallel "index this other document" path,
     * is what lets the existing indexing pipeline serve a document the active window isn't showing.
     */
    fun promptIndexFor(docId: String, keepInterceptedSearch: Boolean = false, preserveHidden: Boolean = false): Boolean {
        val forEpub = forEpubOf(_phase.value) ?: return false
        // A results-selector choice IS the whole search, so it drops an F100 interception; the host's
        // chain to the NEXT unindexed translation of an F100 prompt passes `true` to keep it.
        if (!keepInterceptedSearch) interceptedSearchDocId = null
        _phase.value = ReadingSearchPhase.NeedsIndex(docId, forEpub)
        if (!preserveHidden || _sheetVisible.value) {
            _sheetVisible.value = true
            requestFieldRelease()
        }
        indexPromptIsExplicit = true
        attachIfIndexing(docId, forEpub)
        return true
    }

    private fun attachIfIndexing(docId: String, forEpub: Boolean): Boolean {
        if (!isIndexing(docId)) return false
        _phase.value = ReadingSearchPhase.Indexing(docId, forEpub)
        onObserveIndexing(docId)
        return true
    }

    /**
     * The toolbar overflow's "Rebuild index": prompt for a rebuild of the document THIS SESSION is
     * addressing. Returns `false` when there is no session (nothing to rebuild); when a build is
     * already running it raises the sheet on the in-progress build instead of restarting it.
     *
     * Classic had to start the `SearchIndex` Activity for this (`Search.kt:269-280`); the in-sheet
     * panel that replaced it is one call away, and it already words itself as a rebuild when the
     * document has a working index. So this is a redirect into the existing pipeline, not a feature.
     */
    fun requestRebuildIndex(): Boolean {
        val p = _phase.value
        // Already building: show the build in progress rather than restarting it. The sheet is a
        // NON-modal `BottomSheetScaffold`, so the toolbar's overflow stays tappable during indexing —
        // and overwriting the phase to `NeedsIndex` here would orphan `onIndexingFinished`'s
        // `as? Indexing` guard. The real build's completion would be swallowed, the sheet would sit on
        // the prompt, and accepting again would start a SECOND concurrent build. Every phase-related
        // transition names its IME instruction explicitly rather than relying on what a predecessor
        // left standing, and this one is no exception: the sheet is showing progress, nothing is to be
        // typed, so release.
        if (p is ReadingSearchPhase.Indexing) {
            _sheetVisible.value = true
            requestFieldRelease()
            return true
        }
        val docId = docIdOf(p) ?: return false
        return promptIndexFor(docId, keepInterceptedSearch = true)
    }

    fun acceptIndexing() {
        val p = _phase.value as? ReadingSearchPhase.NeedsIndex ?: return
        if (attachIfIndexing(p.docId, p.forEpub)) return
        onStartIndexing(p.docId)
        _phase.value = ReadingSearchPhase.Indexing(p.docId, p.forEpub)
        _sheetVisible.value = true
        requestFieldRelease()
    }

    /**
     * The active window, or the document shown in it, changed while search mode is open. The phases
     * that describe what will be searched NEXT follow it; the ones that describe work already done
     * or in flight do not (F44/B3):
     *
     * - [ReadingSearchPhase.Form] and a non-explicit [ReadingSearchPhase.NeedsIndex] re-resolve;
     * - [ReadingSearchPhase.Results] keeps the document its rows came from, so a result tap still
     *   opens the document the hit was found in; only [searchedQuery] follows the change;
     * - [ReadingSearchPhase.Indexing] keeps the document whose build is running;
     * - an [SearchKind.Unavailable] new document leaves the session untouched — there is nothing to
     *   show for it, and [submit] reports it honestly if the user then searches.
     */
    fun activeDocumentChanged() {
        val p = _phase.value
        if (p is ReadingSearchPhase.Results) refreshSearchedQuery()
        val refreshable = p is ReadingSearchPhase.Form ||
            (p is ReadingSearchPhase.NeedsIndex && !indexPromptIsExplicit)
        if (!refreshable) return
        when (val kind = searchKindFor(resolveDoc())) {
            SearchKind.Unavailable -> Unit
            is SearchKind.NeedsIndex -> _phase.value = ReadingSearchPhase.NeedsIndex(kind.docId, kind.forEpub)
            is SearchKind.Bible -> _phase.value = ReadingSearchPhase.Form(kind.docId, forEpub = false)
            is SearchKind.Epub -> _phase.value = ReadingSearchPhase.Form(kind.docId, forEpub = true)
        }
    }

    /** The field's text was changed: the document may have changed while the text was another one. */
    fun queryEdited() {
        if (_phase.value is ReadingSearchPhase.Results) refreshSearchedQuery()
    }

    /**
     * The same Bible search would find something else now (the Greek Strong's numbering changed): the loaded results stay
     * on screen, but their text counts as unsearched, so the next search runs. An EPUB search does not depend on it.
     */
    fun bibleResultsOutdated() {
        if (lastResults?.forEpub == false) lastResults = null
    }

    /** The loaded results count as those of [docId] too: one of them opened there, or their target moved to it. */
    fun resultsCover(docId: String) {
        searchedDocIds = searchedDocIds + docId
        refreshSearchedQuery()
    }

    /**
     * Edited text is unsearched whatever the document, and resolving the target then has a side effect in the host
     * (an edited Strong's query drops its target), so only the unchanged query is looked at; [queryEdited] looks again once the text is back.
     */
    private fun refreshSearchedQuery() {
        val searched = lastResults?.query ?: return
        if (queries.query.value.trim() != searched) return
        val target = docIdOf(searchKindFor(resolveDoc()))
        _searchedQuery.value = searched.takeIf { target == null || target in searchedDocIds }
    }

    /**
     * Called when the indexing job reports done. On success the search runs automatically if a query is
     * already waiting; otherwise the form takes over. On failure we fall back to the prompt rather than
     * pretending the document is searchable.
     */
    fun onIndexingFinished(indexDone: Boolean) {
        val p = _phase.value as? ReadingSearchPhase.Indexing ?: return
        // This is the only IME-instruction producer that is NOT driven by a gesture on the search UI —
        // a JSword WorkListener fires it whenever the build happens to finish. Search mode deliberately
        // outlives the sheet, so by then the user may be typing a note in a WebView editor. Touching the
        // IME at all would then steal their focus or hide their keyboard (spec §4's constraint, arriving
        // through the focus channel rather than the padding one). If they are no longer watching this
        // session, the session changes phase silently.
        val stillWatching = _sheetVisible.value
        if (!indexDone) {
            _phase.value = ReadingSearchPhase.NeedsIndex(p.docId, p.forEpub)
            if (stillWatching) requestFieldRelease()
            return
        }
        val q = queries.query.value.trim()
        if (q.isEmpty()) {
            _phase.value = ReadingSearchPhase.Form(p.docId, p.forEpub)
            _sheetVisible.value = false
            if (stillWatching) requestFieldFocus()
        } else {
            // A full-screen list would also cover what they are typing, so it waits behind "Show search results".
            runSearch(interceptedSearchDocId ?: p.docId, p.forEpub, q, touchIme = stillWatching,
                raiseSheet = stillWatching || !resultsCoverField())
        }
    }

    /** The settings sheet closed: re-run if there is something to re-run (spec §2), against the
     *  document the active window shows now — same rule as [submit], including its
     *  [keepIndexingInFlight] exception. */
    fun settingsClosed() {
        if (_phase.value == ReadingSearchPhase.Closed) return
        val q = queries.query.value.trim()
        if (q.isEmpty()) return
        if (keepIndexingInFlight()) return
        val kind = searchKindFor(resolveDoc())
        if (deferSearch { settingsClosed() }) return
        when (kind) {
            SearchKind.Unavailable -> onUnavailable()
            is SearchKind.NeedsIndex -> promptIndexImplicitly(kind.docId, kind.forEpub)
            is SearchKind.Bible -> if (!promptForUnindexedSelection(kind.docId)) runSearch(kind.docId, false, q)
            is SearchKind.Epub -> runSearch(kind.docId, true, q)
        }
    }

    /**
     * Re-open the sheet on the results that are already loaded — the toolbar's back-to-results
     * button (spec §7). Returns false and changes nothing unless the phase is [ReadingSearchPhase.Results].
     *
     * It deliberately does NOT re-run the search. The rows are still in the host's results controller
     * and the list state is still hoisted, so the sheet returns exactly as it was left, scroll
     * position included — which is the whole point of the affordance. Re-running would also retarget
     * to whatever document the active window shows NOW, silently replacing the results the user is
     * asking to see again.
     */
    fun showResults(): Boolean {
        resultTapPending = false
        if (_phase.value !is ReadingSearchPhase.Results) return false
        _sheetVisible.value = true
        requestFieldRelease()
        return true
    }

    /** First back press. Returns true if it consumed the press. */
    fun closeSheet(): Boolean {
        if (!_sheetVisible.value) return false
        _sheetVisible.value = false
        return true
    }

    /**
     * Second back press. Returns true if it consumed the press.
     *
     * Leaving search mode RESETS the session (spec D7): the query goes with the phase, so re-entering
     * always starts at an empty form rather than re-running whatever was last searched. What survives
     * is what is persisted and belongs to the user rather than to this session — the recent-terms MRU
     * and the search settings. The ROWS are cleared by the host, which owns the two results
     * controllers (`ComposeReadingViewHost.onSearchModeClosed`).
     */
    fun closeSearchMode(): Boolean {
        if (!_searchModeActive.value) return false
        _searchModeActive.value = false
        _phase.value = ReadingSearchPhase.Closed
        lastResults = null
        queries.setQuery("")
        _imeRequest.value = null
        indexPromptIsExplicit = false
        interceptedSearchDocId = null
        resultTapPending = false
        return true
    }

    private fun docIdOf(kind: SearchKind): String? = when (kind) {
        is SearchKind.Bible -> kind.docId
        is SearchKind.Epub -> kind.docId
        is SearchKind.NeedsIndex -> kind.docId
        SearchKind.Unavailable -> null
    }

    private fun docIdOf(p: ReadingSearchPhase): String? = when (p) {
        is ReadingSearchPhase.Form -> p.docId
        is ReadingSearchPhase.NeedsIndex -> p.docId
        is ReadingSearchPhase.Indexing -> p.docId
        is ReadingSearchPhase.Results -> p.docId
        ReadingSearchPhase.Closed -> null
    }
}
