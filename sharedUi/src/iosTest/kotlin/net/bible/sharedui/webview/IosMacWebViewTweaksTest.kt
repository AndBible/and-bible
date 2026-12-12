package net.bible.sharedui.webview

import kotlin.test.Test
import net.bible.sharedui.components.IosAppOnMac
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.COpaque
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.interpretCPointer
import kotlinx.cinterop.interpretObjCPointerOrNull
import kotlinx.cinterop.invoke
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.reinterpret
import platform.Foundation.NSClassFromString
import platform.UIKit.UIPointerInteraction
import platform.UIKit.UIPointerRegion
import platform.UIKit.UIPointerRegionRequest
import platform.darwin.NSObject
import platform.Foundation.addObserver
import platform.Foundation.removeObserver
import platform.objc.class_getName
import kotlinx.cinterop.toKString
import platform.UIKit.UIPointerStyle
import platform.objc.class_getMethodImplementation
import platform.objc.object_getClass
import platform.objc.sel_registerName
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.CoreGraphics.CGRectMake

@OptIn(ExperimentalForeignApi::class)
class IosMacWebViewTweaksTest {
    private fun newWebView() = WKWebView(CGRectMake(0.0, 0.0, 320.0, 480.0), WKWebViewConfiguration())

    /** Needs a real WebKit content view: runs on the Mac / simulator only. */
    @Test
    fun findsContentViewAndHidingLeavesBothGroupsEmpty() {
        val webView = newWebView()
        assertNotNull(IosMacWebViewTweaks.contentViewOf(webView))
        assertTrue(IosMacWebViewTweaks.hideShortcutsBar(webView))
        assertEquals(0 to 0, IosMacWebViewTweaks.shortcutsBarGroupCounts(webView))
    }

    /** Calls `pointerInteraction:styleForRegion:` on [content] through the runtime, as UIKit does. */
    private fun styleThroughRuntime(content: platform.UIKit.UIView): UIPointerStyle? {
        val sel = sel_registerName("pointerInteraction:styleForRegion:")
        val imp = class_getMethodImplementation(object_getClass(content), sel)!!
        val interaction = UIPointerInteraction(delegate = null)
        val region = UIPointerRegion.regionWithRect(CGRectMake(0.0, 0.0, 10.0, 10.0), identifier = null)
        val raw = imp.reinterpret<CFunction<(COpaquePointer?, COpaquePointer?, COpaquePointer?, COpaquePointer?) -> COpaquePointer?>>()
            .invoke(
                interpretCPointer<COpaque>(content.objcPtr()), sel,
                interpretCPointer<COpaque>(interaction.objcPtr()), interpretCPointer<COpaque>(region.objcPtr()),
            )
        return raw?.let { interpretObjCPointerOrNull<UIPointerStyle>(it.rawValue) }
    }

    /** #3988: the replacement sits on WKContentView's class and answers with a style; also with the log path on. */
    @Test
    fun pointerStyleReplacementIsInstalledAndAnswersWithAStyle() {
        val webView = newWebView()
        val content = assertNotNull(IosMacWebViewTweaks.contentViewOf(webView))
        assertTrue(IosMacWebViewTweaks.installPointerStyle(webView))
        assertTrue(IosMacWebViewTweaks.pointerStyleImpInstalled(object_getClass(content)!!))
        assertTrue(IosMacWebViewTweaks.pointerStyleImpInstalled(NSClassFromString("WKContentView")!!))
        // Idempotent: a second install keeps the replacement (and never saves it as its own "original").
        assertTrue(IosMacWebViewTweaks.installPointerStyle(webView))

        val first = assertNotNull(styleThroughRuntime(content))
        // Same ObjC object (Kotlin may wrap it twice, so compare the pointers).
        assertEquals(first.objcPtr(), styleThroughRuntime(content)?.objcPtr(), "one cached system style")

        // WebKit's own IMP is kept for the log path, and it is never the replacement (no recursion).
        val original = assertNotNull(IosMacWebViewTweaks.savedOriginalStyleImp(object_getClass(content)!!))
        assertNotEquals<COpaquePointer?>(original, class_getMethodImplementation(object_getClass(content), sel_registerName("pointerInteraction:styleForRegion:"))?.reinterpret<COpaque>())
        IosMacWebViewTweaks.pointerLogOverride = true
        try {
            // The log path calls WebKit's own saved IMP for the diagnostic line; the answer stays the cached style.
            assertEquals(first.objcPtr(), styleThroughRuntime(content)?.objcPtr())
        } finally {
            IosMacWebViewTweaks.pointerLogOverride = null
        }
        // The replacement stays installed process-wide (as in the app); later tests in this process see it.
    }

