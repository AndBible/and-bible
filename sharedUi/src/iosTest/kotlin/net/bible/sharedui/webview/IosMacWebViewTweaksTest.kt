package net.bible.sharedui.webview

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IosMacWebViewTweaksTest {
    @Test
    fun matchesWebKitContentViewByPrefix() {
        assertTrue(IosMacWebViewTweaks.isContentViewClassName("WKContentView"))
        assertTrue(IosMacWebViewTweaks.isContentViewClassName("WKContentViewSubclass"))
        assertFalse(IosMacWebViewTweaks.isContentViewClassName("WKScrollView"))
        assertFalse(IosMacWebViewTweaks.isContentViewClassName("MyWKContentView"))
        assertFalse(IosMacWebViewTweaks.isContentViewClassName(null))
    }

    @Test
    fun findsFirstContentViewAmongSiblings() {
        val names = listOf("UIImageView", "WKContentView", "WKContentView2")
        assertEquals(1, IosMacWebViewTweaks.findContentView(names.indices.toList()) { names[it] })
        assertNull(IosMacWebViewTweaks.findContentView(listOf("A", "B")) { it })
    }

    @Test
    fun cursorScriptForcesDefaultCursor() {
        assertTrue("cursor:default!important" in IosMacWebViewTweaks.CURSOR_DEFAULT_SCRIPT)
    }
}
