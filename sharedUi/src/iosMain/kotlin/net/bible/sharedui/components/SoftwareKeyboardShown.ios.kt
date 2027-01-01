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
@file:OptIn(kotlin.experimental.ExperimentalObjCRefinement::class, kotlin.experimental.ExperimentalNativeApi::class)

package net.bible.sharedui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNotificationName
import platform.UIKit.UIKeyboardWillHideNotification
import platform.UIKit.UIKeyboardWillShowNotification

/**
 * The keyboard as UIKit announces it: `willShow` / `willHide`.
 *
 * CMP 1.11.1 derives `WindowInsets.ime` from `willChangeFrame` only; its `keyboardWillHide` does nothing
 * (`ComposeSceneKeyboardOffsetManager`). When the device turns while a note is edited, the web view loses the focus in the
 * middle of the turn: UIKit announces the landscape keyboard's frame and then only `willHide`, so the inset keeps that
 * keyboard's height for good, with no keyboard on the screen (#4436).
 */
internal class IosSoftwareKeyboard(center: NSNotificationCenter = NSNotificationCenter.defaultCenter) {
    private val state = mutableStateOf(false)
    val shown: State<Boolean> get() = state

    init {
        fun on(name: NSNotificationName, value: Boolean) {
            center.addObserverForName(name, null, null) { _ -> state.value = value }
        }
        on(UIKeyboardWillShowNotification, true)
        on(UIKeyboardWillHideNotification, false)
    }
}

/** One for the process, like the keyboard; it lives as long as the app, so its observers are never removed. */
private val softwareKeyboard by lazy { IosSoftwareKeyboard() }

@Composable
actual fun softwareKeyboardShown(): State<Boolean> = softwareKeyboard.shown
