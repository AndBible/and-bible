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

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.Density
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import net.bible.android.control.document.DocumentControl
import net.bible.android.control.page.window.WindowControl
import net.bible.service.history.HistoryItem
import net.bible.service.history.HistoryManager
import net.bible.service.history.HistoryPlatform
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.reading.DrawerGroup
import net.bible.sharedcore.reading.DrawerItem
import net.bible.sharedcore.reading.DrawerMenuState
import net.bible.sharedcore.reading.OptionsMenuItem
import net.bible.sharedcore.reading.ReadingSearchBarState
import net.bible.sharedcore.reading.ToolbarState
import net.bible.sharedcore.window.WindowPaneMenuItem
import net.bible.sharedcore.window.ReadingViewController
import net.bible.sharedcore.window.WindowCommands
import net.bible.sharedcore.window.WindowLayoutState
import net.bible.sharedcore.window.WindowSnapshot
import net.bible.sharedcore.window.WindowStateService
import net.bible.sharedcore.window.WindowStateValue
import net.bible.sharedui.theme.LocalDisableAnimations
import net.bible.sharedui.components.OverlayPresence
import net.bible.android.view.activity.page.screen.PaneMenuAnchor
import net.bible.sharedui.reading.ReadingFocusRegions
import net.bible.sharedui.reading.ReadingSearchBarCallbacks
import net.bible.sharedui.reading.ReadingToolbarCallbacks
import net.bible.sharedui.reading.ReadingToolbarIcons
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme

/**
 * #4389: the reading view's main controls with the keyboard and a screen reader, on the real [ReadingHost] with real
 * keys. A focused node is identified by what a screen reader would call it.
 */
@OptIn(ExperimentalTestApi::class)
class ReadingKeyboardFocusTest {
    private object Settings : AppSettings {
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

    private object NoPlatform : HistoryPlatform {
        override fun screenHistoryItem(window: net.bible.android.control.page.window.Window, screenToken: Any?): HistoryItem? = null
        override fun isOnReadingScreen() = true
        override fun leaveCurrentScreen() = Unit
    }

    private val strings = iosStrings("en")
    private val calls = mutableListOf<String>()
    private val overflowExpanded = mutableStateOf(false)
    private val searchBar = MutableStateFlow<ReadingSearchBarState?>(null)
    private lateinit var inputMode: InputModeManager
    private lateinit var state: ReadingHostState

    @AfterTest fun reset() = OverlayPresence.resetForTests()

    private fun newState(): ReadingHostState {
        val windowControl = WindowControl()
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val documentControl = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, DocumentControl::class.java) as DocumentControl
        return ReadingHostState(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            settings = Settings, windowControl = windowControl,
            historyManager = HistoryManager(windowControl, NoPlatform), documentControl = documentControl,
            hooks = ReadingHostHooks(paneMenuItemsFor = {
                listOf(
                    WindowPaneMenuItem("sync", "Synchronise", checkable = true, checked = true),
                    WindowPaneMenuItem("move", "Move to", submenu = listOf(WindowPaneMenuItem("first", "First position"))),
                )
            }),
        )
    }

