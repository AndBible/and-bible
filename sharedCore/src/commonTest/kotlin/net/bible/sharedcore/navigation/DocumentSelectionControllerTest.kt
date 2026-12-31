/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */
package net.bible.sharedcore.navigation

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DocumentSelectionControllerTest {
    private val en = LangOption("en", "English", "en")
    private val fi = LangOption("fi", "Finnish", "fi")
    private fun row(
        id: String, cat: DocCategory, lang: LangOption = en,
        status: DocInstallStatus = DocInstallStatus.NOT_INSTALLED, recommended: Boolean = false, abbr: String = id,
    ) = DocRow(id, "osis-$id", abbr, "name $id", lang, "repo", cat, status, 0, recommended, false, false, false, false, null)

    // Mirrors DocumentSelectionGoldenTest.kt:46-50's StrongsGreek fixture: docId/osisId
    // "StrongsGreek", abbreviation "Strong" -- a row where the two genuinely differ, which is
    // what makes it able to fail the osisId-search regression below (a fixture whose abbreviation
    // equals its osisId cannot). Built literally rather than through row(), whose default
    // name = "name $id" would itself contain "StrongsGreek" and mask the defect.
    private fun strongsGreekRow() = DocRow(
        docId = "StrongsGreek", osisId = "StrongsGreek", abbreviation = "Strong",
        name = "Strong's Greek Dictionary", language = LangOption("grc", "Greek", "grc"),
        repository = "CrossWire", category = DocCategory.DICTIONARY,
        installStatus = DocInstallStatus.UPGRADE_AVAILABLE, percentDone = 0, recommended = false,
        badWarn = false, locked = false, enciphered = false, canDelete = true, installSizeMb = 1.1,
    )

    private fun controller(
        onConfirmDownload: (String) -> Unit = {},
        onConfirmDelete: () -> Unit = {},
        onConfirmDeleteIndex: (String) -> Unit = {},
    ) = DocumentSelectionController(
        langComparator = compareBy { it.displayName },
        onSelect = {}, onDelete = {}, onAbout = {}, onUnlock = {}, onStickyLanguage = {},
        onConfirmDownload = onConfirmDownload, onConfirmDelete = onConfirmDelete,
        onConfirmDeleteIndex = onConfirmDeleteIndex,
    )

    @Test fun starts_loading_empty() {
        val c = controller()
        assertTrue(c.loading.value)
        assertTrue(c.displayed.value.isEmpty())
    }

    @Test fun setDocuments_clears_loading_and_builds_language_list_deduped_sorted() {
        val c = controller()
        // two rows that group to the same key must appear once; languages sorted by comparator
        val enAlt = LangOption("eng", "English", "en")
        c.setDocuments(listOf(row("a", DocCategory.BIBLE, en), row("b", DocCategory.BIBLE, fi), row("c", DocCategory.BIBLE, enAlt)))
        assertFalse(c.loading.value)
        assertEquals(listOf("English", "Finnish"), c.languages.value.map { it.displayName })
    }

    @Test fun type_filter_all_excludes_addons() {
        val c = controller()
        c.setDocuments(listOf(row("a", DocCategory.BIBLE), row("x", DocCategory.AND_BIBLE)))
        c.setTypeFilter(DocTypeFilter.ALL)
        assertEquals(listOf("a"), c.displayed.value.map { it.docId })
    }

    @Test fun type_filter_bible_only() {
        val c = controller()
        c.setDocuments(listOf(row("a", DocCategory.BIBLE), row("b", DocCategory.COMMENTARY)))
        c.setTypeFilter(DocTypeFilter.BIBLE)
        assertEquals(listOf("a"), c.displayed.value.map { it.docId })
    }

    @Test fun language_filter_matches_grouping_key_and_always_keeps_andbible() {
        val c = controller()
        val rows = listOf(row("a", DocCategory.BIBLE, en), row("b", DocCategory.BIBLE, fi), row("x", DocCategory.AND_BIBLE, fi))
        c.setDocuments(rows)
        // Case 1: type=ALL removes AND_BIBLE entirely, so the "always keep AND_BIBLE" language
        // clause never gets a chance to save row "x". With language=en, "b" (fi) is also filtered out.
        c.setTypeFilter(DocTypeFilter.ALL)
        c.setLanguage(en)
        assertEquals(listOf("a"), c.displayed.value.map { it.docId }) // fi filtered out, addon removed by ALL filter

        // Case 2: exercise the language rule's "always keep AND_BIBLE" clause with a type filter that
        // INCLUDES addons (ADDON). Even with a non-matching language (en) the fi AND_BIBLE row survives.
        c.setTypeFilter(DocTypeFilter.ADDON)
        c.setLanguage(en)
        assertEquals(listOf("x"), c.displayed.value.map { it.docId })
    }

    // Round 17e-2: the query now filters IN the controller, over the same four fields the FTS
    // table indexed (abbreviation, name, language display name, repository) — see
    // matchesDocumentQuery. Replaces search_below_3_chars_is_ignored (the 3-char minimum is gone)
    // and search_results_intersect_by_osisId (setDocuments no longer takes a searchIds set).
    @Test fun the_query_filters_on_abbreviation_name_language_and_repository_from_one_character() {
        val c = arrangingController()
        c.setDocuments(listOf(
            row("KJV", DocCategory.BIBLE).copy(name = "King James Version", repository = "CrossWire"),
            row("FinPR", DocCategory.BIBLE, lang = fi).copy(name = "Raamattu 1938", repository = "eBible"),
        ))
        c.setQuery("kj")
        assertEquals(listOf("KJV"), c.displayed.value.map { it.docId })
        // "Raamattu 1938" shares no word with "Finnish" — this can only match via the language
        // field (fi's displayName), genuinely isolating that language IS a searched field.
        c.setQuery("finnish")
        assertEquals(listOf("FinPR"), c.displayed.value.map { it.docId })
        c.setQuery("ebible")
        assertEquals(listOf("FinPR"), c.displayed.value.map { it.docId })
        c.setQuery("")
        assertEquals(2, c.displayed.value.size)
    }

    // F56(a): download://?initials=StrongsGreek (SwordContentFacade.kt) supplies only the osisId,
    // which `computeDisplayedDocuments` dropped when it replaced the @Fts4 DocumentSearch table --
    // that table indexed FIVE fields, osisId first, and the port only carried over four.
    @Test
    fun `a document is findable by its osisId which is what a download deep link supplies`() {
        val rows = listOf(strongsGreekRow())
        val shown = computeDisplayedDocuments(
            all = rows, lang = null, type = DocTypeFilter.ALL, query = "StrongsGreek",
        )
        assertEquals(
            1, shown.size,
            "download://?initials=StrongsGreek supplies the osisId and nothing else; the FTS table " +
                "this replaced indexed it first of five fields",
        )
    }

    // F56(b): decided with the maintainer, not a regression -- a present search overrides the
    // persisted category filter, because a targeted deep-link search has no way to know or change
    // a filter set in another session.
    @Test
    fun `a search overrides the persisted category filter`() {
        val rows = listOf(strongsGreekRow()) // a DICTIONARY row
        val shown = computeDisplayedDocuments(
            all = rows, lang = null, type = DocTypeFilter.BIBLE, query = "StrongsGreek",
        )
        assertEquals(
            1, shown.size,
            "a targeted search must not be narrowed by a category filter the user set in another " +
                "session -- the deep link has no way to know or change it",
        )
    }

    // ---- F72 (fix batch 3 §2.2.1): the chip shows what the search actually applies --------------

    @Test fun a_live_query_shows_the_chip_as_all_and_keeps_the_persisted_filter() {
        val c = controller()
        c.setDocuments(listOf(row("kjv", DocCategory.BIBLE), row("mhc", DocCategory.COMMENTARY)))
        c.setTypeFilter(DocTypeFilter.BIBLE)
        assertEquals(DocTypeFilter.BIBLE, c.shownTypeFilter.value, "sanity: no query shows the persisted filter")

        c.setQuery("repo")
        assertEquals(DocTypeFilter.ALL, c.shownTypeFilter.value, "F72: a search ignores the filter, so the chip must say All")
        assertEquals(listOf("kjv", "mhc"), c.displayed.value.map { it.docId }, "F56(b): the search still bypasses the persisted filter")
        assertEquals(DocTypeFilter.BIBLE, c.selectedTypeFilter.value, "the persisted filter is untouched")
    }

    @Test fun picking_a_type_during_a_search_narrows_the_search_without_persisting() {
        val c = controller()
        c.setDocuments(listOf(row("kjv", DocCategory.BIBLE), row("mhc", DocCategory.COMMENTARY)))
        c.setQuery("repo")

        assertFalse(c.pickTypeFilter(DocTypeFilter.COMMENTARY), "a pick during a search must not be persisted")
        assertEquals(DocTypeFilter.COMMENTARY, c.shownTypeFilter.value)
        assertEquals(listOf("mhc"), c.displayed.value.map { it.docId })
        assertEquals(DocTypeFilter.ALL, c.selectedTypeFilter.value, "the persisted filter is untouched")
    }

    @Test fun clearingTheQueryDropsTheTransientFilter() {
        val c = controller()
        c.setDocuments(listOf(row("kjv", DocCategory.BIBLE), row("mhc", DocCategory.COMMENTARY)))
        c.setTypeFilter(DocTypeFilter.BIBLE)
        c.setQuery("repo")
        c.pickTypeFilter(DocTypeFilter.COMMENTARY)

        c.setQuery("")
        assertEquals(DocTypeFilter.BIBLE, c.shownTypeFilter.value, "back to the persisted filter")
        assertEquals(listOf("kjv"), c.displayed.value.map { it.docId })
        c.setQuery("repo")
        assertEquals(DocTypeFilter.ALL, c.shownTypeFilter.value, "a new search starts unfiltered again")
    }

    @Test fun picking_a_type_without_a_query_persists_and_applies_it() {
        val c = controller()
        c.setDocuments(listOf(row("kjv", DocCategory.BIBLE), row("mhc", DocCategory.COMMENTARY)))
        assertTrue(c.pickTypeFilter(DocTypeFilter.BIBLE))
        assertEquals(DocTypeFilter.BIBLE, c.selectedTypeFilter.value)
        assertEquals(DocTypeFilter.BIBLE, c.shownTypeFilter.value)
        assertEquals(listOf("kjv"), c.displayed.value.map { it.docId })
    }

    @Test fun sort_puts_being_installed_first_then_not_installed_then_category_then_abbr() {
        val c = controller()
        val rows = listOf(
            row("z", DocCategory.COMMENTARY, status = DocInstallStatus.INSTALLED, abbr = "z"),
            row("a", DocCategory.BIBLE, status = DocInstallStatus.NOT_INSTALLED, abbr = "a"),
            row("d", DocCategory.BIBLE, status = DocInstallStatus.BEING_INSTALLED, abbr = "d"),
        )
        c.setDocuments(rows)
        c.setTypeFilter(DocTypeFilter.ALL)
        // Classic-faithful order (DocumentSelectionBase sort key 2 = `getDocumentByInitials(...) == null`,
        // false < true): BEING_INSTALLED first (d), then among the "else" tier INSTALLED (z, false)
        // sorts before NOT_INSTALLED (a, true). So the expected order is d, z, a.
        assertEquals(listOf("d", "z", "a"), c.displayed.value.map { it.docId })
    }

    @Test fun selection_toggle_and_autoexit_on_refilter() {
        val c = controller()
        c.setDocuments(listOf(row("a", DocCategory.BIBLE)))
        c.enterSelection(); c.toggle("a")
        assertTrue(c.selectionMode.value); assertEquals(setOf("a"), c.selectedIds.value)
        c.setTypeFilter(DocTypeFilter.COMMENTARY) // list changes -> exit selection
        assertFalse(c.selectionMode.value); assertTrue(c.selectedIds.value.isEmpty())
    }

    @Test fun a_reload_keeps_the_selection_of_documents_that_still_exist() {
        val c = controller()
        c.setDocuments(listOf(row("a", DocCategory.BIBLE), row("b", DocCategory.BIBLE), row("c", DocCategory.BIBLE)))
        c.enterSelection(); c.toggle("a"); c.toggle("b")

        c.setDocuments(listOf(row("b", DocCategory.BIBLE), row("c", DocCategory.BIBLE), row("d", DocCategory.BIBLE)))
        assertTrue(c.selectionMode.value, "the next tap must select, not start a download")
        assertEquals(setOf("b"), c.selectedIds.value)

        c.setDocuments(listOf(row("d", DocCategory.BIBLE)))
        assertFalse(c.selectionMode.value, "nothing selected is left")
        assertEquals(emptySet(), c.selectedIds.value)
    }

    @Test fun a_reload_does_not_leave_a_hidden_document_selected() {
        val c = controller()
        c.setDocuments(listOf(row("a", DocCategory.BIBLE, en), row("b", DocCategory.BIBLE, en)))
        c.setLanguage(en)
        c.enterSelection(); c.toggle("a"); c.toggle("b")
        c.setDocuments(listOf(row("a", DocCategory.BIBLE, fi), row("b", DocCategory.BIBLE, en)))
        assertEquals(setOf("b"), c.selectedIds.value)
    }

    @Test fun the_initial_language_keeps_the_selection_it_shows() {
        val c = controller()
        c.setDocuments(listOf(row("a", DocCategory.BIBLE, fi), row("b", DocCategory.BIBLE, en)))
        c.enterSelection(); c.toggle("a"); c.toggle("b")
        c.setInitialLanguage(en)
        assertEquals(setOf("b"), c.selectedIds.value)
        c.setLanguage(en)
        assertFalse(c.selectionMode.value, "a language the user picks ends the selection")
    }

    @Test fun a_confirmed_delete_and_an_unlock_end_the_selection() {
        val c = controller()
        c.setDocuments(listOf(row("a", DocCategory.BIBLE), row("b", DocCategory.BIBLE)))
        c.enterSelection(); c.toggle("a")
        c.requestDeleteConfirm("Delete?")
        c.confirmDialog()
        assertFalse(c.selectionMode.value); assertEquals(emptySet(), c.selectedIds.value)

        c.enterSelection(); c.toggle("b")
        c.unlock()
        assertFalse(c.selectionMode.value); assertEquals(emptySet(), c.selectedIds.value)
    }

    @Test fun setLanguage_reports_sticky() {
        var sticky: LangOption? = null
        val c = DocumentSelectionController(
            langComparator = compareBy { it.displayName },
            onSelect = {}, onDelete = {}, onAbout = {}, onUnlock = {}, onStickyLanguage = { sticky = it },
        )
        c.setDocuments(listOf(row("a", DocCategory.BIBLE, fi)))
        c.setLanguage(fi)
        assertEquals(fi, sticky)
    }

    @Test fun select_delete_about_forward_to_seams() {
        var selected: String? = null; var deleted: Set<String>? = null
        val c = DocumentSelectionController(
            langComparator = compareBy { it.displayName },
            onSelect = { selected = it }, onDelete = { deleted = it }, onAbout = {}, onUnlock = {}, onStickyLanguage = {},
        )
        c.setDocuments(listOf(row("a", DocCategory.BIBLE)))
        c.select("a"); assertEquals("a", selected)
        c.enterSelection(); c.toggle("a"); c.delete(); assertEquals(setOf("a"), deleted)
    }

    // ─── Task 16: the confirm/error dialog slot ───────────────────────────────────────────────

    @Test fun requestDownloadConfirm_shows_the_message_and_confirm_runs_the_action_once_and_clears() {
        var confirmed = mutableListOf<String>()
        val c = controller(onConfirmDownload = { confirmed.add(it) })
        c.requestDownloadConfirm("KJV", "Download KJV")
        assertEquals(DocumentSelectionDialog.ConfirmDownload("Download KJV"), c.dialog.value)

        c.confirmDialog()
        assertEquals(listOf("KJV"), confirmed)
        assertEquals(DocumentSelectionDialog.None, c.dialog.value)

        // A second confirmDialog() call (state is already None) must be a no-op, not a second run.
        c.confirmDialog()
        assertEquals(listOf("KJV"), confirmed)
    }

    @Test fun requestDownloadConfirm_dismiss_clears_without_running_the_action() {
        var confirmed = 0
        val c = controller(onConfirmDownload = { confirmed++ })
        c.requestDownloadConfirm("KJV", "Download KJV")
        c.dismissDialog()
        assertEquals(0, confirmed)
        assertEquals(DocumentSelectionDialog.None, c.dialog.value)
    }

    @Test fun requestDeleteConfirm_shows_the_message_and_confirm_runs_the_action_once_and_clears() {
        var confirmedCount = 0
        val c = controller(onConfirmDelete = { confirmedCount++ })
        c.requestDeleteConfirm("Delete these documents?\n\nKJV\nFinPR")
        assertEquals(DocumentSelectionDialog.ConfirmDelete("Delete these documents?\n\nKJV\nFinPR"), c.dialog.value)

        c.confirmDialog()
        assertEquals(1, confirmedCount)
        assertEquals(DocumentSelectionDialog.None, c.dialog.value)

        c.confirmDialog() // no-op: already None
        assertEquals(1, confirmedCount)
    }

    @Test fun requestDeleteConfirm_dismiss_clears_without_running_the_action() {
        var confirmedCount = 0
        val c = controller(onConfirmDelete = { confirmedCount++ })
        c.requestDeleteConfirm("Delete KJV?")
        c.dismissDialog()
        assertEquals(0, confirmedCount)
        assertEquals(DocumentSelectionDialog.None, c.dialog.value)
    }

    @Test fun showErrors_shows_title_and_message_and_dismiss_clears() {
        val c = controller()
        c.showErrors("Download errors", "boom")
        assertEquals(DocumentSelectionDialog.Errors("Download errors", "boom"), c.dialog.value)
        c.dismissDialog()
        assertEquals(DocumentSelectionDialog.None, c.dialog.value)
    }

    // ─── Task 23: askProceed (classic askIfWantToProceed's yes/don't-ask-again/cancel), the
    // AiPromptsController.chooseImportMode CompletableDeferred shape ──────────────────────────────

    @Test fun askProceed_publishesTheQuestion_thenResolvesWithTheConfirmedAnswer() = runTest {
        val c = controller()
        val answer = async { c.askProceed() }
        yield()
        assertEquals(DocumentSelectionDialog.ProceedWithDownload, c.dialog.value)
        c.confirmProceed(ProceedAnswer.YES)
        assertEquals(ProceedAnswer.YES, answer.await())
        assertEquals(DocumentSelectionDialog.None, c.dialog.value)
    }

    @Test fun askProceed_resolvesDontAskAgainToo() = runTest {
        val c = controller()
        val answer = async { c.askProceed() }
        yield()
        c.confirmProceed(ProceedAnswer.DONT_ASK_AGAIN)
        assertEquals(ProceedAnswer.DONT_ASK_AGAIN, answer.await())
    }

    // Issue #4335: the "don't ask again" write happens on the tap, while the question is still showing and before
    // the asker resumes, so a crash while the dialog is removed cannot lose it. YES and cancel never write.
    @Test fun askProceed_dontAskAgain_persistsOnTheTapBeforeDismissal() = runTest {
        val c = controller()
        val events = mutableListOf<String>()
        val answer = async { c.askProceed(onDontAskAgain = { events += "saved while ${c.dialog.value}" }) }
        yield()
        c.confirmProceed(ProceedAnswer.DONT_ASK_AGAIN)
        assertEquals(listOf("saved while ${DocumentSelectionDialog.ProceedWithDownload}"), events)
        assertEquals(ProceedAnswer.DONT_ASK_AGAIN, answer.await())
    }

    @Test fun askProceed_yesOrCancel_doNotPersist() = runTest {
        val c = controller()
        var saves = 0
        val yes = async { c.askProceed(onDontAskAgain = { saves++ }) }
        yield()
        c.confirmProceed(ProceedAnswer.YES)
        assertEquals(ProceedAnswer.YES, yes.await())
        val cancel = async { c.askProceed(onDontAskAgain = { saves++ }) }
        yield()
        c.dismissProceed()
        assertNull(cancel.await())
        c.confirmProceed(ProceedAnswer.DONT_ASK_AGAIN) // stray answer after the question closed
        assertEquals(0, saves)
    }

    // A failing "don't ask again" write is logged and the answer still goes through (only unsaved); a cancellation
    // or an Error is not swallowed, but the question is still finished first so its asker never hangs.
    @Test fun askProceed_failingWrite_isNotFatalAndStillAnswers() = runTest {
        val c = controller()
        val answer = async { c.askProceed(onDontAskAgain = { throw IllegalStateException("disk full") }) }
        yield()
        c.confirmProceed(ProceedAnswer.DONT_ASK_AGAIN)
        assertEquals(DocumentSelectionDialog.None, c.dialog.value)
        assertEquals(ProceedAnswer.DONT_ASK_AGAIN, answer.await())
    }

    @Test fun askProceed_cancellationOrErrorInWrite_propagatesAfterAnswering() = runTest {
        val c = controller()
        for (failure in listOf<Throwable>(kotlinx.coroutines.CancellationException("cancelled"), AssertionError("bug"))) {
            val answer = async { c.askProceed(onDontAskAgain = { throw failure }) }
            yield()
            val thrown = assertFailsWith<Throwable> { c.confirmProceed(ProceedAnswer.DONT_ASK_AGAIN) }
            assertSame(failure, thrown)
            assertEquals(DocumentSelectionDialog.None, c.dialog.value)
            assertEquals(ProceedAnswer.DONT_ASK_AGAIN, answer.await())
        }
    }

    @Test fun askProceed_dismiss_resolvesNull() = runTest {
        val c = controller()
        val answer = async { c.askProceed() }
        yield()
        c.dismissProceed()
        assertNull(answer.await())
        assertEquals(DocumentSelectionDialog.None, c.dialog.value)
    }

    // Same no-op guard every other confirm/choose function in this batch uses -- a stray second
    // answer (e.g. a double-tap racing the dialog's own onSelect+onDismiss) must not complete an
    // already-completed (or absent) deferred.
    @Test fun confirmProceed_whenNotShowing_isANoOp() = runTest {
        val c = controller()
        c.confirmProceed(ProceedAnswer.YES)
        assertEquals(DocumentSelectionDialog.None, c.dialog.value)
    }

    @Test fun dismissProceed_whenNotShowing_isANoOp() = runTest {
        val c = controller()
        c.dismissProceed()
        assertEquals(DocumentSelectionDialog.None, c.dialog.value)
    }

    // A second askProceed() call while the first is still in flight must not leave the first
    // caller's await() hanging forever -- it is completed with null first, same as a dismiss.
    @Test fun askProceed_calledAgainWhileInFlight_completesThePreviousCallWithNull() = runTest {
        val c = controller()
        val first = async { c.askProceed() }
        yield()
        val second = async { c.askProceed() }
        yield()
        assertNull(first.await())
        assertEquals(DocumentSelectionDialog.ProceedWithDownload, c.dialog.value)
        c.confirmProceed(ProceedAnswer.YES)
        assertEquals(ProceedAnswer.YES, second.await())
    }

    // The caller (the Download arm's LaunchedEffect) can be cancelled while the question is still
    // up -- e.g. the destination is disposed mid-question. CompletableDeferred.await() throws
    // CancellationException there, which askProceed's `finally` must still see, so the dialog state
    // does not outlive a question nobody is going to answer any more.
    @Test fun askProceed_callerCancelled_clearsDialogState() = runTest {
        val c = controller()
        val job = launch { c.askProceed() }
        yield()
        assertEquals(DocumentSelectionDialog.ProceedWithDownload, c.dialog.value)
        job.cancel()
        job.join()
        assertEquals(DocumentSelectionDialog.None, c.dialog.value)
    }

    @Test fun showBooksNotDownloaded_setsDialogState_dismissClears() {
        val c = controller()
        c.showBooksNotDownloaded("KJV<br>ESV")
        assertEquals(DocumentSelectionDialog.BooksNotDownloaded("KJV<br>ESV"), c.dialog.value)
        c.dismissDialog()
        assertEquals(DocumentSelectionDialog.None, c.dialog.value)
    }

    @Test fun showBooksNotDownloaded_confirmDialogClearsToo() {
        val c = controller()
        c.showBooksNotDownloaded("KJV")
        c.confirmDialog()
        assertEquals(DocumentSelectionDialog.None, c.dialog.value)
    }

    // ─── D8-3: delete-index asks one document at a time (a stacked-dialogs regression fix) ────

    @Test fun deleteIndex_asks_one_document_at_a_time_confirm_advances_through_the_whole_selection() {
        val confirmedIds = mutableListOf<String>()
        val c = controller(onConfirmDeleteIndex = { confirmedIds.add(it) })
        c.setDocuments(listOf(row("a", DocCategory.BIBLE), row("b", DocCategory.BIBLE), row("c", DocCategory.BIBLE)))
        c.enterSelection(); c.toggle("a"); c.toggle("b"); c.toggle("c")

        c.deleteIndex()
        assertEquals(DocumentSelectionDialog.ConfirmDeleteIndex("name a"), c.dialog.value, "only doc 1 is shown")

        c.confirmDialog()
        assertEquals(listOf("a"), confirmedIds, "doc 1 deleted")
        assertEquals(DocumentSelectionDialog.ConfirmDeleteIndex("name b"), c.dialog.value, "doc 2 shown, never two pending")

        c.dismissDialog() // Cancel: skip doc 2 only
        assertEquals(listOf("a"), confirmedIds, "doc 2 NOT deleted")
        assertEquals(DocumentSelectionDialog.ConfirmDeleteIndex("name c"), c.dialog.value, "doc 3 shown")

        c.confirmDialog()
        assertEquals(listOf("a", "c"), confirmedIds, "doc 3 deleted")
        assertEquals(DocumentSelectionDialog.None, c.dialog.value, "queue drained")
    }

    @Test fun deleteIndex_with_one_document_shows_it_and_clears_on_confirm() {
        val confirmedIds = mutableListOf<String>()
        val c = controller(onConfirmDeleteIndex = { confirmedIds.add(it) })
        c.setDocuments(listOf(row("a", DocCategory.BIBLE)))
        c.enterSelection(); c.toggle("a")
        c.deleteIndex()
        assertEquals(DocumentSelectionDialog.ConfirmDeleteIndex("name a"), c.dialog.value)
        c.confirmDialog()
        assertEquals(listOf("a"), confirmedIds)
        assertEquals(DocumentSelectionDialog.None, c.dialog.value)
    }

    @Test fun error_show_dismiss() {
        val c = controller()
        c.showError(); assertEquals(ChooserError.FAILED, c.error.value)
        c.dismissError(); assertNull(c.error.value)
    }

    /**
     * Updated 2026-08-14 (Round 6 download-row fix): this test used to pin the exact defect being
     * fixed here — a progress tick re-sorted the displayed list and floated BEING_INSTALLED to the
     * top, moving the row out from under the user. updateDownloadStatus now updates the row IN
     * PLACE and leaves sorting to the four compositional triggers (setDocuments/setLanguage/
     * setTypeFilter/setQuery). See download_progress_keeps_the_row_at_its_index and
     * download_progress_does_not_clear_an_active_selection below for the dedicated coverage.
     */
    @Test fun updateDownloadStatus_does_not_float_and_preserves_selection() {
        val c = controller()
        c.setDocuments(listOf(row("a", DocCategory.BIBLE, abbr = "a"), row("b", DocCategory.BIBLE, abbr = "b")))
        c.setTypeFilter(DocTypeFilter.ALL)
        assertEquals(listOf("a", "b"), c.displayed.value.map { it.docId })
        // Enter selection and select "a" — a progress tick must NOT wipe this.
        c.enterSelection(); c.toggle("a")
        assertTrue(c.selectionMode.value); assertEquals(setOf("a"), c.selectedIds.value)

        // A progress update on the OTHER row -> it becomes BEING_INSTALLED but stays at its index.
        c.updateDownloadStatus("b", DocInstallStatus.BEING_INSTALLED, 30, canDelete = false, installed = false)

        assertEquals(listOf("a", "b"), c.displayed.value.map { it.docId }) // no re-sort, no float
        val bRow = c.displayed.value.first { it.docId == "b" }
        assertEquals(DocInstallStatus.BEING_INSTALLED, bRow.installStatus)
        assertEquals(30, bRow.percentDone)
        // Selection preserved.
        assertTrue(c.selectionMode.value); assertEquals(setOf("a"), c.selectedIds.value)
    }

    @Test fun updateDownloadStatus_noop_when_unchanged() {
        val c = controller()
        c.setDocuments(listOf(row("a", DocCategory.BIBLE), row("b", DocCategory.BIBLE)))
        c.setTypeFilter(DocTypeFilter.ALL)
        c.updateDownloadStatus("a", DocInstallStatus.BEING_INSTALLED, 40, canDelete = false, installed = false)
        val before = c.displayed.value
        // Same status+percent -> no change, same list instance (early return).
        c.updateDownloadStatus("a", DocInstallStatus.BEING_INSTALLED, 40, canDelete = false, installed = false)
        assertTrue(before === c.displayed.value)
        // Unknown docId -> no change.
        c.updateDownloadStatus("does-not-exist", DocInstallStatus.INSTALLED, 100, canDelete = false, installed = true)
        assertTrue(before === c.displayed.value)
    }

/**
     * A completed download has to publish the row's NEW deletability. DocRow.canDelete is derived
     * from the Book's installedDocument, which the host can only resolve when it builds the row —
     * so a document that finished installing while the Download screen stayed open kept
     * canDelete=false and long-pressing it offered no delete action until the user left the screen
     * and came back. The in-place update path now carries the flag.
     */
    @Test fun updateDownloadStatus_applies_a_changed_canDelete() {
        val c = controller()
        c.setDocuments(listOf(row("a", DocCategory.BIBLE), row("b", DocCategory.BIBLE)))
        c.setTypeFilter(DocTypeFilter.ALL)
        assertFalse(c.displayed.value.first { it.docId == "a" }.canDelete)
        assertFalse(anySelectedDeletable(c.displayed.value, setOf("a")))

        c.updateDownloadStatus("a", DocInstallStatus.INSTALLED, 100, canDelete = true, installed = true)

        assertTrue(c.displayed.value.first { it.docId == "a" }.canDelete)
        assertTrue(c.documents.value.first { it.docId == "a" }.canDelete)
        // anySelectedDeletable is what drives the delete action's visibility, so assert through it.
        assertTrue(anySelectedDeletable(c.displayed.value, setOf("a")))
    }

    /**
     * The status and percentage a completed install reports can equal what the row already shows
     * (the host refreshes a row directly on download start AND observes the download events), so
     * canDelete must be part of the equality short-circuit — otherwise the one update that matters
     * is exactly the one it swallows. The short-circuit's own purpose survives: a tick that changes
     * nothing at all still publishes no new list, so it can never reorder or re-scroll the list.
     */
    @Test fun updateDownloadStatus_applies_canDelete_even_when_status_and_progress_are_unchanged() {
        val c = controller()
        c.setDocuments(listOf(row("a", DocCategory.BIBLE, status = DocInstallStatus.INSTALLED)))
        assertFalse(c.displayed.value.single().canDelete)

        c.updateDownloadStatus("a", DocInstallStatus.INSTALLED, 0, canDelete = true, installed = true)
        assertTrue(c.displayed.value.single().canDelete)

        val before = c.displayed.value
        c.updateDownloadStatus("a", DocInstallStatus.INSTALLED, 0, canDelete = true, installed = true)
        assertTrue(before === c.displayed.value)
    }

    @Test fun updateDownloadStatus_applies_installed_even_when_nothing_else_changed() {
        val c = controller()
        c.setDocuments(listOf(row("a", DocCategory.BIBLE, status = DocInstallStatus.INSTALLED)))
        c.updateDownloadStatus("a", DocInstallStatus.INSTALLED, 0, canDelete = false, installed = true)
        assertTrue(c.displayed.value.single().installed)
        assertTrue(c.documents.value.single().installed)
        c.updateDownloadStatus("a", DocInstallStatus.INSTALLED, 0, canDelete = false, installed = false)
        assertFalse(c.displayed.value.single().installed)
    }

    /**
     * Classic parity: a download must not move the row. computeDisplayed floats BEING_INSTALLED
     * to the top, so re-sorting on a progress tick made the row jump — the reported defect.
     */
    @Test fun download_progress_keeps_the_row_at_its_index() {
        val c = controller()
        // Sorted by abbreviation within the same status/category, so ids a..e are indexes 0..4.
        c.setDocuments(
            listOf(
                row("a", DocCategory.BIBLE), row("b", DocCategory.BIBLE), row("c", DocCategory.BIBLE),
                row("d", DocCategory.BIBLE), row("e", DocCategory.BIBLE),
            ),
        )
        assertEquals(2, c.displayed.value.indexOfFirst { it.docId == "c" })

        c.updateDownloadStatus("c", DocInstallStatus.BEING_INSTALLED, 0, canDelete = false, installed = false)
        assertEquals(2, c.displayed.value.indexOfFirst { it.docId == "c" })
        c.updateDownloadStatus("c", DocInstallStatus.BEING_INSTALLED, 45, canDelete = false, installed = false)
        assertEquals(2, c.displayed.value.indexOfFirst { it.docId == "c" })
        assertEquals(45, c.displayed.value[2].percentDone)
        c.updateDownloadStatus("c", DocInstallStatus.INSTALLED, 100, canDelete = false, installed = true)
        assertEquals(2, c.displayed.value.indexOfFirst { it.docId == "c" })
        assertEquals(DocInstallStatus.INSTALLED, c.displayed.value[2].installStatus)
    }

    @Test fun download_progress_leaves_result_count_alone() {
        val c = controller()
        c.setDocuments(listOf(row("a", DocCategory.BIBLE), row("b", DocCategory.BIBLE)))
        assertEquals(2, c.resultCount.value)
        c.updateDownloadStatus("a", DocInstallStatus.BEING_INSTALLED, 10, canDelete = false, installed = false)
        assertEquals(2, c.resultCount.value)
    }

    @Test fun download_progress_for_a_filtered_out_row_updates_documents_only() {
        val c = controller()
        c.setDocuments(listOf(row("a", DocCategory.BIBLE), row("b", DocCategory.COMMENTARY)))
        c.setTypeFilter(DocTypeFilter.BIBLE)
        assertEquals(listOf("a"), c.displayed.value.map { it.docId })

        c.updateDownloadStatus("b", DocInstallStatus.BEING_INSTALLED, 30, canDelete = false, installed = false)

        assertEquals(listOf("a"), c.displayed.value.map { it.docId })
        assertEquals(
            DocInstallStatus.BEING_INSTALLED,
            c.documents.value.first { it.docId == "b" }.installStatus,
        )
    }

    /** The four compositional triggers DO re-sort, so the installing row floats to the top there. */
    @Test fun setDocuments_resorts_and_floats_the_installing_row() {
        val c = controller()
        val rows = listOf(row("a", DocCategory.BIBLE), row("b", DocCategory.BIBLE), row("c", DocCategory.BIBLE))
        c.setDocuments(rows)
        c.updateDownloadStatus("c", DocInstallStatus.BEING_INSTALLED, 20, canDelete = false, installed = false)
        assertEquals(2, c.displayed.value.indexOfFirst { it.docId == "c" })

        // A refresh re-pushes the master list, which is where classic re-sorts too.
        c.setDocuments(c.documents.value)
        assertEquals(0, c.displayed.value.indexOfFirst { it.docId == "c" })
    }

    @Test fun changing_a_filter_resorts_and_floats_the_installing_row() {
        val c = controller()
        c.setDocuments(
            listOf(row("a", DocCategory.BIBLE), row("b", DocCategory.BIBLE), row("c", DocCategory.BIBLE)),
        )
        c.updateDownloadStatus("c", DocInstallStatus.BEING_INSTALLED, 20, canDelete = false, installed = false)
        assertEquals(2, c.displayed.value.indexOfFirst { it.docId == "c" })

        c.setTypeFilter(DocTypeFilter.BIBLE)
        assertEquals(0, c.displayed.value.indexOfFirst { it.docId == "c" })
    }

    @Test fun download_progress_does_not_clear_an_active_selection() {
        val c = controller()
        c.setDocuments(listOf(row("a", DocCategory.BIBLE), row("b", DocCategory.BIBLE)))
        c.enterSelection()
        c.toggle("a")

        c.updateDownloadStatus("b", DocInstallStatus.BEING_INSTALLED, 5, canDelete = false, installed = false)

        assertTrue(c.selectionMode.value)
        assertEquals(setOf("a"), c.selectedIds.value)
    }

    /**
     * Pins the property behind the Round-6 fix wave's Important-1 fix: DownloadComposeActivity's
     * refreshRowStatus() (called from doDownload() after downloadControl.downloadDocument() returns,
     * i.e. on both completion AND cancellation) used to call controller.setDocuments(...), which runs
     * refilter() — a full re-sort plus clearSelection(). On cancel the terminal status is NOT_INSTALLED,
     * which always differs from the BEING_INSTALLED mirror, so that path fired deterministically on
     * every cancellation: the row dropped out of the installing position and any active multi-selection
     * was silently wiped. The fix routes refreshRowStatus() through updateDownloadStatus() instead,
     * which updates the row IN PLACE. This test is host-unreachable (refreshRowStatus is a private
     * method on an Activity with a heavy DI/JSword surface, not exercised by any existing unit test
     * harness), so it pins the equivalent controller-level property the fix relies on: a transition
     * back to NOT_INSTALLED (what a cancel produces) via updateDownloadStatus() keeps the row's index
     * and does not clear an active selection.
     */
    @Test fun cancel_keeps_the_row_at_its_index_and_preserves_selection() {
        val c = controller()
        c.setDocuments(
            listOf(row("a", DocCategory.BIBLE), row("b", DocCategory.BIBLE), row("c", DocCategory.BIBLE)),
        )
        c.enterSelection(); c.toggle("a")
        assertEquals(1, c.displayed.value.indexOfFirst { it.docId == "b" })

        c.updateDownloadStatus("b", DocInstallStatus.BEING_INSTALLED, 30, canDelete = false, installed = false)
        assertEquals(1, c.displayed.value.indexOfFirst { it.docId == "b" })

        // Cancel: getDocumentStatus() reverts to NOT_INSTALLED. This is the exact transition
        // refreshRowStatus() feeds through updateDownloadStatus() after the fix.
        c.updateDownloadStatus("b", DocInstallStatus.NOT_INSTALLED, 0, canDelete = false, installed = false)

        assertEquals(1, c.displayed.value.indexOfFirst { it.docId == "b" }) // row did not move
        assertEquals(DocInstallStatus.NOT_INSTALLED, c.displayed.value[1].installStatus)
        assertTrue(c.selectionMode.value) // selection survived
        assertEquals(setOf("a"), c.selectedIds.value)
    }

    @Test
    fun openSearchDoesNotTouchTheQuery() {
        val c = controller()
        c.setQuery("gen")
        c.openSearch()
        assertTrue(c.searchModeActive.value)
        assertEquals("gen", c.query.value)
    }

    @Test
    fun closeSearchLeavesSearchModeAndClearsTheQuery() {
        val c = controller()
        c.setQuery("gen")
        c.openSearch()
        assertTrue(c.searchModeActive.value)
        c.closeSearch()
        assertFalse(c.searchModeActive.value)
        assertEquals("", c.query.value)
    }

    private fun arrangingController(
        applicable: Set<DocSortKey> = DocSortKey.entries.toSet(),
        stored: String? = null,
        remember: Boolean = true,
        onArrangement: (String?, Boolean) -> Unit = { _, _ -> },
        // Round 17e-1 final-review fix (I3): null (every pre-existing test's choice) keeps
        // moveSortCriterion's commit synchronous, unchanged from before the fix.
        scope: CoroutineScope? = null,
    ) = DocumentSelectionController(
        langComparator = compareBy { it.displayName },
        onSelect = {}, onDelete = {}, onAbout = {}, onUnlock = {}, onStickyLanguage = {},
        applicableSortKeys = applicable,
        applicableGroupKeys = listOf(DocGroupBy.NONE, DocGroupBy.TYPE, DocGroupBy.LANGUAGE, DocGroupBy.REPOSITORY),
        storedArrangement = stored,
        rememberArrangementInitially = remember,
        onArrangementChange = onArrangement,
        scope = scope,
    )

    @Test fun repository_list_is_deduped_sorted_and_drops_blanks() {
        val c = arrangingController()
        c.setDocuments(listOf(
            row("a", DocCategory.BIBLE).copy(repository = "Zeta"),
            row("b", DocCategory.BIBLE).copy(repository = "Alpha"),
            row("c", DocCategory.BIBLE).copy(repository = "Alpha"),
            row("d", DocCategory.BIBLE).copy(repository = ""),
        ))
        assertEquals(listOf("Alpha", "Zeta"), c.repositories.value)
    }

    @Test fun repository_filter_narrows_the_displayed_list_and_the_result_count() {
        val c = arrangingController()
        c.setDocuments(listOf(
            row("a", DocCategory.BIBLE).copy(repository = "Alpha"),
            row("b", DocCategory.BIBLE).copy(repository = "Zeta"),
        ))
        c.setRepositoryFilter("Alpha")
        assertEquals(listOf("a"), c.displayed.value.map { it.docId })
        assertEquals(1, c.resultCount.value)
        c.setRepositoryFilter(null)
        assertEquals(2, c.displayed.value.size)
    }

    @Test fun moving_a_criterion_reorders_the_displayed_list() {
        val c = arrangingController()
        c.setDocuments(listOf(
            row("m", DocCategory.MAPS), row("b", DocCategory.BIBLE),
        ))
        assertEquals(listOf("b", "m"), c.displayed.value.map { it.docId })  // TYPE outranks NAME
        val nameIndex = c.arrangement.value.sort.indexOfFirst { it.key == DocSortKey.NAME }
        c.moveSortCriterion(nameIndex, 0)
        assertEquals(listOf("b", "m"), c.displayed.value.map { it.docId })  // "b" < "m" alphabetically too
        c.toggleSortDirection(DocSortKey.NAME)
        assertEquals(listOf("m", "b"), c.displayed.value.map { it.docId })
    }

    // Round 17e-1 final-review fix (I3): without a [CoroutineScope], moveSortCriterion still
    // commits (persists + refilters) synchronously on every call -- the pre-fix behavior, and the
    // choice every OTHER test in this file (including moving_a_criterion_reorders_the_displayed_list
    // above) implicitly relies on by never passing a scope.
    @Test fun moving_a_criterion_without_a_scope_commits_synchronously() {
        val persisted = mutableListOf<String?>()
        val c = arrangingController(onArrangement = { s, _ -> persisted.add(s) })
        c.setDocuments(listOf(row("zbook", DocCategory.BIBLE), row("amap", DocCategory.MAPS)))
        assertEquals(listOf("zbook", "amap"), c.displayed.value.map { it.docId }) // TYPE outranks NAME
        val nameIndex = c.arrangement.value.sort.indexOfFirst { it.key == DocSortKey.NAME }
        c.moveSortCriterion(nameIndex, 0)
        assertEquals(1, persisted.size) // committed immediately -- no scope to debounce through
        assertEquals(listOf("amap", "zbook"), c.displayed.value.map { it.docId }) // NAME now leads
    }

    // With a scope, a single swap's commit (persistence write + refilter) is deferred rather than
    // synchronous -- the fix's actual point: AbReorderableColumn calls moveSortCriterion once per
    // item swap, and none of that work should happen while the gesture is still live.
    @Test fun moving_a_criterion_with_a_scope_defers_the_commit_until_settled() = runTest {
        val persisted = mutableListOf<String?>()
        val c = arrangingController(onArrangement = { s, _ -> persisted.add(s) }, scope = this)
        c.setDocuments(listOf(row("zbook", DocCategory.BIBLE), row("amap", DocCategory.MAPS)))
        val nameIndex = c.arrangement.value.sort.indexOfFirst { it.key == DocSortKey.NAME }

        c.moveSortCriterion(nameIndex, 0)
        // The sheet's OWN live order updates immediately (it reads `arrangement`, not `displayed`).
        assertEquals(DocSortKey.NAME, c.arrangement.value.sort[0].key)
        // But the expensive part -- the persistence write and the document list re-sort/re-group --
        // has not run yet.
        assertTrue(persisted.isEmpty())
        assertEquals(listOf("zbook", "amap"), c.displayed.value.map { it.docId })

        testScheduler.advanceUntilIdle()
        assertEquals(1, persisted.size)
        assertEquals(listOf("amap", "zbook"), c.displayed.value.map { it.docId }) // now applied
    }

    // AbReorderableColumn fires onMove once per item SWAP, so a single drag gesture can call
    // moveSortCriterion several times in quick succession. All of them must coalesce into ONE
    // commit -- proving the debounce actually debounces, not just defers a single call.
    @Test fun rapid_successive_swaps_within_one_drag_commit_only_once() = runTest {
        val persisted = mutableListOf<String?>()
        val c = arrangingController(onArrangement = { s, _ -> persisted.add(s) }, scope = this)
        c.setDocuments(listOf(row("zbook", DocCategory.BIBLE), row("amap", DocCategory.MAPS)))
        val nameIndex = c.arrangement.value.sort.indexOfFirst { it.key == DocSortKey.NAME }

        c.moveSortCriterion(nameIndex, 0) // swap 1: NAME -> front
        c.moveSortCriterion(0, 1)         // swap 2: NAME -> back one slot
        c.moveSortCriterion(1, 0)         // swap 3: NAME -> front again, same drag settling there
        assertTrue(persisted.isEmpty()) // nothing committed mid-gesture

        testScheduler.advanceUntilIdle()
        assertEquals(1, persisted.size) // exactly one commit for the whole gesture
        assertEquals(DocSortKey.NAME, c.arrangement.value.sort[0].key)
        assertEquals(listOf("amap", "zbook"), c.displayed.value.map { it.docId }) // the settled order
    }

    @Test fun grouping_produces_groups_and_a_flat_displayed_list_that_agree() {
        val c = arrangingController()
        c.setDocuments(listOf(row("m", DocCategory.MAPS), row("b", DocCategory.BIBLE)))
        c.setGroupBy(DocGroupBy.TYPE)
        assertEquals(2, c.grouped.value.size)
        assertEquals(c.displayed.value.map { it.docId }, c.grouped.value.flatMap { g -> g.rows.map { it.docId } })
    }

    @Test fun arrangement_changes_are_persisted_only_while_remember_is_on() {
        val saved = mutableListOf<Pair<String?, Boolean>>()
        val c = arrangingController(onArrangement = { s, r -> saved.add(s to r) })
        c.setGroupBy(DocGroupBy.TYPE)
        assertTrue(saved.last().first!!.contains("|TYPE|"))
        assertEquals(true, saved.last().second)

        // Turning remember OFF clears the stored value once, then stops writing.
        c.setRememberArrangement(false)
        assertEquals(null, saved.last().first)
        val countAfterOff = saved.size
        c.setGroupBy(DocGroupBy.LANGUAGE)
        assertEquals(countAfterOff, saved.size)
        // ...but the live arrangement still changed, so the screen still obeys it.
        assertEquals(DocGroupBy.LANGUAGE, c.arrangement.value.groupBy)
    }

    @Test fun a_stored_arrangement_is_applied_at_construction() {
        val c = arrangingController(stored = "NAME|TYPE|Alpha")
        assertEquals(DocSortKey.NAME, c.arrangement.value.sort.first().key)
        assertEquals(DocGroupBy.TYPE, c.arrangement.value.groupBy)
        assertEquals("Alpha", c.arrangement.value.repository)
        assertFalse(c.arrangementIsDefault.value)
    }

    @Test fun reset_restores_the_default_and_reports_it_as_default() {
        val c = arrangingController(stored = "NAME|TYPE|Alpha")
        c.resetArrangement()
        assertEquals(defaultArrangement(DocSortKey.entries.toSet()), c.arrangement.value)
        assertTrue(c.arrangementIsDefault.value)
    }

    @Test fun seededSearchFoundNothingOnlyForALoadedCatalogueWithoutAMatch() {
        val cat = listOf(row("KJV", DocCategory.BIBLE), row("SBL", DocCategory.BIBLE, fi))
        assertTrue(seededSearchFoundNothing("MyBible-AMPC", loading = false, catalogue = cat))
        assertFalse(seededSearchFoundNothing("KJV", loading = false, catalogue = cat))
        assertFalse(seededSearchFoundNothing("MyBible-AMPC", loading = true, catalogue = emptyList()))
        assertFalse(seededSearchFoundNothing("MyBible-AMPC", loading = false, catalogue = emptyList())) // offline
        assertFalse(seededSearchFoundNothing(null, loading = false, catalogue = cat))
        assertFalse(seededSearchFoundNothing(" ", loading = false, catalogue = cat))
    }

    @Test fun seededSearchFoundNothingIgnoresLanguageTypeAndRepositoryFilters() {
        // the module is listed, but only in a language/repository the screen's filters would hide
        val cat = listOf(row("SBL", DocCategory.BIBLE, fi), row("KJV", DocCategory.BIBLE, en))
        val c = controller()
        c.setDocuments(cat)
        c.setLanguage(en)
        c.setRepositoryFilter("elsewhere")
        c.setQuery("SBL")
        assertEquals(0, c.resultCount.value) // the plain query is narrowed to nothing
        assertFalse(seededSearchFoundNothing("SBL", loading = false, catalogue = c.documents.value))
    }

    @Test fun seedSearchDropsLanguageAndRepositoryFiltersWithoutPersistingThem() {
        val sticky = mutableListOf<LangOption?>()
        val stored = mutableListOf<String?>()
        val c = DocumentSelectionController(
            langComparator = compareBy { it.displayName },
            onSelect = {}, onDelete = {}, onAbout = {}, onUnlock = {}, onStickyLanguage = { sticky += it },
            rememberArrangementInitially = true,
            onArrangementChange = { value, _ -> stored += value },
        )
        c.setDocuments(listOf(row("SBL", DocCategory.BIBLE, fi), row("KJV", DocCategory.BIBLE, en)))
        c.setLanguage(en)
        c.setRepositoryFilter("elsewhere")
        sticky.clear(); stored.clear()
        c.seedSearch("SBL")
        assertEquals(listOf("SBL"), c.displayed.value.map { it.docId })
        assertNull(c.selectedLanguage.value)
        assertNull(c.arrangement.value.repository)
        assertTrue(c.searchSeeded)
        assertTrue(sticky.isEmpty(), "the saved language is untouched")
        assertTrue(stored.isEmpty(), "the stored arrangement is untouched")
        c.setQuery("")
        assertFalse(c.searchSeeded)
    }

    private fun seedController(stored: MutableList<String?>, sticky: MutableList<LangOption?>) = DocumentSelectionController(
        langComparator = compareBy { it.displayName },
        onSelect = {}, onDelete = {}, onAbout = {}, onUnlock = {}, onStickyLanguage = { sticky += it },
        rememberArrangementInitially = true,
        onArrangementChange = { value, _ -> stored += value },
    ).also {
        it.setDocuments(listOf(row("SBL", DocCategory.BIBLE, fi), row("KJV", DocCategory.BIBLE, en)))
        it.setLanguage(en)
        it.setRepositoryFilter("elsewhere")
        sticky.clear(); stored.clear()
    }

    @Test fun seedSearchEndRestoresDroppedFiltersOnSetQueryBlank() {
        val sticky = mutableListOf<LangOption?>()
        val c = seedController(mutableListOf(), sticky)
        c.seedSearch("SBL")
        c.setQuery("")
        assertEquals(en, c.selectedLanguage.value)
        assertEquals("elsewhere", c.arrangement.value.repository)
        assertFalse(c.searchSeeded)
        assertTrue(sticky.isEmpty(), "restoring is not a user pick: nothing is persisted")
    }

    @Test fun seedSearchEndRestoresDroppedFiltersOnCloseSearch() {
        val sticky = mutableListOf<LangOption?>()
        val c = seedController(mutableListOf(), sticky)
        c.seedSearch("SBL")
        c.openSearch()
        c.closeSearch()
        assertEquals(en, c.selectedLanguage.value)
        assertEquals("elsewhere", c.arrangement.value.repository)
        assertTrue(sticky.isEmpty(), "restoring is not a user pick: nothing is persisted")
    }

    @Test fun reseedingKeepsTheOriginalFiltersToRestore() {
        val c = seedController(mutableListOf(), mutableListOf())
        c.seedSearch("SBL")
        c.seedSearch("KJV")
        c.setQuery("")
        assertEquals(en, c.selectedLanguage.value)
        assertEquals("elsewhere", c.arrangement.value.repository)
    }

    @Test fun arrangementChangeDuringSeededSearchNeverPersistsTheDroppedRepository() {
        val stored = mutableListOf<String?>()
        val c = seedController(stored, mutableListOf())
        c.seedSearch("SBL")
        c.setGroupBy(DocGroupBy.LANGUAGE)
        assertTrue(stored.isNotEmpty())
        assertTrue(stored.all { it != null && "elsewhere" in it }, "stored value keeps the user's repository filter: $stored")
        c.setQuery("")
        assertEquals("elsewhere", c.arrangement.value.repository)
    }

    @Test fun pickingAFilterDuringSeededSearchWinsOverTheRestore() {
        val c = seedController(mutableListOf(), mutableListOf())
        c.seedSearch("SBL")
        c.setRepositoryFilter("other")
        c.setLanguage(fi)
        c.setQuery("")
        assertEquals("other", c.arrangement.value.repository)
        assertEquals(fi, c.selectedLanguage.value)
    }

    @Test fun explicitResetDuringSeededSearchWinsOverTheRestoreAndTheStoredValue() {
        val stored = mutableListOf<String?>()
        val c = seedController(stored, mutableListOf())
        c.seedSearch("SBL")
        stored.clear()
        c.resetArrangement()
        assertTrue(stored.isNotEmpty())
        assertTrue(stored.all { it != null && "elsewhere" !in it }, "the reset is stored as the user chose it: $stored")
        c.setQuery("")
        assertNull(c.arrangement.value.repository)
    }

    @Test fun reseedAfterPickingFiltersDuringSeedRestoresThePicks() {
        val c = seedController(mutableListOf(), mutableListOf())
        c.seedSearch("SBL")
        c.setRepositoryFilter("other")
        c.setLanguage(fi)
        c.seedSearch("KJV")
        assertNull(c.arrangement.value.repository)
        assertNull(c.selectedLanguage.value)
        c.setQuery("")
        assertEquals("other", c.arrangement.value.repository)
        assertEquals(fi, c.selectedLanguage.value)
    }

    // --- Strong's add-on sub-rows (#3576) ---

    private fun bible(
        initials: String, repo: String = "R1", lang: LangOption = en,
        status: DocInstallStatus = DocInstallStatus.NOT_INSTALLED,
    ) = row("$repo--$initials", DocCategory.BIBLE, lang, status, abbr = initials)
        .copy(osisId = initials, name = "Bible $initials", repository = repo, initials = initials)

    private fun addon(
        target: String, initials: String = "${target}Strongs", repo: String = "R1", rank: Int = 0,
        status: DocInstallStatus = DocInstallStatus.NOT_INSTALLED, lang: LangOption = en,
    ) = row("$repo--$initials", DocCategory.AND_BIBLE, lang, status, abbr = initials).copy(
        osisId = initials, name = "Numbers for $target", repository = repo, initials = initials,
        addonFor = target, addonVersionRank = rank,
    )

    private fun DocumentSelectionController.keys() = displayed.value.map { it.listKey }
    private fun DocumentSelectionController.groupedKeys() = grouped.value.map { g -> g.rows.map { it.listKey } }
    private fun DocumentSelectionController.sub(key: String) = displayed.value.single { it.listKey == key }

    private fun allGroupingsController() = DocumentSelectionController(
        langComparator = compareBy { it.displayName },
        onSelect = {}, onDelete = {}, onAbout = {}, onUnlock = {}, onStickyLanguage = {},
        applicableGroupKeys = DocGroupBy.entries,
    )

    @Test fun an_addon_follows_its_bible_in_all_bible_and_search() {
        val c = controller()
        c.setDocuments(listOf(addon("Beta"), bible("Alpha"), bible("Beta"), bible("Gamma")))
        val expected = listOf("R1--Alpha", "R1--Beta", "R1--Beta>R1--BetaStrongs", "R1--Gamma")
        assertEquals(expected, c.keys())
        c.setTypeFilter(DocTypeFilter.BIBLE)
        assertEquals(expected, c.keys())
        c.setQuery("Bible Beta")
        assertEquals(listOf("R1--Beta", "R1--Beta>R1--BetaStrongs"), c.keys())
        assertEquals("R1--Beta", c.displayed.value.last().parentDocId)
        assertEquals("R1--BetaStrongs", c.displayed.value.last().docId)
    }

    @Test fun an_addon_follows_its_bible_under_every_sort_and_grouping() {
        val c = allGroupingsController()
        c.setDocuments(listOf(
            // Every sortable property of the add-on differs from its Bible's, so sorting it by itself would move it.
            addon("Beta", initials = "AAA", status = DocInstallStatus.INSTALLED, repo = "R2", lang = fi)
                .copy(installSizeMb = 0.1, recommended = true),
            bible("Alpha").copy(installSizeMb = 5.0), bible("Beta").copy(installSizeMb = 9.0),
            bible("Gamma", lang = fi).copy(installSizeMb = 1.0), row("Comm", DocCategory.COMMENTARY),
        ))
        for (key in DocSortKey.entries) for (descending in listOf(false, true)) for (groupBy in DocGroupBy.entries) {
            c.resetArrangement()
            c.setGroupBy(groupBy)
            c.moveSortCriterion(c.arrangement.value.sort.indexOfFirst { it.key == key }, 0)
            if (descending) c.toggleSortDirection(key)
            val case = "$key descending=$descending $groupBy"
            assertEquals(c.keys().indexOf("R1--Beta") + 1, c.keys().indexOf("R1--Beta>R2--AAA"), case)
            val group = c.groupedKeys().single { "R1--Beta" in it }
            assertEquals(group.indexOf("R1--Beta") + 1, group.indexOf("R1--Beta>R2--AAA"), case)
            assertEquals(5, c.groupedKeys().sumOf { it.size }, case)
        }
    }

    @Test fun grouped_by_status_an_installed_addon_stays_with_its_bible_and_makes_no_group() {
        val c = allGroupingsController()
        c.setGroupBy(DocGroupBy.STATUS)
        c.setDocuments(listOf(bible("Beta"), addon("Beta", status = DocInstallStatus.INSTALLED)))
        assertEquals(listOf(listOf("R1--Beta", "R1--Beta>R1--BetaStrongs")), c.groupedKeys())
        assertEquals(listOf<DocGroupKey>(DocGroupKey.Status(3)), c.grouped.value.map { it.key })
    }

    @Test fun the_target_is_compared_by_initials_ignoring_case_and_only_with_bibles() {
        val all = listOf(
            bible("FinTest"), addon("fintest", initials = "Add"),
            row("R1--FINTEST-c", DocCategory.COMMENTARY).copy(initials = "FinTest"),
        )
        assertEquals(
            listOf("R1--FinTest", "R1--FinTest>R1--Add", "R1--FINTEST-c"),
            attachAddons(all.filter { it.addonFor == null }, all).map { it.listKey },
        )
    }

    @Test fun the_copy_of_the_bibles_own_repository_wins_over_a_newer_one() {
        val c = controller()
        c.setDocuments(listOf(bible("Beta"), addon("Beta", repo = "R2", rank = 9), addon("Beta", repo = "R1", rank = 1)))
        assertEquals(listOf("R1--Beta", "R1--Beta>R1--BetaStrongs"), c.keys())
    }

    @Test fun without_an_own_repository_copy_the_highest_version_wins() {
        val c = controller()
        c.setDocuments(listOf(
            bible("Beta"), addon("Beta", repo = "R2", rank = 1), addon("Beta", repo = "R3", rank = 2),
            addon("Beta", repo = "R4", rank = -1),
        ))
        assertEquals(listOf("R1--Beta", "R1--Beta>R3--BetaStrongs"), c.keys())
    }

    @Test fun the_copies_of_one_addon_are_matched_ignoring_case() {
        val c = controller()
        c.setDocuments(listOf(bible("Beta"), addon("Beta", initials = "add", repo = "R2", rank = 1), addon("BETA", initials = "ADD", repo = "R3", rank = 2)))
        assertEquals(listOf("R1--Beta", "R1--Beta>R3--ADD"), c.keys())
    }

    @Test fun an_installed_or_upgradable_or_downloading_copy_wins_over_the_own_repository() {
        for (status in listOf(DocInstallStatus.INSTALLED, DocInstallStatus.UPGRADE_AVAILABLE, DocInstallStatus.BEING_INSTALLED)) {
            val c = controller()
            c.setDocuments(listOf(
                bible("Beta", repo = "R1"), bible("Beta", repo = "R2"),
                addon("Beta", repo = "R1", rank = 9), addon("Beta", repo = "R3", rank = 1, status = status),
            ))
            assertEquals(status, c.sub("R1--Beta>R3--BetaStrongs").installStatus)
            assertEquals(status, c.sub("R2--Beta>R3--BetaStrongs").installStatus)
        }
    }

    @Test fun an_addon_installed_from_a_repository_outside_the_catalogue_shows_as_installed() {
        val c = controller()
        c.setDocuments(listOf(bible("Beta"), addon("Beta").copy(installedFromOtherRepo = true)))
        assertEquals(DocInstallStatus.INSTALLED, c.sub("R1--Beta>R1--BetaStrongs").installStatus)
        // A download or its failure is still visible.
        c.updateDownloadStatus("R1--BetaStrongs", DocInstallStatus.BEING_INSTALLED, 20, canDelete = true, installed = true)
        assertEquals(DocInstallStatus.BEING_INSTALLED, c.sub("R1--Beta>R1--BetaStrongs").installStatus)
        c.updateDownloadStatus("R1--BetaStrongs", DocInstallStatus.ERROR_DOWNLOADING, 0, canDelete = true, installed = true)
        assertEquals(DocInstallStatus.ERROR_DOWNLOADING, c.sub("R1--Beta>R1--BetaStrongs").installStatus)
    }

    @Test fun two_different_addons_give_two_sub_rows_ordered_by_initials_ignoring_case() {
        val c = controller()
        c.setDocuments(listOf(bible("Beta"), addon("Beta", initials = "Zeta"), addon("Beta", initials = "alef")))
        assertEquals(listOf("R1--Beta", "R1--Beta>R1--alef", "R1--Beta>R1--Zeta"), c.keys())
    }

    @Test fun only_the_sub_rows_of_a_bible_with_several_addons_name_themselves() {
        val c = controller()
        c.setDocuments(listOf(
            bible("Alpha"), addon("Alpha", repo = "R1"), addon("Alpha", initials = "ALPHASTRONGS", repo = "R2"),
            bible("Beta"), addon("Beta", initials = "One"), addon("Beta", initials = "Two"),
        ))
        fun marked() = c.displayed.value.filter { it.addonLabel != null }.map { it.listKey }
        val expected = listOf("R1--Beta>R1--One", "R1--Beta>R1--Two")
        assertEquals(expected, marked(), "two copies of one add-on are not two add-ons")
        c.updateDownloadStatus("R1--One", DocInstallStatus.INSTALLED, 100, canDelete = true, installed = true)
        assertEquals(expected, marked())
    }

    @Test fun addons_of_one_bible_are_named_by_abbreviation_or_by_initials_when_it_is_the_same() {
        val c = controller()
        c.setDocuments(listOf(
            bible("Alpha"), addon("Alpha", initials = "A1").copy(abbreviation = "Old"), addon("Alpha", initials = "A2").copy(abbreviation = "New"),
            bible("Beta"), addon("Beta", initials = "B1").copy(abbreviation = "Num"), addon("Beta", initials = "B2").copy(abbreviation = "Num"),
        ))
        assertEquals(listOf("Old", "New", "B1", "B2"), c.displayed.value.mapNotNull { it.addonLabel })
    }

    @Test fun the_addon_type_does_not_list_an_addon_that_has_its_bible() {
        val bibles = listOf(bible("Beta"), bible("Alpha", status = DocInstallStatus.INSTALLED).copy(installed = true))
        val addons = listOf(
            addon("Beta", repo = "R1"), addon("Beta", repo = "R2"),
            addon("Alpha", status = DocInstallStatus.INSTALLED).copy(installed = true),
        )
        val c = controller()
        c.setDocuments(bibles + addons + row("font", DocCategory.AND_BIBLE))
        c.setTypeFilter(DocTypeFilter.ADDON)
        assertEquals(listOf("font"), c.keys())
        assertEquals(1, c.resultCount.value)
    }

    private fun installedAddon(target: String, repo: String = "R1") =
        addon(target, repo = repo, status = DocInstallStatus.INSTALLED).copy(installed = true, canDelete = true)

    @Test fun an_addon_installed_without_its_bible_is_listed_under_the_addon_type() {
        val c = controller()
        c.setDocuments(listOf(bible("Beta"), installedAddon("Beta")))
        assertEquals(listOf("R1--Beta", "R1--Beta>R1--BetaStrongs"), c.keys())
        c.setTypeFilter(DocTypeFilter.ADDON)
        assertEquals(listOf("R1--BetaStrongs"), c.keys())
        assertTrue(c.displayed.value.single().let { it.canDelete && it.parentDocId == null })
        assertEquals(1, c.resultCount.value)
        // Its Bible is installed: no longer an orphan.
        c.setDocuments(listOf(bible("Beta").copy(installed = true), installedAddon("Beta")))
        assertEquals(emptyList(), c.keys())
    }

    @Test fun an_addon_installed_without_its_bible_is_found_by_search_also_when_the_bible_is_nowhere() {
        val c = controller()
        c.setDocuments(listOf(bible("Alpha"), installedAddon("Beta")))
        assertEquals(listOf("R1--Alpha"), c.keys(), "All types leaves add-ons out")
        c.setQuery("BetaStrongs")
        assertEquals(listOf("R1--BetaStrongs"), c.keys())
        // When the Bible is in the list, the search shows the add-on under it, and once.
        c.setDocuments(listOf(bible("Beta"), installedAddon("Beta")))
        assertEquals(listOf("R1--Beta", "R1--Beta>R1--BetaStrongs"), c.keys())
        c.pickTypeFilter(DocTypeFilter.ADDON)
        assertEquals(listOf("R1--BetaStrongs"), c.keys())
    }

    /** No enabled repository offers the Bible: there is no row to be under, installed or not. */
    @Test fun an_installed_addon_whose_installed_bible_is_not_in_the_list_has_a_row_of_its_own() {
        val c = controller()
        c.setTypeFilter(DocTypeFilter.ADDON)
        c.setDocuments(listOf(installedAddon("Beta").copy(installStatus = DocInstallStatus.UPGRADE_AVAILABLE)))
        val row = c.displayed.value.single()
        assertEquals("R1--BetaStrongs", row.listKey)
        assertTrue(row.canDelete)
        assertEquals(DocInstallStatus.UPGRADE_AVAILABLE, row.installStatus)
    }

    /** Each way in which a copy in the list tells that the Bible is installed. */
    @Test fun an_addon_whose_installed_bible_is_in_the_list_is_only_a_sub_row() {
        val copies = listOf(
            bible("Beta", status = DocInstallStatus.INSTALLED), bible("Beta").copy(installed = true),
            bible("Beta").copy(installedFromOtherRepo = true),
        )
        for (copy in copies) {
            val c = controller()
            c.setTypeFilter(DocTypeFilter.ADDON)
            c.setDocuments(listOf(bible("Beta", repo = "R2"), copy, installedAddon("Beta")))
            assertEquals(emptyList(), c.keys(), "$copy")
        }
    }

    @Test fun an_addon_not_installed_and_without_its_bible_is_not_listed_anywhere() {
        val c = controller()
        // A placeholder only tells that the translation cannot be had.
        c.setDocuments(listOf(bible("Alpha"), bible("Beta").copy(placeholder = true), addon("Beta", repo = "R7", lang = fi)))
        assertEquals(setOf("R1--Alpha", "R1--Beta"), c.keys().toSet())
        for (type in DocTypeFilter.entries) {
            c.setTypeFilter(type)
            assertTrue(c.keys().none { "BetaStrongs" in it }, "$type")
        }
        c.setQuery("BetaStrongs")
        assertEquals(emptyList(), c.keys())
        assertEquals(listOf("R1"), c.repositories.value)
        assertEquals(listOf(en), c.languages.value)
        assertTrue(seededSearchFoundNothing("BetaStrongs", loading = false, catalogue = c.documents.value), "the link says so")
        c.setDocuments(listOf(bible("Beta"), addon("Beta")))
        assertFalse(seededSearchFoundNothing("BetaStrongs", loading = false, catalogue = c.documents.value))
    }

    /** The language filter looks at the Bible, so the language of a sub-row alone would give an empty list. */
    @Test fun the_language_of_an_addon_is_offered_only_when_it_has_a_row_of_its_own() {
        val c = controller()
        c.setDocuments(listOf(bible("Beta"), addon("Beta", lang = fi)))
        assertEquals(listOf(en), c.languages.value)
        c.setDocuments(listOf(bible("Beta"), installedAddon("Beta").copy(language = fi)))
        assertEquals(setOf(en, fi), c.languages.value.toSet())
    }

    @Test fun a_repository_that_holds_only_the_addon_shows_its_bible() {
        val c = allGroupingsController()
        c.setDocuments(listOf(bible("Alpha"), bible("Beta"), addon("Beta", repo = "R2")))
        for (groupBy in DocGroupBy.entries) {
            c.setGroupBy(groupBy)
            c.setRepositoryFilter("R2")
            assertEquals(listOf("R1--Beta", "R1--Beta>R2--BetaStrongs"), c.keys(), "$groupBy")
            assertEquals(listOf(c.keys()), c.groupedKeys(), "$groupBy")
            assertEquals(1, c.resultCount.value, "$groupBy")
        }
        // The Bible that is shown can be searched for by its own name.
        c.setQuery("Bible Beta")
        assertEquals(listOf("R1--Beta", "R1--Beta>R2--BetaStrongs"), c.keys())
        c.setQuery("Bible Alpha")
        assertEquals(emptyList(), c.keys())
    }

    @Test fun language_and_type_look_at_the_bible_that_an_addon_brings_in() {
        val c = controller()
        c.setDocuments(listOf(bible("Beta", lang = fi), addon("Beta", repo = "R2", lang = en)))
        c.setRepositoryFilter("R2")
        c.setLanguage(en)
        assertEquals(emptyList(), c.keys())
        c.setLanguage(fi)
        assertEquals(2, c.keys().size)
        c.setTypeFilter(DocTypeFilter.BIBLE)
        assertEquals(2, c.keys().size)
        for (type in listOf(DocTypeFilter.COMMENTARY, DocTypeFilter.ADDON)) {
            c.setTypeFilter(type)
            assertEquals(emptyList(), c.keys(), "$type")
        }
    }

    @Test fun of_several_copies_the_installed_bible_is_brought_in_else_the_newest() {
        val r1 = bible("Beta", repo = "R1").copy(addonVersionRank = 1)
        val r2 = bible("Beta", repo = "R2").copy(addonVersionRank = 2)
        val r3 = bible("Beta", repo = "R3").copy(addonVersionRank = 0)
        fun found(vararg bibles: DocRow, repo: String? = null): List<String> {
            val c = controller()
            c.setDocuments(bibles.toList() + addon("Beta", repo = "R9") + addon("Beta", repo = "R1"))
            c.setQuery("BetaStrongs")
            c.setRepositoryFilter(repo)
            return c.displayed.value.filter { it.parentDocId == null }.map { it.docId }
        }
        assertEquals(listOf("R2--Beta"), found(r1, r2, r3))
        // The other repositories' rows tell that the module is installed from elsewhere.
        fun DocRow.elsewhere() = copy(installed = true, installedFromOtherRepo = true)
        assertEquals(
            listOf("R3--Beta"),
            found(r1.elsewhere(), r2.elsewhere(), r3.copy(installStatus = DocInstallStatus.INSTALLED, installed = true)),
        )
        assertEquals(listOf("R1--Beta"), found(r1, r2, r3, repo = "R1"), "the filtered repository's own copy")
    }

    @Test fun a_copy_for_a_newer_app_is_a_sub_row_but_gives_way_to_any_other_copy() {
        val newer = installedAddon("Beta").copy(needsNewerApp = true)
        val c = controller()
        c.setDocuments(listOf(bible("Beta").copy(installed = true), newer))
        assertEquals(DocInstallStatus.INSTALLED, c.sub("R1--Beta>R1--BetaStrongs").installStatus)
        assertTrue(c.sub("R1--Beta>R1--BetaStrongs").canDelete)
        val update = installedAddon("Beta", repo = "R2").copy(installStatus = DocInstallStatus.UPGRADE_AVAILABLE)
        c.setDocuments(listOf(bible("Beta").copy(installed = true), newer, update))
        assertEquals(listOf("R1--Beta", "R1--Beta>R2--BetaStrongs"), c.keys())
    }

    @Test fun a_download_leaves_the_rows_in_place_whatever_brought_them_in() {
        val c = controller()
        c.setDocuments(listOf(bible("Alpha"), addon("Alpha", repo = "R2"), bible("Beta"), addon("Beta", repo = "R2")))
        c.setRepositoryFilter("R2")
        val order = listOf("R1--Alpha", "R1--Alpha>R2--AlphaStrongs", "R1--Beta", "R1--Beta>R2--BetaStrongs")
        assertEquals(order, c.keys())
        for (docId in listOf("R1--Beta", "R2--BetaStrongs")) for (status in listOf(DocInstallStatus.BEING_INSTALLED, DocInstallStatus.INSTALLED)) {
            c.updateDownloadStatus(docId, status, 50, canDelete = true, installed = status == DocInstallStatus.INSTALLED)
            assertEquals(order, c.keys(), "$docId $status")
            assertEquals(listOf(order), c.groupedKeys(), "$docId $status")
        }
        // An add-on without its Bible: the row stays, under the type Add-ons, while the Bible is installed.
        c.setRepositoryFilter(null)
        c.setDocuments(listOf(bible("Beta"), installedAddon("Beta")))
        c.setTypeFilter(DocTypeFilter.ADDON)
        c.updateDownloadStatus("R1--Beta", DocInstallStatus.INSTALLED, 100, canDelete = true, installed = true)
        assertEquals(listOf("R1--BetaStrongs"), c.keys())
    }

    @Test fun an_ordinary_addon_is_listed_as_before() {
        val c = controller()
        c.setDocuments(listOf(bible("Beta"), row("font", DocCategory.AND_BIBLE).copy(repository = "R2")))
        assertEquals(listOf("R1--Beta"), c.keys())
        c.setTypeFilter(DocTypeFilter.ADDON)
        assertEquals(listOf("font"), c.keys())
        c.setRepositoryFilter("R2")
        assertEquals(listOf("font"), c.keys())
        c.setQuery("font")
        assertEquals(listOf("font"), c.keys())
    }

    @Test fun a_hidden_bible_brings_no_sub_row() {
        val c = controller()
        c.setDocuments(listOf(bible("Beta", lang = fi), bible("Alpha"), addon("Beta")))
        c.setLanguage(en)
        assertEquals(listOf("R1--Alpha"), c.keys())
        c.setLanguage(null)
        c.setTypeFilter(DocTypeFilter.COMMENTARY)
        assertEquals(emptyList(), c.keys())
    }

    @Test fun the_filters_do_not_apply_to_the_addon_copies() {
        val c = allGroupingsController()
        c.setDocuments(listOf(bible("Beta"), addon("Beta", repo = "R2", lang = fi)))
        c.setLanguage(en)
        c.setRepositoryFilter("R1")
        c.setTypeFilter(DocTypeFilter.BIBLE)
        assertEquals(listOf("R1--Beta", "R1--Beta>R2--BetaStrongs"), c.keys())
    }

    @Test fun a_search_matching_both_lists_the_addon_once_in_every_grouping() {
        val c = allGroupingsController()
        c.setDocuments(listOf(bible("Beta"), addon("Beta", repo = "R1"), addon("Beta", repo = "R2")))
        c.setQuery("Beta")
        for (groupBy in DocGroupBy.entries) {
            c.setGroupBy(groupBy)
            assertEquals(listOf("R1--Beta", "R1--Beta>R1--BetaStrongs"), c.keys(), "$groupBy")
            assertEquals(listOf(c.keys()), c.groupedKeys(), "$groupBy")
            assertEquals(1, c.resultCount.value, "$groupBy")
        }
    }

    @Test fun a_search_for_the_addons_name_shows_its_bible_with_the_addon() {
        val c = controller()
        c.setDocuments(listOf(bible("Beta"), bible("Alpha"), addon("Beta")))
        c.seedSearch("BetaStrongs")
        assertEquals(listOf("R1--Beta", "R1--Beta>R1--BetaStrongs"), c.keys())
        assertEquals(1, c.resultCount.value)
    }

    @Test fun the_result_count_excludes_sub_rows() {
        val c = controller()
        c.setDocuments(listOf(bible("Alpha"), bible("Beta"), addon("Beta"), addon("Alpha")))
        assertEquals(4, c.displayed.value.size)
        assertEquals(2, c.resultCount.value)
    }

    @Test fun a_status_update_reaches_every_copy_of_the_sub_row_and_keeps_order_and_selection() {
        val c = allGroupingsController()
        c.setGroupBy(DocGroupBy.REPOSITORY)
        c.setDocuments(listOf(bible("Beta", "R1"), bible("Beta", "R2"), bible("Alpha", "R2"), addon("Beta", repo = "R3")))
        val order = c.keys()
        val groups = c.groupedKeys()
        c.enterSelection(); c.toggle("R3--BetaStrongs")

        c.updateDownloadStatus("R3--BetaStrongs", DocInstallStatus.BEING_INSTALLED, 30, canDelete = true, installed = true)

        assertEquals(order, c.keys())
        assertEquals(groups, c.groupedKeys())
        for (rows in listOf(c.displayed.value, c.grouped.value.flatMap { it.rows })) {
            val subs = rows.filter { it.docId == "R3--BetaStrongs" }
            assertEquals(listOf(30, 30), subs.map { it.percentDone })
            assertTrue(subs.all { it.canDelete && it.parentDocId != null })
        }
        assertEquals(setOf("R3--BetaStrongs"), c.selectedIds.value)
        assertTrue(c.selectionMode.value)
    }

    @Test fun installing_one_copy_turns_the_sub_row_of_another_repository_installed_too() {
        val c = controller()
        c.setDocuments(listOf(bible("Beta", "R1"), bible("Beta", "R2"), addon("Beta", repo = "R1"), addon("Beta", repo = "R2")))
        assertEquals("R2--BetaStrongs", c.displayed.value.single { it.parentDocId == "R2--Beta" }.docId)
        c.updateDownloadStatus("R1--BetaStrongs", DocInstallStatus.INSTALLED, 100, canDelete = true, installed = true)
        val subs = c.displayed.value.filter { it.parentDocId != null }
        assertEquals(listOf(DocInstallStatus.INSTALLED, DocInstallStatus.INSTALLED), subs.map { it.installStatus })
        assertTrue(subs.all { it.canDelete })
        assertEquals(c.displayed.value, c.grouped.value.flatMap { it.rows })
    }

    @Test fun a_selected_copy_that_a_download_replaces_does_not_stay_selected_unseen() {
        for (alsoBible in listOf(false, true)) {
            val c = controller()
            c.setDocuments(listOf(bible("Beta", "R1"), bible("Beta", "R2"), addon("Beta", repo = "R1"), addon("Beta", repo = "R2")))
            c.enterSelection()
            c.toggle("R1--BetaStrongs")
            if (alsoBible) c.toggle("R1--Beta")
            c.updateDownloadStatus("R1--BetaStrongs", DocInstallStatus.BEING_INSTALLED, 5, canDelete = false, installed = false)
            assertTrue("R1--BetaStrongs" in c.selectedIds.value, "still shown, so still selected")
            c.updateDownloadStatus("R1--BetaStrongs", DocInstallStatus.INSTALL_CANCELLED, 0, canDelete = false, installed = false)
            c.updateDownloadStatus("R2--BetaStrongs", DocInstallStatus.INSTALLED, 100, canDelete = true, installed = true)
            assertEquals(setOf("R2--BetaStrongs"), c.displayed.value.filter { it.parentDocId != null }.map { it.docId }.toSet())
            assertEquals(if (alsoBible) setOf("R1--Beta") else emptySet(), c.selectedIds.value)
            assertEquals(alsoBible, c.selectionMode.value)
        }
    }

    @Test fun a_status_update_of_the_bible_leaves_its_sub_row_alone() {
        val c = controller()
        c.setDocuments(listOf(bible("Alpha"), bible("Beta"), addon("Beta")))
        val sub = c.sub("R1--Beta>R1--BetaStrongs")
        c.updateDownloadStatus("R1--Beta", DocInstallStatus.INSTALLED, 100, canDelete = true, installed = true)
        assertEquals(listOf("R1--Alpha", "R1--Beta", "R1--Beta>R1--BetaStrongs"), c.keys())
        assertEquals(DocInstallStatus.INSTALLED, c.sub("R1--Beta").installStatus)
        assertEquals(sub, c.sub("R1--Beta>R1--BetaStrongs"))
    }

    @Test fun attaching_without_a_strongs_addon_changes_nothing() {
        val shown = listOf(bible("Alpha"), row("font", DocCategory.AND_BIBLE))
        assertSame(shown, attachAddons(shown, shown))
    }

    // --- Strong's add-on in the download question (#3576) ---

    private fun question(vararg rows: DocRow, docId: String = "R1--Beta"): DocumentSelectionDialog.ConfirmDownload {
        val c = controller()
        c.setDocuments(rows.toList())
        c.requestDownloadConfirm(docId, "Download?", ADDON_LABEL)
        return c.dialog.value as DocumentSelectionDialog.ConfirmDownload
    }

    @Test fun a_bible_with_an_uninstalled_addon_offers_it_checked() {
        assertEquals(
            DocumentSelectionDialog.ConfirmDownload("Download?", DownloadExtra("R1--BetaStrongs", ADDON_LABEL, checked = true)),
            question(bible("Beta"), addon("beta", initials = "BetaStrongs"), addon("Alpha")),
        )
    }

    @Test fun an_addon_whose_download_failed_or_was_cancelled_is_offered() {
        for (status in listOf(DocInstallStatus.ERROR_DOWNLOADING, DocInstallStatus.INSTALL_CANCELLED)) {
            assertEquals("R1--BetaStrongs", question(bible("Beta"), addon("Beta", status = status)).extra?.docId, "$status")
        }
    }

    @Test fun without_an_addon_the_question_is_the_ordinary_one() {
        val ordinary = DocumentSelectionDialog.ConfirmDownload("Download?")
        assertEquals(ordinary, question(bible("Beta"), addon("Alpha")))
        // Only a Bible has add-ons: a commentary may share the initials, and the add-on itself is no Bible.
        assertEquals(ordinary, question(bible("Beta").copy(category = DocCategory.COMMENTARY), addon("Beta")))
        assertEquals(ordinary, question(bible("Beta"), addon("Beta"), docId = "R1--BetaStrongs"))
        // The host leaves addonFor out for an add-on that needs a newer app.
        assertEquals(ordinary, question(bible("Beta"), addon("Beta").copy(addonFor = null)))
        // The document chooser gives no label.
        val c = controller()
        c.setDocuments(listOf(bible("Beta"), addon("Beta")))
        c.requestDownloadConfirm("R1--Beta", "Download?")
        assertEquals(ordinary, c.dialog.value)
    }

    @Test fun an_addon_installed_from_any_repository_or_on_its_way_is_not_offered() {
        for (status in listOf(DocInstallStatus.INSTALLED, DocInstallStatus.UPGRADE_AVAILABLE, DocInstallStatus.BEING_INSTALLED)) {
            assertNull(question(bible("Beta"), addon("Beta"), addon("Beta", repo = "R2", status = status)).extra, "$status")
        }
        assertNull(question(bible("Beta"), addon("Beta").copy(installedFromOtherRepo = true)).extra, "a repository not listed")
        // A failed update: the old version is still installed.
        assertNull(question(bible("Beta"), addon("Beta", status = DocInstallStatus.ERROR_DOWNLOADING).copy(installed = true)).extra)
    }

    @Test fun of_two_addons_the_one_whose_initials_sort_first_is_offered() {
        assertEquals("R1--aNumbers", question(bible("Beta"), addon("Beta", "BNumbers"), addon("Beta", "aNumbers")).extra?.docId)
        // It is the one that would be used, so when it is installed the other one is not offered.
        assertNull(question(bible("Beta"), addon("Beta", "BNumbers"), addon("Beta", "aNumbers", status = DocInstallStatus.INSTALLED)).extra)
    }

    @Test fun the_offered_copy_is_the_one_of_the_sub_row() {
        val copies = arrayOf(addon("Beta", repo = "R1", rank = 0), addon("Beta", repo = "R2", rank = 1), addon("Beta", repo = "R3", rank = 2))
        assertEquals("R1--BetaStrongs", question(bible("Beta"), *copies).extra?.docId)
        assertEquals("R3--BetaStrongs", question(bible("Beta", repo = "R9"), *copies, docId = "R9--Beta").extra?.docId)
    }

    /** [confirmed] gets "a" for a document, and "a then b" for a Bible with the add-on that waits for it. */
    private fun downloading(confirmed: MutableList<String>) = DocumentSelectionController(
        langComparator = compareBy { it.displayName },
        onSelect = {}, onDelete = {}, onAbout = {}, onUnlock = {}, onStickyLanguage = {},
        onConfirmDownload = { confirmed += it },
        onConfirmDownloadWithAddon = { bible, addon -> confirmed += "$bible then $addon" },
    )

    @Test fun confirming_downloads_the_bible_and_then_the_addon() {
        val confirmed = mutableListOf<String>()
        val c = downloading(confirmed)
        c.setDocuments(listOf(addon("Beta"), bible("Beta")))
        c.requestDownloadConfirm("R1--Beta", "Download?", ADDON_LABEL)
        c.confirmDialog()
        assertEquals(listOf("R1--Beta then R1--BetaStrongs"), confirmed)
        assertEquals(DocumentSelectionDialog.None, c.dialog.value)
        c.confirmDialog()
        assertEquals(1, confirmed.size)
    }

    @Test fun confirming_unchecked_downloads_only_the_bible() {
        val confirmed = mutableListOf<String>()
        val c = downloading(confirmed)
        c.setDocuments(listOf(bible("Beta"), addon("Beta")))
        c.requestDownloadConfirm("R1--Beta", "Download?", ADDON_LABEL)
        c.setDownloadExtra(false)
        assertEquals(false, (c.dialog.value as DocumentSelectionDialog.ConfirmDownload).extra?.checked)
        c.confirmDialog()
        assertEquals(listOf("R1--Beta"), confirmed)
        // The choice belongs to that question only.
        c.requestDownloadConfirm("R1--Beta", "Download?", ADDON_LABEL)
        c.setDownloadExtra(false)
        c.setDownloadExtra(true)
        c.confirmDialog()
        assertEquals(listOf("R1--Beta", "R1--Beta then R1--BetaStrongs"), confirmed)
    }

    @Test fun cancelling_the_question_downloads_neither() {
        val confirmed = mutableListOf<String>()
        val c = downloading(confirmed)
        c.setDocuments(listOf(bible("Beta"), addon("Beta")))
        c.requestDownloadConfirm("R1--Beta", "Download?", ADDON_LABEL)
        c.dismissDialog()
        c.confirmDialog()
        assertEquals(emptyList(), confirmed)
    }

    @Test fun setting_the_checkbox_does_nothing_without_one() {
        val c = controller()
        c.setDownloadExtra(true)
        assertEquals(DocumentSelectionDialog.None, c.dialog.value)
        c.requestDownloadConfirm("KJV", "Download KJV")
        c.setDownloadExtra(true)
        assertEquals(DocumentSelectionDialog.ConfirmDownload("Download KJV"), c.dialog.value)
    }

    private fun missingBible(vararg rows: DocRow, docId: String = "R1--BetaStrongs", parent: String? = null): String? {
        val c = controller()
        c.setDocuments(rows.toList())
        return c.missingBibleOf(docId, parent)?.docId
    }

    @Test fun an_addon_misses_its_bible_only_when_no_copy_of_it_is_installed_or_on_its_way() {
        assertEquals("R1--beta", missingBible(bible("beta"), addon("Beta")))
        for (status in listOf(DocInstallStatus.INSTALLED, DocInstallStatus.UPGRADE_AVAILABLE, DocInstallStatus.BEING_INSTALLED)) {
            assertNull(missingBible(bible("Beta"), bible("BETA", repo = "R2", status = status), addon("Beta"), parent = "R1--Beta"), "$status")
        }
        assertNull(missingBible(bible("Beta").copy(installedFromOtherRepo = true), addon("Beta")), "a repository not listed")
    }

    /** The only installed Bible cannot be deleted, so canDelete does not tell that it is installed. */
    @Test fun a_bible_whose_update_failed_is_not_missing() {
        val failed = bible("Beta", status = DocInstallStatus.ERROR_DOWNLOADING)
        assertNull(missingBible(failed.copy(installed = true, canDelete = false), addon("Beta")))
        assertEquals("R1--Beta", missingBible(failed, addon("Beta")), "a failed first download")
    }

    @Test fun a_bible_installed_on_this_page_is_not_missing_after_its_update_fails() {
        val c = controller()
        c.setDocuments(listOf(bible("Beta"), addon("Beta")))
        assertEquals("R1--Beta", c.missingBibleOf("R1--BetaStrongs", null)?.docId)
        c.updateDownloadStatus("R1--Beta", DocInstallStatus.INSTALLED, 100, canDelete = false, installed = true)
        c.updateDownloadStatus("R1--Beta", DocInstallStatus.ERROR_DOWNLOADING, 0, canDelete = false, installed = true)
        assertNull(c.missingBibleOf("R1--BetaStrongs", null))
    }

    @Test fun an_addon_installed_on_this_page_is_not_offered_after_its_update_fails() {
        val c = controller()
        c.setDocuments(listOf(bible("Beta"), addon("Beta")))
        c.updateDownloadStatus("R1--BetaStrongs", DocInstallStatus.INSTALLED, 100, canDelete = false, installed = true)
        c.updateDownloadStatus("R1--BetaStrongs", DocInstallStatus.ERROR_DOWNLOADING, 0, canDelete = false, installed = true)
        c.requestDownloadConfirm("R1--Beta", "Download?", ADDON_LABEL)
        assertEquals(DocumentSelectionDialog.ConfirmDownload("Download?"), c.dialog.value)
    }

    @Test fun an_installed_addon_does_not_ask_for_its_missing_bible() {
        val installed = addon("Beta", status = DocInstallStatus.INSTALLED).copy(installed = true)
        assertNull(missingBible(bible("Beta"), installed))
        assertNull(missingBible(bible("Beta"), installed.copy(installStatus = DocInstallStatus.UPGRADE_AVAILABLE), parent = "R1--Beta"))
        // Another repository's copy of it, in the add-on filter.
        assertNull(missingBible(bible("Beta"), installed, addon("beta", "BETASTRONGS", repo = "R2"), docId = "R2--BETASTRONGS"))
        // Another add-on of the same Bible says nothing about this one.
        assertEquals("R1--Beta", missingBible(bible("Beta"), installed, addon("Beta", "Other"), docId = "R1--Other"))
    }

    @Test fun a_bible_in_no_repository_is_not_asked_for() {
        assertNull(missingBible(bible("Alpha"), addon("Beta")))
        assertNull(missingBible(bible("Beta").copy(category = DocCategory.COMMENTARY), addon("Beta")))
        assertNull(missingBible(bible("Beta").copy(placeholder = true), addon("Beta"), parent = "R1--Beta"), "a row that cannot be downloaded")
        assertNull(missingBible(bible("Beta"), addon("Beta"), docId = "R1--Beta"), "a Bible misses none")
    }

    @Test fun the_missing_bible_is_the_tapped_one_then_the_addons_repository_then_the_newest() {
        val r1 = bible("Beta", repo = "R1").copy(addonVersionRank = 0)
        val r2 = bible("Beta", repo = "R2").copy(addonVersionRank = 2)
        val r3 = bible("Beta", repo = "R3").copy(addonVersionRank = 1)
        assertEquals("R3--Beta", missingBible(r1, r2, r3, addon("Beta"), parent = "R3--Beta"))
        assertEquals("R1--Beta", missingBible(r3, r2, r1, addon("Beta")))
        assertEquals("R2--Beta", missingBible(r1, r2, r3, addon("Beta", repo = "R9"), docId = "R9--BetaStrongs"))
    }

    @Test fun confirming_the_bible_question_downloads_the_bible_and_then_the_addon() {
        val confirmed = mutableListOf<String>()
        val c = downloading(confirmed)
        c.setDocuments(listOf(bible("Beta"), addon("Beta")))
        c.requestDownloadWithBibleConfirm("R1--BetaStrongs", "R1--Beta", "As well?", "Why")
        assertEquals(DocumentSelectionDialog.ConfirmDownload("As well?", detail = "Why"), c.dialog.value)
        c.confirmDialog()
        assertEquals(listOf("R1--Beta then R1--BetaStrongs"), confirmed)
        c.requestDownloadWithBibleConfirm("R1--BetaStrongs", "R1--Beta", "As well?")
        c.dismissDialog()
        c.confirmDialog()
        assertEquals(1, confirmed.size, "Cancel downloads nothing")
    }

    @Test fun selecting_a_sub_row_names_its_bible_row() {
        val selected = mutableListOf<Pair<String, String?>>()
        fun selecting(onSelectSubRow: ((String, String) -> Unit)?) = if (onSelectSubRow == null) DocumentSelectionController(
            langComparator = compareBy { it.displayName }, onSelect = { selected += it to null },
            onDelete = {}, onAbout = {}, onUnlock = {}, onStickyLanguage = {},
        ) else DocumentSelectionController(
            langComparator = compareBy { it.displayName }, onSelect = { selected += it to null },
            onDelete = {}, onAbout = {}, onUnlock = {}, onStickyLanguage = {}, onSelectSubRow = onSelectSubRow,
        )
        val c = selecting { docId, parent -> selected += docId to parent }
        c.select("a")
        c.select("b", parentDocId = "a")
        selecting(null).select("c", parentDocId = "a")
        assertEquals(listOf("a" to null, "b" to "a", "c" to null), selected)
    }

    @Test fun failed_repositories_are_published_and_cleared() {
        val c = controller()
        assertEquals(emptyList(), c.failedRepositories.value)
        c.setFailedRepositories(listOf("CrossWire", "Lockman (CrossWire)"))
        assertEquals(listOf("CrossWire", "Lockman (CrossWire)"), c.failedRepositories.value)
        c.setFailedRepositories(emptyList())
        assertEquals(emptyList(), c.failedRepositories.value)
    }

    @Test fun catalogue_loading_is_true_until_the_last_overlapping_load_ends() = runTest {
        val c = controller()
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val a = launch(start = CoroutineStart.UNDISPATCHED) { c.trackCatalogueLoad { first.await() } }
        val b = launch(start = CoroutineStart.UNDISPATCHED) { c.trackCatalogueLoad { second.await() } }
        assertTrue(c.catalogueLoading.value)
        first.complete(Unit); a.join()
        assertTrue(c.catalogueLoading.value)
        second.complete(Unit); b.join()
        assertFalse(c.catalogueLoading.value)
    }

    @Test fun retry_does_not_start_twice_while_a_load_runs() = runTest {
        val c = controller()
        c.setFailedRepositories(listOf("CrossWire"))
        val gate = CompletableDeferred<Unit>()
        var reloads = 0
        val reload: suspend () -> Unit = { reloads++; gate.await(); c.setFailedRepositories(emptyList()) }
        val first = launch(start = CoroutineStart.UNDISPATCHED) { c.retryFailedRepositories(reload) }
        launch(start = CoroutineStart.UNDISPATCHED) { c.retryFailedRepositories(reload) }
        assertEquals(1, reloads)
        gate.complete(Unit); first.join()
        assertEquals(emptyList(), c.failedRepositories.value)
        assertFalse(c.catalogueLoading.value)
    }

    @Test fun retry_is_ignored_while_another_load_runs() = runTest {
        val c = controller()
        val gate = CompletableDeferred<Unit>()
        val load = launch(start = CoroutineStart.UNDISPATCHED) { c.trackCatalogueLoad { gate.await() } }
        var reloads = 0
        c.retryFailedRepositories { reloads++ }
        assertEquals(0, reloads)
        gate.complete(Unit); load.join()
        c.retryFailedRepositories { reloads++ }
        assertEquals(1, reloads)
    }

    @Test fun a_cancelled_load_ends_the_loading_state() = runTest {
        val c = controller()
        val load = launch(start = CoroutineStart.UNDISPATCHED) { c.trackCatalogueLoad { awaitCancellation() } }
        assertTrue(c.catalogueLoading.value)
        load.cancelAndJoin()
        assertFalse(c.catalogueLoading.value)
    }

    private companion object {
        const val ADDON_LABEL = "Also the numbers"
    }
}
