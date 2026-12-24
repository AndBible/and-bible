package net.bible.sharedcore.bookmark

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.bible.sharedcore.search.StyledText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun row(id: String) = BookmarkRow(
    id = id,
    title = "Row $id",
    dateText = "Mon, 2026-07-18 12:00",
    content = StyledText.plain(id),
    notes = null,
    labelColors = emptyList(),
    isSpeak = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
class BookmarksControllerTest {

    /** Records every loadRows() call + provides in-memory pref persistence for sort/showNotes. */
    private class FakeService(
        private val labels: List<BookmarkFilterLabel> = listOf(
            BookmarkFilterLabel(0, "All"),
            BookmarkFilterLabel(1, "Unlabeled"),
            BookmarkFilterLabel(2, "Work"),
        ),
        initialSort: BookmarkSortMode = BookmarkSortMode.BIBLE_ORDER,
        initialShowNotes: Boolean = true,
        private val rowsToReturn: (Int, BookmarkSortMode, String?, Boolean) -> List<BookmarkRow> =
            { _, _, _, _ -> listOf(row("A"), row("B")) },
    ) : BookmarksService {
        data class LoadCall(val filterIndex: Int, val sort: BookmarkSortMode, val search: String?, val showNotes: Boolean)

        var persistedSort: BookmarkSortMode = initialSort
        var persistedShowNotes: Boolean = initialShowNotes
        val loadCalls = mutableListOf<LoadCall>()

        /** Mutable so a test can change the label set between construction and a later refresh(). */
        var currentLabels: List<BookmarkFilterLabel> = labels

        /** While this is set, reading the filter labels waits for it. */
        var labelsGate: CompletableDeferred<Unit>? = null
        override suspend fun filterLabels(): List<BookmarkFilterLabel> {
            labelsGate?.await()
            return currentLabels
        }
        /** A load started while this is set waits for it, and then returns what it read before waiting. */
        var loadGate: CompletableDeferred<Unit>? = null

        override suspend fun loadRows(filterIndex: Int, sort: BookmarkSortMode, search: String?, showNotes: Boolean): List<BookmarkRow> {
            loadCalls.add(LoadCall(filterIndex, sort, search, showNotes))
            val rows = rowsToReturn(filterIndex, sort, search, showNotes)
            loadGate?.await()
            return rows
        }
        override fun loadSortMode(): BookmarkSortMode = persistedSort
        override fun saveSortMode(mode: BookmarkSortMode) { persistedSort = mode }
        override fun loadShowNotes(): Boolean = persistedShowNotes
        override fun saveShowNotes(v: Boolean) { persistedShowNotes = v }
    }

    private class Callbacks {
        var selected: Pair<String, Int>? = null
        var assigned: List<String>? = null
        var deleted: List<String>? = null
        var exportCalled = false
        var importCalled = false
        var manageLabelsCalled = false
    }

    private fun controller(
        service: FakeService = FakeService(),
        scope: CoroutineScope,
        initialFilterIndex: Int = 0,
        callbacks: Callbacks = Callbacks(),
    ): BookmarksController = BookmarksController(
        service = service,
        scope = scope,
        initialFilterIndex = initialFilterIndex,
        onSelectBookmark = { id, pos -> callbacks.selected = id to pos },
        onAssignLabels = { ids -> callbacks.assigned = ids },
        onDeleteSelected = { ids -> callbacks.deleted = ids },
        onExportCsv = { callbacks.exportCalled = true },
        onImportCsv = { callbacks.importCalled = true },
        onManageLabels = { callbacks.manageLabelsCalled = true },
    )

    @Test fun init_loads_rows_with_service_defaults() = runTest(UnconfinedTestDispatcher()) {
        val service = FakeService()
        val c = controller(service, backgroundScope)

        assertEquals(1, service.loadCalls.size)
        assertEquals(FakeService.LoadCall(0, BookmarkSortMode.BIBLE_ORDER, null, true), service.loadCalls.single())
        assertEquals(listOf("A", "B"), c.rows.value.map { it.id })
        assertFalse(c.loading.value)
        assertEquals(service.filterLabels(), c.filterLabels.value)
    }

    @Test fun setFilter_updates_index_and_reloads() = runTest(UnconfinedTestDispatcher()) {
        val service = FakeService()
        val c = controller(service, backgroundScope)

        c.setFilter(2)

        assertEquals(2, c.selectedFilterIndex.value)
        assertEquals(2, service.loadCalls.size)
        assertEquals(2, service.loadCalls.last().filterIndex)
    }

    @Test fun cycleSort_advances_persists_and_reloads() = runTest(UnconfinedTestDispatcher()) {
        val service = FakeService(initialSort = BookmarkSortMode.BIBLE_ORDER)
        val c = controller(service, backgroundScope)

        c.cycleSort()
        assertEquals(BookmarkSortMode.BIBLE_ORDER_DESC, c.sortMode.value)
        assertEquals(BookmarkSortMode.BIBLE_ORDER_DESC, service.persistedSort)
        assertEquals(BookmarkSortMode.BIBLE_ORDER_DESC, service.loadCalls.last().sort)

        c.cycleSort()
        assertEquals(BookmarkSortMode.CREATED_AT_DESC, c.sortMode.value)
        c.cycleSort()
        assertEquals(BookmarkSortMode.CREATED_AT, c.sortMode.value)
        c.cycleSort()
        assertEquals(BookmarkSortMode.BIBLE_ORDER, c.sortMode.value) // wraps
        assertEquals(5, service.loadCalls.size) // init + 4 cycles
    }

    @Test fun setSearch_reloads_with_text_blank_maps_to_null() = runTest(UnconfinedTestDispatcher()) {
        val service = FakeService()
        val c = controller(service, backgroundScope)

        c.setSearch("hello")
        assertEquals("hello", c.searchText.value)
        assertEquals("hello", service.loadCalls.last().search)

        c.setSearch("")
        assertEquals("", c.searchText.value) // state keeps the raw text
        assertNull(service.loadCalls.last().search) // but the seam call gets null
    }

    @Test fun toggleShowNotes_flips_persists_and_reloads() = runTest(UnconfinedTestDispatcher()) {
        val service = FakeService(initialShowNotes = true)
        val c = controller(service, backgroundScope)
        assertTrue(c.showNotes.value)

        c.toggleShowNotes()
        assertFalse(c.showNotes.value)
        assertFalse(service.persistedShowNotes)
        assertFalse(service.loadCalls.last().showNotes)

        c.toggleShowNotes()
        assertTrue(c.showNotes.value)
        assertTrue(service.persistedShowNotes)
    }

    @Test fun toggleShowNotes_off_clears_search() = runTest(UnconfinedTestDispatcher()) {
        val service = FakeService()
        val c = controller(service, backgroundScope)
        c.setSearch("needle")
        assertEquals("needle", c.searchText.value)

        c.toggleShowNotes() // true -> false
        assertEquals("", c.searchText.value)
        assertNull(service.loadCalls.last().search)
    }

    @Test fun toggleShowNotes_on_does_not_clear_search() = runTest(UnconfinedTestDispatcher()) {
        val service = FakeService(initialShowNotes = false)
        val c = controller(service, backgroundScope)
        c.setSearch("needle")

        c.toggleShowNotes() // false -> true
        assertEquals("needle", c.searchText.value) // not cleared when turning ON
    }

    @Test fun selection_enter_toggle_clear() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(scope = backgroundScope)

        c.enterSelection("A")
        assertEquals(setOf("A"), c.selection.value)

        c.toggleSelection("B")
        assertEquals(setOf("A", "B"), c.selection.value)

        c.toggleSelection("A")
        assertEquals(setOf("B"), c.selection.value)

        c.clearSelection()
        assertEquals(emptySet<String>(), c.selection.value)
    }

    @Test fun selectRow_routes_to_onSelectBookmark_when_selection_empty() = runTest(UnconfinedTestDispatcher()) {
        val callbacks = Callbacks()
        val c = controller(scope = backgroundScope, callbacks = callbacks)

        c.selectRow("A", 3)

        assertEquals("A" to 3, callbacks.selected)
        assertEquals(emptySet<String>(), c.selection.value)
    }

    @Test fun selectRow_toggles_selection_when_selection_not_empty() = runTest(UnconfinedTestDispatcher()) {
        val callbacks = Callbacks()
        val c = controller(scope = backgroundScope, callbacks = callbacks)
        c.enterSelection("A")

        c.selectRow("B", 1)

        assertNull(callbacks.selected) // NOT routed to onSelectBookmark
        assertEquals(setOf("A", "B"), c.selection.value)

        c.selectRow("A", 0) // toggling an already-selected row removes it
        assertEquals(setOf("B"), c.selection.value)
    }

    @Test fun assignSelected_emits_id_list() = runTest(UnconfinedTestDispatcher()) {
        val callbacks = Callbacks()
        val c = controller(scope = backgroundScope, callbacks = callbacks)
        c.enterSelection("A")
        c.toggleSelection("B")

        c.assignSelected()
        assertEquals(listOf("A", "B"), callbacks.assigned)
    }

    @Test fun requestDelete_shows_confirm_with_selection_count() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(scope = backgroundScope)
        c.enterSelection("A")
        c.toggleSelection("B")

        c.requestDelete()

        assertEquals(BookmarksDialog.ConfirmDelete(2), c.dialog.value)
    }

    @Test fun requestDelete_with_no_selection_shows_nothing() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(scope = backgroundScope)

        c.requestDelete()

        assertEquals(BookmarksDialog.None, c.dialog.value)
    }

    @Test fun confirmDialog_deletes_exactly_the_selected_ids_once() = runTest(UnconfinedTestDispatcher()) {
        val callbacks = Callbacks()
        val c = controller(scope = backgroundScope, callbacks = callbacks)
        c.enterSelection("A")
        c.toggleSelection("B")
        c.requestDelete()

        c.confirmDialog()

        assertEquals(listOf("A", "B"), callbacks.deleted)
        assertEquals(BookmarksDialog.None, c.dialog.value)

        // Calling confirmDialog() again (e.g. a stray double-tap after the dialog closed) must not
        // delete a second time -- there is no longer a ConfirmDelete to confirm.
        callbacks.deleted = null
        c.confirmDialog()
        assertEquals(null, callbacks.deleted)
    }

    @Test fun dismissDialog_deletes_nothing() = runTest(UnconfinedTestDispatcher()) {
        val callbacks = Callbacks()
        val c = controller(scope = backgroundScope, callbacks = callbacks)
        c.enterSelection("A")
        c.requestDelete()

        c.dismissDialog()

        assertEquals(null, callbacks.deleted)
        assertEquals(BookmarksDialog.None, c.dialog.value)
    }

    @Test fun toolbar_actions_delegate_to_host() = runTest(UnconfinedTestDispatcher()) {
        val callbacks = Callbacks()
        val c = controller(scope = backgroundScope, callbacks = callbacks)

        c.exportCsv(); assertTrue(callbacks.exportCalled)
        c.importCsv(); assertTrue(callbacks.importCalled)
        c.manageLabels(); assertTrue(callbacks.manageLabelsCalled)
    }

    @Test fun refresh_reloads_and_clears_selection() = runTest(UnconfinedTestDispatcher()) {
        val service = FakeService()
        val c = controller(service, backgroundScope)
        c.enterSelection("A")
        val callsBefore = service.loadCalls.size

        c.refresh()

        assertEquals(emptySet<String>(), c.selection.value)
        assertEquals(callsBefore + 1, service.loadCalls.size)
    }

    /** Filter 0 shows A, B and C; 1 shows A; 2 shows nothing. The search text "x" shows B. */
    private fun filteringService() = FakeService(rowsToReturn = { filter, _, search, _ ->
        when {
            search != null -> listOf(row("B"))
            filter == 0 -> listOf(row("A"), row("B"), row("C"))
            filter == 1 -> listOf(row("A"))
            else -> emptyList()
        }
    })

    private fun BookmarksController.select(vararg ids: String) = ids.forEach { enterSelection(it) }

    private fun BookmarksController.delete() {
        requestDelete()
        confirmDialog()
    }

    @Test fun delete_after_a_filter_hid_part_of_the_selection_counts_and_deletes_the_shown_rows() = runTest(UnconfinedTestDispatcher()) {
        val callbacks = Callbacks()
        val c = controller(filteringService(), backgroundScope, callbacks = callbacks)
        c.select("A", "B")

        c.setFilter(1)
        c.requestDelete()

        assertEquals(BookmarksDialog.ConfirmDelete(1), c.dialog.value)
        c.confirmDialog()
        assertEquals(listOf("A"), callbacks.deleted)
    }

    @Test fun assign_after_a_filter_hid_part_of_the_selection_passes_the_shown_rows() = runTest(UnconfinedTestDispatcher()) {
        val callbacks = Callbacks()
        val c = controller(filteringService(), backgroundScope, callbacks = callbacks)
        c.select("A", "B")

        c.setFilter(1)
        c.assignSelected()

        assertEquals(listOf("A"), callbacks.assigned)
    }

    @Test fun a_filter_hiding_all_of_the_selection_ends_it_and_clearing_it_does_not_bring_it_back() = runTest(UnconfinedTestDispatcher()) {
        val callbacks = Callbacks()
        val c = controller(filteringService(), backgroundScope, callbacks = callbacks)
        c.select("A", "B")

        c.setFilter(2)
        c.delete()
        c.assignSelected()
        c.setFilter(0)

        assertEquals(emptySet<String>(), c.selection.value)
        assertEquals(BookmarksDialog.None, c.dialog.value)
        assertNull(callbacks.deleted)
        assertNull(callbacks.assigned)
    }

    @Test fun rows_the_search_text_hides_leave_the_selection() = runTest(UnconfinedTestDispatcher()) {
        val callbacks = Callbacks()
        val c = controller(filteringService(), backgroundScope, callbacks = callbacks)
        c.select("A", "B")

        c.setSearch("x")
        c.delete()
        c.setSearch("")

        assertEquals(listOf("B"), callbacks.deleted)
        assertEquals(setOf("B"), c.selection.value)
    }

    @Test fun nothing_is_acted_on_between_a_filter_change_and_its_rows() = runTest(UnconfinedTestDispatcher()) {
        val callbacks = Callbacks()
        val service = filteringService()
        val c = controller(service, backgroundScope, callbacks = callbacks)
        c.select("A", "B")
        val gate = CompletableDeferred<Unit>()
        service.loadGate = gate
        c.setFilter(1)

        c.assignSelected()
        c.requestDelete()

        assertNull(callbacks.assigned)
        assertEquals(BookmarksDialog.None, c.dialog.value)
        gate.complete(Unit)
        c.assignSelected()
        assertEquals(listOf("A"), callbacks.assigned)
    }

    @Test fun an_open_delete_dialog_follows_a_refresh_that_removes_selected_rows() = runTest(UnconfinedTestDispatcher()) {
        var stored = listOf(row("A"), row("B"))
        val callbacks = Callbacks()
        val service = FakeService(rowsToReturn = { _, _, _, _ -> stored })
        val c = controller(service, backgroundScope, callbacks = callbacks)
        c.select("A", "B")
        c.requestDelete()
        val gate = CompletableDeferred<Unit>()
        service.loadGate = gate
        stored = listOf(row("A"))

        c.refresh(keepSelection = true)
        c.confirmDialog()
        assertNull(callbacks.deleted, "not while the rows are being reloaded")
        assertEquals(BookmarksDialog.ConfirmDelete(2), c.dialog.value)
        gate.complete(Unit)

        assertEquals(BookmarksDialog.ConfirmDelete(1), c.dialog.value)
        c.confirmDialog()
        assertEquals(listOf("A"), callbacks.deleted)
    }

    @Test fun an_open_delete_dialog_closes_when_nothing_selected_is_left() = runTest(UnconfinedTestDispatcher()) {
        var stored = listOf(row("A"), row("B"))
        val c = controller(FakeService(rowsToReturn = { _, _, _, _ -> stored }), backgroundScope)
        c.select("A")
        c.requestDelete()
        stored = listOf(row("B"))

        c.refresh(keepSelection = true)

        assertEquals(BookmarksDialog.None, c.dialog.value)
    }

    @Test fun a_refresh_that_clears_the_selection_closes_the_delete_dialog() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(scope = backgroundScope)
        c.select("A")
        c.requestDelete()

        c.refresh()

        assertEquals(BookmarksDialog.None, c.dialog.value)
    }

    @Test fun a_restored_selection_keeps_only_the_rows_the_first_load_shows() = runTest(UnconfinedTestDispatcher()) {
        val c = BookmarksController(
            service = filteringService(), scope = backgroundScope, initialFilterIndex = 0,
            onSelectBookmark = { _, _ -> }, onAssignLabels = {}, onDeleteSelected = {}, onExportCsv = {},
            onImportCsv = {}, onManageLabels = {},
            restored = BookmarksSnapshot(1, "", false, setOf("A", "B"), emptySet()),
        )

        assertEquals(setOf("A"), c.selection.value)
    }

    @Test fun a_row_a_load_has_removed_cannot_be_selected() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(filteringService(), backgroundScope)
        c.setFilter(1) // lists A only

        c.enterSelection("B") // the long press on the row that was just removed
        assertEquals(emptySet<String>(), c.selection.value)

        c.enterSelection("A")
        c.toggleSelection("B")
        assertEquals(setOf("A"), c.selection.value)
    }

    @Test fun a_refresh_is_loading_from_the_start() = runTest(UnconfinedTestDispatcher()) {
        val callbacks = Callbacks()
        val service = FakeService()
        val c = controller(service, backgroundScope, callbacks = callbacks)
        c.enterSelection("A")
        val gate = CompletableDeferred<Unit>()
        service.labelsGate = gate

        c.refresh(keepSelection = true)

        assertTrue(c.loading.value)
        c.assignSelected()
        assertNull(callbacks.assigned)
        gate.complete(Unit)
        assertFalse(c.loading.value)
    }

    @Test fun refresh_keepSelection_keeps_the_rows_still_shown() = runTest(UnconfinedTestDispatcher()) {
        var stored = listOf(row("A"), row("B"), row("C"))
        val c = controller(FakeService(rowsToReturn = { _, _, _, _ -> stored }), backgroundScope)
        c.select("A", "B", "C")
        stored = listOf(row("A"), row("C"))

        c.refresh(keepSelection = true)

        assertEquals(setOf("A", "C"), c.selection.value)
    }

    @Test fun refresh_refetches_filterLabels_when_changed() = runTest(UnconfinedTestDispatcher()) {
        val service = FakeService()
        val c = controller(service, backgroundScope)
        c.enterSelection("A")
        val callsBefore = service.loadCalls.size
        assertEquals(service.currentLabels, c.filterLabels.value)

        val newLabels = listOf(
            BookmarkFilterLabel(0, "All"),
            BookmarkFilterLabel(1, "Unlabeled"),
            BookmarkFilterLabel(2, "Work"),
            BookmarkFilterLabel(3, "Home"),
        )
        service.currentLabels = newLabels

        c.refresh()

        assertEquals(newLabels, c.filterLabels.value)
        assertEquals(emptySet<String>(), c.selection.value)
        assertEquals(callsBefore + 1, service.loadCalls.size)
    }

    @Test fun initialFilterIndex_is_clamped_into_range() = runTest(UnconfinedTestDispatcher()) {
        val service = FakeService() // 3 labels: indices 0..2
        val c = controller(service, backgroundScope, initialFilterIndex = 99)
        assertEquals(2, c.selectedFilterIndex.value)

        val c2 = controller(service, backgroundScope, initialFilterIndex = -5)
        assertEquals(0, c2.selectedFilterIndex.value)
    }

    @Test
    fun closeSearchLeavesSearchModeAndClearsTheText() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(scope = backgroundScope)
        c.setSearch("note")
        c.openSearch()
        assertTrue(c.searchModeActive.value)
        c.closeSearch()
        assertFalse(c.searchModeActive.value)
        assertEquals("", c.searchText.value)
    }

    @Test
    fun switchingShowNotesOffAlsoClosesSearchMode() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(scope = backgroundScope)          // showNotes starts on in this fixture; assert it, then toggle
        assertTrue(c.showNotes.value)
        c.openSearch()
        assertTrue(c.searchModeActive.value)
        c.setSearch("note")
        c.toggleShowNotes()
        assertFalse(c.showNotes.value)
        assertFalse(c.searchModeActive.value, "the search icon is gone, so the bar must not stay in search mode")
        assertEquals("", c.searchText.value)
    }

    @Test
    fun no_row_is_expanded_to_begin_with() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(scope = backgroundScope)
        assertEquals(emptySet(), c.expandedIds.value)
    }

    @Test
    fun toggleExpanded_expands_then_collapses_the_same_row() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(scope = backgroundScope)
        c.toggleExpanded("b1")
        assertEquals(setOf("b1"), c.expandedIds.value)
        c.toggleExpanded("b1")
        assertEquals(emptySet(), c.expandedIds.value)
    }

    @Test
    fun two_rows_expand_independently() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(scope = backgroundScope)
        c.toggleExpanded("b1")
        c.toggleExpanded("b2")
        assertEquals(setOf("b1", "b2"), c.expandedIds.value)
        c.toggleExpanded("b1")
        assertEquals(setOf("b2"), c.expandedIds.value)
    }

    @Test
    fun expansion_is_independent_of_the_selection() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(scope = backgroundScope)
        c.toggleExpanded("b1")
        c.enterSelection("B")
        assertEquals(setOf("b1"), c.expandedIds.value)
        assertEquals(setOf("B"), c.selection.value)
        c.clearSelection()
        assertEquals(setOf("b1"), c.expandedIds.value)
    }

    /** L1a: the filter labels come from a suspending service call, so the constructor cannot read
     *  them; they, the index clamp and the first row load all land on [scope], in that order. */
    @Test fun filter_labels_load_on_the_scope_before_the_clamped_first_row_load() = runTest {
        val service = FakeService() // 3 labels: indices 0..2
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val c = controller(service, scope, initialFilterIndex = 99)

        assertEquals(emptyList(), c.filterLabels.value)
        assertTrue(c.loading.value)
        assertEquals(emptyList(), service.loadCalls)

        scope.testScheduler.advanceUntilIdle()

        assertEquals(service.currentLabels, c.filterLabels.value)
        assertEquals(2, c.selectedFilterIndex.value)
        assertEquals(listOf(2), service.loadCalls.map { it.filterIndex })
        assertFalse(c.loading.value)
    }

    /** A throwing loadRows still propagates to the scope's handler, but must not leave the spinner on forever. */
    @Test fun loading_is_reset_when_loadRows_throws() = runTest {
        val service = FakeService(rowsToReturn = { _, _, _, _ -> throw IllegalStateException("boom") })
        val failures = mutableListOf<Throwable>()
        val scope = CoroutineScope(
            StandardTestDispatcher(testScheduler) + CoroutineExceptionHandler { _, e -> failures.add(e) },
        )
        val c = controller(service, scope)
        assertTrue(c.loading.value)

        testScheduler.advanceUntilIdle()

        assertFalse(c.loading.value)
        assertEquals(listOf("boom"), failures.map { it.message })
    }
}
