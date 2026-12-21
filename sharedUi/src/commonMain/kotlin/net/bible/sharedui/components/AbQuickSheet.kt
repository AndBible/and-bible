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

package net.bible.sharedui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * The reading view's quick-sheet shell: header, optional tabs, a bounded+faded scroll region and an
 * optional fixed footer row. Round 15b, spec §4.2.
 *
 * WHY A FOURTH SHELL. Round 14a's `AbChoiceSheet`/`AbMultiSelectSheet`/`AbActionSheet` are
 * dialog-shaped — a title, a list, a dismiss. None supports a back affordance, header actions, tabs
 * or a footer, and all four of round 15b's surfaces need some of those.
 *
 * THE BACK CONTRACT, and why the hide-then-reshow is unavoidable here (fix round 2 correction: an
 * earlier version of this kdoc claimed the shell could decide "before M3 hides anything" — that is
 * false, and the claim below replaces it). Disassembling this project's own `material3` jar shows
 * every M3 dismiss path — `animateToDismiss` for swipe/scrim/back, `settleToDismiss` for a flung
 * swipe — runs `sheetState.hide()` **to completion** and only THEN calls [onDismiss]'s
 * `onDismissRequest`. M3 does carry its own internal effect that re-shows a sheet after such a hide,
 * but it is keyed on the `sheetState` OBJECT IDENTITY, so it never re-fires for a state this
 * composable keeps alive across recompositions — which is exactly why `SpeakSettingsSheet.kt:111`
 * has to re-show by hand, and why this shell must too. A `BackHandler` intercepting back BEFORE M3
 * ever saw it would avoid the blip, but it cannot live in commonMain — this port already records
 * that twice, at `SettingsEditorSheet.kt:64` and `SpeakSettingsSheet.kt:57` — and closing the whole
 * sheet on any gesture dismiss (the alternative considered and rejected) would make a swipe or
 * system back on a back-able page skip past the header's own back arrow and exit the sheet entirely,
 * which is worse.
 *
 * So: a dismiss request with [canGoBack] == true calls [onBack] **and** re-shows the sheet via
 * `sheetState.show()`, both from this ONE explicit place, keyed on the caller's own [canGoBack] —
 * not a per-sheet `LaunchedEffect(sheetState.isVisible)` keyed on visibility, which would also fire
 * on every REAL close and have nothing to distinguish the two. That is this shell's actual
 * contribution: one hide/show blip, decided in one place, instead of the visibility-keyed workaround
 * duplicated per sheet.
 *
 * [dismissRoutesToBack] is the ONE escape hatch from that routing, and it exists because the routing
 * has a real cost: with it on, a swipe-down or a scrim tap on a back-able page CANNOT close the
 * sheet at all — both pop one page and the sheet re-shows, leaving ✕ as the only way out, where a
 * scrim tap means "close this" everywhere else in this app. Setting it to `false` sends every M3
 * dismiss straight to [onDismiss] (swipe, scrim AND back), which is only correct for a host that
 * separates system back out for itself with its own `BackHandler` — and a `BackHandler` cannot live
 * in commonMain, so by construction only an `:app`-side host may pass `false`. Round 15b's grid
 * quick sheet (`ComposeReadingViewHost`, spec §4.6) is the one such caller today; every other quick
 * sheet keeps the default, so their contract is exactly as described above.
 *
 * ROBORAZZI: never capture this composable — an open `ModalBottomSheet` hangs the capture and takes
 * the whole `:app` suite with it. Capture [AbQuickSheetContent] instead.
 */
/**
 * Test tag on the open sheet's surface. The sheet draws in its own window, so a tag on a wrapper composed around the
 * sheet (`ReadingQuickSheetTag`) has no size there and is invisible to XCUITest; this one carries the sheet's frame.
 */
const val AbQuickSheetTag = "ab-quick-sheet"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AbQuickSheet(
    open: Boolean,
    title: String,
    onDismiss: () -> Unit,
    canGoBack: () -> Boolean = { false },
    onBack: () -> Unit = {},
    dismissRoutesToBack: Boolean = true,
    actions: (@Composable RowScope.() -> Unit)? = null,
    tabs: List<AbQuickSheetTab> = emptyList(),
    selectedTabId: String? = null,
    onTabSelected: (String) -> Unit = {},
    footer: (@Composable () -> Unit)? = null,
    canScrollForward: () -> Boolean = { false },
    bodyFillsSheetCap: Boolean = false,
    minCapHeight: Dp = AbSheetMinCapHeight,
    body: @Composable () -> Unit,
) {
    if (!open) return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    AbModalBottomSheet(
        // Swipe, scrim tap and back all arrive here, and M3 cannot tell them apart. When the body
        // has somewhere to go back to, that is what a dismiss means; only an empty stack closes —
        // unless the caller has its own BackHandler and opted out with `dismissRoutesToBack = false`,
        // in which case everything arriving here really is a swipe or a scrim tap and means "close".
        onDismissRequest = {
            if (dismissRoutesToBack && canGoBack()) {
                onBack()
                // M3 has ALREADY completed hide() by the time it calls us (verified against this
                // project's material3 bytecode), and its own re-show effect is keyed on the
                // sheetState identity, so it will not re-fire. Re-showing here is therefore not a
                // workaround we could design away — it is the only way a page-stack pop can keep the
                // sheet on screen. A BackHandler that intercepted back BEFORE M3 saw it would avoid
                // the hide/show blip, but it cannot live in commonMain (SettingsEditorSheet.kt:64,
                // SpeakSettingsSheet.kt:57).
                scope.launch { sheetState.show() }
            } else {
                onDismiss()
            }
        },
        sheetState = sheetState,
        showDragHandle = false,
        minCapHeight = minCapHeight,
        modifier = Modifier.testTag(AbQuickSheetTag),
    ) {
        AbQuickSheetContent(
            title = title,
            onClose = onDismiss,
            canGoBack = canGoBack,
            onBack = onBack,
            actions = actions,
            tabs = tabs,
            selectedTabId = selectedTabId,
            onTabSelected = onTabSelected,
            footer = footer,
            canScrollForward = canScrollForward,
            bodyFillsSheetCap = bodyFillsSheetCap,
            body = body,
        )
    }
}

