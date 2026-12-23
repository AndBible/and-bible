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

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified

/** Owns the working checked set; [onCheckedChange] reports it on every toggle (the select-all/none
 *  toggle included). The content never commits anything itself — committing is the caller's
 *  confirm button's job. */
@Composable
fun <T> AbMultiSelectContent(
    options: List<T>,
    selectedIds: List<String>,
    idOf: (T) -> String,
    labelOf: (T) -> String,
    onCheckedChange: (List<String>) -> Unit,
    selectAllText: String? = null,
    selectNoneText: String? = null,
    modifier: Modifier = Modifier,
    // Round 14a: hoistable so a sheet shell can drive `Modifier.abBottomFade` from the same state
    // this list scrolls (spec §7.b). Defaulted, so the dialog below and both existing golden call
    // sites are untouched.
    listState: LazyListState = rememberLazyListState(),
    // The sheets bound the list themselves; the dialog passes Dp.Unspecified because the shell's middle
    // area already scrolls (a cap here would nest a second scroll inside it).
    maxHeight: Dp = 400.dp,
) {
    // Labels may relocalize while open; only option identities or initial selection reset the draft.
    // AppDialogHost keys each request separately so a new request never inherits this working set.
    val checked = remember(options.map(idOf), selectedIds) {
        mutableStateListOf<String>().apply { addAll(selectedIds) }
    }
    LazyColumn(state = listState, userScrollEnabled = sheetUserScrollEnabled(listState), modifier = (if (maxHeight.isSpecified) Modifier.heightIn(max = maxHeight) else Modifier).then(modifier).platformScrollbar(listState)) {
        if (selectAllText != null) {
            item {
                val allSelected = options.isNotEmpty() && checked.size == options.size
                TextButton(onClick = {
                    if (allSelected) checked.clear()
                    else { checked.clear(); checked.addAll(options.map { idOf(it) }) }
                    onCheckedChange(checked.toList())
                }) { Text(if (allSelected) (selectNoneText ?: selectAllText) else selectAllText) }
            }
        }
        items(options, key = { idOf(it) }) { option ->
            val id = idOf(option)
            val isChecked = checked.contains(id)
            val toggle = {
                if (isChecked) checked.remove(id) else checked.add(id)
                onCheckedChange(checked.toList())
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = isChecked, role = Role.Checkbox, onValueChange = { toggle() }).padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = isChecked, onCheckedChange = null)
                Spacer(Modifier.width(8.dp))
                Text(labelOf(option))
            }
        }
    }
}

/**
 * A generic, portable multiselect chooser: a titled [AbAlertDialog] with one checkbox row per option
 * (label = [labelOf]), pre-checked from [selectedIds]. Confirm reports the currently-checked ids via
 * [onConfirm]; Cancel/dismiss reports nothing. Self-contained (commonMain, no Android APIs).
 *
 * @param options the selectable items.
 * @param idOf     stable identity for an option (also the value reported to [onConfirm]).
 * @param labelOf  the human-readable row label.
 * @param selectAllText  when non-null, shows a neutral "select all / select none" toggle above the
 *   option list (opt-in; existing callers passing nothing get no toggle, unchanged behavior).
 * @param selectNoneText label shown instead of [selectAllText] once everything is already selected;
 *   falls back to [selectAllText] itself when not given.
 */
@Composable
fun <T> AbMultiSelectDialog(
    title: String,
    options: List<T>,
    selectedIds: List<String>,
    idOf: (T) -> String,
    labelOf: (T) -> String,
    confirmText: String,
    dismissText: String,
    onConfirm: (List<String>) -> Unit,
    onDismiss: () -> Unit,
    selectAllText: String? = null,
    selectNoneText: String? = null,
) {
    // Local working copy of the checked set; committed to the host only on Confirm.
    var current by remember(options.map(idOf), selectedIds) { mutableStateOf(selectedIds) }
    AbAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            AbMultiSelectContent(
                options = options,
                selectedIds = selectedIds,
                idOf = idOf,
                labelOf = labelOf,
                onCheckedChange = { current = it },
                selectAllText = selectAllText,
                selectNoneText = selectNoneText,
                maxHeight = Dp.Unspecified,
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(current) }) { Text(confirmText) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismissText) } },
    )
}
