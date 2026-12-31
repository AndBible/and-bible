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

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.BottomSheetScaffoldState
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberStandardBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import net.bible.sharedcore.reading.DrawerGroup
import net.bible.sharedcore.reading.DrawerItem
import net.bible.sharedcore.reading.DrawerMenuState
import net.bible.sharedui.desktop.input.LocalTouchPress
import net.bible.sharedui.reading.ReadingDrawerSheet
import net.bible.sharedui.search.SearchSheetContent
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #4438: a finger on a list inside something that can itself be dragged: the open main menu, a modal sheet, the search
 * results sheet. Material sees a mouse there, whose drag starts after an eighth of a dp. A real finger always wobbles, so
 * every drag here is done with several amounts of sideways movement.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalMaterial3Api::class)
class TouchInDraggableSurfaceTest {
    @AfterTest
    fun tearDown() = OverlayPresence.resetForTests()

    private var clicks = 0

    private fun ComposeUiTest.show(touch: Boolean, content: @Composable () -> Unit) {
        clicks = 0
        setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f), LocalTouchPress provides { touch }, LocalStrings provides iosStrings("en"),
            ) { AbTheme { Box(Modifier.fillMaxSize()) { content() } } }
        }
        waitForIdle()
    }

    /** Moves by [by] in small steps, beside the straight line by up to [wobble], then a little only sideways, and rests before the lift (no fling). */
    private fun ComposeUiTest.drag(tag: String, from: Offset, by: Offset, wobble: Float = 0f) {
        onNodeWithTag(tag).performMouseInput {
            val across = if (by.x == 0f) Offset(wobble, 0f) else Offset(0f, wobble)
            moveTo(from); press()
            for (i in 1..40) moveTo(from + by * (i / 40f) + across * (if (i % 4 < 2) 1f else 0.5f), 12)
            // Only sideways, and not at all: such moves scroll nothing, but they are still the list's.
            val side = if (by.x == 0f) Offset(1f, 0f) else Offset(0f, 1f)
            for (i in listOf(1, 2, 2, 3)) moveTo(from + by + across + side * i.toFloat(), 12)
            advanceEventTime(500); moveTo(from + by + across); release()
        }
        waitForIdle()
    }

    private fun ComposeUiTest.trembledTap(tag: String, at: Offset) {
        onNodeWithTag(tag).performMouseInput {
            moveTo(at); press(); moveTo(at + Offset(2f, 1f), 16); moveTo(at + Offset(3f, 5f), 16); release()
        }
        waitForIdle()
    }

    private val wobbles = listOf(0f, 1f, 3f)

    // ---- the main menu ----

    private class Drawer {
        lateinit var state: DrawerState
        val scroll = ScrollState(300)
    }

    private fun ComposeUiTest.showDrawer(touch: Boolean = true, rows: Int = 60) = Drawer().also { d ->
        show(touch) {
            d.state = rememberDrawerState(DrawerValue.Open)
            val menu = DrawerMenuState("App", listOf(DrawerGroup(null, List(rows) { DrawerItem("$it", "Row $it", "") })), "1")
            AbNavigationDrawer(
                modifier = Modifier.testTag("all"),
                drawerState = d.state,
                gesturesEnabled = d.state.isOpen,
                scrimColor = DrawerDefaults.scrimColor,
                drawerContent = {
                    ReadingDrawerSheet(menu, { null }, { clicks++ }, Modifier.testTag("menu"), scrollState = d.scroll, open = true)
                },
            ) { Box(Modifier.fillMaxSize()) }
        }
    }

    @Test
    fun theMenuScrollsWithAFingerThatWobbles() = wobbles.forEach { wobble ->
        runComposeUiTest {
            val d = showDrawer()
            val start = d.scroll.value
            drag("menu", Offset(100f, 500f), Offset(0f, -200f), wobble)
            assertTrue(d.scroll.value - start in 170..200, "up, wobble $wobble: $start -> ${d.scroll.value}")
            drag("menu", Offset(100f, 200f), Offset(0f, 200f), wobble)
            assertTrue(d.scroll.value - start in -30..30, "down, wobble $wobble: ${d.scroll.value}")
            assertEquals(DrawerValue.Open, d.state.currentValue)
            assertEquals(0f, d.state.currentOffset, "the menu itself did not move")
            assertEquals(0, clicks)
        }
    }

    @Test
    fun aTapInTheMenuClicksAlsoWhenTheFingerTrembles() = listOf(60, 2).forEach { rows ->
        runComposeUiTest {
            val d = showDrawer(rows = rows)
            trembledTap("menu", Offset(100f, 130f))
            assertEquals(1, clicks, "$rows rows")
            assertEquals(DrawerValue.Open, d.state.currentValue)
        }
    }

    @Test
    fun aSidewaysDragStillClosesTheMenu() = listOf(true, false).forEach { touch ->
        runComposeUiTest {
            val d = showDrawer(touch)
            drag("menu", Offset(250f, 300f), Offset(-240f, 0f), 2f)
            assertEquals(DrawerValue.Closed, d.state.currentValue, "touch $touch")
            assertEquals(0, clicks)
        }
    }

    @Test
    fun theScrimStillClosesTheMenu() = listOf(true, false).forEach { touch ->
        runComposeUiTest {
            val d = showDrawer(touch)
            onNodeWithTag("all").performMouseInput { moveTo(Offset(width - 50f, 300f)); press(); advanceEventTime(50); release() }
            waitForIdle()
            assertEquals(DrawerValue.Closed, d.state.currentValue, "touch $touch")
        }
    }

    /** #4448 */
    @Test
    fun aTapOnTheScrimClosesTheMenuAlsoWhenTheFingerTrembles() = runComposeUiTest {
        val d = showDrawer()
        trembledTap("all", Offset(700f, 300f))
        assertEquals(DrawerValue.Closed, d.state.currentValue)
    }

    @Test
    fun aSidewaysDragOnTheScrimClosesTheMenu() = listOf(true, false).forEach { touch ->
        runComposeUiTest {
            val d = showDrawer(touch)
            drag("all", Offset(700f, 300f), Offset(-250f, 0f), 2f)
            assertEquals(DrawerValue.Closed, d.state.currentValue, "touch $touch")
        }
    }

    @Test
    fun aMouseDragOnTheMenuDoesNotScroll() = runComposeUiTest {
        val d = showDrawer(touch = false)
        drag("menu", Offset(100f, 500f), Offset(0f, -200f))
        assertEquals(300, d.scroll.value)
    }

    // ---- a modal sheet ----

    private class Sheet {
        lateinit var state: SheetState
        val scroll = ScrollState(300)
        var dismissed = 0
    }

    private fun ComposeUiTest.showSheet(touch: Boolean = true, rows: Int = 60) = Sheet().also { s ->
        show(touch) {
            s.state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            AbModalBottomSheet(onDismissRequest = { s.dismissed++ }, sheetState = s.state, showDragHandle = false) {
                Box(Modifier.fillMaxWidth().height(48.dp).testTag("header"))
                Column(Modifier.fillMaxWidth().testTag("list").sheetScroll(s.scroll)) {
                    repeat(rows) { Box(Modifier.fillMaxWidth().height(48.dp).clickable { clicks++ }) }
                }
            }
        }
    }

    @Test
    fun aSheetsListScrollsWithAFingerThatWobbles() = wobbles.forEach { wobble ->
        runComposeUiTest {
            val s = showSheet()
            val top = s.state.requireOffset()
            drag("list", Offset(100f, 200f), Offset(0f, -150f), wobble)
            assertTrue(s.scroll.value - 300 in 120..150, "up, wobble $wobble: ${s.scroll.value}")
            drag("list", Offset(100f, 20f), Offset(0f, 150f), wobble)
            assertTrue(s.scroll.value - 300 in -30..30, "down, wobble $wobble: ${s.scroll.value}")
            assertEquals(top, s.state.requireOffset(), "the sheet itself did not move")
            assertEquals(0, s.dismissed)
            assertEquals(0, clicks)
        }
    }

    @Test
    fun aTapInASheetClicksAlsoWhenTheFingerTrembles() = listOf(60, 2).forEach { rows ->
        runComposeUiTest {
            val s = showSheet(rows = rows)
            trembledTap("list", Offset(100f, 60f))
            assertEquals(1, clicks, "$rows rows")
            assertEquals(0, s.dismissed)
        }
    }

    /** By the header or by a list that fits; a mouse can also take a list that scrolls, as it always could. */
    @Test
    fun aDragDownStillClosesASheet() = listOf(
        Triple(true, 60, "header"), Triple(true, 4, "list"), Triple(false, 60, "header"), Triple(false, 60, "list"),
    ).forEach { (touch, rows, tag) ->
        runComposeUiTest {
            val s = showSheet(touch, rows)
            drag(tag, Offset(100f, 10f), Offset(0f, 260f), 2f)
            assertEquals(1, s.dismissed, "touch $touch, $rows rows, by the $tag")
            assertEquals(0, clicks)
        }
    }

    // ---- the search results sheet ----

    @Test
    fun theSearchResultsScrollWithAFingerThatWobbles() = wobbles.forEach { wobble ->
        runComposeUiTest {
            val list = LazyListState(10)
            lateinit var sheet: BottomSheetScaffoldState
            show(touch = true) {
                sheet = rememberBottomSheetScaffoldState(
                    rememberStandardBottomSheetState(initialValue = SheetValue.Expanded, skipHiddenState = false),
                )
                BottomSheetScaffold(
                    scaffoldState = sheet, sheetPeekHeight = 0.dp, sheetDragHandle = null,
                    sheetContent = {
                        Box(Modifier.height(400.dp).testTag("results")) {
                            SearchSheetContent(
                                countLabel = "100", loading = false, error = null, empty = false, listState = list,
                                onDismissError = {}, onClose = {}, resultCount = 100, requestResultsFocus = false,
                            ) { items(100) { Box(Modifier.fillMaxWidth().height(40.dp).clickable { clicks++ }) } }
                        }
                    },
                ) { Box(Modifier.fillMaxSize()) }
            }
            drag("results", Offset(100f, 350f), Offset(0f, -200f), wobble)
            assertTrue(list.firstVisibleItemIndex >= 13, "up, wobble $wobble: ${list.firstVisibleItemIndex}")
            drag("results", Offset(100f, 100f), Offset(0f, 200f), wobble)
            assertTrue(list.firstVisibleItemIndex in 9..11, "down, wobble $wobble: ${list.firstVisibleItemIndex}")
            assertEquals(SheetValue.Expanded, sheet.bottomSheetState.currentValue)
            assertEquals(0, clicks)
            trembledTap("results", Offset(100f, 200f))
            assertEquals(1, clicks)
        }
    }
}
