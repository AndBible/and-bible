@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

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

package net.bible.sharedui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ComposeUIViewController
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import platform.Foundation.NSArray
import platform.Foundation.NSDate
import platform.Foundation.NSRunLoop
import platform.Foundation.NSThread
import platform.Foundation.date
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.valueForKey
import platform.UIKit.UIGestureRecognizer
import platform.UIKit.UIHoverGestureRecognizer
import platform.UIKit.UIView
import platform.darwin.NSObject
import platform.UIKit.UIScreen
import platform.UIKit.UIWindow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Issue #4335 on real Compose Multiplatform layers: [IosLayerHoverPort] and the guard run against the views and
 * recognizers CMP creates on the simulator (no pointer is needed for the recognizers to exist). The JVM
 * `LayerHoverGuardTest` fakes the port; this test is what fails when CMP renames `onHover:`, changes its views, or the
 * port stops finding or silencing them.
 */
class IosLayerHoverPortTest {
    /** Hosts [content] in a real `ComposeUIViewController` in its own window, with the port searching that window. */
    private fun hosted(
        content: @Composable () -> Unit,
        provided: (IosLayerHoverPort) -> LayerHoverPort = { it },
        block: (IosLayerHoverPort) -> Unit,
    ) {
        check(NSThread.isMainThread)
        val window = UIWindow(frame = UIScreen.mainScreen.bounds)
        val port = IosLayerHoverPort { listOf(window) }
        // The test binary has no Info.plist, so CMP's plist sanity check must be off.
        window.rootViewController = ComposeUIViewController(configure = { enforceStrictPlistSanityCheck = false }) {
            CompositionLocalProvider(LocalLayerHoverPort provides provided(port)) {
                Box(Modifier.fillMaxSize()) { Text("main") }
                content()
            }
        }
        window.makeKeyAndVisible()
        try {
            block(port)
        } finally {
            window.hidden = true
            window.rootViewController = null
            pumpFor(0.2)
        }
    }

    private fun now() = NSDate.date().timeIntervalSince1970

