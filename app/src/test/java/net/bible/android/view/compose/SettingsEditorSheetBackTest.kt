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
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import net.bible.android.TEST_SDK
import net.bible.sharedcore.settings.SettingsEditorPage
import net.bible.sharedcore.settings.SettingsEditorStack
import net.bible.sharedui.settings.SettingsEditorSheet
import net.bible.sharedui.strings.AndroidStrings
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.theme.AbTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun systemBackReturnsToTheVisibleParentThenClosesAtTheRoot() {
        val parent = SettingsEditorPage.Row("Language")
        val child = SettingsEditorPage.Row("Custom language")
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
                    }
                }
            }
        }
        compose.onNodeWithText("Custom language options").assertIsDisplayed()
        pressSheetBack()
        assertEquals(listOf(parent), editor.pages.value)
        compose.onNodeWithText("Language options").assertIsDisplayed()
        compose.onNodeWithText("Custom language options").assertDoesNotExist()

        val dialog = pressSheetBack()
        assertEquals(emptyList<SettingsEditorPage>(), editor.pages.value)
        compose.onNodeWithText("Language options").assertDoesNotExist()
        compose.runOnIdle { assertFalse(dialog.isShowing) }
    }

    // Material owns Back in the sheet's dialog window, not in the host activity.
    private fun pressSheetBack(): ComponentDialog {
        val dialog = ShadowDialog.getLatestDialog() as ComponentDialog
        compose.runOnUiThread { dialog.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        return dialog
    }
}
