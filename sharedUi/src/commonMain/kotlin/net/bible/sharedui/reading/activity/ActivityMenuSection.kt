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


@file:OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)

package net.bible.sharedui.reading.activity

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.bible.android.control.activity.ActivityItem
import net.bible.android.control.activity.ActivityKind
import net.bible.android.control.activity.ActivityState
import net.bible.sharedui.components.AbLoadingIndicator
import net.bible.sharedui.components.AbMenuItem
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.theme.isPureMonochrome

/** Most rows the overflow menu shows; the rest are behind "Show all". */
internal const val MENU_ACTIVITY_ROWS = 3

/**
 * The activity section at the top of the overflow menu (#4007): up to [MENU_ACTIVITY_ROWS] rows (running first,
 * then failures; newest first within each; finished successes only appear in the full list), each a title with a slim progress bar or the
 * failure message, then "Show all (N)" (N = what the full list shows) when the list holds more than the rows shown,
 * any failure exists, or a compact document-sync summary hides transfer details, then a divider.
 * Renders nothing when there is nothing to show, so the menu is then exactly the normal one.
 */
@kotlin.native.HiddenFromObjC
const val ACTIVITY_DISMISS_TAG = "activityDismiss"

@kotlin.native.HiddenFromObjC
@Composable
fun ActivityMenuSection(activity: ActivityMenuState, onSyncClick: (() -> Unit)? = null) {
    // Stable sort: the incoming order (newest first) is kept within each state.
    // Same filter as the full list (ActivityListContent): cancelled items are never shown anywhere.
    val all = activity.items.value.filter { it.state != ActivityState.CANCELLED }
    val shown = all
        .filter { it.state == ActivityState.RUNNING || it.state == ActivityState.FAILED || it.state == ActivityState.INTERRUPTED }
        .sortedWith(compareBy<ActivityItem> { if (it.attention) 0 else 1 }.thenBy { it.state.menuRank() })
    val sync = activity.syncNow?.takeIf { it.available.value }
    if (shown.isEmpty() && sync == null) return
    val strings = LocalStrings.current
    Column(Modifier.testTag(ACTIVITY_SECTION_TAG)) {
        if (sync != null) SyncNowRow(sync, onSyncClick ?: sync.onClick)
        val rows = shown.take(MENU_ACTIVITY_ROWS)
        rows.forEach { item ->
            ActivityRow(item, onClick = { activity.onOpenItem(item) }, onDismiss = { activity.onDismissItem(item) })
        }
        // Compact sync rows omit transfer details even when there is only one activity.
        if (shown.isNotEmpty() && (all.size > rows.size || shown.any {
            it.state == ActivityState.FAILED || it.kind == ActivityKind.DOCUMENT_SYNC
        })) {
            AbMenuItem(text = strings.activityShowAll(all.size), onClick = activity.onShowAll)
        }
        HorizontalDivider()
    }
}

private fun ActivityState.menuRank(): Int = when (this) {
    ActivityState.RUNNING -> 0
    else -> 1
}

@Composable
private fun ActivityRow(item: ActivityItem, onClick: () -> Unit, onDismiss: () -> Unit) {
    val strings = LocalStrings.current
    val mono = isPureMonochrome()
    val progress = item.progress
    val message = item.message
    val documentSync = item.kind == ActivityKind.DOCUMENT_SYNC
    // Dropdowns measure intrinsic width: maxLines alone still lets changing text widen the popup.
    // A preferred width also supplies a stable intrinsic width, but yields to narrow parent constraints.
    val rowWidth = if (documentSync) Modifier.width(280.dp) else Modifier.fillMaxWidth()
    Row(
        rowWidth.clickable(onClick = onClick)
            .then(if (documentSync) Modifier.semantics { contentDescription = item.title } else Modifier)
            .padding(start = 16.dp, end = if (item.state == ActivityState.RUNNING) 16.dp else 8.dp, top = 8.dp, bottom = 8.dp)
            .testTag(ACTIVITY_ROW_TAG),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            val summary = if (documentSync) item.compactMessage
                ?: message?.takeIf { item.state != ActivityState.RUNNING } ?: item.title else item.title
            Text(summary, style = MaterialTheme.typography.bodyMedium,
                color = if (documentSync && item.state == ActivityState.FAILED && !mono) MaterialTheme.colorScheme.error
                    else LocalContentColor.current,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            when {
                // Text, not an empty bar, as on the document's row in the download list.
                item.state == ActivityState.RUNNING && item.waiting -> Text(
                    strings.downloadWaiting, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                item.state == ActivityState.RUNNING -> {
                    if (message != null && item.kind == ActivityKind.AI_AGENT) {
                        Text(message, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val barColor = LocalContentColor.current
                    val trackColor = barColor.copy(alpha = 0.2f)
                    val barModifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp)
                    if (progress != null) {
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0, 100) / 100f },
                            modifier = barModifier, color = barColor, trackColor = trackColor,
                        )
                    } else {
                        AbLoadingIndicator(modifier = barModifier, color = barColor, trackColor = trackColor)
                    }
                }
                message != null && !documentSync -> Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (item.state == ActivityState.FAILED && !mono) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (item.state == ActivityState.FAILED || item.state == ActivityState.INTERRUPTED) {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(40.dp).testTag(ACTIVITY_DISMISS_TAG),
                colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
            ) {
                Icon(Icons.Filled.Close, contentDescription = strings.dismiss, modifier = Modifier.size(18.dp))
            }
        }
    }
}
