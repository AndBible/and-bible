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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import net.bible.sharedcore.ui.dialog.DialogAnswer
import net.bible.sharedui.components.dialog.AbAnswerCard
import net.bible.sharedui.components.dialog.AbDialogButton
import net.bible.sharedui.components.dialog.AbDialogCheckboxRow
import net.bible.sharedui.components.dialog.AbDialogShell
import net.bible.sharedui.components.dialog.DialogButtonRole
import net.bible.sharedui.components.dialog.abDialogDetailStyle

/**
 * Three or more answers to one question (spec §6.2, class F "answers"), on [AbDialogShell]. A list of ACTIONS belongs
 * in `AbActionSheet` instead (spec §7). [message] is HTML, shown as the detail under the lead ([title]).
 *
 * Each answer is an [AbAnswerCard] in the scrolling middle area, so every answer stays reachable at any font scale.
 * With [checkboxLabel] the dialog keeps a checkbox row and the answers become end-aligned buttons in the button row
 * (Confirm role, Destructive for a destructive answer); there are no cards then. An oversized button row scrolls
 * independently so the headline, message and checkbox stay reachable too.
 */
@Composable
fun AbOptionsDialog(
    title: String?,
    message: String?,
    options: List<DialogAnswer>,
    onSelect: (String) -> Unit,
    onDismissRequest: () -> Unit,
    dismissText: String? = null,
    cancellable: Boolean = true,
    checkboxLabel: String? = null,
    onSelectWithCheckbox: ((String, Boolean) -> Unit)? = null,
    initialChecked: Boolean = false,
) {
    var checked by remember { mutableStateOf(initialChecked) }
    AbDialogShell(
        onDismissRequest = { if (cancellable) onDismissRequest() },
        properties = DialogProperties(dismissOnBackPress = cancellable, dismissOnClickOutside = cancellable),
        lead = title?.let { t -> { Text(t) } },
        content = {
            if (message != null) AbHtmlText(message, Modifier.testTag("dialog-detail"), style = abDialogDetailStyle())
            if (checkboxLabel != null) {
                // Its height comes from the padding; the pointer target is still extended to 48dp.
                AbDialogCheckboxRow(
                    checkboxLabel, checked, onCheckedChange = { checked = it }, minHeight = 0.dp, verticalPadding = 8.dp,
                )
            } else {
                Column(
                    Modifier.padding(top = if (message != null) 12.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    options.forEach { option -> AbAnswerCard(option, onClick = { onSelect(option.value) }) }
                }
            }
        },
        buttons = {
            if (dismissText != null) AbDialogButton(dismissText, DialogButtonRole.Cancel, onDismissRequest)
            if (checkboxLabel != null) {
                options.asReversed().forEach { option ->
                    AbDialogButton(
                        option.label,
                        if (option.destructive) DialogButtonRole.Destructive else DialogButtonRole.Confirm,
                        onClick = {
                            if (onSelectWithCheckbox != null) onSelectWithCheckbox(option.value, checked)
                            else onSelect(option.value)
                        },
                    )
                }
            }
        },
    )
}
