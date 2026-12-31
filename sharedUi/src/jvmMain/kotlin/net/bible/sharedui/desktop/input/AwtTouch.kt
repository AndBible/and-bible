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
package net.bible.sharedui.desktop.input

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.input.pointer.PointerEvent
import java.awt.event.MouseEvent
import java.lang.reflect.Method

/**
 * Tells a finger from a mouse on Windows (#4438). AWT has no touch events: Windows turns a finger into mouse events, and
 * Compose reports every AWT event as `PointerType.Mouse`. AWT only keeps a private mark on the event, `causedByTouchEvent`.
 *
 * The mark is on presses and releases, never on drags: ask at the press and remember the answer until the release.
 *
 * False on every other system, and when the runtime does not open the mark
 * (`--add-exports java.desktop/sun.awt=ALL-UNNAMED`, see `desktopApp/build.gradle.kts`): touch then works as a mouse, as before.
 */
object AwtTouch {
    private class Mark(private val accessor: Any, private val method: Method) {
        fun isSet(event: MouseEvent) = method.invoke(accessor, event) as Boolean
    }

    private val mark: Mark? by lazy {
        if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) null
        else runCatching(::openMark).onFailure { System.err.println("touch input is not recognised: $it") }.getOrNull()
    }

    private fun openMark(): Mark {
        val accessor = Class.forName("sun.awt.AWTAccessor").getMethod("getMouseEventAccessor").invoke(null)
        val method = Class.forName("sun.awt.AWTAccessor\$MouseEventAccessor").getMethod("isCausedByTouchEvent", MouseEvent::class.java)
        return Mark(accessor, method)
    }

    /** Whether a finger can be told from a mouse here. */
    val available: Boolean get() = mark != null

    fun isTouch(event: MouseEvent): Boolean = mark?.isSet(event) == true

    fun isTouch(event: PointerEvent): Boolean = (event.awtEventOrNull as? MouseEvent)?.let(::isTouch) == true
}

/** Whether a press comes from a finger. Replaced in tests, which have no AWT events. */
internal val LocalTouchPress = staticCompositionLocalOf<(PointerEvent) -> Boolean> { AwtTouch::isTouch }
