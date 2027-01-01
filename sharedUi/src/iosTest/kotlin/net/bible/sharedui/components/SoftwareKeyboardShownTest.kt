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

import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIKeyboardWillChangeFrameNotification
import platform.UIKit.UIKeyboardWillHideNotification
import platform.UIKit.UIKeyboardWillShowNotification
import kotlin.test.Test
import kotlin.test.assertEquals

class SoftwareKeyboardShownTest {
    /** The order UIKit posts when the device turns while a note is edited (#4436): the hide is not a frame change. */
    @Test
    fun aHideWithoutAFrameChangeEndsTheKeyboard() {
        val center = NSNotificationCenter()
        val keyboard = IosSoftwareKeyboard(center)
        val seen = mutableListOf(keyboard.shown.value)
        for (name in listOf(
            UIKeyboardWillChangeFrameNotification, UIKeyboardWillShowNotification,
            UIKeyboardWillHideNotification, UIKeyboardWillChangeFrameNotification, UIKeyboardWillShowNotification,
            UIKeyboardWillHideNotification,
        )) {
            center.postNotificationName(name, null)
            seen += keyboard.shown.value
        }
        assertEquals(listOf(false, false, true, false, false, true, false), seen)
    }
}
