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
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import net.bible.android.TEST_SDK
import net.bible.sharedcore.settings.SettingsEditorPage
import net.bible.sharedcore.settings.SettingsEditorStack
import net.bible.sharedcore.speak.SpeakSheetPage
import net.bible.sharedcore.speak.SpeakSheetStack
import net.bible.sharedui.settings.SettingsEditorSheet
import net.bible.sharedui.speak.SpeakSettingsSheet
import net.bible.sharedui.strings.AndroidStrings
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.theme.AbTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [TEST_SDK], application = Application::class)
class SettingsEditorSheetBackTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val parent = SettingsEditorPage.Row("Language")
    private val child = SettingsEditorPage.Row("Custom language")

    @Test fun systemBackReturnsToTheVisibleParentThenClosesAtTheRoot() {
        val editor = openChildPage()
        pressSheetBack()
        assertEquals(listOf(parent), editor.pages.value)
        compose.onNodeWithText("Language options").assertIsDisplayed()
        compose.onNodeWithText("Custom language options").assertDoesNotExist()

        val dialog = pressSheetBack()
        assertEquals(emptyList<SettingsEditorPage>(), editor.pages.value)
        compose.onNodeWithText("Language options").assertDoesNotExist()
        compose.runOnIdle { assertFalse(dialog.isShowing) }
    }

    @Test fun completedPredictiveBackReturnsToTheParentAtFullWidth() {
        val editor = openChildPage()
        val fullWidth = sheetBodyWidth()
        swipeSheetBack(fullWidth)

        assertEquals(listOf(parent), editor.pages.value)
        compose.onNodeWithText("Language options").assertIsDisplayed()
        assertEquals("the parent's body should not remain scaled", fullWidth, sheetBodyWidth(), 1f)
    }

    @Test fun headerBackReplacesThePageInTheSameDialog() {
        val editor = openChildPage()
        val dialog = latestDialog()
        val back = AndroidStrings(compose.activity).settingsEditorBack

        compose.onNodeWithContentDescription(back).performSemanticsAction(SemanticsActions.OnClick)

        compose.waitForIdle()
        assertEquals(listOf(parent), editor.pages.value)
        compose.onNodeWithText("Language options").assertExists()
        assertSame(dialog, latestDialog())
    }

    @Test fun completedPredictiveBackReturnsToThePreviousSpeakGridStepAtFullWidth() {
        val range = SpeakSheetPage.RepeatRange
        val picker = SpeakSheetPage.PickVerse(end = false)
        val stack = SpeakSheetStack().apply { open(SpeakSheetPage.Settings); push(range); push(picker) }
        val gridStep = mutableIntStateOf(1)
        compose.setContent {
            CompositionLocalProvider(LocalStrings provides AndroidStrings(compose.activity)) {
                AbTheme(darkTheme = false) {
                    val pages by stack.pages.collectAsState()
                    SpeakSettingsSheet(
                        page = pages.lastOrNull(),
                        depth = pages.size,
                        onDismiss = { if (gridStep.intValue > 0) gridStep.intValue-- else stack.pop() },
                        onClose = { stack.close() },
                    ) { page, _ ->
                        Text(if (page == picker) "Grid step ${gridStep.intValue}" else "Range options")
                        SizedBody()
                    }
                }
            }
        }
        compose.onNodeWithText("Grid step 1").assertIsDisplayed()
        val fullWidth = sheetBodyWidth()

        swipeSheetBack(fullWidth)

        assertEquals(picker, stack.current)
        compose.onNodeWithText("Grid step 0").assertIsDisplayed()
        assertEquals("the previous grid step should not remain scaled", fullWidth, sheetBodyWidth(), 1f)
        swipeSheetBack(fullWidth)

        assertEquals(range, stack.current)
        compose.onNodeWithText("Range options").assertIsDisplayed()
        assertEquals("the repeat range should not remain scaled", fullWidth, sheetBodyWidth(), 1f)
    }

    private fun swipeSheetBack(fullWidth: Float) {
        val dispatcher = latestDialog().onBackPressedDispatcher
        compose.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 200f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(250f, 200f, 0.9f, BackEventCompat.EDGE_LEFT))
        }
        assertTrue("the gesture must visibly scale the sheet before release", sheetBodyWidth() < fullWidth)
        pressSheetBack()
    }

    private fun openChildPage(): SettingsEditorStack {
        val editor = SettingsEditorStack().apply { open(parent); push(child) }
        compose.setContent {
            CompositionLocalProvider(LocalStrings provides AndroidStrings(compose.activity)) {
                AbTheme(darkTheme = false) {
                    val pages by editor.pages.collectAsState()
                    val page = pages.lastOrNull() as? SettingsEditorPage.Row
                    SettingsEditorSheet(
                        page = page,
                        title = page?.key.orEmpty(),
                        showBack = pages.size > 1,
                        onDismiss = { editor.pop() },
                        onClose = { editor.close() },
                    ) {
                        Text("${page?.key} options")
                        SizedBody()
                    }
                }
            }
        }
        compose.onNodeWithText("Custom language options").assertIsDisplayed()
        return editor
    }

    @Composable
    private fun SizedBody() {
        Spacer(Modifier.fillMaxWidth().height(48.dp).testTag("sheet-body"))
    }

    private fun sheetBodyWidth(): Float = compose.onNodeWithTag("sheet-body").fetchSemanticsNode().boundsInRoot.width

    private fun latestDialog(): ComponentDialog = ShadowDialog.getLatestDialog() as ComponentDialog

    // Material owns Back in the sheet's dialog window, not in the host activity.
    private fun pressSheetBack(): ComponentDialog {
        val dialog = latestDialog()
        compose.runOnUiThread { dialog.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        return dialog
    }
}
