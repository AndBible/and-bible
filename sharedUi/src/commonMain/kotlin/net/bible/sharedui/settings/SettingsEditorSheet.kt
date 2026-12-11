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

package net.bible.sharedui.settings

import net.bible.sharedui.components.sheetFlexible
import net.bible.sharedui.components.SheetScrollBody
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import net.bible.sharedui.components.AbModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.bible.sharedcore.settings.SettingsEditorPage
import net.bible.sharedcore.settings.SettingsEditorStack
import net.bible.sharedcore.settings.SettingsItem
import net.bible.sharedcore.settings.SettingsScreenState
import net.bible.sharedui.components.AbListChoiceContent
import net.bible.sharedui.components.AbMultiSelectContent
import net.bible.sharedui.components.AbTextInputContent
import net.bible.sharedui.components.dialog.AbDialogButton
import net.bible.sharedui.components.dialog.AbDialogShell
import net.bible.sharedui.components.dialog.DialogButtonRole
import net.bible.sharedui.strings.LocalStrings

/**
 * The settings editor sheet shell. Renders nothing when [page] is null, so a host can render it
 * unconditionally — the same self-hiding contract `SearchSettingsSheet` uses, which is what lets the
 * reading view keep it as an unconditional sibling overlay.
 *
 * [onDismiss] is wired to the sheet's single `onDismissRequest`. Material3 gives one callback for
 * back, scrim tap and swipe-down and they cannot be told apart, and `BackHandler` cannot live in
 * commonMain — so a host maps it to `SettingsEditorStack.pop()`, which steps back one page and
 * closes at depth 1. That is deliberate: DO NOT "fix" it into a whole-sheet dismiss, or the page
 * stack becomes unreachable by back. [onClose] is the header ✕, which always closes outright.
 *
 * ROBORAZZI: never capture this composable with a non-null [page]. Forcing a `ModalBottomSheet` open
 * in a capture hangs Roborazzi and takes the whole `:app` suite with it. Golden the page's `*Content`
 * composable directly inside a plain `Column` instead — see `SettingsEditorSheetGoldenTest`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsEditorSheet(
    page: SettingsEditorPage?,
    title: String,
    showBack: Boolean,
    onDismiss: () -> Unit,
    onClose: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (page == null) return
    val strings = LocalStrings.current
    // skipPartiallyExpanded (round 14b §7.a / spec D4): every sheet in the port opens at content
    // height. Setting it HERE covers ColorSettingsEditorSheet, TextSettingRowEditorSheet and
    // GenericSettingsEditorSheet at once — all three reach Material3's sheet only through this shell.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    AbModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, showDragHandle = false) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showBack) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = strings.settingsEditorBack)
                    }
                } else {
                    Spacer(Modifier.padding(horizontal = 12.dp))
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onClose) {
                    Icon(Icons.Filled.Close, contentDescription = strings.settingsEditorClose)
                }
            }
            content()
        }
    }
}

/** A sheet page's confirm/cancel pair, right-aligned — the sheet analogue of AlertDialog's button row. */
@Composable
fun SheetConfirmRow(
    confirmLabel: String,
    cancelLabel: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    confirmEnabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onCancel) { Text(cancelLabel) }
        TextButton(onClick = onConfirm, enabled = confirmEnabled) { Text(confirmLabel) }
    }
}

/** A sheet page's reset/cancel/confirm triple — the sheet analogue of the numeric and margin
 *  dialogs' neutral "reset to inherited" button beside Cancel and OK. */
@Composable
fun SheetResetConfirmRow(
    resetLabel: String,
    confirmLabel: String,
    cancelLabel: String,
    onReset: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onReset) { Text(resetLabel) }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onCancel) { Text(cancelLabel) }
        TextButton(onClick = onConfirm) { Text(confirmLabel) }
    }
}

/**
 * A sheet page's page-switch/cancel/confirm triple — shaped exactly like [SheetResetConfirmRow] but
 * for a page that toggles between two BODIES of the same page (e.g. the colour picker's presets/
 * custom pages) rather than resetting a value to its inherited default. Kept as its own function
 * rather than reusing [SheetResetConfirmRow]'s `onReset` slot for this: that slot's name would then
 * lie about what the button does (it does not reset anything), and this branch has already paid
 * for a misleading name twice. [switchLabel] re-labels itself to the page it would switch TO,
 * mirroring [AbColorPickerDialog]'s neutral button.
 */
