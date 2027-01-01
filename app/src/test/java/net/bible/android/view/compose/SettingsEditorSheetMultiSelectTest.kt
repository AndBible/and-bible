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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import net.bible.android.TEST_SDK
import net.bible.sharedcore.settings.SettingsEditorPage
import net.bible.sharedcore.settings.SettingsEditorStack
import net.bible.sharedcore.settings.SettingsItem
import net.bible.sharedcore.settings.SettingsScreenState
import net.bible.sharedui.settings.GenericSettingsEditorSheet
import net.bible.sharedui.strings.AndroidStrings
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.theme.AbTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [TEST_SDK], application = Application::class)
class SettingsEditorSheetMultiSelectTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** New options reset the ticks on screen ("Explore" comes with the knowledge graph), so Apply must save those. */
    @Test fun applySavesTheTicksThatAreShownAfterTheOptionsChanged() {
        var options by mutableStateOf(listOf("A", "B"))
        var saved: Set<String>? = null
        val page = SettingsEditorPage.Row("buttons")
        val editor = SettingsEditorStack().apply { open(page) }
        compose.setContent {
            CompositionLocalProvider(LocalStrings provides AndroidStrings(compose.activity)) {
                AbTheme(darkTheme = false) {
                    GenericSettingsEditorSheet(
                        state = SettingsScreenState("Settings", listOf(SettingsItem.MultiSelectRow(
                            key = "buttons", title = "Buttons", selectedValues = setOf("A", "B"),
                            options = options.map { SettingsItem.Choice(it, "Option $it") },
                        ))),
                        editor = editor, page = page, depth = 1,
                        onListChoice = { _, _ -> }, onTextInput = { _, _ -> },
                        onMultiSelectChange = { _, values -> saved = values },
                    )
                }
            }
        }
        compose.onNodeWithText("Option A").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { options = listOf("A", "B", "C") }
        compose.onNodeWithText(AndroidStrings(compose.activity).settingsEditorApply)
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(setOf("A", "B"), saved) }
    }
}
