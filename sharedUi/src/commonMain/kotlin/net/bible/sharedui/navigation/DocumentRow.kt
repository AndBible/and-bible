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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import net.bible.sharedcore.navigation.DocInstallStatus
import net.bible.sharedcore.navigation.DocRow
import net.bible.sharedcore.theme.accentArgbFor
import net.bible.sharedui.components.AbDocumentListRow
import net.bible.sharedui.generated.resources.Res
import net.bible.sharedui.generated.resources.ic_strongs_hebrew
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.Strings
import net.bible.sharedui.theme.LocalDisplayColorMode
import net.bible.sharedui.theme.isPureMonochrome
import org.jetbrains.compose.resources.painterResource

/** The size of a download: "4.2 MB", and "48 kB" where megabytes would show as 0.0. */
fun documentSizeText(mb: Double, strings: Strings): String =
    if (mb < 0.1) strings.moduleSizeKb((mb * 1000).roundToInt().coerceAtLeast(1)) else strings.moduleSizeMb(mb)

/** From the icon column to the text column of an ordinary row, less the 3dp of air around the sub-row's small icon. */
private val SUB_ROW_INDENT = 37.dp

/** Classic `@color/yellow_600` (`document_list_item.xml`'s recommendedIcon tint). */
private val RECOMMENDED_STAR_ARGB: Int = 0xFFFDD835.toInt()

/**
 * One row in the document-selection list. Renders a leading checkbox (selection mode) or a category
 * icon, a two-line title/subtitle, the recommended/bad-document/locked markers, and an
 * install-status affordance.
 *
 * Modernization note: the classic red/green lock and status colours are intentionally dropped in
 * favour of [MaterialTheme.colorScheme] tints, so black-and-white / e-ink themes degrade automatically.
 *
 * A Strong's add-on sub-row ([DocRow.parentDocId]) is indented under its Bible, by the same amount with and without the
 * checkbox of selection mode, and has a small Strong's icon. [joinedBelow] says that the next row is a sub-row of the same
 * Bible: the two are then drawn close together, so that they read as one group.
 *
 * Built on the shared [AbDocumentListRow] anatomy (extracted round 17e-2); this function supplies
 * only the document-specific leading/trailing content.
 */
