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
package net.bible.sharedui.desktop.reading

import net.bible.android.view.activity.page.SwipeAction
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedui.desktop.reading.DesktopReadingGestures.TouchStep
import net.bible.sharedui.host.reading.HostReadingGestures
import net.bible.sharedui.reading.host.ReadingFullScreen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DesktopReadingGesturesTest {
    private class MemorySettings : AppSettings {
        private val values = mutableMapOf<String, Any?>()
        override fun getString(key: String, default: String?) = values["String:$key"] as? String ?: default
        override fun getLong(key: String, default: Long) = values["Long:$key"] as? Long ?: default
        override fun getInt(key: String, default: Int) = values["Int:$key"] as? Int ?: default
        override fun getBoolean(key: String, default: Boolean) = values["Boolean:$key"] as? Boolean ?: default
        override fun getDouble(key: String, default: Double) = values["Double:$key"] as? Double ?: default
        override fun getFloat(key: String, default: Float) = values["Float:$key"] as? Float ?: default
        override fun setString(key: String, value: String?) { values["String:$key"] = value }
        override fun setLong(key: String, value: Long?) { values["Long:$key"] = value }
        override fun setInt(key: String, value: Int?) { values["Int:$key"] = value }
        override fun setBoolean(key: String, value: Boolean?) { values["Boolean:$key"] = value }
        override fun setDouble(key: String, value: Double?) { values["Double:$key"] = value }
        override fun setFloat(key: String, value: Float?) { values["Float:$key"] = value }
    }

    private val fullScreen = ReadingFullScreen()
    private val settings = MemorySettings()
    private val swipes = mutableListOf<Pair<String, SwipeAction>>()
    private var touched = 0
    private val activated = mutableListOf<String>()
    private val real = HostReadingGestures(fullScreen, settings, { false }, { id, a, _ -> swipes += id to a }, onPaneTouched = { touched++ }, onPaneActivated = { activated += it })
    private val gestures = DesktopReadingGestures({ real })

    @Test fun aClickInThePageActivatesItsWindowAndCountsAsATouch() {
        gestures.onClick("w2")
        assertEquals(listOf("w2"), activated)
        assertEquals(1, touched)
    }

    @Test fun doubleTapDoesNotEnterFullscreenByDefaultOnDesktop() {
        real.onDoubleTap()
        assertFalse(fullScreen.state.value)
    }

    @Test fun storedDoubleTapChoiceOverridesTheDesktopDefaultAndIsReadLive() {
        settings.setBoolean("double_tap_to_fullscreen", true)
        real.onDoubleTap()
        assertTrue(fullScreen.state.value)
        real.onDoubleTap()
        assertFalse(fullScreen.state.value)
        settings.setBoolean("double_tap_to_fullscreen", false)
        real.onDoubleTap()
        assertFalse(fullScreen.state.value)
    }

    /** #4083: only a double tap that toggled full screen is reported to the page, which then undoes its margin page turns. */
    @Test fun doubleTapReportsWhetherItToggledFullScreen() {
        assertFalse(real.onDoubleTap(), "setting off, not in full screen: nothing happened")
        settings.setBoolean("double_tap_to_fullscreen", true)
        assertTrue(real.onDoubleTap(), "entered full screen")
        settings.setBoolean("double_tap_to_fullscreen", false)
        assertTrue(real.onDoubleTap(), "left full screen, whatever the setting")
        assertFalse(fullScreen.state.value)
    }

    @Test fun fractionalWheelDeltasAccumulate() {
        settings.setBoolean("auto_fullscreen_pref", true)
        // 0.4 px per frame would round to nothing; 200 frames in under a second (the gesture rules cap accumulation to a rolling second) are 80 px, past the 56 point threshold.
        for (i in 0 until 200) gestures.onWheel("w1", 0.0, 0.4, 1000L + i * 4L)
        assertTrue(fullScreen.state.value)
    }

    @Test fun smallWheelDeltasBelowTheThresholdDoNothing() {
        settings.setBoolean("auto_fullscreen_pref", true)
        for (i in 0 until 20) gestures.onWheel("w1", 0.0, 0.4, 1000L + i * 4L)
        assertFalse(fullScreen.state.value)
    }

    @Test fun horizontalDeltaDoesNotSwitchWindow() {
        // Only the swipe path is used for a horizontal gesture; it fires at most once per gesture and never focuses.
        for (i in 0 until 20) gestures.onWheel("w1", 20.0, 0.0, 1000L + i * 16L)
        assertEquals(1, swipes.size)
        assertEquals("w1", swipes[0].first)
        // A new gesture after a pause may swipe again.
        for (i in 0 until 20) gestures.onWheel("w1", 20.0, 0.0, 5000L + i * 16L)
        assertEquals(2, swipes.size)
    }

    @Test fun smallOrMostlyVerticalHorizontalDriftDoesNotSwipe() {
        for (i in 0 until 5) gestures.onWheel("w1", 20.0, 0.0, 1000L + i * 16L) // 100 px < 150
        for (i in 0 until 20) gestures.onWheel("w2", 20.0, 60.0, 2000L + i * 16L) // mostly vertical
        assertEquals(emptyList(), swipes)
    }

    @Test fun swipeDirectionFollowsTheDeltaSign() {
        for (i in 0 until 20) gestures.onWheel("w1", 20.0, 0.0, 1000L + i * 16L)
        for (i in 0 until 20) gestures.onWheel("w1", -20.0, 0.0, 5000L + i * 16L)
        assertEquals(2, swipes.size)
        assertNotEquals(swipes[0].second, swipes[1].second)
    }

    @Test fun clickOnVerseSelectsAsTapDoesOnIos() {
        // The click is only reported as a touch; nothing is consumed, and the script never cancels a click.
        gestures.onClick("w1")
        assertEquals(1, touched)
        assertFalse(DesktopInputScript.CLICK_PART.contains("preventDefault"))
        assertFalse(DesktopInputScript.WHEEL_PART.contains("preventDefault"))
        assertTrue(DesktopInputScript.WHEEL_PART.contains("passive"))
    }

    @Test fun noGesturesBoundIsHarmless() {
        val none = DesktopReadingGestures({ null })
        none.onWheel("w1", 1.0, 1.0, 1L)
        none.onClick("w1")
    }

    // ---- a finger (#4438) ----

    /** Moves the finger evenly through [to] in ten steps that take [millis], and lifts it. */
    private fun finger(from: Pair<Double, Double>, to: Pair<Double, Double>, millis: Long = 200, restMillis: Long = 0) {
        gestures.onTouch("w1", TouchStep.START, from.first, from.second, 1000)
        for (i in 1..10) gestures.onTouch(
            "w1", TouchStep.MOVE, from.first + (to.first - from.first) * i / 10, from.second + (to.second - from.second) * i / 10,
            1000 + restMillis + millis * i / 10,
        )
        gestures.onTouch("w1", TouchStep.END, to.first, to.second, 1000 + restMillis + millis)
    }

    @Test fun aSidewaysFingerSwipeTurnsTheChapterOnce() {
        finger(400.0 to 300.0, 200.0 to 310.0)
        assertEquals(listOf("w1" to SwipeAction.NextChapter), swipes)
        finger(200.0 to 300.0, 400.0 to 290.0)
        assertEquals(listOf("w1" to SwipeAction.NextChapter, "w1" to SwipeAction.PreviousChapter), swipes)
    }

    @Test fun aVerticalScrollNeverTurnsTheChapterEvenWhenItEndsSideways() {
        gestures.onTouch("w1", TouchStep.START, 400.0, 300.0, 0)
        gestures.onTouch("w1", TouchStep.MOVE, 400.0, 270.0, 50)
        gestures.onTouch("w1", TouchStep.MOVE, 200.0, 280.0, 150)
        gestures.onTouch("w1", TouchStep.END, 100.0, 290.0, 200)
        assertEquals(emptyList(), swipes)
    }

    @Test fun aShortSlowOrSlantedSidewaysDragIsNoSwipe() {
        finger(400.0 to 300.0, 365.0 to 300.0)
        finger(400.0 to 300.0, 200.0 to 300.0, millis = 1500)
        finger(400.0 to 300.0, 300.0 to 345.0)
        assertEquals(emptyList(), swipes)
    }

    @Test fun aFingerThatRestedFirstSelectsTextAndIsNoSwipeOrScroll() {
        settings.setBoolean("auto_fullscreen_pref", true)
        finger(400.0 to 300.0, 200.0 to 300.0, restMillis = 600)
        finger(400.0 to 300.0, 400.0 to 100.0, restMillis = 600)
        assertEquals(emptyList(), swipes)
        assertFalse(fullScreen.state.value)
    }

    @Test fun aFingerScrollDrivesAutoFullScreenAsOnAndroid() {
        settings.setBoolean("auto_fullscreen_pref", true)
        finger(400.0 to 400.0, 400.0 to 200.0)
        assertTrue(fullScreen.state.value, "reading on hides the bars")
        finger(400.0 to 200.0, 400.0 to 400.0)
        assertFalse(fullScreen.state.value)
    }

    @Test fun aFingerActivatesItsWindowWhenItLands() {
        gestures.onTouch("w2", TouchStep.START, 10.0, 10.0, 0)
        assertEquals(listOf("w2"), activated)
    }

    @Test fun aCancelledTouchIsForgotten() {
        gestures.onTouch("w1", TouchStep.START, 400.0, 300.0, 0)
        gestures.onTouch("w1", TouchStep.MOVE, 300.0, 300.0, 50)
        gestures.onTouch("w1", TouchStep.CANCEL, 300.0, 300.0, 60)
        gestures.onTouch("w1", TouchStep.END, 100.0, 300.0, 100)
        assertEquals(emptyList(), swipes)
    }

    @Test fun thePagesTouchMessagesReachTheGestures() {
        var now = 0L
        val input = DesktopReadingInputImpl(gestures = gestures, installMouseListener = {}, clockMillis = { now })
        fun send(step: String, x: Int) = assertTrue(
            input.handleMessage("w1", """{"desktopInput":{"type":"touch","step":"$step","x":$x,"y":300}}"""),
        )
        send("start", 400); now = 100; send("move", 300); now = 200; send("end", 200)
        assertEquals(listOf("w1" to SwipeAction.NextChapter), swipes)
        send("nonsense", 0)
        assertEquals(1, swipes.size)
    }
}