@Composable
fun SheetPageSwitchConfirmRow(
    switchLabel: String,
    confirmLabel: String,
    cancelLabel: String,
    onSwitchPage: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onSwitchPage) { Text(switchLabel) }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onCancel) { Text(cancelLabel) }
        TextButton(onClick = onConfirm) { Text(confirmLabel) }
    }
}

/**
 * The page body of a [SettingsItem.TextInputRow] editor: the text field plus its Apply/Cancel row.
 * Split out of [GenericSettingsEditorSheet] so it can be driven directly (a test or golden needs no
 * open `ModalBottomSheet`). It takes the sheet's [ColumnScope] receiver so the children land in the
 * same column as before the split, with no extra layout node.
 *
 * [onApply] receives the value to store: trimmed when the row is [SettingsItem.TextInputRow.nonNegativeIntOnly].
 * [onCancel] is called for Cancel only; the caller owns navigation.
 */
@Composable
fun ColumnScope.TextInputRowEditorContent(
    row: SettingsItem.TextInputRow,
    onApply: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val strings = LocalStrings.current
    var current by remember(row.key, row.value) { mutableStateOf(row.value) }
    SheetScrollBody {
        AbTextInputContent(
            initial = row.value,
            onValueChange = { current = it },
            numeric = row.numeric,
            masked = row.masked,
        )
    }
    // CR-9: a row that only takes a non-negative integer cannot apply anything else, so
    // the sheet never closes on a value the screen would silently drop.
    val applied = if (row.nonNegativeIntOnly) current.trim() else current
    val valid = !row.nonNegativeIntOnly || (applied.toIntOrNull()?.let { it >= 0 } == true)
    SheetConfirmRow(
        confirmLabel = strings.settingsEditorApply,
        cancelLabel = strings.cancel,
        onConfirm = { onApply(applied) },
        onCancel = onCancel,
        confirmEnabled = valid,
    )
}

/**
 * The generic settings editor sheet: the three item kinds `AbSettingsContent` used to open dialogs
 * for. Re-resolves the row from [state] on every recomposition and closes the sheet if the key has
 * vanished — the same discipline the three dialogs had, now expressed through
 * [SettingsEditorStack.closeIf].
 *
 * Public, not `internal`: [AbSettingsScreen] is not [AbSettingsContent]'s only caller —
 * [net.bible.sharedui.settings.SyncSettingsScreen] and [net.bible.sharedui.ai.PromptEditScreen]'s
 * Advanced tab also render it standalone (a host with its own top bar, per [AbSettingsContent]'s
 * kdoc), so they reuse this composable rather than duplicating its `when` block. It was `internal`
 * (module-scoped) until Settings editor sheets T10, when a SECOND module started rendering it:
 * [net.bible.android.view.activity.page.screen.ComposeReadingViewHost]'s reading-view in-place
 * editor, in `:app`, needed the SAME list-choice/text-input/multi-select page bodies for the four
 * text-display-settings `ListChoiceRow` types (FONTFAMILY/STRONGS/PAGE_SCROLL_AMOUNT/
 * SCROLL_HELPER_LINE_STYLE) that `AbSettingsContent` itself never routes through the editor stack
 * for the settings screen — see [net.bible.sharedcore.settings.textSettingEditorPageFor]. Widening
 * the visibility was the ruled-out alternative to duplicating this `when` block a third time (which
 * this project's review rubric treats as a defect, and the copies would drift). Lives here, not in
 * `AbSettingsScreen.kt`, for the same module-shared-infrastructure reason as
 * [SettingsEditorSheet]/[SheetConfirmRow] above.
 */