@Composable
fun DocumentRow(
    row: DocRow,
    downloadMode: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    joinedBelow: Boolean = false,
) {
    val strings = LocalStrings.current
    val isSubRow = row.parentDocId != null
    AbDocumentListRow(
        title = if (isSubRow) strings.downloadStrongsAddon else "${row.abbreviation} ${row.name}",
        subtitle = buildSubtitle(row, downloadMode, strings),
        onClick = onClick,
        onLongClick = onLongClick,
        // TWO lines, because the bold "Recommended!" caption prefixes this line in download
        // mode and one line then ellipsized away both the repository and the install size --
        // the one number a download decision needs, missing on exactly the documents the
        // user is most likely to choose. A non-recommended row still fits one line.
        subtitleMaxLines = 2,
        // The 48dp status slot keeps both rows at least that high.
        topPadding = if (isSubRow) 0.dp else 12.dp,
        bottomPadding = if (joinedBelow) 0.dp else 12.dp,
        leadingGap = if (isSubRow) 8.dp else 16.dp,
        textPadding = if (isSubRow || joinedBelow) 4.dp else 0.dp,
        leading = {
            // Leading: checkbox in selection mode, else the classic per-category icon (via the host
            // seam) with the "recommended" star as a BADGE in its bottom-right corner.
            //
            // The badge position was tried once before (4f7b8774f) and reverted for two reasons, both
            // answered here. It dimmed the star against the icon it overlapped -- so the star now sits
            // on a background-coloured halo (a filled circle one third larger than the glyph), which
            // separates it from whatever it covers in every theme. And in selection mode it landed on
            // top of the checkbox -- so, as before, the star is simply not drawn there: it is
            // decoration, and selection mode has no room for it.
            //
            // Why a badge at all: as an inline marker it pushed the whole text column 22dp to the
            // right on recommended rows only, so the list's text edge jittered down the page. A badge
            // costs no horizontal space, so the text column starts at the same x on every row.
            //
            // The bad-document marker (badWarn) sits BEFORE the text column, not after it -- kept
            // here as a sibling of the icon/checkbox box rather than moved to the trailing slot, so
            // this extraction doesn't shift it.
            Row(verticalAlignment = Alignment.CenterVertically) {
                // The icon starts at the text column of the Bible above.
                if (isSubRow) Spacer(Modifier.width(SUB_ROW_INDENT))
                Box(contentAlignment = Alignment.Center, modifier = if (isSubRow) Modifier.size(24.dp) else Modifier) {
                    if (selectionMode) {
                        Checkbox(checked = selected, onCheckedChange = null)
                    } else if (isSubRow) {
                        Icon(
                            painter = painterResource(Res.drawable.ic_strongs_hebrew),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Icon(
                            painter = LocalCategoryIcon.current(row.category),
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                        )
                        if (row.recommended) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .offset(x = 3.dp, y = 3.dp)
                                    .size(14.dp)
                                    .background(MaterialTheme.colorScheme.background, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Filled.Star,
                                    contentDescription = strings.recommendedDocument,
                                    // accentArgbFor keeps classic's amber in the normal mode and greys
                                    // it on BW; MONOCHROME and COLOR_EINK use ink.
                                    tint = if (isPureMonochrome()) MaterialTheme.colorScheme.onSurface
                                    else Color(accentArgbFor(RECOMMENDED_STAR_ARGB, LocalDisplayColorMode.current)),
                                    modifier = Modifier.size(11.dp),
                                )
                            }
                        }
                    }
                }
                if (row.badWarn) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Filled.ThumbDown,
                        contentDescription = strings.badDocumentWarning,
                        // colorScheme.error, not classic's hardcoded red, per this file's standing
                        // modernization note -- so BW/e-ink degrade automatically.
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        },
        trailing = {
            // Trailing markers: locked/enciphered (theme-tinted, not classic red/green).
            if (row.locked || row.enciphered) {
                Spacer(Modifier.width(8.dp))
                Icon(
                    Icons.Filled.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }

            Spacer(Modifier.width(8.dp))
            InstallAffordance(row, downloadMode, onDownload, onCancel)
        },
    )
}

/**
 * The subtitle line. A recommended document leads with classic's bold "Recommended!" caption
 * (`recommendedString` in `document_list_item.xml`, which the port had dropped) — as a prefix
 * rather than classic's own dedicated line, so it costs no row height. The caption stays in
 * selection mode: it is text, and unlike the star marker nothing can overlap it.
 *
 * Field order in download mode is `[caption ·] size · language · repository` — deliberately NOT
 * alphabetical or "most specific last". With `maxLines = 2` the line still ellipsizes on a narrow
 * phone (measured: at 320dp the subtitle column is 176dp wide and overflows even at two lines;
 * 360dp is the first width that fits), so the field ORDER decides what survives truncation, not
 * just what is technically present. The install size is the one number a download decision
 * needs, so it goes first among the data fields (right after the caption); the repository is the
 * least decision-relevant field, so it is placed last and is the one sacrificed when space runs
 * out. Non-download mode (Choose-documents) has no size at all and stays `language · repository`.
 */
private fun buildSubtitle(
    row: DocRow,
    downloadMode: Boolean,
    strings: Strings,
): AnnotatedString = buildAnnotatedString {
    if (row.recommended) {
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(strings.recommendedDocument) }
        append(" · ")
    }
    // The titles of a Bible's sub-rows are the same, so where it has several this is what tells them apart: it goes first.
    row.addonLabel?.let { label ->
        append(label)
        append(" · ")
    }
    // The ring of a waiting sub-row looks like one at 0 %. In place of the size and the repository, so that no line is added.
    if (row.parentDocId != null && row.installStatus == DocInstallStatus.BEING_INSTALLED && row.waiting) {
        append(strings.downloadWaiting)
        return@buildAnnotatedString
    }
    val sizeMb = row.installSizeMb
    if (downloadMode && sizeMb != null) {
        append(documentSizeText(sizeMb, strings))
        append(" · ")
    }
    // A sub-row has its Bible's language, but can come from another repository.
    val source = listOf(if (row.parentDocId == null) row.language.displayName else "", row.repository)
    append(source.filter { it.isNotEmpty() }.joinToString(" · "))
}