/**
 * One tab of [AbQuickSheet], carrying a stable [id] alongside its display [label].
 *
 * Identity-keyed rather than index-keyed on purpose: a caller that hides a tab (or has its tab list
 * arrive asynchronously) can persist and restore a SELECTION, where an index would silently restore
 * a different tab the first time the list's shape changed.
 */
data class AbQuickSheetTab(val id: String, val label: String)

/**
 * [AbQuickSheet]'s body. Stateless and free of any sheet container, which is what makes it
 * capturable — and what `SettingsEditorSheetGuardTest` requires of every sheet body.
 *
 * The sheet as a whole is capped at [AbSheetMaxHeightFraction] of the window by [AbModalBottomSheet]; the body is the
 * flexible part ([AbSheetScrollBound]), so the header, tabs and [footer] stay visible and the body scrolls in what is
 * left.
 *
 * [bodyFillsSheetCap]: false keeps the fixed [AbSheetContentMaxHeight] upper limit on the body. True lifts it inside
 * a sheet, for a body that sizes itself to its content and should get all the room the half-window cap leaves (the
 * grid key chooser, #4133; the label list). A content-only frame has no sheet cap and keeps its old bound.
 */
@Composable
fun AbQuickSheetContent(
    title: String,
    onClose: () -> Unit,
    canGoBack: () -> Boolean = { false },
    onBack: () -> Unit = {},
    actions: (@Composable RowScope.() -> Unit)? = null,
    tabs: List<AbQuickSheetTab> = emptyList(),
    selectedTabId: String? = null,
    onTabSelected: (String) -> Unit = {},
    footer: (@Composable () -> Unit)? = null,
    canScrollForward: () -> Boolean = { false },
    bodyFillsSheetCap: Boolean = false,
    body: @Composable () -> Unit,
) {
    if (!bodyFillsSheetCap || LocalAbSheetHeightCapped.current) {
        // Inside a sheet the half-window cap bounds everything and the body flexes; only the fixed upper limit is
        // chosen here (none for a body that fills what the cap leaves).
        val bodyMax = if (bodyFillsSheetCap) Dp.Unspecified else AbSheetContentMaxHeight
        QuickSheetColumn(title, onClose, canGoBack, onBack, actions, tabs, selectedTabId, onTabSelected, footer,
            canScrollForward, bodyMax, body)
    } else {
        // A content-only frame (goldens, UI tests) has no sheet cap: keep the bound it always had, 70 % of the
        // height it is given, or the fixed limit when unbounded, so the frames' goldens do not move.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val bodyMax = if (maxHeight == Dp.Infinity) AbSheetContentMaxHeight else maxHeight * FrameBodyFraction
            QuickSheetColumn(title, onClose, canGoBack, onBack, actions, tabs, selectedTabId, onTabSelected, footer,
                canScrollForward, bodyMax, body)
        }
    }
}

/** Frame-only body share (see [AbQuickSheetContent]); a real sheet is capped by [AbSheetMaxHeightFraction] instead. */
private const val FrameBodyFraction = 0.7f

@Composable
private fun QuickSheetColumn(
    title: String,
    onClose: () -> Unit,
    canGoBack: () -> Boolean,
    onBack: () -> Unit,
    actions: (@Composable RowScope.() -> Unit)?,
    tabs: List<AbQuickSheetTab>,
    selectedTabId: String?,
    onTabSelected: (String) -> Unit,
    footer: (@Composable () -> Unit)?,
    canScrollForward: () -> Boolean,
    bodyMaxHeight: Dp,
    body: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        AbSheetHeader(title = title, onClose = onClose, canGoBack = canGoBack, onBack = onBack, actions = actions)
        if (tabs.isNotEmpty()) {
            // Tap only, deliberately: a HorizontalPager would add a third gesture competing with
            // the sheet's vertical drag and the list's vertical scroll (spec §4.2).
            // An unknown or null id falls back to the first tab, so a caller restoring a tab that
            // is not visible this time lands somewhere sane instead of on nothing.
            val selectedIndex = tabs.indexOfFirst { it.id == selectedTabId }.coerceAtLeast(0)
            CappedBarFontScale {
                TabRow(selectedTabIndex = selectedIndex) {
                    tabs.forEachIndexed { index, tab ->
                        Tab(
                            selected = index == selectedIndex,
                            onClick = { onTabSelected(tab.id) },
                            text = { Text(tab.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            }
        }
        AbSheetScrollBound(
            canScrollForward = canScrollForward,
            maxHeight = bodyMaxHeight,
            modifier = if (LocalAbSheetHeightCapped.current) Modifier.keepScrollInSheetBody() else Modifier,
            content = body,
        )
        if (footer != null) {
            HorizontalDivider()
            footer()
        }
    }
}

/**
 * The fixed footer row: the single affordance by which a quick sheet reaches its full screen.
 * Outside the scroll region on purpose, so it is reachable from every tab and frames the scroll
 * area's bottom (the `SheetConfirmRow` idiom, `SettingsEditorSheet.kt:118`).
 */
@Composable
fun AbQuickSheetFooterRow(text: String, onClick: () -> Unit) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 16.dp),
    )
}
