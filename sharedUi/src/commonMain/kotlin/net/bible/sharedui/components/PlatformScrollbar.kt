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

import androidx.compose.ui.input.key.Key
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset

/**
 * True where scrolling needs more than a wheel or a finger: the desktop app (#4355). It turns on the arrow-key focus of
 * the main menu; [platformScrollbar] is the matching scrollbar and page keys. False on Android and iOS.
 */
internal expect val platformDesktopScrolling: Boolean

/** The keyboard's Menu key as the platform reports it. */
internal expect val platformContextMenuKey: Key

/**
 * The desktop's scroll aids for the vertical scroll container that [state] drives: a draggable scrollbar drawn over the
 * end edge while the content does not fit, and Page Up/Down, Home and End. Returns the receiver unchanged on Android
 * and iOS. No layout effect anywhere.
 *
 * Put it directly **before** `verticalScroll` (or on the lazy list itself), so it measures the viewport and not the
 * content. [volumeScrollTarget], [volumeVerticalScroll], [sheetScroll] and [AbDropdownMenu] already include it.
 *
 * @param pageKeysWithoutFocus also take the page keys that no focused element used (see `DesktopScrollKeys`). False for
 *   a container that stays composed while hidden, such as the closed drawer, and for a small scrolling box inside a
 *   page that scrolls too.
 * @param coversLists an open menu: the lists behind it get no page keys, also when the menu itself has nothing to
 *   scroll. Sheets and dialogs say the same through [OverlayPresence].
 */
internal expect fun Modifier.platformScrollbar(
    state: ScrollableState,
    pageKeysWithoutFocus: Boolean = true,
    coversLists: Boolean = false,
): Modifier

/**
 * For the content of a sheet that Material lets be dragged along [orientation]: a finger on Windows moves it only after the
 * touch slop, as on a phone (#4438). Without this a finger has the slop of a mouse there, next to nothing, and a list in the
 * content can never scroll. Returns the receiver unchanged on Android and iOS, and does nothing for a mouse. Where the
 * draggable is not a window of its own, [FingerTouchSlop] does the same for all of it.
 */
internal expect fun Modifier.fingerDragSlop(orientation: Orientation): Modifier

/** `verticalScroll` with the desktop's scrollbar and page keys ([platformScrollbar]). */
fun Modifier.abVerticalScroll(state: ScrollState, pageKeysWithoutFocus: Boolean = true): Modifier =
    platformScrollbar(state, pageKeysWithoutFocus).verticalScroll(state)

/**
 * [abVerticalScroll] for a viewport with at least [TrackMargin] of its parent's padding at its end: on desktop the
 * scrollbar is drawn in that padding, beside the content instead of over it. The content's size and position do not
 * change, and Android and iOS get a plain `verticalScroll`.
 */
internal fun Modifier.verticalScrollWithTrackInEndMargin(state: ScrollState): Modifier =
    if (!platformDesktopScrolling) verticalScroll(state)
    else layout { measurable, constraints ->
        val margin = TrackMargin.roundToPx()
        val placeable = measurable.measure(constraints.offset(horizontal = margin))
        // Narrower than the child, which so sticks out at the end; placeRelative mirrors that right to left.
        layout(placeable.width - margin, placeable.height) { placeable.placeRelative(0, 0) }
    }.platformScrollbar(state).verticalScroll(state).padding(end = TrackMargin)

private val TrackMargin = 12.dp
