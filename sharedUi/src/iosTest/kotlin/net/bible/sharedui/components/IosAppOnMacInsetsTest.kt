@file:OptIn(InternalComposeUiApi::class, BetaInteropApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)

package net.bible.sharedui.components

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.PlatformInsets
import androidx.compose.ui.platform.PlatformWindowInsets
import androidx.compose.ui.platform.safeDrawing
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.toKString
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSSelectorFromString
import platform.UIKit.UIKeyboardWillChangeFrameNotification
import platform.UIKit.UIKeyboardWillHideNotification
import platform.UIKit.UIKeyboardWillShowNotification
import platform.darwin.NSObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The iOS-app-on-Mac inset corrections: the window-controls band off the top, no keyboard overlap. */
class IosAppOnMacInsetsTest {
    private class Insets(override val left: Int, override val top: Int, override val right: Int, override val bottom: Int) :
        PlatformInsets

    /** CMP's window insets as the Mac reports them: the controls' band (52 px) in every safe-area top, a phantom IME. */
    private class MacLikePlatformInsets(var top: Int = 52) : PlatformWindowInsets {
        var excludedWith: Pair<Boolean, Boolean>? = null
        override val ime: PlatformInsets get() = Insets(0, 0, 0, 300)
        override val statusBars: PlatformInsets get() = Insets(0, top, 0, 0)
        override val systemBars: PlatformInsets get() = Insets(10, top, 12, 20)
        override val displayCutout: PlatformInsets get() = Insets(0, top, 0, 0)
        override val mandatorySystemGestures: PlatformInsets get() = Insets(0, top, 0, 20)
        override val tappableElement: PlatformInsets get() = Insets(0, top, 0, 0)
        override val systemGestures: PlatformInsets get() = Insets(8, top + 8, 8, 28)
        override fun excluding(safeInsets: Boolean, ime: Boolean): PlatformWindowInsets {
            excludedWith = safeInsets to ime
            return MacLikePlatformInsets(if (safeInsets) 0 else top)
        }
    }

    private fun PlatformWindowInsets.allTops() = listOf(statusBars, systemBars, displayCutout, mandatorySystemGestures,
        tappableElement, systemGestures).map { it.top }

    /** Measured on macOS 26 with a separate title bar (2026-12-05): safe top 20 pt (40 px), controls band 0. */
    @Test fun topIsZeroOnTheMacWithoutTheControlsBand() {
        assertEquals(List(6) { 0 }, MacWindowInsets(MacLikePlatformInsets(top = 40)) { false }.allTops())
    }

    /** Controls in the content at an unknown place, or the simulator's real status bar: the top is CMP's. */
    @Test fun topIsKeptWhenAskedButImeStaysZero() {
        val insets = MacWindowInsets(MacLikePlatformInsets(top = 40)) { true }
        assertEquals(listOf(40, 40, 40, 40, 40, 48), insets.allTops())
        assertEquals(listOf(40, 40, 40, 40, 40, 48), insets.excluding(safeInsets = false, ime = false).allTops())
        assertEquals(0, insets.ime.bottom)
    }

    @Test fun imeIsZeroOnTheMac() {
        val insets = MacWindowInsets(MacLikePlatformInsets()) { false }
        assertEquals(0, insets.ime.bottom)
        // safeDrawing is built from ime too: the phantom keyboard must not come back through it.
        assertEquals(20, insets.safeDrawing.bottom)
    }

    @Test fun everyTopIsZeroAndOnlyTheTop() {
        val insets = MacWindowInsets(MacLikePlatformInsets()) { false }
        assertEquals(List(6) { 0 }, insets.allTops())
        with(insets.systemBars) {
            assertEquals(10, left); assertEquals(12, right); assertEquals(20, bottom)
        }
    }

    @Test fun topStaysZeroWhenTheRawTopChanges() {
        val raw = MacLikePlatformInsets()
        val systemBars = MacWindowInsets(raw) { false }.systemBars
        assertEquals(0, systemBars.top)
        raw.top = 70
        assertEquals(0, systemBars.top)
        assertEquals(0, MacWindowInsets(raw) { false }.systemBars.top)
    }

    @Test fun excludedInsetsKeepTheZeroTop() {
        val excluded = MacWindowInsets(MacLikePlatformInsets(top = 40)) { false }.excluding(safeInsets = false, ime = false)
        assertEquals(List(6) { 0 }, excluded.allTops())
    }

    @Test fun excludingKeepsTheCorrectionAndIsCached() {
        val raw = MacLikePlatformInsets()
        val insets = MacWindowInsets(raw) { false }
        val excluded = insets.excluding(safeInsets = false, ime = true)
        assertEquals(false to true, raw.excludedWith)
        assertEquals(0, excluded.ime.bottom)
        assertEquals(0, excluded.statusBars.top)
        assertSame(excluded, insets.excluding(safeInsets = false, ime = true))
    }

    /** Stands in for CMP's `NativeKeyboardVisibilityListener` (same selectors, a Kotlin NSObject subclass too). */
    private class ProbeKeyboardListenerForMacTest : NSObject() {
        var shows = 0
        var changes = 0
        var hides = 0

        @ObjCAction fun keyboardWillShow(arg: NSNotification) { shows++ }
        @ObjCAction fun keyboardWillChangeFrame(arg: NSNotification) { changes++ }
        @ObjCAction fun keyboardWillHide(arg: NSNotification) { hides++ }
    }

    @Test fun silencedListenerIgnoresShowAndFrameChangesButStillHides() {
        val center = NSNotificationCenter()
        val probe = ProbeKeyboardListenerForMacTest()
        for ((selector, name) in listOf(
            "keyboardWillShow:" to UIKeyboardWillShowNotification,
            "keyboardWillChangeFrame:" to UIKeyboardWillChangeFrameNotification,
            "keyboardWillHide:" to UIKeyboardWillHideNotification,
        )) center.addObserver(probe, NSSelectorFromString(selector), name, null)
        fun postAll() = listOf(UIKeyboardWillShowNotification, UIKeyboardWillChangeFrameNotification,
            UIKeyboardWillHideNotification).forEach { center.postNotificationName(it, null) }

        postAll()
        assertEquals(listOf(1, 1, 1), listOf(probe.shows, probe.changes, probe.hides), "the probe must see the notifications")

        val probeClass = probe.`class`()
        val found = CmpKeyboardOverlap.findListenerClasses()
        val cls = assertNotNull(found.firstOrNull { it == probeClass },
            "the probe's class ${platform.objc.class_getName(probeClass)?.toKString()} is not found by its selectors")
        assertEquals(2, CmpKeyboardOverlap.silence(cls))
        postAll()
        assertEquals(listOf(1, 1, 2), listOf(probe.shows, probe.changes, probe.hides))
        center.removeObserver(probe)
    }

    /** A Kotlin NSObject with only some of the keyboard selectors is not taken for the listener. */
    private class PartialKeyboardObserverForMacTest : NSObject() {
        @ObjCAction fun keyboardWillShow(arg: NSNotification) {}
    }

    @Test fun aClassWithoutAllThreeSelectorsIsNotTheListener() {
        val partial = PartialKeyboardObserverForMacTest().`class`()
        assertTrue(CmpKeyboardOverlap.findListenerClasses().none { it == partial })
    }
}
