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

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.v2.ScrollbarAdapter
import androidx.compose.foundation.v2.maxScrollOffset
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import net.bible.sharedui.theme.isPureMonochrome
import androidx.compose.foundation.ScrollbarAdapter as scrollbarAdapter

internal actual val platformDesktopScrolling: Boolean = true

internal actual val platformContextMenuKey: Key = Key(java.awt.event.KeyEvent.VK_CONTEXT_MENU)

private val ThumbWidth = 8.dp
private val ThumbMargin = 2.dp
private val ThumbMinLength = 32.dp

/** The strip along the end edge that belongs to the scrollbar instead of the row under it. */
private val TrackWidth = 12.dp

/**
 * One modifier instead of Compose's `VerticalScrollbar` composable: that one needs a Box around every list, and the
 * lists sit in weighted columns, sheets and menus whose layout must not change. Nothing here is animated, so "disable
 * animations" needs no branch.
 */
internal actual fun Modifier.platformScrollbar(
    state: ScrollableState,
    pageKeysWithoutFocus: Boolean,
    coversLists: Boolean,
): Modifier = composed {
    val adapter = remember(state) { adapterFor(state) } ?: return@composed Modifier
    val scope = rememberCoroutineScope()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val ink = MaterialTheme.colorScheme.onSurface
    val mono = isPureMonochrome()
    var hovered by remember { mutableStateOf(false) }
    var dragged by remember { mutableStateOf(false) }

    val target = remember(adapter, scope) { DesktopScrollKeys.Target(adapter, scope, coversLists) }
    if (pageKeysWithoutFocus) {
        DisposableEffect(target) {
            DesktopScrollKeys.register(target)
            onDispose { DesktopScrollKeys.unregister(target) }
        }
        // A coroutine starts after every effect of this composition, the overlay's own TrackOverlay included.
        LaunchedEffect(target) { target.overlayDepth = OverlayPresence.count }
    }

    onKeyEvent(target::onKey)
        .pointerInput(adapter, rtl) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val x = event.changes.first().position.x
                    hovered = event.type != PointerEventType.Exit && inTrack(x, size.width, rtl)
                }
            }
        }
        .pointerInput(adapter, rtl) {
            awaitEachGesture {
                // Initial pass: the press must not reach the row under the scrollbar, nor drag a sheet.
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val thumb = thumb(adapter, size.height.toFloat()) ?: return@awaitEachGesture
                if (!currentEvent.buttons.isPrimaryPressed || !inTrack(down.position.x, size.width, rtl)) return@awaitEachGesture
                down.consume()
                val y = down.position.y
                val grab = y - thumb.top
                val onThumb = grab in 0f..thumb.length
                if (!onThumb) target.page(down = grab > 0)
                dragged = onThumb
                try {
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (!change.pressed) break
                        if (!onThumb) continue
                        // Absolute, and measured anew each time: a lazy list's content height is an estimate that
                        // changes as rows are met, and the thumb must stay under the pointer.
                        val now = thumb(adapter, size.height.toFloat()) ?: continue
                        val travel = size.height - now.length
                        if (travel > 0) target.scrollTo((change.position.y - grab) / travel * adapter.maxScrollOffset)
                    }
                } finally {
                    dragged = false
                }
            }
        }
        .touchDragScroll(state)
        .drawWithContent {
            drawContent()
            val thumb = thumb(adapter, size.height) ?: return@drawWithContent
            val width = ThumbWidth.toPx()
            val left = if (rtl) ThumbMargin.toPx() else size.width - width - ThumbMargin.toPx()
            // E-ink has no use for a translucent grey; elsewhere the thumb stays quiet until the pointer is on it.
            val alpha = if (mono) 1f else if (hovered || dragged) 0.7f else 0.4f
            drawRoundRect(ink, Offset(left, thumb.top), Size(width, thumb.length), CornerRadius(width / 2), alpha = alpha)
        }
}

private fun adapterFor(state: ScrollableState): ScrollbarAdapter? = when (state) {
    is ScrollState -> scrollbarAdapter(state)
    is LazyListState -> scrollbarAdapter(state)
    is LazyGridState -> scrollbarAdapter(state)
    else -> null
}

private fun Density.inTrack(x: Float, width: Int, rtl: Boolean): Boolean =
    if (rtl) x <= TrackWidth.toPx() else x >= width - TrackWidth.toPx()

private class Thumb(val top: Float, val length: Float)

/** Null while the content fits: then there is no scrollbar and the edge belongs to the rows. */
private fun Density.thumb(adapter: ScrollbarAdapter, track: Float): Thumb? {
    val max = adapter.maxScrollOffset
    // An estimated content height can be a fraction of a pixel over the viewport.
    if (max < 1.0 || track <= 0f) return null
    val length = (track * adapter.viewportSize / adapter.contentSize).toFloat()
        .coerceAtLeast(ThumbMinLength.toPx()).coerceAtMost(track)
    return Thumb(((track - length) * (adapter.scrollOffset / max)).toFloat().coerceIn(0f, track - length), length)
}

/**
 * Page Up/Down, Home and End for the lists that have [platformScrollbar]. A list gets them first from the focused
 * element inside it (its own `onKeyEvent`). After a mouse click nothing has the focus, so the window offers the keys
 * that nobody consumed to [onUnhandledKey], which gives them to the list that was shown last in the topmost overlay. A text field consumes
 * these keys itself, and a reading pane keeps all its keys (`DesktopWebPaneKeys`), so neither loses any.
 *
 * Event (composition) thread only.
 */
internal object DesktopScrollKeys {
    private val targets = mutableListOf<Target>()

    init {
        // A screen opened from a menu was counted under the closing menu, and must not pass for a part of the next dialog.
        OverlayPresence.onCountDropped = { open -> targets.forEach { it.overlayDepth = minOf(it.overlayDepth, open) } }
    }

    fun register(target: Target) { targets += target }
    fun unregister(target: Target) { targets -= target }

    fun onUnhandledKey(event: KeyEvent): Boolean {
        // A sheet, dialog or menu covers the lists that were there before it, also when it has nothing to scroll itself.
        val top = targets.lastOrNull { it.overlayDepth >= OverlayPresence.count && (it.canScroll || it.coversLists) }
        return top?.onKey(event) ?: false
    }

    class Target(private val adapter: ScrollbarAdapter, private val scope: CoroutineScope, val coversLists: Boolean) {
        /** How many overlays were open when this list appeared. */
        var overlayDepth = 0

        val canScroll get() = adapter.maxScrollOffset >= 1.0

        fun scrollTo(offset: Double) {
            scope.launch { adapter.scrollTo(offset.coerceIn(0.0, adapter.maxScrollOffset)) }
        }

        fun page(down: Boolean) {
            val step = adapter.viewportSize * 0.9
            scrollTo(adapter.scrollOffset + if (down) step else -step)
        }

        fun onKey(event: KeyEvent): Boolean {
            if (event.type != KeyEventType.KeyDown || !canScroll) return false
            if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed || event.isShiftPressed) return false
            when (event.key) {
                Key.PageDown -> page(down = true)
                Key.PageUp -> page(down = false)
                Key.MoveHome -> scrollTo(0.0)
                Key.MoveEnd -> scrollToEnd()
                else -> return false
            }
            return true
        }

        /** A lazy list only knows its true height near the end, so the first jump may stop short of it. */
        private fun scrollToEnd() {
            scope.launch {
                repeat(5) {
                    adapter.scrollTo(adapter.maxScrollOffset)
                    if (adapter.maxScrollOffset - adapter.scrollOffset < 1.0) return@launch
                }
            }
        }
    }
}
