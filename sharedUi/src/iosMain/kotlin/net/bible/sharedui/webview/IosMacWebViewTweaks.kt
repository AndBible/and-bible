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
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.COpaque
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.interpretCPointer
import kotlinx.cinterop.invoke
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import net.bible.sharedcore.log.nsLog
import net.bible.sharedui.components.IosAppOnMac
import platform.Foundation.NSClassFromString
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSUserDefaults
import platform.Foundation.setValue
import platform.Foundation.valueForKey
import platform.darwin.NSObject
import platform.UIKit.UIKeyboardWillShowNotification
import platform.UIKit.UIPointerInteraction
import platform.UIKit.UIView
import platform.WebKit.WKWebView
import platform.objc.class_getMethodImplementation
import platform.objc.class_getName
import platform.objc.class_replaceMethod
import platform.objc.object_getClass
import platform.objc.sel_registerName

/**
 * Mac-only ("Designed for iPad" app on a Mac, [IosAppOnMac.isMac]) adjustments to WebKit's private `WKContentView`
 * inside a reading [WKWebView]. iPhone and iPad are never touched.
 *
 * - **#4286, shortcuts bar.** While a web text field is focused, WebKit's content view fills the iPadOS keyboard
 *   shortcuts bar (`inputAssistantItem`), which shows as a dark bar over the window's bottom on a Mac. The bar's button
 *   groups are emptied when the web view gets a window ([onAttached]) and again on every
 *   `UIKeyboardWillShowNotification`, followed by `reloadInputViews()` so UIKit rebuilds the bar from the empty groups.
 *   Fallback, off by default ([nilInputAccessoryFallback]): `WKContentView.inputAccessoryView` returns nil. The
 *   fallback's `class_replaceMethod` is process-wide (every `WKContentView` in the app) and is never undone.
 * - **#3988, pointer.** WebKit's own `UIPointerInteraction`s on the content view are disabled so the pointer stays the
 *   arrow everywhere. Fallback, off by default ([cssCursorFallback]): a Mac-only injected `*{cursor:default!important}`
 *   user script ([CURSOR_DEFAULT_SCRIPT], added in `IosReadingWebViews.entry()`).
 *
 * Fallbacks are switched on for a Mac check with a launch argument, no rebuild: `-macWebKitNilInputAccessory YES`
 * and/or `-macWebKitCssCursor YES` (NSUserDefaults reads launch arguments).
 *
 * The `MAC-WEBKIT` [nsLog] lines are for the first Mac check only (they never run off the Mac); remove them once the
 * maintainer has verified the behaviour on a Mac.
 */
internal object IosMacWebViewTweaks {
    /** #3988 fallback: hides every page cursor through CSS instead of disabling the pointer interactions. */
    const val CURSOR_DEFAULT_SCRIPT =
        "(function(){var s=document.createElement('style');s.textContent='*{cursor:default!important}';" +
            "(document.head||document.documentElement).appendChild(s);})();"

    private fun flag(name: String) = NSUserDefaults.standardUserDefaults.boolForKey(name)

    val nilInputAccessoryFallback: Boolean get() = IosAppOnMac.isMac && flag("macWebKitNilInputAccessory")
    val cssCursorFallback: Boolean get() = IosAppOnMac.isMac && flag("macWebKitCssCursor")

    /** WebKit's private content view under [webView]'s scroll view, found by class (survives KVO isa-swizzling). */
    fun contentViewOf(webView: WKWebView): UIView? {
        val contentClass = NSClassFromString("WKContentView") ?: return null
        return webView.scrollView.subviews.filterIsInstance<UIView>().firstOrNull { it.isKindOfClass(contentClass) }
    }

    /** Empties the shortcuts bar of [webView]'s content view; true when a content view was found. */
    fun hideShortcutsBar(webView: WKWebView): Boolean {
        val content = contentViewOf(webView) ?: return false
        emptyGroups(content)
        if (nilInputAccessoryFallback) nilInputAccessory(content)
        reloadInputViews(content)
        return true
    }

    /**
     * The shortcuts bar's [button groups][leadingKey] through key-value coding on public UIKit keys: the Kotlin/Native
     * UIKit bindings do not expose `inputAssistantItem`, `interactions`, `UIPointerInteraction.enabled` or
     * `reloadInputViews` (compile-checked 2026-12-06).
     */
    private fun emptyGroups(content: UIView) {
        val assistant = content.valueForKey("inputAssistantItem") as? NSObject ?: return
        assistant.setValue(emptyList<Any>(), forKey = leadingKey)
        assistant.setValue(emptyList<Any>(), forKey = trailingKey)
    }

    /** Current button-group counts of [webView]'s shortcuts bar as (leading, trailing); null without a content view. */
    internal fun shortcutsBarGroupCounts(webView: WKWebView): Pair<Int, Int>? {
        val assistant = contentViewOf(webView)?.valueForKey("inputAssistantItem") as? NSObject ?: return null
        val leading = (assistant.valueForKey(leadingKey) as? List<*>).orEmpty().size
        val trailing = (assistant.valueForKey(trailingKey) as? List<*>).orEmpty().size
        return leading to trailing
    }

    /** `-[UIResponder reloadInputViews]` through its IMP: the binding is missing and `performSelector` is not exposed. */
    private fun reloadInputViews(content: UIView) {
        val sel = sel_registerName("reloadInputViews")
        val imp = class_getMethodImplementation(object_getClass(content), sel) ?: return
        imp.reinterpret<CFunction<(COpaquePointer?, COpaquePointer?) -> Unit>>().invoke(interpretCPointer<COpaque>(content.objcPtr()), sel)
    }

    private const val leadingKey = "leadingBarButtonGroups"
    private const val trailingKey = "trailingBarButtonGroups"

    private val nilAccessory = staticCFunction { _: COpaquePointer?, _: COpaquePointer? -> null as COpaquePointer? }
    private val replacedClasses = HashSet<String>()

    private fun nilInputAccessory(content: UIView) {
        val cls = object_getClass(content) ?: return
        val name = class_getName(cls)?.toKString() ?: return
        if (!replacedClasses.add(name)) return
        class_replaceMethod(cls, sel_registerName("inputAccessoryView"), nilAccessory.reinterpret(), "@@:")
        nsLog("MAC-WEBKIT inputAccessoryView now nil on $name")
    }

    /** Disables WebKit's own pointer interactions on [webView]'s content view; returns how many it disabled. */
    fun disablePointerInteractions(webView: WKWebView): Int {
        val content = contentViewOf(webView) ?: return 0
        val pointer = (content.valueForKey("interactions") as? List<*>).orEmpty().filterIsInstance<UIPointerInteraction>()
        // `enabled` is a public key; only genuine UIPointerInteractions get it (an unknown key would throw NSUnknownKeyException).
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

    /** Applies the tweaks that need a window (call from `didMoveToWindow`). */
    fun onAttached(webView: WKWebView) {
        if (!IosAppOnMac.isMac || webView.window == null) return
        hideShortcutsBar(webView)
        val n = disablePointerInteractions(webView)
        nsLog("MAC-WEBKIT disabled $n pointer interaction(s)")
    }

    fun stop(token: Any?) {
        if (token != null) NSNotificationCenter.defaultCenter.removeObserver(token)
    }
}
