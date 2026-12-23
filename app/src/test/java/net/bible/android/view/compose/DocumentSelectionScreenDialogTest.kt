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

package net.bible.android.view.compose

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import net.bible.android.TEST_SDK
import net.bible.service.common.DisplayColorMode
import net.bible.sharedcore.navigation.ChooserError
import net.bible.sharedcore.navigation.DocCategory
import net.bible.sharedcore.navigation.DocGroupBy
import net.bible.sharedcore.navigation.DocInstallStatus
import net.bible.sharedcore.navigation.DocRow
import net.bible.sharedcore.navigation.DocTypeFilter
import net.bible.sharedcore.navigation.DocumentSelectionDialog
import net.bible.sharedcore.navigation.DownloadExtra
import net.bible.sharedcore.navigation.LangOption
import net.bible.sharedcore.navigation.ProceedAnswer
import net.bible.sharedcore.navigation.attachAddons
import net.bible.sharedcore.navigation.defaultArrangement
import net.bible.sharedcore.navigation.groupDocuments
import net.bible.sharedui.ProvideAppLocals
import net.bible.sharedui.navigation.DocumentSelectionScreen
import net.bible.sharedui.theme.AbTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** Runs the test at font scale 3. */
@Retention(AnnotationRetention.RUNTIME) private annotation class LargestFont

