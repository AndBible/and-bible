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


package net.bible.sharedui.reading

import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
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
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import net.bible.sharedcore.reading.DrawerMenuState
import net.bible.sharedui.components.platformDesktopScrolling

/**
 * Arrow keys and Tab in the desktop's main menu (#4355, #4389). The open menu itself takes the focus, unmarked, so that
 * the keys work after a mouse click opened it; Up and Down (and Tab, which goes round at the ends) then move it between the
 * enabled items, and Enter is the item's own click. The items are stepped through by id instead of with `moveFocus`, which
 * would walk out of the menu into the toolbar behind it at either end.
 */
internal class DrawerKeyboard(
    private val scrollState: ScrollState,
    private val inputMode: InputModeManager,
    private val outline: Color,
) {
    private class Item(val requester: FocusRequester = FocusRequester(), var top: Float = 0f, var height: Int = 0)

    private val menu = FocusRequester()
    private val items = mutableMapOf<String, Item>()
    var enabledIds: List<String> = emptyList()
    var hasFocus = false
        private set
    private var focusedId by mutableStateOf<String?>(null)

    fun takeFocus() { runCatching { menu.requestFocus() } }

    val menuModifier: Modifier = Modifier.onFocusChanged { hasFocus = it.hasFocus }.onKeyEvent(::onKey)
    /** A closed menu is no Tab stop. */
    fun focusModifier(open: Boolean): Modifier = Modifier.focusRequester(menu).focusable(enabled = open)

    /** The rows of a closed menu stay composed, off screen, and are no Tab stops either. */
    fun itemModifier(id: String, open: Boolean): Modifier {
        val item = items.getOrPut(id) { Item() }
        return Modifier
            .focusProperties { canFocus = open }
            .onPlaced { item.top = it.positionInParent().y; item.height = it.size.height }
            // Material's focus tint alone is close to invisible, and e-ink shows none of it.
            .then(if (focusedId == id) Modifier.border(2.dp, outline) else Modifier)
            .focusRequester(item.requester)
            .onFocusChanged { if (it.isFocused) focusedId = id else if (focusedId == id) focusedId = null }
    }

    private fun onKey(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown || event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return false
        val tab = event.key == Key.Tab
        val down = event.key == Key.DirectionDown || (tab && !event.isShiftPressed)
        if (!tab && (event.isShiftPressed || (event.key != Key.DirectionDown && event.key != Key.DirectionUp))) return false
        // The arrows stop at the ends; Tab goes round, as it must not leave the open menu for what is behind it.
        val next = next(down) ?: (if (tab) (if (down) enabledIds.firstOrNull() else enabledIds.lastOrNull()) else null) ?: return true
        // Clickable rows refuse the focus in touch mode, which is what a mouse click leaves behind.
        inputMode.requestInputMode(InputMode.Keyboard)
        items[next]?.requester?.requestFocus()
        return true
    }

    /** The neighbour of the focused item; without one on screen (menu just opened, or paged away) the first visible one. */
    private fun next(down: Boolean): String? {
        val top = scrollState.value
        val bottom = top + scrollState.viewportSize
        fun visible(id: String) = items[id]?.let { it.top + it.height > top && it.top < bottom } == true
        fun whole(id: String) = items[id]?.let { it.top >= top && it.top + it.height <= bottom } == true
        val index = enabledIds.indexOf(focusedId)
        if (index >= 0 && visible(enabledIds[index])) return enabledIds.getOrNull(if (down) index + 1 else index - 1)
        return if (down) enabledIds.firstOrNull(::whole) else enabledIds.lastOrNull(::whole)
    }
}

/** Null where the menu has no keyboard handling of its own (Android and iOS). */
@Composable
internal fun rememberDrawerKeyboard(state: DrawerMenuState, scrollState: ScrollState, open: Boolean): DrawerKeyboard? {
    if (!platformDesktopScrolling) return null
    val inputMode = LocalInputModeManager.current
    val outline = MaterialTheme.colorScheme.primary
    val focusManager = LocalFocusManager.current
    val keyboard = remember(scrollState, inputMode, outline) { DrawerKeyboard(scrollState, inputMode, outline) }
    keyboard.enabledIds = state.groups.flatMap { it.items }.filter { it.enabled }.map { it.id }
    val regions = LocalReadingFocusRegions.current
    val wasOpen = remember { booleanArrayOf(false) }
    LaunchedEffect(open, keyboard) {
        // A closed menu must not keep the keys: they go to the button that opened it with the keyboard (#4389), else the
        // pane that had them gets them back from the host. Its rows may have lost the focus already, being no longer
        // focusable.
        if (open) {
            // Not again for a new [keyboard] (a theme change): the menu has the focus by then.
            if (!wasOpen[0]) regions?.menuOpening()
            wasOpen[0] = true
            keyboard.takeFocus()
            return@LaunchedEffect
        }
        wasOpen[0] = false
        if (regions?.returnToMenuButton() != true && keyboard.hasFocus) {
            focusManager.clearFocus()
        }
    }
    return keyboard
}
