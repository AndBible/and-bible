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
@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package net.bible.sharedui.webview

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import net.bible.sharedcore.log.nsLog
import net.bible.sharedui.components.IosAppOnMac
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIKeyboardWillShowNotification
import platform.darwin.NSObject
import platform.Foundation.setValue
import platform.Foundation.valueForKey
import platform.UIKit.UIView
import platform.WebKit.WKWebView
import platform.objc.class_getName
import platform.objc.class_replaceMethod
import platform.objc.object_getClass
import platform.objc.sel_registerName

/**
 * Mac-only ("Designed for iPad" app on a Mac, [IosAppOnMac.isMac]) adjustments to WebKit's private `WKContentView`
 * inside a reading [WKWebView]. iPhone and iPad are never touched.
 *
 * - **#4286, shortcuts bar.** While a web text field is focused, WebKit's content view fills the iPadOS keyboard
 *   shortcuts bar (`inputAssistantItem`), which shows as a dark bar over the window's bottom on a Mac. On every
 *   `UIKeyboardWillShowNotification` the bar's button groups are emptied. Fallback, off by default
 *   ([nilInputAccessoryFallback]): `WKContentView.inputAccessoryView` returns nil.
 * - **#3988, pointer.** WebKit's own `UIPointerInteraction`s on the content view are disabled so the pointer stays the
 *   arrow everywhere. Fallback, off by default ([cssCursorFallback]): a Mac-only injected `*{cursor:default!important}`
 *   user script ([CURSOR_DEFAULT_SCRIPT], added in `IosReadingWebViews.entry()`).
 *
 * Fallbacks are switched on for a Mac check with a launch argument, no rebuild: `-macWebKitNilInputAccessory YES`
 * and/or `-macWebKitCssCursor YES` (NSUserDefaults reads launch arguments).
 */
internal object IosMacWebViewTweaks {
    /** `WKContentView` is WebKit's private class; match by prefix so a renamed variant still matches. */
    private const val CONTENT_VIEW_PREFIX = "WKContentView"

    /** #3988 fallback: hides every page cursor through CSS instead of disabling the pointer interactions. */
    const val CURSOR_DEFAULT_SCRIPT =
        "(function(){var s=document.createElement('style');s.textContent='*{cursor:default!important}';" +
            "(document.head||document.documentElement).appendChild(s);})();"

    internal fun isContentViewClassName(name: String?): Boolean = name?.startsWith(CONTENT_VIEW_PREFIX) == true

    /** The first of [views] whose class name passes [isContentViewClassName]; [nameOf] is injectable for tests. */
    internal fun <T> findContentView(views: List<T>, nameOf: (T) -> String?): T? =
        views.firstOrNull { isContentViewClassName(nameOf(it)) }

    private fun flag(name: String) = NSUserDefaults.standardUserDefaults.boolForKey(name)

    val nilInputAccessoryFallback: Boolean get() = IosAppOnMac.isMac && flag("macWebKitNilInputAccessory")
    val cssCursorFallback: Boolean get() = IosAppOnMac.isMac && flag("macWebKitCssCursor")

    fun contentViewOf(webView: WKWebView): UIView? =
        findContentView(webView.scrollView.subviews.filterIsInstance<UIView>()) { objcClassName(it) }

    private fun objcClassName(view: UIView): String? = class_getName(object_getClass(view))?.toKString()

    /** Empties the shortcuts bar of [webView]'s content view; true when a content view was found. */
    fun hideShortcutsBar(webView: WKWebView): Boolean {
        val content = contentViewOf(webView) ?: return false
        // Key-value coding: Kotlin/Native's UIKit bindings do not expose `inputAssistantItem` / `interactions`.
        val assistant = content.valueForKey("inputAssistantItem") as? NSObject
        assistant?.setValue(emptyList<Any>(), forKey = "leadingBarButtonGroups")
        assistant?.setValue(emptyList<Any>(), forKey = "trailingBarButtonGroups")
        if (nilInputAccessoryFallback) nilInputAccessory(content)
        return true
    }

    private val nilAccessory = staticCFunction { _: COpaquePointer?, _: COpaquePointer? -> null as COpaquePointer? }
    private val replacedClasses = HashSet<String>()

    private fun nilInputAccessory(content: UIView) {
        val cls = object_getClass(content) ?: return
        val name = objcClassName(content) ?: return
        if (!replacedClasses.add(name)) return
        class_replaceMethod(cls, sel_registerName("inputAccessoryView"), nilAccessory.reinterpret(), "@@:")
        nsLog("MAC-WEBKIT inputAccessoryView now nil on $name")
    }

    /** Disables WebKit's own pointer interactions on [webView]'s content view; returns how many it disabled. */
    fun disablePointerInteractions(webView: WKWebView): Int {
        val content = contentViewOf(webView) ?: return 0
        val pointer = (content.valueForKey("interactions") as? List<*>).orEmpty()
            .filterIsInstance<NSObject>()
            .filter { class_getName(object_getClass(it))?.toKString()?.contains("PointerInteraction") == true }
        pointer.forEach { it.setValue(false, forKey = "enabled") }
        return pointer.size
    }

    /** Starts the Mac tweaks for [webView]; returns the keyboard observer to hand to [stop], null off the Mac. */
    fun start(webView: WKWebView): Any? {
        if (!IosAppOnMac.isMac) return null
        val weak = kotlin.native.ref.WeakReference(webView)
        return NSNotificationCenter.defaultCenter.addObserverForName(
            UIKeyboardWillShowNotification, null, NSOperationQueue.mainQueue,
        ) { _ -> weak.get()?.let { hideShortcutsBar(it) } }
    }

    /** Re-applies the tweaks that need a window (call from `didMoveToWindow`). */
    fun onAttached(webView: WKWebView) {
        if (!IosAppOnMac.isMac || webView.window == null) return
        val n = disablePointerInteractions(webView)
        nsLog("MAC-WEBKIT disabled $n pointer interaction(s)")
    }

    fun stop(token: Any?) {
        if (token != null) NSNotificationCenter.defaultCenter.removeObserver(token)
    }
}