    private fun pumpFor(seconds: Double) {
        val end = now() + seconds
        while (now() < end) NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.02))
    }

    private fun pumpUntil(what: String, timeout: Double = 10.0, done: () -> Boolean) {
        val end = now() + timeout
        while (!done()) {
            if (now() > end) fail("Timed out waiting for $what")
            NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.02))
        }
    }

    /** The number of target-action pairs of [recognizer] (UIKit keeps them in its `_targets` ivar). */
    private fun targets(recognizer: UIGestureRecognizer): Int =
        // UIKit leaves `_targets` nil until the first target is added.
        (recognizer.valueForKey("_targets") as? NSArray)?.count?.toInt() ?: 0

    /** The target objects of [recognizer]'s target-action pairs (UIKit's `UIGestureRecognizerTarget._target`). */
    private fun targetObjects(recognizer: UIGestureRecognizer): List<Any?> =
        (recognizer.valueForKey("_targets") as? NSArray)?.let { arr ->
            (0 until arr.count.toInt()).map { (arr.objectAtIndex(it.toULong()) as NSObject).valueForKey("_target") }
        } ?: fail("UIGestureRecognizer._targets missing")

    /**
     * Opens the layer [shown] controls, checks that exactly one Compose hover recognizer came with it, closes it and
     * checks that the guard silenced that recognizer and left the main scene's alone.
     */
    private fun checkLayer(shown: MutableState<Boolean>, port: IosLayerHoverPort) {
        pumpUntil("the main scene's hover recognizer") { port.hoverHandles().isNotEmpty() }
        pumpFor(0.3) // let the first frames settle
        val before = port.hoverHandles()
        assertEquals(1, before.size, "only the main scene's input view carries a hover recognizer: $before")
        val main = before.single() as UIGestureRecognizer
        assertEquals(1, targets(main))

        shown.value = true
        pumpUntil("the layer's hover recognizer") { port.hoverHandles().size > 1 }
        pumpFor(0.3)
        val added = port.hoverHandles() - before
        assertEquals(1, added.size, "the layer brings exactly one hover recognizer: $added")
        val layer = added.single() as UIGestureRecognizer
        val layerView = assertNotNull(layer.view)
        val mainView = assertNotNull(main.view)
        assertTrue(layerView.respondsToSelector(IosLayerHoverPort.ON_HOVER), "the layer's own Compose input view")
        assertFalse(layerView.isDescendantOfView(mainView) || mainView.isDescendantOfView(layerView), "a separate view")
        assertEquals(1, targets(layer), "the open layer still has its hover action")

        shown.value = false
        pumpUntil("the layer to close") { port.hoverHandles().size == 1 }
        assertEquals(0, targets(layer), "the closed layer's recognizer was silenced")
        assertEquals(setOf<Any>(main), port.hoverHandles())
        assertEquals(1, targets(main), "the main scene keeps its hover action")
    }

    @Test
    fun dialogRecognizerIsFoundAndSilencedOnClose() {
        val shown = mutableStateOf(false)
        hosted({
            if (shown.value) {
                val before = rememberLayerHoverSnapshot()
                Dialog(onDismissRequest = {}) { Text("dialog") }
                SilenceLayerHoverOnClose(before)
            }
        }) { port -> checkLayer(shown, port) }
    }

    @Test
    fun popupRecognizerIsFoundAndSilencedOnClose() {
        val shown = mutableStateOf(false)
        hosted({
            if (shown.value) {
                val before = rememberLayerHoverSnapshot()
                Popup(onDismissRequest = {}) { Text("popup") }
                SilenceLayerHoverOnClose(before)
            }
        }) { port -> checkLayer(shown, port) }
    }

    @Test
    fun dropdownMenuRecognizerIsFoundAndSilencedOnClose() {
        val shown = mutableStateOf(false)
        hosted({
            AbDropdownMenu(expanded = shown.value, onDismissRequest = {}) { Text("item") }
        }) { port -> checkLayer(shown, port) }
    }

    @Test
    fun restoreSkipsARecognizerThatIsNoLongerOnAComposeInputView() {
        val port = IosLayerHoverPort { emptyList() }
        val detached = UIHoverGestureRecognizer()
        port.restore(detached) // no view at all
        assertEquals(0, targets(detached))
        val plainView = UIView() // a view that is not Compose's input view (no `onHover:`)
        plainView.addGestureRecognizer(detached)
        port.restore(detached)
        assertEquals(0, targets(detached))
    }

    @Test
    fun dropdownMenuReopenedWhileClosingGetsItsHoverBack() {
        val shown = mutableStateOf(false)
        var silences = 0
        var reopened = false
        // Reopens in the very call that silences the closing menu, so the test never races Material's ~75 ms exit
        // animation on a slow frame: the reopen is queued before that frame can finish.
        val reopening: (IosLayerHoverPort) -> LayerHoverPort = { real ->
            object : LayerHoverPort by real {
                override fun silence(handle: Any) {
                    real.silence(handle)
                    silences++
                    if (!reopened) {
                        reopened = true
                        shown.value = true
                    }
                }
            }
        }
        hosted({
            AbDropdownMenu(expanded = shown.value, onDismissRequest = {}) { Text("item") }
        }, provided = reopening) { port ->
            pumpUntil("the main scene's hover recognizer") { port.hoverHandles().isNotEmpty() }
            pumpFor(0.3)
            val before = port.hoverHandles()
            shown.value = true
            pumpUntil("the menu's hover recognizer") { port.hoverHandles().size > before.size }
            pumpFor(0.3)
            val popup = (port.hoverHandles() - before).single() as UIGestureRecognizer

            val originalTargets = targetObjects(popup)
            assertEquals(1, originalTargets.size)
            assertEquals(popup.view, originalTargets.single(), "Compose's target is the popup's input view")

            shown.value = false
            pumpUntil("the menu to start closing") { silences > 0 }
            // The reopen already happened inside silence(), in the same frame: no animation clock is raced.
            assertTrue(popup in port.hoverHandles(), "the popup is still animating out")
            pumpFor(0.3)
            assertEquals(before + popup, port.hoverHandles(), "the reopened menu reused its popup")
            assertEquals(1, targets(popup), "the reused popup has its hover action back")
            assertEquals(originalTargets, targetObjects(popup), "restored to the original target object")

            shown.value = false
            pumpUntil("the menu to close") { port.hoverHandles() == before }
            assertEquals(0, targets(popup))
        }
    }
}
