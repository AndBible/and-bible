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
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCClass
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.interpretCPointer
import kotlinx.cinterop.interpretObjCPointerOrNull
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import net.bible.sharedcore.log.nsLog
import net.bible.sharedui.components.IosAppOnMac
import platform.Foundation.NSClassFromString
import platform.Foundation.NSDate
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSUserDefaults
import platform.Foundation.setValue
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.valueForKey
import platform.UIKit.UIKeyboardWillShowNotification
import platform.UIKit.UIPointerInteraction
import platform.UIKit.UIPointerStyle
import platform.UIKit.UIView
import platform.WebKit.WKWebView
import platform.darwin.NSObject
import platform.objc.class_copyIvarList
import platform.objc.class_getInstanceMethod
import platform.objc.class_getMethodImplementation
import platform.objc.class_getInstanceVariable
import platform.objc.class_getName
import platform.objc.class_getSuperclass
import platform.objc.class_replaceMethod
import platform.objc.ivar_getName
import platform.objc.ivar_getTypeEncoding
import platform.objc.object_getClass
import platform.objc.object_getIvar
import platform.objc.sel_registerName
import platform.posix.free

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
 * - **#3988, pointer.** The content view's `pointerInteraction:styleForRegion:` (WebKit's I-beam/hand) is replaced per
 *   class to always return the system arrow, and `pointerInteraction:regionForRequest:defaultRegion:` to return the
 *   default region (no position-information round trips). WebKit's interaction stays enabled; its lazy creation and
 *   re-creation after a web-process relaunch no longer matter, because the content view is always its delegate.
 *   Diagnostics with `macWebKitPointerLog`: the content view's interactions at attach and on every
 *   keyboard-will-show, and a rate-limited line saying what WebKit's own style would have been (nil, a beam or another
 *   style; WebKit's regions are kept while logging so that answer is real). Second layer, always on
 *   a Mac: the `mac-host` class ([macHostScript], added in `createBibleWkWebView`) and its CSS rule in bibleview-js.
 *
 * The switches `macWebKitNilInputAccessory`, `macWebKitCssCursor` (default ON; NO = swizzle only) and `macWebKitPointerLog` are NSUserDefaults
 * booleans, no rebuild: a launch argument (`-macWebKitPointerLog YES`) or, for a TestFlight build, `defaults write`
 * from Terminal: `defaults write org.andbible.ios macWebKitPointerLog -bool YES`, or with the sandbox container's
 * plist path (`~/Library/Containers/<UUID>/Data/Library/Preferences/org.andbible.ios.plist`) in place of the domain.
 * They are read once per launch.
 *
 * The `MAC-WEBKIT` [nsLog] lines are for the Mac checks only (they never run off the Mac; the app's log sink writes
 * them `.public`, so a release build shows them in Console.app); remove them once the maintainer has verified the
 * behaviour on a Mac.
 */
internal object IosMacWebViewTweaks {
    /**
     * #3988: on a Mac the page gets the `mac-host` class on `<html>` (document start, every navigation); bibleview-js's
     * `common.scss` then forces `cursor: default !important` on every element. iPad and iPhone never get it.
     */
    const val MAC_HOST_SCRIPT = "document.documentElement.classList.add('mac-host');"

    /** The user script source for [MAC_HOST_SCRIPT] on a Mac, null elsewhere. */
    fun macHostScript(): String? = if (IosAppOnMac.isMac && cssCursorEnabled()) MAC_HOST_SCRIPT else null

    /** `macWebKitCssCursor`: on by default; `defaults write org.andbible.ios macWebKitCssCursor -bool NO` leaves only the pointer-style swizzle. */
    fun cssCursorEnabled(defaults: NSUserDefaults = NSUserDefaults.standardUserDefaults): Boolean =
        defaults.objectForKey("macWebKitCssCursor") == null || defaults.boolForKey("macWebKitCssCursor")

    private fun flag(name: String) = NSUserDefaults.standardUserDefaults.boolForKey(name)

    val nilInputAccessoryFallback: Boolean get() = IosAppOnMac.isMac && flag("macWebKitNilInputAccessory")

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

