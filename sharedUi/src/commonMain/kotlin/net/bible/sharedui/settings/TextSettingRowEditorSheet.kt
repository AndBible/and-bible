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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import net.bible.sharedcore.settings.SettingsEditorPage
import net.bible.sharedcore.settings.TextSettingRow
import net.bible.sharedcore.settings.TextSettingRowValue
import net.bible.sharedcore.settings.TextSettingType
import net.bible.sharedui.components.SheetScrollBody

/**
 * The sheet pages for the text display settings whose editor is a slider or a set of sliders:
 * FONTSIZE / TOPMARGIN / LINE_SPACING (one slider) and MARGINSIZE (three). Public and in its own
 * file because two hosts render it — the settings screen and the reading view's in-place editor —
 * and they must show the same editor.
 *
 * [rows] rather than the whole `TextDisplaySettingsScreenState`: neither host needs a title, search
 * state or item list to drive this composable, only the raw row values it edits.
 *
 * Re-resolves the row from [rows] on every recomposition (never a click-time snapshot — see
 * [TextDisplaySettingsScreen]'s own kdoc for why) and self-closes via [onClose] if the row vanishes
 * from underneath it, mirroring [GenericSettingsEditorSheet]'s identical discipline.
 *
 * [onPop] is wired to the sheet's `onDismiss` (back/scrim/swipe-down) and [onClose] to its header
 * ✕ — see [SettingsEditorSheet]'s kdoc for why those are different callbacks. Committing (OK),
 * reverting and cancelling all call [onClose], not [onPop]: these pages are always opened at depth 1
 * from the settings list, and every one of those three actions should return to the list, not to a
 * parent page — true even if a future caller pushes this page deeper, which [onPop] alone would not
 * guarantee.
 */
