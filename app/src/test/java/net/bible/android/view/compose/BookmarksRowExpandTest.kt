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

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import net.bible.android.TEST_SDK
import net.bible.android.activity.R
import net.bible.service.common.DisplayColorMode
import net.bible.sharedcore.bookmark.BookmarkFilterLabel
import net.bible.sharedcore.bookmark.BookmarkRow
import net.bible.sharedcore.bookmark.BookmarkSortMode
import net.bible.sharedcore.bookmark.BookmarksController
import net.bible.sharedcore.bookmark.BookmarksService
import net.bible.sharedcore.search.StyledText
import net.bible.sharedui.ProvideAppLocals
import net.bible.sharedui.bookmark.BookmarksScreen
import net.bible.sharedui.theme.AbTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [TEST_SDK], application = android.app.Application::class)
class BookmarksRowExpandTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val expandText: String get() = context.getString(R.string.bookmark_expand_row)

    // Long enough to overflow three lines of bodyMedium at the default Robolectric width.
    private val longText = List(12) {
        "In the beginning God created the heavens and the earth and the earth was without form."
    }.joinToString(" ")

    private fun row(id: String, content: String, notes: String? = null) = BookmarkRow(
        id = id,
        title = "Genesis 1:1",
        dateText = "Mon, 2026-07-13 09:15",
        content = StyledText.plain(content),
        notes = notes?.let { StyledText.plain(it) },
        labelColors = emptyList(),
        isSpeak = false,
    )

    /**
     * [showNotes] is a lambda, not a plain Boolean, so a test can flip it mid-composition: it is
     * read inside `setContent`, which makes the read a tracked snapshot read.
     */
    private fun setScreen(
        rows: List<BookmarkRow>,
        expandedIds: Set<String> = emptySet(),
        showNotes: () -> Boolean = { true },
        onToggleExpand: (String) -> Unit = {},
        onRowClick: (String, Int) -> Unit = { _, _ -> },
        controller: BookmarksController? = null,
    ) {
        compose.setContent {
            ProvideAppLocals {
                AbTheme(darkTheme = false, colorMode = DisplayColorMode.NORMAL, disableAnimations = true) {
                    BookmarksScreen(
                        title = "Bookmarks",
                        rows = controller?.rows?.collectAsState()?.value ?: rows,
                        filterLabels = listOf(BookmarkFilterLabel(0, "All")),
                        selectedFilterIndex = 0,
                        sortMode = BookmarkSortMode.BIBLE_ORDER,
                        searchText = "",
                        showNotes = showNotes(),
                        selection = emptySet(),
                        expandedIds = expandedIds,
                        loading = false,
                        onSelectFilter = {},
                        onCycleSort = {},
                        onSearch = {},
                        searchModeActive = false,
                        onOpenSearch = {},
                        onCloseSearch = {},
                        onToggleShowNotes = {},
                        onRowClick = onRowClick,
                        onRowLongClick = {},
                        onToggleSelected = {},
                        onToggleExpand = onToggleExpand,
                        onAssignSelected = {},
                        onDeleteSelected = {},
                        onClearSelection = {},
                        onManageLabels = {},
                        onExportCsv = {},
                        onImportCsv = {},
                        onUp = {},
                    )
                }
            }
        }
    }

    @Test fun previews_load_only_for_rows_brought_into_view() {
        val requested = mutableSetOf<Int>()
        val rows = List(2_000) { index ->
            row("b$index", "").copy(content = null, loadContent = {
                requested.add(index)
                StyledText.plain("Preview $index")
            })
        }
        setScreen(rows)
        compose.onNodeWithText("Preview 0").assertIsDisplayed()
        compose.runOnIdle {
            assertFalse(1_000 in requested)
            assertTrue(requested.size < 100)
        }

        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(1_000)
        compose.onNodeWithText("Preview 1000").assertIsDisplayed()
        compose.runOnIdle { assertTrue(requested.size < 100) }
    }

    @Test fun refreshing_the_list_keeps_the_visible_preview_without_requesting_it_again() {
        var previewLoads = 0
        var listLoads = 0
        val service = object : BookmarksService {
            override suspend fun filterLabels() = listOf(BookmarkFilterLabel(0, "All"))
            override suspend fun loadRows(
                filterIndex: Int, sort: BookmarkSortMode, search: String?, showNotes: Boolean,
            ): List<BookmarkRow> {
                listLoads++
                return listOf(row("b1", "").copy(content = null, loadContent = {
                    previewLoads++
                    StyledText.plain(longText)
                }))
            }
            override suspend fun existingIds(ids: Set<String>) = ids
            override fun loadSortMode() = BookmarkSortMode.BIBLE_ORDER
            override fun saveSortMode(mode: BookmarkSortMode) = Unit
            override fun loadShowNotes() = true
            override fun saveShowNotes(v: Boolean) = Unit
        }
        val controller = BookmarksController(service, CoroutineScope(Dispatchers.Unconfined), 0,
            { _, _ -> }, {}, {}, {}, {}, {})
        setScreen(emptyList(), controller = controller)
        compose.onNodeWithContentDescription(expandText).assertIsDisplayed()
        compose.runOnIdle { controller.refresh() }
        compose.onNodeWithText(longText).assertIsDisplayed()
        compose.onNodeWithContentDescription(expandText).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(2, listLoads)
            assertEquals(1, previewLoads)
        }
    }

    @Test fun a_failed_preview_displays_the_error_fallback() {
        setScreen(listOf(row("b1", "").copy(content = null, loadContent = {
            throw IllegalStateException("Preview unavailable")
        })))
        compose.onNodeWithText(context.getString(R.string.error_occurred)).assertIsDisplayed()
    }

    @Test fun a_short_row_gets_no_expand_chevron() {
        setScreen(listOf(row("b1", "For God so loved the world.")))
        compose.onNodeWithContentDescription(expandText).assertDoesNotExist()
    }

    @Test fun a_clipped_row_gets_an_expand_chevron() {
        setScreen(listOf(row("b1", longText)))
        compose.onNodeWithContentDescription(expandText).assertIsDisplayed()
    }

    @Test fun a_row_whose_only_long_field_is_the_note_gets_a_chevron_too() {
        setScreen(listOf(row("b1", "Short verse.", notes = longText)))
        compose.onNodeWithContentDescription(expandText).assertIsDisplayed()
    }