    // #3988: WebKit's pointer style replaced per class. WKContentView creates its single UIPointerInteraction lazily in
    // its own didMoveToWindow (which may run after ours) and recreates it when the web process exits or relaunches, so
    // disabling interactions once missed it. The content view is the interaction's delegate; its
    // pointerInteraction:styleForRegion: is where the I-beam comes from, so that method is replaced instead and
    // WebKit's interaction stays enabled.

    private const val STYLE_SELECTOR = "pointerInteraction:styleForRegion:"
    private const val REGION_SELECTOR = "pointerInteraction:regionForRequest:defaultRegion:"

    /**
     * The one style every region gets: the system arrow. Held strongly here, so returning it at +0 is safe. Created in
     * [prepare], never inside a swizzled callback; null (-> `nil`, the system pointer anyway) before that.
     */
    private var systemStyle: UIPointerStyle? = null

    /** True with the `macWebKitPointerLog` default (launch argument or `defaults write`): the MAC-WEBKIT pointer diagnostics. */
    internal var pointerLogOverride: Boolean? = null
    private var pointerLogDefault = false
    private val pointerLog: Boolean get() = pointerLogOverride ?: pointerLogDefault

    /** Reads the log flag and creates [systemStyle] once, on the caller's thread, before any callback can run. */
    private fun prepare() {
        if (systemStyle != null) return
        pointerLogDefault = flag("macWebKitPointerLog")
        systemStyle = UIPointerStyle.systemPointerStyle()
    }

    /** WebKit's own IMPs by selector and class name, kept for the diagnostics (called only while [pointerLog]). */
    private val originalImps = HashMap<String, COpaquePointer>()
    private val pointerClasses = HashSet<String>()

    private val pointerStyle = staticCFunction { self: COpaquePointer?, _: COpaquePointer?, interaction: COpaquePointer?, region: COpaquePointer? ->
        // A Kotlin exception escaping a UIKit callback would abort the app: the diagnostics never may.
        if (pointerLog) try { logOriginalStyle(self, interaction, region) } catch (t: Throwable) { nsLog("MAC-WEBKIT style log failed: $t") }
        systemStyle?.let { interpretCPointer<COpaque>(it.objcPtr()) }
    }

    private val pointerRegion = staticCFunction { self: COpaquePointer?, sel: COpaquePointer?, interaction: COpaquePointer?, request: COpaquePointer?, default: COpaquePointer? ->
        // With the log on, WebKit's own regions are kept so the logged "original style" is WebKit's real answer.
        if (!pointerLog) return@staticCFunction default
        try {
            val imp = originalImp(REGION_SELECTOR, self) ?: return@staticCFunction default
            imp.reinterpret<CFunction<(COpaquePointer?, COpaquePointer?, COpaquePointer?, COpaquePointer?, COpaquePointer?) -> COpaquePointer?>>()
                .invoke(self, sel, interaction, request, default)
        } catch (t: Throwable) {
            nsLog("MAC-WEBKIT region failed: $t")
            default
        }
    }

    /** The saved WebKit IMP of [selector] for [self]'s class or the nearest superclass that had one replaced. */
    internal fun originalImp(selector: String, self: COpaquePointer?): COpaquePointer? {
        val obj = interpretObjCPointerOrNull<NSObject>(self?.rawValue ?: return null) ?: return null
        return originalImpForClass(selector, object_getClass(obj))
    }

    /** [originalImp] by class: [cls] or its nearest superclass with a saved IMP for [selector]. */
    private fun originalImpForClass(selector: String, start: ObjCClass?): COpaquePointer? {
        var cls: ObjCClass? = start
        while (cls != null) {
            class_getName(cls)?.toKString()?.let { name -> originalImps["$selector|$name"]?.let { return it } }
            cls = class_getSuperclass(cls)
        }
        return null
    }