    private fun ComposeUiTest.show(disableAnimations: Boolean = true) {
        state = newState()
        val windows = listOf("w1", "w2").map {
            WindowSnapshot(it, WindowStateValue.VISIBLE, 1f, true, isPinMode = false, isSynchronised = false, syncGroup = 0, isLinksWindow = false)
        } + WindowSnapshot("w3", WindowStateValue.MINIMISED, 1f, false, isPinMode = false, isSynchronised = false, syncGroup = 0, isLinksWindow = true)
        val layout = WindowLayoutState(windows, "w1", null, reverseSplitMode = false, restoreButtonsVisible = true)
        val commands = Proxy.newProxyInstance(WindowCommands::class.java.classLoader, arrayOf(WindowCommands::class.java)) { _, m, a ->
            calls += "${m.name} ${a?.firstOrNull()}"; null
        } as WindowCommands
        val icon = ColorPainter(Color.Gray)
        fun call(name: String): () -> Unit = { calls += name }
        val deps = ReadingHostDeps(
            state = state,
            controller = ReadingViewController(object : WindowStateService { override val layout = MutableStateFlow(layout) }, commands),
            toolbarCallbacks = ReadingToolbarCallbacks(
                onHome = state::toggleDrawer, onTitleTap = call("title"), onTitleLongPress = call("titleLong"),
                onTitleFlingVertical = {}, onTitleFlingHorizontal = {}, onBible = call("bible"), onBibleLong = call("bibleLong"),
                onCommentary = {}, onCommentaryLong = {}, onStrongs = {}, onStrongsLong = {}, onSearch = {}, onSpeak = {},
                onSpeakLong = {}, onWorkspace = {}, onOverflow = { overflowExpanded.value = true },
            ),
            toolbarIcons = { ReadingToolbarIcons(icon, icon, icon, icon, icon, icon, icon, icon, icon) },
            toolbar = MutableStateFlow(ToolbarState("Gen 1:1", "King James", false, true, true, true, 1, true, true, true)),
            disableAnimations = { disableAnimations },
            overflowItems = mutableStateOf(listOf(
                OptionsMenuItem("full", "Fullscreen", checkable = true, checked = false, enabled = true, opensDialog = false),
                OptionsMenuItem("labels", "Label settings", checkable = false, checked = false, enabled = true, opensDialog = false),
            )),
            overflowExpanded = overflowExpanded,
            onOverflowDismiss = { overflowExpanded.value = false },
            windowLabel = { "KJV" }, windowTopLabel = { "Gen ${it.id.last()}" },
            drawerMenu = mutableStateOf(DrawerMenuState(
                "AndBible",
                listOf(DrawerGroup(null, listOf(
                    DrawerItem("a", "Downloads", "k"), DrawerItem("b", "Backup", "k", enabled = false), DrawerItem("c", "Settings", "k"),
                ))),
                "1.0",
            )),
            searchBar = searchBar,
            searchBarCallbacks = ReadingSearchBarCallbacks({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}),
        )
        setContent {
            inputMode = LocalInputModeManager.current
            CompositionLocalProvider(
                LocalStrings provides strings, LocalDensity provides Density(1f), LocalDisableAnimations provides disableAnimations,
                LocalReadingPane provides { id, modifier -> Box(modifier.testTag("pane-$id").focusable()) },
            ) { AbTheme(darkTheme = false) { ReadingHost(deps) } }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.press(key: Key, shift: Boolean = false) {
        // The topmost root gets the keys: an open menu is its own root.
        val roots = onAllNodes(isRoot())
        roots[roots.fetchSemanticsNodes().lastIndex].performKeyInput {
            if (shift) withKeyDown(Key.ShiftLeft) { pressKey(key) } else pressKey(key)
        }
        waitForIdle()
    }

    /**
     * What Esc ends in. The key itself is turned into a back event by the real window (seen live, see the status note of
     * #4389), which a test scene does not have.
     */
    private fun ComposeUiTest.escape() {
        runOnIdle { state.closeDrawer(); state.closePaneMenu(); overflowExpanded.value = false }
        waitForIdle()
    }

    private fun SemanticsNode.name(): String =
        config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(", ")
            ?: config.getOrNull(SemanticsProperties.Text)?.joinToString(", ") { it.text }.orEmpty()

    private fun ComposeUiTest.focused(): String? = onAllNodes(isFocused()).fetchSemanticsNodes().lastOrNull()?.name()

    private fun ComposeUiTest.tabTo(name: String) {
        repeat(25) { if (focused() == name) return else press(Key.Tab) }
        error("Tab never reached '$name'")
    }

    private val title = "Gen 1:1, King James"
    private val tab1 = "Gen 1, KJV"
    private val tab3 = "Gen 3, KJV, minimized, links window"

    @Test fun tabWalksTheToolbarThePanesAndTheWindowButtonsInReadingOrder() = runComposeUiTest {
        show()
        val expected = listOf(
            strings.menu, title, strings.bible, strings.docTypeCommentary, strings.prefsShowStrongsTitle, strings.search,
            strings.speak, strings.switchToWorkspace, strings.readingToolbarOptions,
            tab1, strings.paneWindowMenu, "Gen 2, KJV", strings.paneWindowMenu,
            strings.railExpandCollapse, tab1, "Gen 2, KJV", tab3,
        )
        press(Key.Tab)
        val forward = expected.map { _ -> focused().also { press(Key.Tab) } }
        assertEquals(expected, forward)
        assertEquals(strings.menu, focused(), "the closed drawer's rows are no Tab stops")
        press(Key.Tab, shift = true)
        assertEquals(tab3, focused())
    }

    @Test fun everyControlHasANameAndARole() = runComposeUiTest {
        show()
        fun check(where: String, known: String) {
            val nodes = onAllNodes(hasClickAction()).fetchSemanticsNodes()
            assertTrue(nodes.any { it.name() == known }, "$where is not shown")
            for (node in nodes) {
                if (node.name() == "Close navigation menu") continue // Material's scrim beside the drawer
                assertTrue(node.name().isNotBlank(), "$where: a control without a name at ${node.boundsInRoot}")
                val field = SemanticsActions.SetText in node.config // AWT knows a text field by its actions
                assertTrue(field || node.config.getOrNull(SemanticsProperties.Role) != null, "$where: '${node.name()}' has no role")
            }
        }
        check("reading view", title)
        runOnIdle { state.openDrawer() }; waitForIdle()
        check("drawer", "Downloads")
        runOnIdle { state.closeDrawer(); overflowExpanded.value = true }; waitForIdle()
        check("three-dot menu", "Fullscreen")
        runOnIdle { overflowExpanded.value = false; state.openPaneMenu("w1", PaneMenuAnchor.Rail) }; waitForIdle()
        check("window menu", "Synchronise")
        runOnIdle { state.closePaneMenu(); searchBar.value = ReadingSearchBarState("light") }; waitForIdle()
        check("search row", strings.search)
    }

    @Test fun statesAreExposed() = runComposeUiTest {
        show()
        fun node(name: String) = onAllNodes(hasClickAction()).fetchSemanticsNodes().last { it.name() == name }.config
        assertEquals(true, node(tab1).getOrNull(SemanticsProperties.Selected))
        assertEquals(false, node(tab3).getOrNull(SemanticsProperties.Selected))
        for (opener in listOf(strings.menu, strings.readingToolbarOptions, strings.paneWindowMenu)) {
            assertTrue(SemanticsActions.Expand in node(opener), opener)
        }
        assertTrue(node(strings.bible)[SemanticsActions.OnLongClick].label != null, "an unlabelled long click is hidden from AWT")
        runOnIdle { overflowExpanded.value = true }; waitForIdle()
        assertTrue(SemanticsActions.Collapse in node(strings.readingToolbarOptions))
        assertEquals(ToggleableState.Off, node("Fullscreen").getOrNull(SemanticsProperties.ToggleableState))
        runOnIdle { overflowExpanded.value = false; state.openPaneMenu("w1", PaneMenuAnchor.Rail) }; waitForIdle()
        assertEquals(ToggleableState.On, node("Synchronise").getOrNull(SemanticsProperties.ToggleableState))
        assertEquals(Role.Checkbox, node("Synchronise").getOrNull(SemanticsProperties.Role))
        assertTrue(SemanticsActions.Expand in node("Move to"))
    }

    @Test fun enterAndTheMenuKeyWorkOnTheTitleAndTheToolbar() = runComposeUiTest {
        show()
        tabTo(title)
        press(Key.Enter)
        press(Key.Spacebar)
        press(Key.F10, shift = true)
        tabTo(strings.bible)
        press(Key.Enter)
        press(CONTEXT_MENU)
        assertEquals(listOf("title", "title", "titleLong", "bible", "bibleLong"), calls)
    }

    @Test fun drawerStepsThroughItsItemsAndClosingReturnsToTheMenuButton() {
        for (disableAnimations in listOf(true, false)) runComposeUiTest {
            show(disableAnimations)
            tabTo(strings.menu)
            press(Key.Enter)
            onNodeWithText("Downloads").assertExists()
            press(Key.Tab); assertEquals("Downloads", focused())
            press(Key.Tab); assertEquals("Settings", focused(), "a disabled item is skipped")
            press(Key.Tab); assertEquals("Downloads", focused(), "Tab stays in the open menu")
            press(Key.Tab, shift = true); assertEquals("Settings", focused())
            escape()
            assertEquals(false, state.drawerOpen.value)
            assertEquals(strings.menu, focused(), "animations off: $disableAnimations")
        }
    }

    @Test fun menusGiveTheFocusBackToTheirButton() {
        for (disableAnimations in listOf(true, false)) runComposeUiTest {
            show(disableAnimations)
            tabTo(strings.readingToolbarOptions)
            press(Key.Enter)
            onNodeWithText("Fullscreen").assertExists()
            press(Key.DirectionDown)
            escape()
            onNodeWithText("Fullscreen").assertDoesNotExist()
            assertEquals(strings.readingToolbarOptions, focused(), "animations off: $disableAnimations")

            press(Key.Tab); press(Key.Tab)
            assertEquals(strings.paneWindowMenu, focused())
            press(Key.Enter)
            onNodeWithText("Synchronise").assertExists()
            escape()
            assertEquals(strings.paneWindowMenu, focused())

            tabTo(tab3)
            press(CONTEXT_MENU)
            onNodeWithText("Synchronise").assertExists()
            escape()
            assertEquals(tab3, focused())
        }
    }

    @Test fun f6MovesBetweenTheToolbarTheActivePaneAndTheWindowButtons() = runComposeUiTest {
        show()
        runOnIdle { inputMode.requestInputMode(InputMode.Touch) }
        fun f6(forward: Boolean = true): String? {
            runOnIdle { ReadingFocusRegions.current!!.cycle(forward) }
            waitForIdle()
            return focused()
        }
        assertEquals(listOf(strings.menu, tab1, strings.railExpandCollapse, strings.menu), List(4) { f6() })
        assertEquals(strings.railExpandCollapse, f6(forward = false))
        assertEquals(tab1, f6(forward = false))
        assertTrue(onNodeWithTag("pane-w1").fetchSemanticsNode().config[SemanticsProperties.Focused])
        runOnIdle { state.openDrawer() }; waitForIdle()
        val inDrawer = focused()
        assertEquals(inDrawer, f6(), "an open menu keeps the focus")
    }

    @Test fun aMousePressLeavesNoFocusOnTheControls() = runComposeUiTest {
        show()
        onAllNodesWithText("KJV")[0].performMouseInput { click() }
        waitForIdle()
        assertEquals(null, focused())
    }

    @Test fun aMousePressElsewhereTakesTheKeysFromTheFocusedControl() = runComposeUiTest {
        show()
        for (control in listOf(title, tab1)) {
            tabTo(control)
            onNodeWithTag("pane-w2").performMouseInput { click() }
            waitForIdle()
            calls.clear() // the click itself activates its window
            press(Key.Spacebar)
            assertEquals(emptyList(), calls, "Space after a click elsewhere pressed '$control'")
        }
    }

    private companion object {
        val CONTEXT_MENU = Key(java.awt.event.KeyEvent.VK_CONTEXT_MENU)
    }
}
