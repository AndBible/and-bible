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
package net.bible.sharedui.reading.host

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import net.bible.android.control.document.DocumentControl
import net.bible.android.control.page.window.Window
import net.bible.android.control.page.window.WindowControl
import net.bible.service.history.HistoryItem
import net.bible.service.history.HistoryManager
import net.bible.service.history.HistoryPlatform
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.reading.DrawerGroup
import net.bible.sharedcore.reading.DrawerItem
import net.bible.sharedcore.reading.DrawerMenuState
import net.bible.sharedcore.window.ReadingViewController
import net.bible.sharedcore.window.WindowCommands
import net.bible.sharedcore.window.WindowLayoutState
import net.bible.sharedcore.window.WindowSnapshot
import net.bible.sharedcore.window.WindowStateService
import net.bible.sharedcore.window.WindowStateValue
import net.bible.sharedui.reading.ReadingToolbarCallbacks
import net.bible.sharedui.reading.ReadingToolbarIcons
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme

/** Composition tests of the common [ReadingHost]: what it lays out from its deps and its [ReadingHostState]. */
@OptIn(ExperimentalTestApi::class)
class ReadingHostCompositionTest {
    private class MapSettings : AppSettings {
        override fun getString(key: String, default: String?) = default
        override fun getLong(key: String, default: Long) = default
        override fun getInt(key: String, default: Int) = default
        override fun getBoolean(key: String, default: Boolean) = default
        override fun getDouble(key: String, default: Double) = default
        override fun getFloat(key: String, default: Float) = default
        override fun setString(key: String, value: String?) = Unit
        override fun setLong(key: String, value: Long?) = Unit
        override fun setInt(key: String, value: Int?) = Unit
        override fun setBoolean(key: String, value: Boolean?) = Unit
        override fun setDouble(key: String, value: Double?) = Unit
        override fun setFloat(key: String, value: Float?) = Unit
    }

    private class NoPlatform : HistoryPlatform {
        override fun screenHistoryItem(window: Window, screenToken: Any?): HistoryItem? = null
        override fun isOnReadingScreen() = true
        override fun leaveCurrentScreen() = Unit
    }

