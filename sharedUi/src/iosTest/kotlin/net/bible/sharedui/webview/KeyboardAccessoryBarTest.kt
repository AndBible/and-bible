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
@file:OptIn(ExperimentalForeignApi::class)

package net.bible.sharedui.webview

import kotlinx.cinterop.COpaque
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.interpretCPointer
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSSelectorFromString
import platform.UIKit.UIUserInterfaceSizeClass
import platform.UIKit.UIUserInterfaceSizeClassCompact
import platform.UIKit.UIUserInterfaceSizeClassRegular
import platform.UIKit.UIView
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.objc.class_getInstanceMethod
import platform.objc.method_setImplementation
import platform.objc.sel_registerName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

private val webKitsBar = UIView()
private val webKitsAnswer = staticCFunction { _: COpaquePointer?, _: COpaquePointer? ->
    interpretCPointer<COpaque>(webKitsBar.objcPtr())
}

/** #4436: asks the reading web view for the bar above the keyboard as UIKit does. */
class KeyboardAccessoryBarTest {
    private val webView = ReadingWkWebView(CGRectMake(0.0, 0.0, 400.0, 800.0), WKWebViewConfiguration())

    private fun barIn(verticalSizeClass: UIUserInterfaceSizeClass): Any? {
        webView.traitOverrides.setVerticalSizeClass(verticalSizeClass)
        webView.updateTraitsIfNeeded()
        assertEquals(verticalSizeClass, webView.traitCollection.verticalSizeClass)
        return webView.performSelector(NSSelectorFromString("inputAccessoryView"))
    }

    @Test
    fun onlyAPhoneOnItsSideHasNoBar() {
        // WebKit has a bar only while a field of the page has the focus, which a page without a window never gets.
        val method = class_getInstanceMethod(WKWebView.`class`(), sel_registerName("inputAccessoryView"))
        val original = method_setImplementation(method, webKitsAnswer.reinterpret())
        try {
            assertNull(barIn(UIUserInterfaceSizeClassCompact))
            assertSame(webKitsBar, barIn(UIUserInterfaceSizeClassRegular))
        } finally {
            method_setImplementation(method, original)
        }
    }

    @Test
    fun theQuestionForTheBarArmsTheScrollGuard() {
        val scrollView = webView.scrollView
        scrollView.setContentSize(CGSizeMake(400.0, 3700.0))
        for (sizeClass in listOf(UIUserInterfaceSizeClassCompact, UIUserInterfaceSizeClassRegular)) {
            scrollView.setContentOffset(CGPointMake(0.0, 808.0), animated = false)
            barIn(sizeClass)
            UIView.animateWithDuration(0.25) { scrollView.setContentOffset(CGPointMake(0.0, 1144.0), animated = false) }
            assertEquals(808.0, scrollView.contentOffset.useContents { y }, "size class $sizeClass")
            // Ends the guard, so that the next question has to arm it again.
            webView.focusScrollGuard.scrollViewWillBeginDragging(scrollView)
        }
    }
}
