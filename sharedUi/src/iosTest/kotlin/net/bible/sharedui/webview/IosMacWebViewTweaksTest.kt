package net.bible.sharedui.webview

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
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

    @Test
    fun cursorScriptForcesDefaultCursor() {
        assertTrue("cursor:default!important" in IosMacWebViewTweaks.CURSOR_DEFAULT_SCRIPT)
    }
}
