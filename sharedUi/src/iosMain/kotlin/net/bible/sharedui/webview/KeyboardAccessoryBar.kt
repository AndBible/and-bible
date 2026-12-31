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

package net.bible.sharedui.webview

import kotlinx.cinterop.CFunction
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.interpretObjCPointerOrNull
import kotlinx.cinterop.invoke
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import platform.UIKit.UIUserInterfaceSizeClassCompact
import platform.UIKit.UIView
import platform.WebKit.WKWebView
import platform.objc.class_addMethod
import platform.objc.class_getMethodImplementation
import platform.objc.object_getClass
import platform.objc.sel_registerName

/**
 * [ReadingWkWebView]'s answer to WebKit's question for the bar above the on-screen keyboard (previous field, next field,
 * done; #4436).
 *
 * There is none on a phone on its side: it takes about 60 pt, and 45 pt of the reading view were left, less than the
 * header of a note. A tap outside the note ends the editing too. Upright and on an iPad the bar stays.
 *
 * The question also comes when an editor of the page gets the focus, before WebKit scrolls to it and with a hardware keyboard
 * too: it arms the [FocusScrollGuard]. It can come at other times as well, which is why the guard has its own limits.
 *
 * This overrides the public `UIResponder.inputAccessoryView`, which WebKit asks its web view for. The Kotlin bindings do
 * not have it, so the method is added to the class at run time; [install] is for a subclass of ours, not for WebKit's class.
 */
@OptIn(ExperimentalForeignApi::class)
internal object KeyboardAccessoryBar {
    private const val TYPES = "@@:"
    private val selector get() = sel_registerName("inputAccessoryView")

    private val accessoryView = staticCFunction { self: COpaquePointer?, sel: COpaquePointer? ->
        // An exception that leaves a UIKit callback ends the app.
        val lowScreen = try {
            val webView = self?.let { interpretObjCPointerOrNull<UIView>(it.rawValue) } as? ReadingWkWebView
            webView?.let { it.focusScrollGuard.arm(it.scrollView) }
            webView?.traitCollection?.verticalSizeClass == UIUserInterfaceSizeClassCompact
        } catch (_: Throwable) {
            false
        }
        if (lowScreen) null else webKits?.reinterpret<CFunction<(COpaquePointer?, COpaquePointer?) -> COpaquePointer?>>()?.invoke(self, sel)
    }

    /** WebKit's own answer. */
    private val webKits: COpaquePointer? by lazy { class_getMethodImplementation(WKWebView.`class`(), selector) }

    /** Call from the initialiser: later the object can have a class made by key-value observing. */
    fun install(webView: ReadingWkWebView) {
        webKits
        // Does nothing when the class has the method already, so from the second web view on.
        class_addMethod(object_getClass(webView), selector, accessoryView.reinterpret(), TYPES)
    }
}
