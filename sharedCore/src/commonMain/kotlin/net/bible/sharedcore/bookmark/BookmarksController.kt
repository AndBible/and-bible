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

    /** How many refreshes have asked to deselect deleted bookmarks, and how many of those a published load has done. */
    private var dropGoneRequested = 0L
    private var dropGoneDone = 0L

    private fun reload() {
        val generation = ++loadGeneration
        val dropGone = dropGoneRequested
        _loading.value = true
        val filterIndex = _selectedFilterIndex.value
        val sort = _sortMode.value
        val search = _searchText.value.ifBlank { null }
        val showNotes = _showNotes.value
        scope.launch {
            try {
                val r = service.loadRows(filterIndex, sort, search, showNotes)
                if (generation != loadGeneration) return@launch
                if (dropGone > dropGoneDone) {
                    // A selected row this load does not show may only be hidden by the search or filter: ask.
                    val unseen = _selection.value - r.map { it.id }.toSet()
                    if (unseen.isNotEmpty()) {
                        val gone = unseen - service.existingIds(unseen)
                        if (generation != loadGeneration) return@launch
                        _selection.value -= gone
                    }
                    dropGoneDone = dropGone
                }
                _rows.value = r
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
    fun enterSelection(id: String) {
        _selection.value = _selection.value + id
    }
    fun toggleSelection(id: String) {
        val current = _selection.value
        _selection.value = if (current.contains(id)) current - id else current + id
    }
    fun clearSelection() {
        _selection.value = emptySet()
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
    fun assignSelected() = onAssignLabels(_selection.value.toList())

    /** Classic's `AlertDialog` question ("Delete N selected bookmarks?"), moved off the host into
     *  this controller's own [dialog] state (Task 13) — [confirmDialog] runs the deletion, which
     *  still lives in the host because it needs the Room entities behind the selected ids. */
    fun requestDelete() {
        val count = _selection.value.size
        if (count > 0) _dialog.value = BookmarksDialog.ConfirmDelete(count)
    }
    fun confirmDialog() {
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
     * it is cleared; [keepSelection] is for a round trip some other list started: what is selected here stays, but
     * for the bookmarks that are gone. The next load to publish deselects those, whichever call started it.
     */
    fun refresh(keepSelection: Boolean = false) {
        if (keepSelection) dropGoneRequested++ else clearSelection()
        scope.launch {
            _filterLabels.value = service.filterLabels()
            reload()
        }
    }
}
