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
package net.bible.android.view.compose

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import net.bible.android.TEST_SDK
import net.bible.android.view.activity.navigation.layoutGrid
import net.bible.sharedcore.navigation.BookPick
import net.bible.sharedcore.navigation.ChapterPick
import net.bible.sharedcore.navigation.GridButton
import net.bible.sharedcore.navigation.GridChoosePassageController
import net.bible.sharedcore.navigation.GridOptions
import net.bible.sharedcore.navigation.GridUi
import net.bible.sharedui.components.AbQuickSheetTag
import net.bible.sharedui.reading.host.slots.GridKeyChooserSheetFor
import net.bible.sharedui.strings.AndroidStrings
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.theme.AbTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #4411: the book chooser's default presentation from Android's own screen and window size. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [TEST_SDK], application = Application::class)
class GridChooserDefaultPresentationAndroidTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /** Opens a 66-book chooser without a user choice; [staleSize] replaces what Compose reports as the window size. */
    private fun assertFullScreen(expected: Boolean, staleSize: IntSize? = null) {
        val layout = layoutGrid(66, isPortrait = true, isBookGrid = true)
        val controller = GridChoosePassageController(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            initialOptions = GridOptions(true, false, true, false, false, false),
            buildStep = { step, _ ->
                GridUi(step, "Books", layout.columns, false, false, false, (0 until 66).map { GridButton(it, "b$it") }, minRows = layout.rows)
            },
            onPersistOptions = {},
            onPickBook = { BookPick.GoChapter },
            onPickChapter = { ChapterPick.GoVerse },
            onPickVerse = { "x" },
            onFinish = {},
        )
        composeRule.setContent {
            val real = LocalWindowInfo.current
            val window = if (staleSize == null) real else object : WindowInfo by real {
                override val containerSize get() = staleSize
            }
            CompositionLocalProvider(LocalStrings provides AndroidStrings(composeRule.activity), LocalWindowInfo provides window) {
                AbTheme(darkTheme = false, disableAnimations = true) { GridKeyChooserSheetFor(controller, "Fallback") {} }
            }
        }
        composeRule.waitForIdle()
        fun count(tag: String) = composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size
        assertEquals("full screen to sheet", if (expected) 1 to 0 else 0 to 1, count("gridKeyChooserFullScreen") to count(AbQuickSheetTag))
    }

    @Config(qualifiers = "w360dp-h640dp-xhdpi")
    @Test fun smallPhoneOpensFullScreen() = assertFullScreen(true)

    @Config(qualifiers = "w411dp-h960dp-xhdpi")
    @Test fun tallPhoneOpensTheSheet() = assertFullScreen(false)

    /** 700dp is too low for the books, so only the screen's width keeps the sheet here. */
    @Config(qualifiers = "w610dp-h700dp-xhdpi")
    @Test fun tabletKeepsTheSheet() = assertFullScreen(false)

    @Config(sdk = [23], qualifiers = "w360dp-h640dp-xhdpi")
    @Test fun smallPhoneOpensFullScreenOnAndroid6() = assertFullScreen(true)

    @Config(sdk = [23], qualifiers = "w610dp-h700dp-xhdpi")
    @Test fun tabletKeepsTheSheetOnAndroid6() = assertFullScreen(false)

    /** Compose can keep the window size from before a rotation (#4220). */
    @Config(qualifiers = "w411dp-h960dp-xhdpi")
    @Test fun aStaleComposeWindowSizeDoesNotDecide() = assertFullScreen(false, staleSize = IntSize(1920, 822))
}