@Composable
fun GenericSettingsEditorSheet(
    state: SettingsScreenState,
    editor: SettingsEditorStack,
    page: SettingsEditorPage?,
    depth: Int,
    onListChoice: (String, String) -> Unit,
    onTextInput: (String, String) -> Unit,
    onMultiSelectChange: (String, Set<String>) -> Unit,
    /** Optional content above the editor, e.g. a [WindowOverrideNote]. */
    header: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val rowPage = page as? SettingsEditorPage.Row ?: return
    val row = state.visibleItems.firstOrNull { it.key == rowPage.key }
    LaunchedEffect(rowPage, row) {
        if (row == null) editor.closeIf { it is SettingsEditorPage.Row && it.key == rowPage.key }
    }
    if (row == null) return
    val strings = LocalStrings.current
    val title = when (row) {
        is SettingsItem.ListChoiceRow -> row.title
        is SettingsItem.TextInputRow -> row.title
        is SettingsItem.MultiSelectRow -> row.title
        // RenderSettingsItem only ever calls openListChoice/openTextInput/openMultiSelect for these
        // three row kinds, so a Row page can never resolve to any other SettingsItem subtype today.
        // Not exhaustively provable from this function alone, so kept as a safe no-op (a blank sheet
        // never renders — SettingsEditorSheet only renders once `page` is non-null AND this function
        // has returned a title) rather than an assertion that would crash if that ever changed.
        else -> return
    }
    SettingsEditorSheet(
        page = page,
        title = title,
        showBack = depth > 1,
        onDismiss = { editor.pop() },
        onClose = { editor.close() },
    ) {
        header?.invoke(this)
        when (row) {
            is SettingsItem.ListChoiceRow -> {
                // AbListChoiceContent's own modifier parameter lands INSIDE its `verticalScroll`
                // (`Modifier.verticalScroll(rememberScrollState()).then(modifier)`), so a height bound
                // passed there is measured by verticalScroll's child with maxHeight = Infinity, clamps
                // the inner Column's reported size only, and never reduces verticalScroll's own
                // viewport — scroll range collapses to 0 and rows past the bound become unreachable
                // rather than merely scroll-capped. Bounding from this true ANCESTOR Box instead makes
                // verticalScroll receive the finite maxHeight it needs to compute a real scroll range.
                // Matches AbMultiSelectContent's 400.dp — no reason for the sheet's two list editors to
                // clip at different heights.
                Box(modifier = Modifier.heightIn(max = 400.dp)) {
                    AbListChoiceContent(
                        choices = row.entries,
                        selectedValue = row.selectedValue,
                        // A single-choice pick commits and closes, exactly as the dialog's row onClick did.
                        onSelect = { onListChoice(row.key, it); editor.pop() },
                    )
                }
            }
            is SettingsItem.TextInputRow -> TextInputRowEditorContent(
                row = row,
                onApply = { onTextInput(row.key, it); editor.pop() },
                onCancel = { editor.pop() },
            )
            is SettingsItem.MultiSelectRow -> {
                var current by remember(row.key, row.selectedValues) {
                    mutableStateOf(row.selectedValues.toList())
                }
                AbMultiSelectContent(
                    options = row.options,
                    selectedIds = row.selectedValues.toList(),
                    idOf = { it.value },
                    labelOf = { it.label },
                    onCheckedChange = { current = it },
                    selectAllText = strings.selectAll,
                    selectNoneText = strings.selectNone,
                    // Flexible: the list takes what the sheet's half-window cap leaves above the confirm row.
                    modifier = sheetFlexible(),
                )
                SheetConfirmRow(
                    confirmLabel = strings.settingsEditorApply,
                    cancelLabel = strings.cancel,
                    onConfirm = { onMultiSelectChange(row.key, current.toSet()); editor.pop() },
                    onCancel = { editor.pop() },
                )
            }
            else -> Unit
        }
    }
}

/**
 * Tells the user that the current window keeps its own value of the setting being edited at
 * workspace level, so the edit does not show there (#4296), with [actionLabel] to let the window
 * follow the workspace value again. Theme colours only, so it stays grey in monochrome mode.
 */
@Composable
fun WindowOverrideNote(note: String, actionLabel: String, onAction: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(
            text = note,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onAction) { Text(actionLabel) }
    }
}

/**
 * The long-press dialog of a text-settings row whose value the active window overrides (#4296):
 * every row type (switch, list choice, sheet-edited) reaches the window action through it, since only
 * the sheet-edited rows have an editor of their own to hold a [WindowOverrideNote].
 * Buttons: cancel, [resetLabel] (the row's usual long-press revert) and [useInWindowLabel].
 */
@Composable
fun WindowOverrideDialog(
    note: String,
    useInWindowLabel: String,
    resetLabel: String,
    cancelLabel: String,
    onUseInWindow: () -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    AbDialogShell(
        onDismissRequest = onDismiss,
        buttons = {
            AbDialogButton(cancelLabel, DialogButtonRole.Cancel, onDismiss)
            AbDialogButton(resetLabel, DialogButtonRole.Neutral, onReset)
            AbDialogButton(useInWindowLabel, DialogButtonRole.Confirm, onUseInWindow)
        },
        lead = { Text(note) },
    )
}