    /**
     * Makes [cls] answer every pointer-style request with the system arrow ([STYLE_SELECTOR]) and the default region
     * ([REGION_SELECTOR]); once per class. A class that already inherits the replacement (e.g. a KVO subclass of
     * `WKContentView`) is left alone, so a saved "original" can never be the replacement itself. Returns whether the
     * class now answers with the replacement.
     */
    internal fun installPointerStyle(cls: ObjCClass): Boolean {
        val name = class_getName(cls)?.toKString() ?: return false
        if (name in pointerClasses) return true
        prepare()
        val styleSel = sel_registerName(STYLE_SELECTOR)
        val ours = pointerStyle.reinterpret<COpaque>()
        val current = class_getMethodImplementation(cls, styleSel)?.reinterpret<COpaque>()
        if (current == ours) return true
        if (class_getInstanceMethod(cls, styleSel) == null) return false
        if (!replace(cls, name, STYLE_SELECTOR, ours, "@@:@@")) return false
        pointerClasses.add(name)
        val region = replace(cls, name, REGION_SELECTOR, pointerRegion.reinterpret(), "@@:@@@")
        nsLog("MAC-WEBKIT pointer style replaced on $name (region replaced=$region)")
        return true
    }

    private fun replace(cls: ObjCClass, name: String, selector: String, imp: COpaquePointer, types: String): Boolean {
        val sel = sel_registerName(selector)
        if (class_getInstanceMethod(cls, sel) == null) return false
        class_getMethodImplementation(cls, sel)?.let { originalImps["$selector|$name"] = it.reinterpret() }
        class_replaceMethod(cls, sel, imp.reinterpret(), types)
        return true
    }

    /** Test hook: WebKit's saved IMP of `styleForRegion` for [cls] (or a superclass); never the replacement. */
    internal fun savedOriginalStyleImp(cls: ObjCClass): COpaquePointer? = originalImpForClass(STYLE_SELECTOR, cls)

    /** [installPointerStyle] on [webView]'s content view class (the instance's real class, after any isa swizzling). */
    internal fun installPointerStyle(webView: WKWebView): Boolean {
        val content = contentViewOf(webView) ?: return false
        val cls = object_getClass(content) ?: return false
        return installPointerStyle(cls)
    }

    internal fun pointerStyleImpInstalled(cls: ObjCClass): Boolean =
        class_getMethodImplementation(cls, sel_registerName(STYLE_SELECTOR))?.reinterpret<COpaque>() == pointerStyle.reinterpret<COpaque>()

    private var lastStyleLogAt = 0.0
    private var lastStyleKind: String? = null

    /**
     * Rate-limited: what WebKit's own IMP would have returned, as `nil` (system), `BEAM` or `other`; a change of kind
     * always logs. `UIPointerStyle.description` does not name the shape, so its private shape ivar is added ([shapeOf]).
     *
     * **Risk (diagnostics only, [pointerLog]):** this calls WebKit's private saved IMP. An Objective-C exception
     * raised inside it is not a Kotlin Throwable, so the surrounding `try/catch` cannot stop it and the app would
     * terminate. The call is kept minimal (one call, same arguments UIKit passed) and only made when a saved IMP
     * exists and [self] still responds to the selector.
     */
    private fun logOriginalStyle(self: COpaquePointer?, interaction: COpaquePointer?, region: COpaquePointer?) {
        val imp = originalImp(STYLE_SELECTOR, self) ?: return
        val sel = sel_registerName(STYLE_SELECTOR)
        val obj = interpretObjCPointerOrNull<NSObject>(self?.rawValue ?: return) ?: return
        if (class_getInstanceMethod(object_getClass(obj), sel) == null) return
        val raw = imp.reinterpret<CFunction<(COpaquePointer?, COpaquePointer?, COpaquePointer?, COpaquePointer?) -> COpaquePointer?>>()
            .invoke(self, sel, interaction, region)
        val style = raw?.let { interpretObjCPointerOrNull<NSObject>(it.rawValue) }
        val shape = style?.let { shapeOf(it) }
        val text = if (style == null) "nil" else "${style.description} shape=$shape"
        val kind = when {
            style == null -> "nil (system)"
            "beam" in text.lowercase() -> "BEAM"
            else -> "other"
        }
        val now = NSDate().timeIntervalSince1970
        if (kind == lastStyleKind && now - lastStyleLogAt < 1.0) return
        lastStyleLogAt = now
        lastStyleKind = kind
        nsLog("MAC-WEBKIT styleForRegion: WebKit would return $kind: $text")
    }