/**
 * Task 16 (run-2 plan, appendix rows 7954/8004/8034/8234/9306/9333): `manageDownload`/
 * `handleDownloadDelete`/`handleDownloadDeleteIndex`/`showDownloadErrors` (and their ChooseDocument
 * counterparts) moved their `AlertDialog.Builder` confirm/error questions into
 * `DocumentSelectionController.dialog` (a `DocumentSelectionDialog`). This proves
 * [DocumentSelectionScreen] renders each variant's text and answers the right callback -- the
 * controller-level request/confirm/dismiss sequencing itself is `DocumentSelectionControllerTest`'s
 * job, including the D8-3 one-at-a-time queue.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [TEST_SDK], application = android.app.Application::class)
class DocumentSelectionScreenDialogTest {
    /** `@LargestFont` tests run at font scale 3, set before [compose] launches its activity (see AbDialogShellTest). */
    @get:Rule(order = 0) val fontScaleRule = TestRule { base, description ->
        object : Statement() {
            override fun evaluate() {
                RuntimeEnvironment.setFontScale(if (description.getAnnotation(LargestFont::class.java) != null) 3f else 1f)
                try { base.evaluate() } finally { RuntimeEnvironment.setFontScale(1f) }
            }
        }
    }
    @get:Rule(order = 1) val compose = createComposeRule()

    private var confirmCalls = 0
    private var dismissCalls = 0
    private var confirmProceedAnswer: ProceedAnswer? = null
    private var dismissProceedCalls = 0
    private val extraChanges = mutableListOf<Boolean>()
    private val clicked = mutableListOf<DocRow>()
    private val longClicked = mutableListOf<DocRow>()
    private val downloaded = mutableListOf<DocRow>()

    private fun show(dialog: DocumentSelectionDialog, rows: List<DocRow> = emptyList()) = compose.setContent {
        ProvideAppLocals {
            AbTheme(darkTheme = false, colorMode = DisplayColorMode.NORMAL, disableAnimations = true) {
                DocumentSelectionScreen(
                    title = "Documents",
                    downloadMode = true,
                    loading = false,
                    isRefreshing = false,
                    onRefresh = {},
                    grouped = groupDocuments(rows, DocGroupBy.NONE),
                    languages = emptyList(),
                    selectedLanguage = null,
                    typeFilters = emptyList(),
                    selectedTypeFilter = DocTypeFilter.ALL,
                    query = "",
                    resultCount = "0 documents",
                    selectionMode = false,
                    selectedIds = emptySet(),
                    error = null as ChooserError?,
                    dialog = dialog,
                    topBarActions = {},
                    onQueryChange = {},
                    searchModeActive = false,
                    onOpenSearch = {},
                    onCloseSearch = {},
                    onLanguageChange = {},
                    onTypeFilterChange = {},
                    arrangement = defaultArrangement(emptySet()),
                    groupKeys = listOf(DocGroupBy.NONE),
                    repositories = emptyList(),
                    rememberArrangement = false,
                    arrangementIsDefault = true,
                    onMoveSort = { _, _ -> },
                    onToggleSortDirection = {},
                    onGroupByChange = {},
                    onRepositoryChange = {},
                    onRememberChange = {},
                    onResetArrangement = {},
                    onRowClick = { clicked += it },
                    onRowLongClick = { longClicked += it },
                    onDownload = { downloaded += it },
                    onCancel = {},
                    onSelectionAbout = {},
                    onSelectionDelete = {},
                    onSelectionDeleteIndex = {},
                    onSelectionUnlock = {},
                    unlockVisible = false,
                    deleteVisible = false,
                    onDismissError = {},
                    onConfirmDialog = { confirmCalls++ },
                    onDownloadExtraChange = { extraChanges += it },
                    onDismissDialog = { dismissCalls++ },
                    onConfirmProceed = { confirmProceedAnswer = it },
                    onDismissProceed = { dismissProceedCalls++ },
                    onNavigateUp = {},
                    onExitSelection = {},
                )
            }
        }
    }

    @Test fun noneShowsNoDialog() {
        show(DocumentSelectionDialog.None)
        compose.onNodeWithText("Download King James Version").assertDoesNotExist()
    }

    @Test fun confirmDownload_showsTheMessage_okAnswersConfirm() {
        show(DocumentSelectionDialog.ConfirmDownload("Download King James Version"))
        compose.onNodeWithText("Download King James Version").assertExists()
        compose.onNodeWithText("Download", substring = false).performClick()
        assertEquals(1, confirmCalls)
        assertEquals(0, dismissCalls)
    }

    @Test fun confirmDownload_cancelAnswersDismiss_notConfirm() {
        show(DocumentSelectionDialog.ConfirmDownload("Download King James Version"))
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, confirmCalls)
        assertEquals(1, dismissCalls)
    }

    @Test fun confirmDownloadBackCancels() {
        show(DocumentSelectionDialog.ConfirmDownload("Download King James Version"))
        compose.waitForIdle()
        val dialog = ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog
        compose.runOnUiThread { dialog.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals("Back is Cancel", 1, dismissCalls)
        assertEquals(0, confirmCalls)
    }

    @Test fun confirmDownloadScrimTapDoesNothing() {
        show(DocumentSelectionDialog.ConfirmDownload("Download King James Version"))
        compose.waitForIdle()
        val dialog = ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog
        val now = SystemClock.uptimeMillis()
        compose.runOnUiThread {
            // A touch far outside the dialog window is what a scrim tap delivers to Dialog.onTouchEvent.
            dialog.onTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, -1000f, -1000f, 0))
            dialog.onTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, -1000f, -1000f, 0))
        }
        compose.waitForIdle()
        assertEquals(0, dismissCalls)
        assertEquals(0, confirmCalls)
        assertTrue("dialog still showing", dialog.isShowing)
        compose.onNodeWithText("Download King James Version").assertExists()
    }

    @Test fun confirmDelete_showsTheMessage_yesAnswersConfirm() {
        show(DocumentSelectionDialog.ConfirmDelete("Delete King James Version?"))
        compose.onNodeWithText("Delete King James Version?").assertExists()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(1, confirmCalls)
        assertEquals(0, dismissCalls)
    }

    @Test fun confirmDelete_noAnswersDismiss() {
        show(DocumentSelectionDialog.ConfirmDelete("Delete these documents?\n\nKJV\nESV"))
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, confirmCalls)
        assertEquals(1, dismissCalls)
    }

    // The SCREEN formats the lead (R.string.delete_search_index_question) from the bare docName the controller carries.
    @Test fun confirmDeleteIndex_showsTheFormattedMessage_deleteAnswersConfirm() {
        show(DocumentSelectionDialog.ConfirmDeleteIndex("King James Version"))
        compose.onNodeWithText("Delete the search index of “King James Version”?").assertExists()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(1, confirmCalls)
        assertEquals(0, dismissCalls)
    }

    @Test fun confirmDeleteIndex_cancelAnswersDismiss() {
        show(DocumentSelectionDialog.ConfirmDeleteIndex("King James Version"))
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, confirmCalls)
        assertEquals(1, dismissCalls)
    }

    @Test fun errors_showsTitleAndMessage_okAnswersDismiss() {
        show(DocumentSelectionDialog.Errors("Download errors", "Could not connect to the repository."))
        compose.onNodeWithText("Download errors").assertExists()
        compose.onNodeWithText("Could not connect to the repository.").assertExists()
        compose.onNodeWithText("OK").performClick()
        assertEquals(1, dismissCalls)
        assertEquals(0, confirmCalls)
    }

    // Task 23: classic askIfWantToProceed() (NH:7605-7623) -- title/message resolved through
    // ApplicationProvider the same way DocumentFilterBarTest's strings.all test does, rather than
    // hardcoding the English copy.
    private fun androidString(id: Int): String =
        androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getString(id)

    @Test fun proceedWithDownload_showsTitleAndOptions_yesAnswersConfirmProceedYes() {
        show(DocumentSelectionDialog.ProceedWithDownload)
        compose.onNodeWithText(androidString(net.bible.android.activity.R.string.download_documents_question)).assertExists()
        compose.onNodeWithText(
            androidString(net.bible.android.activity.R.string.install_zip), substring = true,
        ).assertExists()
        compose.onNodeWithText(androidString(net.bible.android.activity.R.string.download_dont_ask_again_consequence)).assertExists()
        compose.onNodeWithText("Download").performClick()
        assertEquals(ProceedAnswer.YES, confirmProceedAnswer)
        assertEquals(0, dismissProceedCalls)
    }

    @Test fun proceedWithDownload_doNotAskAgainAnswersConfirmProceedDontAskAgain() {
        show(DocumentSelectionDialog.ProceedWithDownload)
        compose.onNodeWithText(androidString(net.bible.android.activity.R.string.download_dont_ask_again)).performClick()
        assertEquals(ProceedAnswer.DONT_ASK_AGAIN, confirmProceedAnswer)
        assertEquals(0, dismissProceedCalls)
    }

    @Test fun proceedWithDownload_cancelAnswersDismissProceed_notConfirm() {
        show(DocumentSelectionDialog.ProceedWithDownload)
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(null, confirmProceedAnswer)
        assertEquals(1, dismissProceedCalls)
    }

    // Task 23: classic warnUserBooksNotDownloaded() (NH:8100-8114) -- one "OK" button, wired to the
    // same generic onDismissDialog every other single-button dialog in this screen uses (see
    // DocumentSelectionScreen's own comment on that branch for why confirm/dismiss are the same call).
    // Fix round 1: the classic layout's intro TextView (R.string.download_dialog_message, "The
    // following books could not be downloaded:") sits ABOVE the list; NavHostComposeActivity
    // .warnUserBooksNotDownloaded now rebuilds that shape as one HTML string (intro + "\n\n" +
    // names, plainTextToHtml'd together -- see that function's KDoc), so the fixture here mirrors
    // what the host actually sends rather than a bare name list.
    @Test fun booksNotDownloaded_showsTheIntroAndTheMessage_okAnswersDismiss() {
        val intro = androidString(net.bible.android.activity.R.string.download_dialog_message)
        // "<br>" (HtmlRuns' own escaping/joining format) renders as a newline (HtmlRuns.brBreak).
        show(DocumentSelectionDialog.BooksNotDownloaded("$intro<br><br>KJV<br>ESV"))
        compose.onNodeWithText(intro, substring = true).assertExists()
        compose.onNodeWithText("KJV\nESV", substring = true).assertExists()
        compose.onNodeWithText("OK").performClick()
        assertEquals(1, dismissCalls)
        assertEquals(0, confirmCalls)
    }

    /** The callbacks of a Strong's sub-row (#3576) get the sub-row itself: the add-on's id and the Bible row it is under. */
    @Test fun aSubRowHandsItselfToTheRowCallbacks() {
        val bible = DocRow(
            docId = "R1--ORB", osisId = "ORB", abbreviation = "ORB", name = "Orchard Bible",
            language = LangOption("en", "English", "en"), repository = "R1", category = DocCategory.BIBLE,
            installStatus = DocInstallStatus.INSTALLED, percentDone = 0, recommended = false, badWarn = false,
            locked = false, enciphered = false, canDelete = false, installSizeMb = 4.2, initials = "ORB",
        )
        val addon = bible.copy(
            docId = "R2--ORBStrongs", initials = "ORBStrongs", repository = "R2", category = DocCategory.AND_BIBLE,
            installStatus = DocInstallStatus.NOT_INSTALLED, addonFor = "ORB",
        )
        show(DocumentSelectionDialog.None, attachAddons(listOf(bible), listOf(bible, addon)))
        val subRow = compose.onNodeWithText("+ Strong's numbers")
        subRow.performClick()
        subRow.performTouchInput { longClick() }
        compose.onNodeWithContentDescription("Download").performClick()
        val expected = listOf("R2--ORBStrongs" to "R1--ORB")
        assertEquals(expected, clicked.map { it.docId to it.parentDocId })
        assertEquals(expected, longClicked.map { it.docId to it.parentDocId })
        assertEquals(expected, downloaded.map { it.docId to it.parentDocId })
    }

    // --- The Strong's add-on checkbox of the download question (#3576) ---

    @Test
    fun theDownloadQuestionShowsItsDetail() {
        show(DocumentSelectionDialog.ConfirmDownload("Download “Orchard Bible” as well?", detail = "The numbers need it."))
        compose.onNodeWithText("The numbers need it.").assertIsDisplayed()
    }

    private fun withExtra(checked: Boolean) = DocumentSelectionDialog.ConfirmDownload(
        "Download “Orchard Bible”?", DownloadExtra("R1--ORBStrongs", "Also download Strong's numbers", checked),
    )

    @Test fun confirmDownload_withoutAnExtraHasNoCheckbox() {
        show(DocumentSelectionDialog.ConfirmDownload("Download King James Version"))
        compose.onNode(isToggleable()).assertDoesNotExist()
    }

    @Test fun confirmDownload_theExtraIsOneCheckboxNodeWithItsLabel() {
        show(withExtra(checked = true))
        compose.onNodeWithText("Download “Orchard Bible”?").assertIsDisplayed()
        compose.onNode(isToggleable()).assertIsDisplayed().assertIsOn()
            .assertTextEquals("Also download Strong's numbers")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertHeightIsAtLeast(48.dp)
    }

    @Test fun confirmDownload_theWholeCheckboxRowToggles() {
        show(withExtra(checked = false))
        compose.onNode(isToggleable()).assertIsOff()
            .performTouchInput { click(centerLeft) }
            .performTouchInput { click(centerRight) }
        assertEquals("the state lives in the controller, so each tap asks for the opposite", listOf(true, true), extraChanges)
        assertEquals(0, confirmCalls + dismissCalls)
        compose.onNodeWithText("Download").performClick()
        assertEquals(1, confirmCalls)
    }

    @LargestFont
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "w320dp-h470dp")
    @Test fun confirmDownload_atTheLargestFontOnANarrowScreenEverythingIsReachable() {
        show(withExtra(checked = true))
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithText("Download").assertIsDisplayed()
        compose.onNodeWithText("Download “Orchard Bible”?").performScrollTo().assertIsDisplayed()
        compose.onNode(isToggleable()).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(96.dp).performClick()
        assertEquals(listOf(false), extraChanges)
        compose.onNodeWithText("Download").performClick()
        assertEquals(1, confirmCalls)
    }
}