    /** #3988: with the log off the region replacement hands back UIKit's default region unchanged. */
    @Test
    fun regionReplacementReturnsTheDefaultRegion() {
        val webView = newWebView()
        val content = assertNotNull(IosMacWebViewTweaks.contentViewOf(webView))
        assertTrue(IosMacWebViewTweaks.installPointerStyle(webView))
        val sel = sel_registerName("pointerInteraction:regionForRequest:defaultRegion:")
        val imp = class_getMethodImplementation(object_getClass(content), sel)!!
        val interaction = UIPointerInteraction(delegate = null)
        val request = UIPointerRegionRequest()
        val default = UIPointerRegion.regionWithRect(CGRectMake(0.0, 0.0, 320.0, 480.0), identifier = null)
        val raw = imp.reinterpret<CFunction<(COpaquePointer?, COpaquePointer?, COpaquePointer?, COpaquePointer?, COpaquePointer?) -> COpaquePointer?>>()
            .invoke(
                interpretCPointer<COpaque>(content.objcPtr()), sel, interpretCPointer<COpaque>(interaction.objcPtr()),
                interpretCPointer<COpaque>(request.objcPtr()), interpretCPointer<COpaque>(default.objcPtr()),
            )
        assertEquals(default.objcPtr(), raw?.rawValue)
    }

    /** A KVO-swizzled content view inherits the replacement; the log path still finds WebKit's IMP (no recursion). */
    @Test
    fun kvoSubclassInheritsTheReplacement() {
        val webView = newWebView()
        val content = assertNotNull(IosMacWebViewTweaks.contentViewOf(webView))
        val observer = NSObject()
        content.addObserver(observer, forKeyPath = "tag", options = 0u, context = null)
        try {
            assertTrue(IosMacWebViewTweaks.installPointerStyle(webView))
            val cls = object_getClass(content)!!
            assertNotEquals("WKContentView", class_getName(cls)?.toKString())
            assertTrue(IosMacWebViewTweaks.pointerStyleImpInstalled(cls))
            assertNotNull(IosMacWebViewTweaks.savedOriginalStyleImp(cls))
            IosMacWebViewTweaks.pointerLogOverride = true
            try {
                assertNotNull(styleThroughRuntime(content))
            } finally {
                IosMacWebViewTweaks.pointerLogOverride = null
            }
        } finally {
            content.removeObserver(observer, forKeyPath = "tag")
        }
    }

    @Test
    fun macHostScriptAddsTheClassOnlyOnAMac() {
        assertTrue("classList.add('mac-host')" in IosMacWebViewTweaks.MAC_HOST_SCRIPT)
        assertEquals(if (IosAppOnMac.isMac) IosMacWebViewTweaks.MAC_HOST_SCRIPT else null, IosMacWebViewTweaks.macHostScript())
    }

    @Test
    fun cssCursorFlagDefaultsOnAndCanBeSwitchedOff() {
        val defaults = platform.Foundation.NSUserDefaults(suiteName = "cssCursorFlagTest")
        try {
            defaults.removeObjectForKey("macWebKitCssCursor")
            assertTrue(IosMacWebViewTweaks.cssCursorEnabled(defaults))
            defaults.setBool(false, forKey = "macWebKitCssCursor")
            assertEquals(false, IosMacWebViewTweaks.cssCursorEnabled(defaults))
            defaults.setBool(true, forKey = "macWebKitCssCursor")
            assertTrue(IosMacWebViewTweaks.cssCursorEnabled(defaults))
        } finally {
            defaults.removePersistentDomainForName("cssCursorFlagTest")
        }
    }
}
