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
package net.bible.sharedui.navigation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.bible.sharedcore.navigation.DocCategory
import net.bible.sharedcore.navigation.DocRow
import net.bible.sharedui.components.platformScrollbar
import net.bible.sharedui.components.sheetUserScrollEnabled

/**
 * One tab's worth of the document QUICK switch (spec §4.5): category icon, abbreviation + name,
 * language. The current document's row is bold and inert — `QuickDocPicker`'s
 * visible-but-not-selectable idiom, which classic's `menuForDocs` established.
 *
 * `DocumentRow` is deliberately NOT reused: its download affordance, recommended star, bad-doc
 * marker and lock icon all belong to the management screen, and none of them means anything while
 * choosing what to read.
 */
@Composable
fun DocumentQuickContent(
    rows: List<DocRow>,
    currentDocId: String?,
    onSelect: (String) -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
    groupHeader: ((DocCategory) -> String)? = null,
) {
    val categoryIcon = LocalCategoryIcon.current
    // I1 (whole-branch review fix wave): fillMaxWidth, not fillMaxSize -- see WorkspaceQuickContent
    // for the full rationale. Under the host's bounded `heightIn(max = AbSheetContentMaxHeight)`,
    // fillMaxSize sets minHeight = maxHeight, pinning the sheet at 400dp for the Recent tab's two or
    // three rows exactly as for a full document list.
    LazyColumn(state = listState, userScrollEnabled = sheetUserScrollEnabled(listState), modifier = modifier.fillMaxWidth().platformScrollbar(listState)) {
        itemsIndexed(rows, key = { _, row -> row.docId }) { index, row ->
            // Rows arrive sorted by type when grouped (see [buildDocumentQuickTabs]); a heading opens each run.
            if (groupHeader != null && (index == 0 || rows[index - 1].category != row.category)) {
                Text(
                    text = groupHeader(row.category),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
                        .semantics { heading() },
                )
            }
            val isCurrent = row.docId == currentDocId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (isCurrent) Modifier else Modifier.clickable { onSelect(row.docId) })
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painter = categoryIcon(row.category), contentDescription = null)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = row.abbreviation,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = row.name,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = row.language.code,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
