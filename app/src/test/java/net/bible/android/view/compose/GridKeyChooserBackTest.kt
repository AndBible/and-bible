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
package net.bible.android.view.compose

import android.app.Application
import android.graphics.Color
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import net.bible.android.TEST_SDK
import net.bible.sharedcore.navigation.BookPick
import net.bible.sharedcore.navigation.ChapterPick
import net.bible.sharedcore.navigation.GridButton
import net.bible.sharedcore.navigation.GridChoosePassageController
import net.bible.sharedcore.navigation.GridOptions
import net.bible.sharedcore.navigation.GridStep
import net.bible.sharedcore.navigation.GridUi
import net.bible.sharedui.reading.host.slots.GridKeyChooserSheetFor
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowWindowManagerImpl

/**
 * Spec §4.6 / Amendment D3, with a REAL back press: inside the grid key-chooser sheet, system back
 * pops the grid level first (the `PlatformBackHandler` inside the sheet content wins over Material's
 * own back handling because it registers later on the dialog's dispatcher), and only at the book step
 * does back close the sheet. This exercises the Android dialog's own dispatcher; JVM host tests
 * exercise the corresponding host dispatcher separately.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [TEST_SDK], application = Application::class)
class GridKeyChooserBackTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun controller(fullScreen: Boolean = false): GridChoosePassageController {
        fun ui(step: GridStep) = GridUi(
            step = step, title = "Step-$step", columns = 1, showLongNames = false, showProgress = false,
            showDeutToggle = false, buttons = listOf(GridButton(0, "b")),
        )
        return GridChoosePassageController(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            initialOptions = GridOptions(true, false, true, false, false, false, fullScreen = fullScreen),
            buildStep = { step, _ -> ui(step) },
            onPersistOptions = {},
            onPickBook = { BookPick.GoChapter },
            onPickChapter = { ChapterPick.GoVerse },
            onPickVerse = { "x" },
            onFinish = {},
        )
    }

    @Test fun fullScreenSystemBackPopsStepsThenClosesWithoutReachingActivity() {
        val controller = controller(fullScreen = true)
        var closed = 0
        var outer = 0
        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                net.bible.sharedui.strings.LocalStrings provides net.bible.sharedui.strings.AndroidStrings(composeRule.activity),
            ) {
                net.bible.sharedui.theme.AbTheme(darkTheme = false, disableAnimations = true) {
                    net.bible.sharedui.PlatformBackHandler(true) { outer++ }
                    GridKeyChooserSheetFor(controller, "Fallback") { closed++ }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNode(androidx.compose.ui.test.hasTestTag("gridKeyChooserFullScreen")).assertExists()
        composeRule.runOnIdle { controller.pick(0); controller.pick(0) }
        composeRule.waitForIdle()
        val dialog = ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog
        for (expected in listOf(GridStep.CHAPTER, GridStep.BOOK)) {
            dialog.onBackPressedDispatcher.onBackPressed()
            composeRule.waitForIdle()
            assertEquals(expected, controller.step.value)
            assertEquals(0, outer)
            assertEquals(0, closed)
        }
        dialog.onBackPressedDispatcher.onBackPressed()
        composeRule.waitForIdle()
        assertEquals(1, closed)
        assertEquals(0, outer)
    }

    @Test fun fullScreenHardwareBackKeyPopsStepWithoutReachingActivity() {
        val controller = controller(fullScreen = true)
        var outer = 0
        var closed = 0
        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                net.bible.sharedui.strings.LocalStrings provides net.bible.sharedui.strings.AndroidStrings(composeRule.activity),
            ) {
                net.bible.sharedui.theme.AbTheme(darkTheme = false, disableAnimations = true) {
                    net.bible.sharedui.PlatformBackHandler(true) { outer++ }
                    GridKeyChooserSheetFor(controller, "Fallback") { closed++ }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { controller.pick(0); controller.pick(0) }
        composeRule.waitForIdle()
        val dialog = ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog
        composeRule.runOnIdle {
            dialog.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK))
            dialog.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK))
        }
        composeRule.waitForIdle()
        assertEquals(GridStep.CHAPTER, controller.step.value)
        assertEquals(0, outer)
        assertEquals(0, closed)
    }

    @Implements(className = "android.view.WindowManagerImpl", isInAndroidSdk = false)
    class CaptureWindowAdds : ShadowWindowManagerImpl() {
        @Implementation
        override fun addView(view: View, params: ViewGroup.LayoutParams) {
            // Copy the value, not the mutable LayoutParams that a content effect may later edit.
            animationAtAdd = (params as WindowManager.LayoutParams).windowAnimations
            super.addView(view, params)
        }

        companion object {
            var animationAtAdd: Int? = null
        }
    }

    @Config(shadows = [CaptureWindowAdds::class])
    @Test fun disabledAnimationsAreAppliedWhenTheDialogWindowIsAdded() {
        val controller = controller(fullScreen = true)
        val enabledController = controller(fullScreen = true)
        val open = androidx.compose.runtime.mutableStateOf<Boolean?>(null)
        composeRule.runOnUiThread { composeRule.activity.setTheme(android.R.style.Theme_Material_Light_Dialog) }
        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                net.bible.sharedui.strings.LocalStrings provides net.bible.sharedui.strings.AndroidStrings(composeRule.activity),
            ) {
                open.value?.let { disabled ->
                    net.bible.sharedui.theme.AbTheme(darkTheme = false, disableAnimations = disabled) {
                        GridKeyChooserSheetFor(if (disabled) controller else enabledController, "Fallback") {}
                    }
                }
            }
        }
        composeRule.runOnIdle { CaptureWindowAdds.animationAtAdd = null; open.value = false }
        composeRule.waitForIdle()
        val animated = checkNotNull(CaptureWindowAdds.animationAtAdd) { "no window was added" }
        org.junit.Assert.assertNotEquals("the fixture must supply an animation style", 0, animated)
        composeRule.runOnIdle { open.value = null }
        composeRule.runOnIdle { CaptureWindowAdds.animationAtAdd = null; open.value = true }
        composeRule.waitForIdle()
        assertEquals("the window must arrive without an enter animation", 0, CaptureWindowAdds.animationAtAdd)
    }

    @Test fun disablingAnimationsClearsAndRestoresDialogWindowAnimation() {
        val controller = controller(fullScreen = true)
        val disabled = androidx.compose.runtime.mutableStateOf(false)
        composeRule.runOnUiThread { composeRule.activity.setTheme(android.R.style.Theme_Material_Light_Dialog) }
        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                net.bible.sharedui.strings.LocalStrings provides net.bible.sharedui.strings.AndroidStrings(composeRule.activity),
            ) {
                net.bible.sharedui.theme.AbTheme(darkTheme = false, disableAnimations = disabled.value) {
                    GridKeyChooserSheetFor(controller, "Fallback") {}
                }
            }
        }
        composeRule.waitForIdle()
        val window = (ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).window!!
        val animationStyle = window.attributes.windowAnimations
        org.junit.Assert.assertNotEquals("the fixture must supply an animation style", 0, animationStyle)
        composeRule.runOnIdle { disabled.value = true }
        composeRule.waitForIdle()
        assertEquals("disabled animations must clear the dialog window animation", 0, window.attributes.windowAnimations)
        composeRule.runOnIdle { disabled.value = false }
        composeRule.waitForIdle()
        assertEquals("re-enabling animations restores the prior style", animationStyle, window.attributes.windowAnimations)
    }

    private fun showFullScreenDialog(disableAnimations: Boolean = true): Window {
        val controller = controller(fullScreen = true)
        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                net.bible.sharedui.strings.LocalStrings provides net.bible.sharedui.strings.AndroidStrings(composeRule.activity),
            ) {
                net.bible.sharedui.theme.AbTheme(darkTheme = false, disableAnimations = disableAnimations) {
                    GridKeyChooserSheetFor(controller, "Fallback") {}
                }
            }
        }
        composeRule.waitForIdle()
        return checkNotNull(ShadowDialog.getLatestDialog().window)
    }

    @Test fun fullScreenDialogUsesANonFloatingWindow() {
        val window = showFullScreenDialog()
        org.junit.Assert.assertFalse("a floating window is inset from the screen edges", window.isFloating)
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, window.attributes.width)
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, window.attributes.height)
    }

    @Test fun fullScreenDialogKeepsHostStylingWithoutADialogTheme() {
        val animationStyle = composeRule.runOnUiThread {
            val activity = composeRule.activity
            // Use an overlay that supplies an animation style but does not define dialogTheme.
            activity.setTheme(activity.resources.newTheme().apply {
                applyStyle(android.R.style.ThemeOverlay_Material_Dialog, true)
            })
            val value = TypedValue()
            activity.theme.resolveAttribute(android.R.attr.dialogTheme, value, true)
            assertEquals("the fixture must not supply a dialog theme", 0, value.resourceId)
            org.junit.Assert.assertTrue(activity.theme.resolveAttribute(android.R.attr.windowAnimationStyle, value, true))
            org.junit.Assert.assertNotEquals("the fixture must supply an animation style", 0, value.resourceId)
            value.resourceId
        }

        val window = showFullScreenDialog(disableAnimations = false)
        assertEquals("the dialog must retain the host's animation style", animationStyle, window.attributes.windowAnimations)
    }

    @Config(sdk = [23], qualifiers = "notnight")
    @Test fun fullScreenDialogKeepsBlackBackingForLightLegacyNavigationButtons() {
        composeRule.runOnUiThread { composeRule.activity.setTheme(net.bible.android.activity.R.style.Theme_AbCompose) }
        val window = showFullScreenDialog()
        val value = TypedValue()
        org.junit.Assert.assertTrue(window.context.theme.resolveAttribute(android.R.attr.navigationBarColor, value, true))
        org.junit.Assert.assertNotEquals("the fixture theme must not already supply black", Color.BLACK, value.data)
        assertEquals("legacy light navigation buttons need a dark backing", Color.BLACK, window.navigationBarColor)
    }

    @Config(sdk = [29])
    @Test fun fullScreenDialogShowsChooserContentBehindSystemBars() {
        composeRule.runOnUiThread { composeRule.activity.setTheme(android.R.style.Theme_Material_Light) }
        val window = showFullScreenDialog()
        assertEquals("the chooser app bar must show behind the status icons", Color.TRANSPARENT, window.statusBarColor)
        assertEquals("the chooser surface must show behind the navigation controls", Color.TRANSPARENT, window.navigationBarColor)
        org.junit.Assert.assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS != 0)
        org.junit.Assert.assertFalse("the platform must not add a navigation bar scrim", window.isNavigationBarContrastEnforced)
    }

    @Config(sdk = [35])
    @Test fun fullScreenDialogDisablesNavigationBarContrastOnAndroid15() {
        val window = showFullScreenDialog()
        org.junit.Assert.assertFalse("Android 15 must not add a three-button navigation scrim", window.isNavigationBarContrastEnforced)
    }

    // Before API 30, WindowInsetsControllerCompat writes visibility flags to the dialog decor.
    // API 30+ requests visibility through WindowInsetsController instead of updating those flags.
    @Config(sdk = [29])
    @Test fun fullScreenDialogMirrorsHiddenHostSystemBars() {
        val controller = controller(fullScreen = true)
        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                net.bible.sharedui.strings.LocalStrings provides net.bible.sharedui.strings.AndroidStrings(composeRule.activity),
                net.bible.sharedui.components.LocalHostSystemBars provides net.bible.sharedui.components.HostSystemBars(false, false),
            ) {
                net.bible.sharedui.theme.AbTheme(darkTheme = false, disableAnimations = true) {
                    GridKeyChooserSheetFor(controller, "Fallback") {}
                }
            }
        }
        composeRule.waitForIdle()
        val window = (ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).window!!
        val flags = window.decorView.systemUiVisibility
        org.junit.Assert.assertTrue("status bar must be hidden", flags and android.view.View.SYSTEM_UI_FLAG_FULLSCREEN != 0)
        org.junit.Assert.assertTrue("navigation bar must be hidden", flags and android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION != 0)
    }

    @Test fun closingFullScreenRestoresSystemBarColours() {
        val controller = controller(fullScreen = true)
        val open = androidx.compose.runtime.mutableStateOf(false)
        composeRule.setContent {
            net.bible.sharedui.ProvideAppLocals {
                net.bible.sharedui.theme.AbTheme(darkTheme = false, disableAnimations = true) {
                    if (open.value) GridKeyChooserSheetFor(controller, "Fallback") { open.value = false }
                }
            }
        }
        val window = composeRule.activity.window
        composeRule.runOnIdle {
            window.statusBarColor = android.graphics.Color.MAGENTA
            window.navigationBarColor = android.graphics.Color.CYAN
            window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
        val status = window.statusBarColor
        val navigation = window.navigationBarColor
        val appearance = window.decorView.systemUiVisibility
        composeRule.runOnIdle { open.value = true }
        composeRule.waitForIdle()
        composeRule.onNode(androidx.compose.ui.test.hasTestTag("gridKeyChooserFullScreen")).assertExists()
        // A dialog must not write through the activity's LocalSystemBarSync even while open.
        assertEquals(status, window.statusBarColor)
        assertEquals(navigation, window.navigationBarColor)
        assertEquals(appearance, window.decorView.systemUiVisibility)
        val dialog = ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog
        dialog.onBackPressedDispatcher.onBackPressed()
        composeRule.waitForIdle()
        assertEquals(false, open.value)
        assertEquals(status, window.statusBarColor)
        assertEquals(navigation, window.navigationBarColor)
        assertEquals(appearance, window.decorView.systemUiVisibility)
    }

    @Test fun systemBackPopsTheGridLevelBeforeClosingTheSheet() {
        val controller = controller()
        var closed = 0
        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                net.bible.sharedui.strings.LocalStrings provides net.bible.sharedui.strings.AndroidStrings(composeRule.activity),
            ) {
                net.bible.sharedui.theme.AbTheme(darkTheme = false) {
                    GridKeyChooserSheetFor(controller, "Fallback") { closed++ }
                }
            }
        }
        composeRule.waitForIdle()
        controller.pick(0) // BOOK -> CHAPTER
        controller.pick(0) // CHAPTER -> VERSE
        composeRule.waitForIdle()
        assertEquals(GridStep.VERSE, controller.step.value)

        val dialog = ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog
        dialog.onBackPressedDispatcher.onBackPressed()
        composeRule.waitForIdle()
        assertEquals("first back pops VERSE -> CHAPTER", GridStep.CHAPTER, controller.step.value)
        assertEquals(0, closed)

        dialog.onBackPressedDispatcher.onBackPressed()
        composeRule.waitForIdle()
        assertEquals("second back pops CHAPTER -> BOOK", GridStep.BOOK, controller.step.value)
        assertEquals(0, closed)

        dialog.onBackPressedDispatcher.onBackPressed() // at the root the grid's handler is off: Material closes
        composeRule.waitForIdle()
        assertEquals("back at the book step closes the sheet", 1, closed)
    }
}