    /** Name of [style]'s class's first object ivar whose name contains "shape" (UIPointerStyle keeps it private). */
    private var shapeIvar: String? = null

    /**
     * Description of [style]'s pointer shape: `UIPointerStyle.description` says only `type = shape`. The ivar is found
     * by listing the class's ivars and read with `object_getIvar` (its type encoding is checked to be an object), never
     * through KVC: `valueForKey` on a missing key raises an Objective-C exception that Kotlin cannot catch.
     */
    private fun shapeOf(style: NSObject): String? {
        val cls = object_getClass(style)
        val name = shapeIvar ?: memScoped {
            val count = alloc<UIntVar>()
            val list = class_copyIvarList(cls, count.ptr) ?: return null
            try {
                (0 until count.value.toInt()).firstNotNullOfOrNull { i ->
                    val ivar = list[i] ?: return@firstNotNullOfOrNull null
                    val n = ivar_getName(ivar)?.toKString() ?: return@firstNotNullOfOrNull null
                    val type = ivar_getTypeEncoding(ivar)?.toKString().orEmpty()
                    n.takeIf { "shape" in it.lowercase() && type.startsWith("@") }
                }
            } finally {
                free(list)
            }
        }?.also { shapeIvar = it } ?: return null
        val ivar = class_getInstanceVariable(cls, name) ?: return null
        val value = object_getIvar(style, ivar) ?: return "nil"
        return (value as? NSObject)?.description ?: value.toString()
    }

    /** MAC-WEBKIT line listing the content view's interactions (class@hash, `enabled` for pointer ones). */
    private fun logInteractions(webView: WKWebView, moment: String) {
        if (!pointerLog) return
        val content = contentViewOf(webView)
        if (content == null) {
            nsLog("MAC-WEBKIT interactions at $moment: no content view")
            return
        }
        val items = (content.valueForKey("interactions") as? List<*>).orEmpty().filterIsInstance<NSObject>().map {
            val cls = object_getClass(it)?.let { c -> class_getName(c)?.toKString() } ?: "?"
            // `enabled` is asked only of genuine UIPointerInteractions (an unknown key throws NSUnknownKeyException).
            val enabled = if (it is UIPointerInteraction) " enabled=${it.valueForKey("enabled")}" else ""
            "$cls@${it.hash}$enabled"
        }
        val installed = object_getClass(content)?.let { pointerStyleImpInstalled(it) }
        nsLog("MAC-WEBKIT interactions at $moment (style replaced=$installed): ${items.joinToString()}")
    }

    /** Starts the Mac tweaks for [webView]; returns the keyboard observer to hand to [stop], null off the Mac. */
    fun start(webView: WKWebView): Any? {
        if (!IosAppOnMac.isMac) return null
        prepare()
        val weak = kotlin.native.ref.WeakReference(webView)
        // The class is known before any instance has a window; KVO subclasses inherit the replacement.
        NSClassFromString("WKContentView")?.let { installPointerStyle(it) }
        return NSNotificationCenter.defaultCenter.addObserverForName(
            UIKeyboardWillShowNotification, null, NSOperationQueue.mainQueue,
        ) { _ ->
            weak.get()?.let {
                hideShortcutsBar(it)
                installPointerStyle(it)
                logInteractions(it, "keyboard-will-show")
            }
        }
    }

    /** Applies the tweaks that need a window (call from `didMoveToWindow`). */
    fun onAttached(webView: WKWebView) {
        if (!IosAppOnMac.isMac || webView.window == null) return
        hideShortcutsBar(webView)
        installPointerStyle(webView)
        logInteractions(webView, "attach")
    }

    fun stop(token: Any?) {
        if (token != null) NSNotificationCenter.defaultCenter.removeObserver(token)
    }
}