private val RING_WIDTH = 3.dp

/**
 * The trailing status affordance, driven by [DocRow.installStatus].
 *
 * Every single-mark state renders inside a fixed 48dp slot (the same footprint as the download
 * [IconButton]'s touch target) so the trailing marks line up down the list regardless of state.
 * BEING_INSTALLED is the exception: it shows a progress bar, or a text while the download waits, plus a cancel button.
 * A Strong's sub-row is too narrow for the bar: its progress is a ring around the cancel button, inside the slot, so its
 * text does not wrap when a download starts. While it waits the ring is empty and the subtitle says so ([buildSubtitle]).
 */
@Composable
private fun InstallAffordance(
    row: DocRow,
    downloadMode: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
) {
    if (row.installStatus == DocInstallStatus.BEING_INSTALLED) {
        if (row.parentDocId != null) {
            // In pure monochrome the default track is the paper colour, where nothing would show at 0 %. Grey is not
            // allowed there, so the track is a thin ink circle under the thicker progress arc.
            val mono = isPureMonochrome()
            val ink = MaterialTheme.colorScheme.onSurface
            val waitingText = LocalStrings.current.downloadWaiting
            Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    progress = { row.percentDone / 100f },
                    modifier = Modifier.size(36.dp).semantics { if (row.waiting) stateDescription = waitingText }.drawBehind {
                        if (mono) {
                            val radius = (size.minDimension - RING_WIDTH.toPx()) / 2
                            drawCircle(ink, radius, style = Stroke(1.dp.toPx()))
                        }
                    },
                    strokeWidth = RING_WIDTH,
                    trackColor = if (mono) Color.Transparent else ProgressIndicatorDefaults.circularDeterminateTrackColor,
                )
                IconButton(onClick = onCancel) {
                    Icon(Icons.Filled.Close, contentDescription = LocalStrings.current.cancel, modifier = Modifier.size(18.dp))
                }
            }
            return
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (row.waiting) {
                // Text, not an indeterminate bar: that would be an animation, and look like a running transfer.
                Text(LocalStrings.current.downloadWaiting, style = MaterialTheme.typography.bodySmall)
            } else {
                LinearProgressIndicator(
                    progress = { row.percentDone / 100f },
                    modifier = Modifier.width(64.dp),
                )
            }
            IconButton(onClick = onCancel) {
                Icon(Icons.Filled.Close, contentDescription = LocalStrings.current.cancel)
            }
        }
        return
    }
    Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        when (row.installStatus) {
            DocInstallStatus.INSTALLED ->
                Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            DocInstallStatus.UPGRADE_AVAILABLE ->
                Icon(Icons.Filled.ArrowUpward, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            DocInstallStatus.ERROR_DOWNLOADING ->
                Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            DocInstallStatus.NOT_INSTALLED,
            DocInstallStatus.INSTALL_CANCELLED ->
                if (downloadMode) {
                    // Amber accent in old modes; pure monochrome uses ink.
                    // via accentArgbFor + LocalDisplayColorMode, like the rest of this file.
                    val downloadTint = if (isPureMonochrome()) MaterialTheme.colorScheme.onSurface
                    else Color(accentArgbFor(0xFFFFC107.toInt(), LocalDisplayColorMode.current))
                    IconButton(onClick = onDownload) {
                        Icon(
                            Icons.Filled.Download,
                            contentDescription = LocalStrings.current.cloudActionDownload,
                            tint = downloadTint,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
            DocInstallStatus.BEING_INSTALLED -> {} // handled above
        }
    }
}
