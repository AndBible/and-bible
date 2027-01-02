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

package net.bible.sharedui.search

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.bible.sharedcore.search.BibleOption
import net.bible.sharedcore.search.SwordResultRow
import net.bible.sharedcore.search.TranslationMatchVd
import net.bible.sharedui.components.AbActionIcon
import net.bible.sharedui.components.AbMenuItem
import net.bible.sharedui.components.AbMultiSelectDialog
import net.bible.sharedui.components.AbOverflowMenu
import net.bible.sharedui.components.UncappedFontScale
import net.bible.sharedui.components.toggleStateSemantics
import net.bible.sharedui.strings.LocalStrings

/**
 * The SWORD/Bible result-list **actions**, with no layout node of its own: the translation-selector
 * chip, the scripture/deuterocanonical toggle and the overflow menu, emitted as plain siblings so
 * the hosting `Row` (a top app bar's `actions`, or [SearchSheetContent]'s header) lays them out
 * exactly as if they were written inline.
 *
 * Shared by the reading sheet header and its translation chooser dialog.
 * The chooser's open state lives here (not in the caller) because both the affordance and the dialog
 * are part of this action set.
 *
 * @param selectedAbbreviations abbreviations of the currently-searched translations; the chip shows as many as
 *   fit, then "+N".
 * @param initiallyChooserOpen open the translation chooser on first composition (deterministic
 *   golden capture; false in production, where the user taps the chip to open it).
 */
@Composable
fun RowScope.BibleResultsActions(
    candidates: List<BibleOption>,
    selectedIds: List<String>,
    selectedAbbreviations: List<String>,
    scriptureToggleVisible: Boolean,
    scriptureShown: Boolean,
    onToggleScripture: () -> Unit,
    onOpenInWindow: () -> Unit,
    onSelectTranslations: (List<String>) -> Unit,
    openResultInLinksWindow: Boolean = false,
    onOpenResultInLinksWindowChange: (Boolean) -> Unit = {},
    fullScreen: Boolean = false,
    onFullScreenChange: (Boolean) -> Unit = {},
    initiallyChooserOpen: Boolean = false,
) {
    val strings = LocalStrings.current
    var chooserOpen by remember { mutableStateOf(initiallyChooserOpen) }

    if (candidates.isNotEmpty()) {
        // The chip takes only what the Close, menu and toggle buttons leave; it never pushes them out (#4303).
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            AssistChip(
                onClick = { chooserOpen = true },
                label = { FittedAbbreviations(selectedAbbreviations) },
                leadingIcon = {
                    Icon(
                        Icons.Filled.Translate,
                        contentDescription = null,
                        modifier = Modifier.size(AssistChipDefaults.IconSize),
                    )
                },
                modifier = Modifier
                    .padding(end = 4.dp)
                    .semantics { contentDescription = strings.chooseTranslations },
            )
        }
    }
    if (scriptureToggleVisible) {
        AbActionIcon(
            icon = if (scriptureShown) Icons.AutoMirrored.Filled.MenuBook else Icons.Filled.Book,
            contentDescription = if (scriptureShown) strings.deuterocanonical else strings.bible,
            onClick = onToggleScripture,
        )
    }
    SearchResultTargetActions(
        openResultInLinksWindow, onOpenResultInLinksWindowChange, fullScreen, onFullScreenChange, onOpenInWindow,
    )

    if (chooserOpen) {
        // Declared inside the top bar's actions, so it would inherit the bar's capped font scale: a dialog keeps the system scale.
        UncappedFontScale {
            AbMultiSelectDialog(
                title = strings.chooseTranslations,
                options = candidates,
                selectedIds = selectedIds,
                idOf = { it.id },
                labelOf = { it.abbreviation },
                confirmText = strings.okay,
                dismissText = strings.cancel,
                onConfirm = { ids -> chooserOpen = false; onSelectTranslations(ids) },
                onDismiss = { chooserOpen = false },
            )
        }
    }
}

/**
 * [abbreviations] on one line: as many as fit the available width, then "+N" for the rest.
 * At least the first one is always shown (ellipsized if even that does not fit).
 */