    /** [DocumentControl] has nine collaborators and is only read by the document tabs; skip its constructor. */
    private fun allocateDocumentControl(): DocumentControl {
        val field = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        return unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, DocumentControl::class.java) as DocumentControl
    }

    private fun newState(): ReadingHostState {
        val windowControl = WindowControl()
        return ReadingHostState(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            settings = MapSettings(),
            windowControl = windowControl,
            historyManager = HistoryManager(windowControl, NoPlatform()),
            documentControl = allocateDocumentControl(),
        )
    }

    private fun snapshot(id: String) = WindowSnapshot(
        id = id, state = WindowStateValue.VISIBLE, weight = 1f, isVisible = true, isPinMode = false,
        isSynchronised = false, syncGroup = 0, isLinksWindow = false,
    )

    private fun noopCommands(): WindowCommands = Proxy.newProxyInstance(
        WindowCommands::class.java.classLoader, arrayOf(WindowCommands::class.java),
    ) { _, _, _ -> null } as WindowCommands

    private fun controller(vararg windowIds: String): ReadingViewController {
        val layout = WindowLayoutState(
            windows = windowIds.map(::snapshot),
            activeWindowId = windowIds.first(),
            maximizedWindowId = null,
            reverseSplitMode = false,
            restoreButtonsVisible = true,
        )
        val service = object : WindowStateService { override val layout = MutableStateFlow(layout) }
        return ReadingViewController(service, noopCommands())
    }

    private fun deps(
        state: ReadingHostState,
        controller: ReadingViewController,
        drawerMenu: DrawerMenuState = DrawerMenuState.EMPTY,
        quickSheetContent: @Composable (net.bible.sharedcore.reading.ReadingQuickSheet) -> Unit = {},
        fullScreen: androidx.compose.runtime.State<Boolean> = mutableStateOf(false),
        onExitFullScreen: (() -> Unit)? = null,
        onRailLayoutChanged: (Set<String>, Set<String>?) -> Unit = { _, _ -> },
        searchSheetFullScreen: androidx.compose.runtime.State<Boolean>? = null,
        searchWindowLimit: MutableStateFlow<net.bible.sharedui.reading.host.slots.ResultsWindowLimit?> = MutableStateFlow(null),
        searchSheetSlot: @Composable () -> Unit = {},
    ): ReadingHostDeps {
        val icon = ColorPainter(Color.Gray)
        return ReadingHostDeps(
            state = state,
            controller = controller,
            toolbarCallbacks = ReadingToolbarCallbacks(
                onHome = {}, onTitleTap = {}, onTitleLongPress = {}, onTitleFlingVertical = {},
                onTitleFlingHorizontal = {}, onBible = {}, onBibleLong = {}, onCommentary = {},
                onCommentaryLong = {}, onStrongs = {}, onStrongsLong = {}, onSearch = {}, onSpeak = {},
                onSpeakLong = {}, onWorkspace = {}, onOverflow = {},
            ),
            toolbarIcons = {
                ReadingToolbarIcons(icon, icon, icon, icon, icon, icon, icon, icon, icon)
            },
            drawerMenu = mutableStateOf(drawerMenu),
            quickSheetContent = quickSheetContent,
            fullScreen = fullScreen,
            onExitFullScreen = onExitFullScreen,
            onRailLayoutChanged = onRailLayoutChanged,
            searchSheetVisible = MutableStateFlow(searchSheetFullScreen != null),
            searchSheetFullScreen = { searchSheetFullScreen?.value == true },
            searchWindowLimit = searchWindowLimit,
            onSearchWindowLimitShown = { searchWindowLimit.value = null },
            searchSheetSlot = searchSheetSlot,
        )
    }

    // The host clears the pending limit at once; the message must outlive that.
    @Test
    fun aWindowWithOnlyTheFirstResultsSaysSo() = runComposeUiTest {
        val limit = MutableStateFlow<net.bible.sharedui.reading.host.slots.ResultsWindowLimit?>(null)
        val deps = deps(newState(), controller("w1"), searchWindowLimit = limit)
        setContent {
            Themed {
                CompositionLocalProvider(LocalReadingPane provides { _, modifier -> Box(modifier) }) { ReadingHost(deps) }
            }
        }
        limit.value = net.bible.sharedui.reading.host.slots.ResultsWindowLimit(1000, 4321)
        waitForIdle()
        onNodeWithText("The window shows the first 1000 of 4321 results").assertIsDisplayed()
        assertEquals(null, limit.value)
    }

    // #4434: the results fill the window in both directions (a sheet is at most 640 dp wide and 60 % high), and
    // switching back and forth keeps the sheet open and its content composed.
    @Test
    fun fullScreenSearchSheetFillsAWideWindowAndReturnsToASheet() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val full = mutableStateOf(false)
        val compositions = mutableListOf<Unit>()
        val deps = deps(newState(), controller("w1"), searchSheetFullScreen = full) {
            androidx.compose.runtime.remember { compositions += Unit }
            Box(androidx.compose.ui.Modifier.fillMaxSize().testTag("results"))
        }
        setContent {
            Themed {
                CompositionLocalProvider(LocalReadingPane provides { _, modifier -> Box(modifier) }) { ReadingHost(deps) }
            }
        }
        fun bounds() = onNodeWithTag("results").fetchSemanticsNode().boundsInRoot
        val sheet = bounds()
        assertEquals(640f, sheet.width, 1f)
        assertEquals(540f, sheet.height, 1f)
        assertEquals(900f, sheet.bottom, 1f)

        runOnIdle { full.value = true }
        assertEquals(androidx.compose.ui.geometry.Rect(0f, 0f, 1400f, 900f), bounds())

        runOnIdle { full.value = false }
        assertEquals(sheet, bounds())
        assertEquals(1, compositions.size)
    }

    @Composable
    private fun Themed(content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalStrings provides iosStrings("en")) {
            AbTheme(darkTheme = false) { content() }
        }
    }

    @Test
    fun fullscreenRailRemovalNotifiesDocumentHostsAndReleasesTheStrip() = runComposeUiTest {
        val state = newState()
        val fullScreen = mutableStateOf(false)
        val coverage = mutableListOf<Set<String>>()
        val deps = deps(state, controller("w1", "w2"),
            fullScreen = fullScreen,
            onRailLayoutChanged = { covered, _ -> coverage += covered },
        )
        setContent {
            Themed {
                CompositionLocalProvider(LocalReadingPane provides { _, modifier -> Box(modifier) }) {
                    ReadingHost(deps)
                }
            }
        }
        waitForIdle()
        kotlin.test.assertTrue(coverage.last().isNotEmpty())
        runOnIdle { fullScreen.value = true }
        waitForIdle()
        assertEquals(emptySet(), coverage.last(), "fullscreen hides the rail while restoreButtonsVisible stays true")
        runOnIdle { fullScreen.value = false }
        waitForIdle()
        kotlin.test.assertTrue(coverage.last().isNotEmpty(), "leaving fullscreen restores the strip")
    }

    @Test
    fun fullscreenExitButtonClearsTopInsetAndRestoresChrome() = runComposeUiTest {
        val fullScreen = mutableStateOf(true)
        val deps = deps(newState(), controller("w1"), fullScreen = fullScreen,
            onExitFullScreen = { fullScreen.value = false })
        setContent {
            Themed {
                CompositionLocalProvider(
                    LocalReadingPane provides { _, modifier -> Box(modifier) },
                    LocalReadingTopSafeInset provides 48.dp,
                    androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f),
                ) { ReadingHost(deps) }
            }
        }
        val button = onNodeWithContentDescription("Exit fullscreen")
        val bounds = button.fetchSemanticsNode().boundsInRoot
        kotlin.test.assertTrue(bounds.top >= 47f, "the exit button must clear the top safe area")
        button.performClick()
        waitForIdle()
        kotlin.test.assertFalse(fullScreen.value)
        button.assertDoesNotExist()
    }

    @Test
    fun twoWindowsRenderTwoPanes() = runComposeUiTest {
        val rendered = mutableListOf<String>()
        val state = newState()
        val deps = deps(state, controller("w1", "w2"))
        setContent {
            Themed {
                CompositionLocalProvider(
                    LocalReadingPane provides { windowId, modifier ->
                        rendered += windowId
                        Box(modifier.testTag("pane-$windowId"))
                    },
                ) { ReadingHost(deps) }
            }
        }
        onNodeWithTag("pane-w1").assertExists()
        onNodeWithTag("pane-w2").assertExists()
        assertEquals(setOf("w1", "w2"), rendered.toSet())
    }

    @Test
    fun quickSheetShowsWhenStateOpensIt() = runComposeUiTest {
        val state = newState()
        val deps = deps(state, controller("w1"), quickSheetContent = { Text("quick-sheet-body") })
        setContent { Themed { ReadingHost(deps) } }
        onNodeWithTag(ReadingQuickSheetTag).assertDoesNotExist()

        state.showHistorySheet()
        waitForIdle()

        onNodeWithTag(ReadingQuickSheetTag).assertExists()
        onNodeWithText("quick-sheet-body").assertExists()
        assertEquals("reading-quick-sheet", ReadingQuickSheetTag)

        state.closeQuickSheet()
        waitForIdle()
        onNodeWithTag(ReadingQuickSheetTag).assertDoesNotExist()
    }

    @Test
    fun drawerOpensFromState() = runComposeUiTest {
        val state = newState()
        val menu = DrawerMenuState(
            appName = "AndBible",
            groups = listOf(DrawerGroup(null, listOf(DrawerItem("settings", "Drawer Settings Row", "settings")))),
            versionText = "1.0",
        )
        val deps = deps(state, controller("w1"), drawerMenu = menu)
        setContent { Themed { ReadingHost(deps) } }
        // M3 composes the drawer sheet off-screen while closed, so "closed" means not displayed.
        onNodeWithText("Drawer Settings Row").assertIsNotDisplayed()

        state.openDrawer()
        waitForIdle()

        onNodeWithText("Drawer Settings Row").assertIsDisplayed()
        // #4355: the open drawer has the keyboard focus on desktop, so the arrow keys work after a mouse click.
        onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        onNodeWithText("Drawer Settings Row").assertIsFocused()

        state.closeDrawer()
        waitForIdle()

        onNodeWithText("Drawer Settings Row").assertIsNotDisplayed()
    }
    @Test
    fun drawerReopensAtTheTopAfterScrolling() = runComposeUiTest {
        val state = newState()
        val menu = DrawerMenuState(
            appName = "Drawer Header",
            groups = listOf(DrawerGroup(null, (1..30).map {
                DrawerItem("item-$it", "Drawer Row $it", "settings")
            })),
            versionText = "1.0",
        )
        val deps = deps(state, controller("w1"), drawerMenu = menu)
        setContent { Themed { ReadingHost(deps) } }

        repeat(2) { opening ->
            if (opening == 0) {
                state.openDrawer()
            } else {
                onRoot().performTouchInput {
                    down(androidx.compose.ui.geometry.Offset(4f, centerY))
                    repeat(40) { moveBy(androidx.compose.ui.geometry.Offset(6f, 0f), delayMillis = 16) }
                    up()
                }
            }
            waitForIdle()
            onNodeWithText("Drawer Header").assertIsDisplayed()
            val scrollRange = onNode(hasScrollAction()).fetchSemanticsNode()
                .config[SemanticsProperties.VerticalScrollAxisRange]
            assertEquals(0f, scrollRange.value(), "each opening must start at the top")
            onNodeWithText("Drawer Row 30").performScrollTo().assertIsDisplayed()
            onNodeWithText("Drawer Header").assertIsNotDisplayed()
            assertTrue(scrollRange.value() > 0f, "the menu must actually scroll")
            state.closeDrawer()
            waitForIdle()
            onNodeWithText("Drawer Row 30").assertIsNotDisplayed()
        }
    }

    @Test
    fun openDrawerKeepsItsScrollAfterSavedStateRestore() = runComposeUiTest {
        val state = newState()
        val menu = DrawerMenuState(
            appName = "Drawer Header",
            groups = listOf(DrawerGroup(null, (1..30).map {
                DrawerItem("item-$it", "Drawer Row $it", "settings")
            })),
            versionText = "1.0",
        )
        val deps = deps(state, controller("w1"), drawerMenu = menu)
        val registry = mutableStateOf<SaveableStateRegistry?>(SaveableStateRegistry(null) { true })
        setContent {
            registry.value?.let { reg ->
                CompositionLocalProvider(LocalSaveableStateRegistry provides reg) {
                    Themed { ReadingHost(deps) }
                }
            }
        }
        state.openDrawer()
        waitForIdle()
        onNodeWithText("Drawer Row 30").performScrollTo().assertIsDisplayed()
        val scrollBefore = onNode(hasScrollAction()).fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue(scrollBefore > 0f)
        var saved: Map<String, List<Any?>> = emptyMap()
        runOnIdle { saved = registry.value!!.performSave() }
        runOnIdle { registry.value = null }
        waitForIdle()
        runOnIdle { registry.value = SaveableStateRegistry(saved) { true } }
        waitForIdle()
        onNodeWithText("Drawer Row 30").assertIsDisplayed()
        assertEquals(scrollBefore, onNode(hasScrollAction()).fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value())
    }

    /** #4074: the leading-edge swipe opens the real host's drawer (and its request state); a swipe in the panes does not. */
    @Test
    fun edgeSwipeOpensTheDrawerButAPaneSwipeDoesNot() = runComposeUiTest {
        val state = newState()
        val menu = DrawerMenuState(
            appName = "AndBible",
            groups = listOf(DrawerGroup(null, listOf(DrawerItem("settings", "Drawer Settings Row", "settings")))),
            versionText = "1.0",
        )
        val deps = deps(state, controller("w1"), drawerMenu = menu)
        setContent {
            Themed {
                CompositionLocalProvider(
                    LocalReadingPane provides { windowId, modifier -> Box(modifier.testTag("pane-$windowId")) },
                    androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f),
                ) { ReadingHost(deps) }
            }
        }
        waitForIdle()
        val pane = onNodeWithTag("pane-w1")
        val paneBounds = pane.fetchSemanticsNode().boundsInRoot
        val y = paneBounds.center.y
        onRoot().performTouchInput {
            down(androidx.compose.ui.geometry.Offset(paneBounds.center.x, y))
            repeat(40) { moveBy(androidx.compose.ui.geometry.Offset(6f, 0f), delayMillis = 16) }
            up()
        }
        waitForIdle()
        onNodeWithText("Drawer Settings Row").assertIsNotDisplayed()
        assertEquals(false, state.drawerOpen.value)

        onRoot().performTouchInput {
            down(androidx.compose.ui.geometry.Offset(4f, y))
            repeat(40) { moveBy(androidx.compose.ui.geometry.Offset(6f, 0f), delayMillis = 16) }
            up()
        }
        waitForIdle()
        onNodeWithText("Drawer Settings Row").assertIsDisplayed()
        assertEquals(true, state.drawerOpen.value)
    }
}
