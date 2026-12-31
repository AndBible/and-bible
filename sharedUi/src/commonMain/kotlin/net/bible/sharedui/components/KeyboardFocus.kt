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

import androidx.compose.foundation.focusable
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.InputMode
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
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp

private val MarkWidth = 2.5.dp

/**
 * A ring drawn inside the control while it has the keyboard focus (#4389); nothing on Android and iOS, nor after a mouse
 * press. Material's own focus tint is close to invisible and e-ink shows none of it. Put it before the modifier that makes
 * the control focusable.
 *
 * @param color of the ring: the control's own content colour, which is ink in monochrome
 * @param invert swaps the control's light and dark instead of drawing the ring: in monochrome a window button has a border
 *   of its own that means something else (the active window), and a ring would look the same
 */
@Composable
internal fun Modifier.keyboardFocusMark(
    shape: Shape = RectangleShape,
    color: Color = LocalContentColor.current,
    invert: Boolean = false,
): Modifier {
    if (!platformDesktopScrolling) return this
    val inputMode = LocalInputModeManager.current
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged {
        if (it.isFocused && !focused) OverlayPresence.onControlFocused?.invoke()
        focused = it.isFocused
    }.drawWithContent {
        drawContent()
        if (focused && inputMode.inputMode == InputMode.Keyboard) {
            if (invert) drawOutline(shape.createOutline(size, layoutDirection, this), Color.White, blendMode = BlendMode.Difference)
            else ring(shape, color)
        }
    }
}

private fun ContentDrawScope.ring(shape: Shape, color: Color) {
    val stroke = MarkWidth.toPx()
    val edge = stroke / 2
    val inner = Size((size.width - 2 * edge).coerceAtLeast(0f), (size.height - 2 * edge).coerceAtLeast(0f))
    translate(edge, edge) { drawOutline(shape.createOutline(inner, layoutDirection, this), color, style = Stroke(stroke)) }
}

/**
 * Makes a control that only knows pointer gestures a Tab stop on the desktop: Enter and Space are [onClick], the Menu key
 * and Shift+F10 [onMenu]. Unchanged on Android and iOS, whose focus order must not gain stops.
 */
@Composable
internal fun Modifier.keyboardButton(onClick: () -> Unit, onMenu: () -> Unit): Modifier {
    if (!platformDesktopScrolling) return this
    val inputMode = LocalInputModeManager.current
    return keyPress(::isClickKey, onClick).contextMenuKey(onMenu)
        // A mouse press takes the focus away: the mark is gone then, and a later Space would still press the control.
        .focusProperties { canFocus = inputMode.inputMode == InputMode.Keyboard }
        .focusable()
}

/** The Menu key and Shift+F10 on a focused control run [onMenu], what a long press or a right click does; desktop only. */
@Composable
internal fun Modifier.contextMenuKey(onMenu: (() -> Unit)?): Modifier =
    if (!platformDesktopScrolling || onMenu == null) this else keyPress(::isMenuKey, onMenu)

private fun isClickKey(e: KeyEvent) = e.key == Key.Enter || e.key == Key.NumPadEnter || e.key == Key.Spacebar

private fun isMenuKey(e: KeyEvent) = e.key == platformContextMenuKey || (e.key == Key.F10 && e.isShiftPressed)

/**
 * Runs [action] when a key that [matches] is released after being pressed here, as Compose's own clickables do: a held
 * key fires once, and the release that follows the opening of a menu is not left for the menu.
 */
@Composable
private fun Modifier.keyPress(matches: (KeyEvent) -> Boolean, action: () -> Unit): Modifier {
    val currentAction = rememberUpdatedState(action)
    val pressed = remember { PressedKey() }
    return onFocusChanged { if (!it.isFocused) pressed.key = null }.onKeyEvent { event ->
        when {
            event.type == KeyEventType.KeyDown && matches(event) && !event.hasCommandModifier() -> {
                pressed.key = event.key
                true
            }
            event.type == KeyEventType.KeyUp && pressed.key == event.key -> {
                pressed.key = null
                currentAction.value()
                true
            }
            else -> false
        }
    }
}

private class PressedKey(var key: Key? = null)

private fun KeyEvent.hasCommandModifier() = isCtrlPressed || isAltPressed || isMetaPressed