@Composable
private fun FittedAbbreviations(abbreviations: List<String>) {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current
    val density = LocalDensity.current
    BoxWithConstraints {
        // The label's constraints already exclude the chip's icon and padding; keep a hair of slack for rounding.
        val available = (maxWidth - 2.dp).coerceAtLeast(0.dp)
        val text = fitAbbreviations(abbreviations) { candidate ->
            with(density) { measurer.measure(candidate, style, maxLines = 1).size.width.toDp() } <= available
        }
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The longest "A, B, C +N" prefix of [abbreviations] that [fits]. When not even "A +N" fits, only the number of
 * translations (the chip's translate icon says what it counts); a lone abbreviation is always shown whole.
 * Empty input gives "".
 */
fun fitAbbreviations(abbreviations: List<String>, fits: (String) -> Boolean): String {
    if (abbreviations.isEmpty()) return ""
    if (abbreviations.size == 1) return abbreviations.first()
    for (shown in abbreviations.size downTo 1) {
        val label = abbreviations.take(shown).joinToString(", ") +
            if (shown < abbreviations.size) " +${abbreviations.size - shown}" else ""
        if (fits(label)) return label
    }
    return abbreviations.size.toString()
}

@Composable
fun SearchResultTargetActions(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    fullScreen: Boolean,
    onFullScreenChange: (Boolean) -> Unit,
    onOpenInWindow: (() -> Unit)? = null,
) {
    AbOverflowMenu(contentDescription = null) { close ->
        SearchResultTargetMenuRows(checked, onCheckedChange, fullScreen, onFullScreenChange, onOpenInWindow, close)
    }
}

/** Menu rows shared with screenshot tests without opening a popup. */
@Composable
fun SearchResultTargetMenuRows(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    fullScreen: Boolean,
    onFullScreenChange: (Boolean) -> Unit,
    onOpenInWindow: (() -> Unit)?,
    close: () -> Unit,
) {
    val strings = LocalStrings.current
    if (onOpenInWindow != null) {
        AbMenuItem(
            text = strings.openResultsInWindow,
            onClick = { close(); onOpenInWindow() },
            icon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null) },
        )
    }
    AbMenuItem(
        text = strings.openResultInLinksWindow,
        onClick = { close(); onCheckedChange(!checked) },
        checkable = true,
        checked = checked,
    )
    AbMenuItem(
        text = strings.menuFullScreen,
        onClick = { close(); onFullScreenChange(!fullScreen) },
        icon = { Icon(Icons.Filled.Fullscreen, contentDescription = null) },
        checkable = true,
        checked = fullScreen,
        modifier = Modifier.toggleStateSemantics(fullScreen),
    )
}

/**
 * The SWORD/Bible result rows as `LazyColumn` items — one [BibleResultCard] per verse reference,
 * keyed by reference name in the reading view's search sheet.
 *
 * @param expanded which reference names are expanded; owned by the caller (the host hoists it so
 *   expansion survives a re-search). A `SnapshotStateMap` is what makes toggling recompose.
 * @param labelSingleMatchTranslation F27: label a single-match card with its matched translation.
 *   Only meaningful when more than one translation is being searched — the caller decides.
 */
fun LazyListScope.bibleResultRows(
    rows: List<SwordResultRow>,
    expanded: MutableMap<String, Boolean>,
    labelSingleMatchTranslation: Boolean,
    onSelect: (referenceName: String, translationId: String?) -> Unit,
    selectedIndex: Int = -1,
) {
    itemsIndexed(rows, key = { _, row -> row.referenceName }) { index, row ->
        BibleResultCard(
            selected = index == selectedIndex,
            row = row,
            expanded = expanded[row.referenceName] == true,
            onToggleExpand = { expanded[row.referenceName] = !(expanded[row.referenceName] == true) },
            onSelect = onSelect,
            labelSingleMatchTranslation = labelSingleMatchTranslation,
        )
    }
}

/** A verse card with collapsed translation chips and an optional per-translation breakdown. */
@Composable
internal fun BibleResultCard(
    row: SwordResultRow,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onSelect: (referenceName: String, translationId: String?) -> Unit,
    labelSingleMatchTranslation: Boolean = false,
    selected: Boolean = false,
) {
    val strings = LocalStrings.current
    val multi = row.matches.size > 1
    val outline = MaterialTheme.colorScheme.onSurface
    val cardModifier = Modifier.fillMaxWidth().then(
        if (selected) Modifier.border(2.dp, outline, MaterialTheme.shapes.medium) else Modifier,
    ).let {
        if (!multi) it.clickable { onSelect(row.referenceName, row.matches.firstOrNull()?.translationId) } else it
    }
    Card(cardModifier) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    row.referenceName,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                if (multi) {
                    IconButton(onClick = onToggleExpand) {
                        Icon(
                            imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            contentDescription = if (expanded) strings.collapseRow else strings.expandRow,
                        )
                    }
                }
            }
            if (multi && expanded) {
                // F20: expanded = per-translation breakdown only (no primary duplication).
                Spacer(Modifier.height(4.dp))
                row.matches.forEach { match: TranslationMatchVd ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(row.referenceName, match.translationId) }
                            .padding(vertical = 4.dp),
                    ) {
                        Text(match.abbreviation, style = MaterialTheme.typography.labelSmall)
                        Text(
                            styledTextToAnnotatedString(match.preview),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            } else {
                // Collapsed (single OR multi): one primary preview.
                if (!multi && labelSingleMatchTranslation) {
                    // F27: single-match card gets the matched-translation label (chips are multi-only).
                    row.matches.firstOrNull()?.let { match ->
                        Text(match.abbreviation, style = MaterialTheme.typography.labelSmall)
                        Spacer(Modifier.height(2.dp))
                    }
                }
                Text(
                    styledTextToAnnotatedString(row.primaryPreview),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (multi) {
                    // F19: show which translations matched even while collapsed.
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.matches.forEach { match ->
                            AssistChip(
                                onClick = { onSelect(row.referenceName, match.translationId) },
                                label = { Text(match.abbreviation) },
                            )
                        }
                    }
                }
            }
        }
    }
}
