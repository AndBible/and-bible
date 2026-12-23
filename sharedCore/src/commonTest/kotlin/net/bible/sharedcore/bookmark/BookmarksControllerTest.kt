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

        override suspend fun filterLabels(): List<BookmarkFilterLabel> = currentLabels
        /** A load started while this is set waits for it, and then returns what it read before waiting. */
        var loadGate: CompletableDeferred<Unit>? = null

        /** What is stored, whatever the filter and search show. */
        var existing: Set<String> = setOf("A", "B", "C")

        override suspend fun loadRows(filterIndex: Int, sort: BookmarkSortMode, search: String?, showNotes: Boolean): List<BookmarkRow> {
            loadCalls.add(LoadCall(filterIndex, sort, search, showNotes))
            val rows = rowsToReturn(filterIndex, sort, search, showNotes)
            loadGate?.await()
            return rows
        }
        override suspend fun existingIds(ids: Set<String>): Set<String> = ids intersect existing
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

    @Test fun refresh_keepSelection_drops_only_the_rows_that_went_away() = runTest(UnconfinedTestDispatcher()) {
        var stored = listOf(row("A"), row("B"), row("C"))
        val service = FakeService(rowsToReturn = { _, _, search, _ -> stored.filter { search == null || it.id != "C" } })
        val c = controller(service, backgroundScope)
        listOf("A", "B", "C").forEach { c.enterSelection(it) }
        c.setSearch("x")
        assertEquals(setOf("A", "B", "C"), c.selection.value, "a row the search hides stays selected")

        stored = listOf(row("A"), row("C"))
        service.existing = setOf("A", "C")
        c.refresh(keepSelection = true)

        assertEquals(setOf("A", "C"), c.selection.value, "B is gone, C is only hidden")
        c.setSearch("")
        assertEquals(setOf("A", "C"), c.selection.value)
    }

    @Test fun refresh_keepSelection_over_an_unpublished_filter_keeps_the_rows_it_only_hides() = runTest(UnconfinedTestDispatcher()) {
        val service = FakeService(rowsToReturn = { filter, _, _, _ -> if (filter == 0) listOf(row("A"), row("B")) else listOf(row("A")) })
        val c = controller(service, backgroundScope)
        listOf("A", "B").forEach { c.enterSelection(it) }
        val gate = CompletableDeferred<Unit>()
        service.loadGate = gate
        c.setFilter(2)

        c.refresh(keepSelection = true)
        gate.complete(Unit)

        assertEquals(listOf("A"), c.rows.value.map { it.id })
        assertEquals(setOf("A", "B"), c.selection.value)
    }

    @Test fun refresh_keepSelection_superseded_by_another_load_still_drops_the_deleted_row() = runTest(UnconfinedTestDispatcher()) {
        var stored = listOf(row("A"), row("B"))
        val service = FakeService(rowsToReturn = { _, _, _, _ -> stored })
        val c = controller(service, backgroundScope)
        listOf("A", "B").forEach { c.enterSelection(it) }
        stored = listOf(row("A"))
        service.existing = setOf("A")
        val gate = CompletableDeferred<Unit>()
        service.loadGate = gate
        c.refresh(keepSelection = true)

        c.setSearch("x")
        gate.complete(Unit)

        assertEquals(setOf("A"), c.selection.value)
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
        c.enterSelection("b2")
        assertEquals(setOf("b1"), c.expandedIds.value)
        assertEquals(setOf("b2"), c.selection.value)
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