/**
     * The measured clipping flags self-correct while the measured `Text` stays in composition — but
     * the notes `Text` LEAVES composition when "Show notes" is switched off, so nothing could clear
     * `notesClipped` and the row kept a chevron that expanded nothing visible. Flipping the flag on
     * a live composition is the only way to see it: a screen composed with showNotes=false from the
     * start never sets the flag at all.
     */
    @Test fun hiding_the_notes_retires_the_chevron_that_only_a_long_note_earned() {
        val showNotes = mutableStateOf(true)
        setScreen(
            rows = listOf(row("b1", "Short verse.", notes = longText)),
            showNotes = { showNotes.value },
        )
        compose.onNodeWithContentDescription(expandText).assertIsDisplayed()

        showNotes.value = false
        compose.waitForIdle()

        compose.onNodeWithContentDescription(expandText).assertDoesNotExist()
    }

    @Test fun tapping_the_chevron_toggles_expansion_and_does_not_open_the_bookmark() {
        var expanded: String? = null
        var opened: String? = null
        setScreen(
            rows = listOf(row("b1", longText)),
            onToggleExpand = { expanded = it },
            onRowClick = { id, _ -> opened = id },
        )
        compose.onNodeWithContentDescription(expandText).performClick()
        assertEquals("b1", expanded)
        // The chevron's own clickable must consume the tap; if it bubbles to the row's
        // combinedClickable the user gets navigated away instead of a longer row.
        assertNull(opened)
    }

    @Test fun tapping_the_row_still_opens_the_bookmark() {
        var opened: String? = null
        setScreen(rows = listOf(row("b1", longText)), onRowClick = { id, _ -> opened = id })
        compose.onNodeWithText("Genesis 1:1").performClick()
        assertEquals("b1", opened)
    }

    @Test fun an_expanded_row_offers_the_collapse_affordance() {
        setScreen(rows = listOf(row("b1", longText)), expandedIds = setOf("b1"))
        // Fully expanded, longText's ~1100 characters push the chevron below Robolectric's tiny
        // default viewport (320x470px) -- scroll it into view first, same as a real long list.
        compose.onNodeWithContentDescription(context.getString(R.string.bookmark_collapse_row))
            .performScrollTo()
            .assertIsDisplayed()
    }
}
