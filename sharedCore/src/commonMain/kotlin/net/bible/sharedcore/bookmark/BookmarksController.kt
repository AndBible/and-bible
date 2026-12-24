package net.bible.sharedcore.bookmark

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.bible.sharedcore.search.SearchModeController

/** Which modal the Bookmarks list is currently showing (screen-local, driven by the controller). */
sealed interface BookmarksDialog {
    data object None : BookmarksDialog
    data class ConfirmDelete(val count: Int) : BookmarksDialog
}

/**
 * Owns the UI state for the Bookmarks list (mirrors classic `Bookmarks.kt`): filter/sort/search/
 * showNotes selection plus the loaded [rows] and multi-[selection]. Every state change that affects
 * which rows are shown (filter, sort, search, showNotes) triggers [reload], which asks the
 * [BookmarksService] seam to (re)load the rows on [scope] — the actual Room/JSword work, and pref
 * persistence, live in the seam / host, keeping this class portable to iOS.
 */
data class BookmarksSnapshot(
    val filter: Int,
    val query: String,
    val searchOpen: Boolean,
    val selection: Set<String>,
    val expanded: Set<String>,
)

class BookmarksController(
    private val service: BookmarksService,
    private val scope: CoroutineScope,
    initialFilterIndex: Int,
    private val onSelectBookmark: (id: String, listPosition: Int) -> Unit,
    private val onAssignLabels: (ids: List<String>) -> Unit,
    private val onDeleteSelected: (ids: List<String>) -> Unit,
    private val onExportCsv: () -> Unit,
    private val onImportCsv: () -> Unit,
    private val onManageLabels: () -> Unit,
    restored: BookmarksSnapshot? = null,
) {
    /** Empty until the initial load in `init` has read them (the service call is `suspend`). */
    private val _filterLabels = MutableStateFlow<List<BookmarkFilterLabel>>(emptyList())
    val filterLabels: StateFlow<List<BookmarkFilterLabel>> = _filterLabels.asStateFlow()

    /** Holds the raw [initialFilterIndex] until the labels are loaded; the initial load clamps it. */
    private val _selectedFilterIndex = MutableStateFlow(initialFilterIndex)
    val selectedFilterIndex: StateFlow<Int> = _selectedFilterIndex.asStateFlow()

    private val _sortMode = MutableStateFlow(service.loadSortMode())
    val sortMode: StateFlow<BookmarkSortMode> = _sortMode.asStateFlow()

    private val _searchText = MutableStateFlow("")
    val searchText: StateFlow<String> = _searchText.asStateFlow()

    private val searchMode = SearchModeController(onClearQuery = { setSearch("") })
    val searchModeActive: StateFlow<Boolean> = searchMode.active

    private val _showNotes = MutableStateFlow(service.loadShowNotes())
    val showNotes: StateFlow<Boolean> = _showNotes.asStateFlow()

    private val _selection = MutableStateFlow<Set<String>>(emptySet())
    val selection: StateFlow<Set<String>> = _selection.asStateFlow()

    private val _expandedIds = MutableStateFlow<Set<String>>(emptySet())
    val expandedIds: StateFlow<Set<String>> = _expandedIds.asStateFlow()

    private val _rows = MutableStateFlow<List<BookmarkRow>>(emptyList())
    val rows: StateFlow<List<BookmarkRow>> = _rows.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _dialog = MutableStateFlow<BookmarksDialog>(BookmarksDialog.None)
    val dialog: StateFlow<BookmarksDialog> = _dialog.asStateFlow()

    // The filter labels are read first, then the selected index is clamped against them and the
    // rows load, all on [scope] (the service calls are `suspend`). Rows were already loaded
    // asynchronously, so the screen shows its loading state for the same first frames as before.
    init {
        restored?.let {
            _selectedFilterIndex.value = it.filter
            _searchText.value = it.query
            _selection.value = it.selection
            _expandedIds.value = it.expanded
            if (it.searchOpen) searchMode.open()
        }
        _loading.value = true
        scope.launch {
            val labels = service.filterLabels()
            _filterLabels.value = labels
            _selectedFilterIndex.value = _selectedFilterIndex.value.coerceIn(0, (labels.size - 1).coerceAtLeast(0))
            reload()
        }
    }

    fun snapshot() = BookmarksSnapshot(
        selectedFilterIndex.value, searchText.value, searchModeActive.value, selection.value, expandedIds.value,
    )

    private var loadGeneration = 0L

    private fun reload() {
        val generation = ++loadGeneration
        _loading.value = true
        val filterIndex = _selectedFilterIndex.value
        val sort = _sortMode.value
        val search = _searchText.value.ifBlank { null }
        val showNotes = _showNotes.value
        scope.launch {
            try {
                val r = service.loadRows(filterIndex, sort, search, showNotes)
                if (generation != loadGeneration) return@launch
                _rows.value = r
                // The selection never holds a row that is not shown (issue #4365).
                setSelection(_selection.value.intersect(r.mapTo(mutableSetOf()) { it.id }))
            } finally {
                // A throwing (or cancelled) load must not leave the spinner up; a superseded load leaves it to the newer one.
                if (generation == loadGeneration) _loading.value = false
            }
        }
    }

    fun setFilter(index: Int) {
        _selectedFilterIndex.value = index
        reload()
    }

    fun cycleSort() {
        val next = _sortMode.value.next()
        _sortMode.value = next
        service.saveSortMode(next)
        reload()
    }

    fun setSearch(text: String) {
        _searchText.value = text
        reload()
    }

    fun openSearch() = searchMode.open()
    fun closeSearch() = searchMode.close()

    fun toggleShowNotes() {
        val next = !_showNotes.value
        _showNotes.value = next
        service.saveShowNotes(next)
        if (!next) { _searchText.value = ""; searchMode.reset() }
        reload()
    }

    // ---- selection ----
    /** An open delete question always counts the current selection, and closes when nothing is left of it. */
    private fun setSelection(ids: Set<String>) {
        _selection.value = ids
        if (_dialog.value is BookmarksDialog.ConfirmDelete) {
            _dialog.value = if (ids.isEmpty()) BookmarksDialog.None else BookmarksDialog.ConfirmDelete(ids.size)
        }
    }

    /** A tap can arrive for a row that a load has just removed: only listed rows can be added. */
    fun enterSelection(id: String) {
        if (_rows.value.any { it.id == id }) setSelection(_selection.value + id)
    }
    fun toggleSelection(id: String) {
        if (id in _selection.value) setSelection(_selection.value - id) else enterSelection(id)
    }
    fun clearSelection() {
        setSelection(emptySet())
    }

    /**
     * Expand or collapse one row's full bible text and note. This is view state, hoisted here
     * rather than remembered inside the row so the screen stays stateless — and so a unit test and
     * a golden can drive it. It is deliberately NOT reset by [reload] or [refresh]: ids that leave
     * the list simply stop matching, and a filter change that keeps a row should keep its state.
     */
    fun toggleExpanded(id: String) {
        val current = _expandedIds.value
        _expandedIds.value = if (current.contains(id)) current - id else current + id
    }

    fun selectRow(id: String, listPosition: Int) {
        if (_selection.value.isEmpty()) onSelectBookmark(id, listPosition)
        else toggleSelection(id)
    }

    // ---- selection actions (delegate to host) ----
    // None of these acts while a load is under way: the screen still shows the previous rows and their count, but the
    // bookmarks behind them may already be those of the new load.
    fun assignSelected() {
        val ids = _selection.value.toList()
        if (ids.isNotEmpty() && !_loading.value) onAssignLabels(ids)
    }

    /** Classic's `AlertDialog` question ("Delete N selected bookmarks?"), moved off the host into
     *  this controller's own [dialog] state (Task 13) — [confirmDialog] runs the deletion, which
     *  still lives in the host because it needs the Room entities behind the selected ids. */
    fun requestDelete() {
        val count = _selection.value.size
        if (count > 0 && !_loading.value) _dialog.value = BookmarksDialog.ConfirmDelete(count)
    }
    /** While a load is under way the question stays open; its count follows what the load publishes. */
    fun confirmDialog() {
        if (_loading.value) return
        val wasConfirmDelete = _dialog.value is BookmarksDialog.ConfirmDelete
        _dialog.value = BookmarksDialog.None
        if (wasConfirmDelete) onDeleteSelected(_selection.value.toList())
    }
    fun dismissDialog() { _dialog.value = BookmarksDialog.None }

    // ---- toolbar actions (delegate to host) ----
    fun exportCsv() = onExportCsv()
    fun importCsv() = onImportCsv()
    fun manageLabels() = onManageLabels()

    /**
     * Host calls this after assign/delete/import round-trips. These used up the selection they were started with, so
     * it is cleared; [keepSelection] is for a change this list did not start (another list's write, a sync): what is
     * selected here stays, but for the rows the reloaded list no longer shows.
     */
    fun refresh(keepSelection: Boolean = false) {
        if (!keepSelection) clearSelection()
        // Loading already while the labels are read: the shown rows may be out of date from here on.
        val generation = ++loadGeneration
        _loading.value = true
        scope.launch {
            try {
                _filterLabels.value = service.filterLabels()
                reload()
            } finally {
                // Only when reload() was never reached (a throwing read); otherwise it owns the flag.
                if (generation == loadGeneration) _loading.value = false
            }
        }
    }
}