@Composable
fun TextSettingRowEditorSheet(
    pages: List<SettingsEditorPage>,
    rows: Map<TextSettingType, TextSettingRow>,
    dialogLabels: TextDisplaySettingsScreenLabels,
    onNumericChange: (String, Int) -> Unit,
    onMarginsChange: (String, Int, Int, Int) -> Unit,
    onRevert: (String) -> Unit,
    onPop: () -> Unit,
    onClose: () -> Unit,
    fontSizeMultiplierPercent: Int = 100,
    /** Lets the active window follow the workspace value of the given key again (#4296). */
    onUseInWindow: (String) -> Unit = {},
) {
    val editorPage = pages.lastOrNull()
    val rowPage = editorPage as? SettingsEditorPage.Row
    val pageType = rowPage?.key?.let { k -> TextSettingType.entries.firstOrNull { it.name == k } }
    val pageRow = pageType?.let { rows[it] }
    LaunchedEffect(rowPage, pageRow) {
        if (rowPage != null && pageRow == null) onClose()
    }
    if (rowPage != null && pageType != null && pageRow != null) {
        val sheetTitle = when (pageType) {
            TextSettingType.FONTSIZE -> dialogLabels.fontSizeDialogTitle
            TextSettingType.TOPMARGIN -> dialogLabels.topMarginDialogTitle
            TextSettingType.LINE_SPACING -> dialogLabels.lineSpacingDialogTitle
            TextSettingType.MARGINSIZE -> dialogLabels.marginSizeDialogTitle
            else -> ""
        }
        SettingsEditorSheet(
            page = editorPage,
            title = sheetTitle,
            showBack = pages.size > 1,
            onDismiss = onPop,
            onClose = onClose,
        ) {
            if (pageType == TextSettingType.MARGINSIZE) {
                // Safe cast, not a hard assertion -- matches GenericSettingsEditorSheet's documented
                // "safe no-op" discipline (SettingsEditorSheet.kt:216,232). `pageType == MARGINSIZE`
                // guarantees `pageRow.value` is a `Margins` for every key the CURRENT routing tables
                // (`textSettingEditorPageFor`, `ComposeReadingViewHost.listChoiceTextSettingKeys`) hand
                // this composable, but nothing in THIS file enforces that invariant, and this file is
                // shared by two hosts. Adding a ninth sheet-editable type and forgetting one host's
                // table would otherwise crash mid-compose of the reading view on an unchecked cast --
                // render nothing instead.
                val margins = pageRow.value as? TextSettingRowValue.Margins ?: return@SettingsEditorSheet
                var left by remember(margins) { mutableIntStateOf(margins.left) }
                var right by remember(margins) { mutableIntStateOf(margins.right) }
                var maxWidth by remember(margins) { mutableIntStateOf(margins.maxWidth) }
                // SheetScrollBody (#4207): under the half-window cap the sliders scroll and the confirm row below
                // keeps its height; a plain body would squeeze the row to nothing.
                SheetScrollBody {
                    MarginContent(
                        margins = margins,
                        leftLabelFormat = dialogLabels.marginLeftLabelFormat,
                        rightLabelFormat = dialogLabels.marginRightLabelFormat,
                        maxWidthLabelFormat = dialogLabels.marginMaxWidthLabelFormat,
                        onValueChange = { l, r, m -> left = l; right = r; maxWidth = m },
                    )
                    if (pageRow.overriddenInActiveWindow) {
                        WindowOverrideNote(dialogLabels.windowOverrideNote, dialogLabels.useInWindowLabel,
                            onAction = { onUseInWindow(rowPage.key) })
                    }
                }
                SheetResetConfirmRow(
                    resetLabel = dialogLabels.resetToInheritedLabel,
                    confirmLabel = dialogLabels.okLabel,
                    cancelLabel = dialogLabels.cancelLabel,
                    onReset = { onRevert(rowPage.key); onClose() },
                    onConfirm = { onMarginsChange(rowPage.key, left, right, maxWidth); onClose() },
                    onCancel = onClose,
                )
            } else {
                // Same safe-cast reasoning as the Margins branch above -- the "safe no-op" discipline
                // matters here specifically because [pageRow] came from the RECOMPOSITION-time state,
                // not a click-time snapshot, so a shape mismatch surfaces mid-compose, not on a button
                // press.
                val numeric = pageRow.value as? TextSettingRowValue.Numeric ?: return@SettingsEditorSheet
                var current by remember(numeric.value, numeric.min, numeric.max) { mutableIntStateOf(numeric.value) }
                val fontChoice = rows[TextSettingType.FONTFAMILY]?.value as? TextSettingRowValue.Choice
                val font = fontChoice?.entries?.firstOrNull { it.value == fontChoice.selectedValue }?.font
                    ?: fontChoice?.selectedValue?.let { net.bible.sharedcore.settings.SettingsItem.ChoiceFont.Family(it) }
                // Same as the margins page: the slider and its fixed-height preview scroll, the row stays.
                SheetScrollBody {
                    NumericTextSettingContent(
                        type = pageType,
                        numeric = numeric,
                        fontSize = (rows[TextSettingType.FONTSIZE]?.value as? TextSettingRowValue.Numeric)?.value ?: 16,
                        lineSpacing = (rows[TextSettingType.LINE_SPACING]?.value as? TextSettingRowValue.Numeric)?.value ?: 16,
                        font = font,
                        fontSizeMultiplierPercent = fontSizeMultiplierPercent,
                        onValueChange = { current = it },
                    )
                    if (pageRow.overriddenInActiveWindow) {
                        WindowOverrideNote(dialogLabels.windowOverrideNote, dialogLabels.useInWindowLabel,
                            onAction = { onUseInWindow(rowPage.key) })
                    }
                }
                SheetResetConfirmRow(
                    resetLabel = dialogLabels.resetToInheritedLabel,
                    confirmLabel = dialogLabels.okLabel,
                    cancelLabel = dialogLabels.cancelLabel,
                    onReset = { onRevert(rowPage.key); onClose() },
                    onConfirm = { onNumericChange(rowPage.key, current); onClose() },
                    onCancel = onClose,
                )
            }
        }
    }
}
