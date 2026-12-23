@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package net.bible.sharedui.readingplan

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import net.bible.sharedcore.readingplan.DayEntry
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import kotlin.test.Test
import kotlin.test.assertTrue

/** The day list opens at the plan's current day and afterwards leaves the user's scrolling alone (#4344). */
class DailyReadingListScreenTest {
    private fun days(current: Int, count: Int = 365) =
        (1..count).map { DayEntry(it, "Day $it", "Readings $it", isCurrent = it == current) }

    /** What the screen is given; [shown] false = the destination is covered by another (its composition disposed). */
    private class State(initial: List<DayEntry>) {
        var days by mutableStateOf(initial)
        var shown by mutableStateOf(true)
    }

    private fun run(initial: List<DayEntry>, body: ComposeUiTest.(State) -> Unit) = runComposeUiTest {
        val state = State(initial)
        setContent {
            CompositionLocalProvider(LocalStrings provides iosStrings("en")) {
                val holder = rememberSaveableStateHolder()
                Box(Modifier.height(600.dp)) {
                    if (state.shown) holder.SaveableStateProvider("list") {
                        DailyReadingListScreen("Plan", state.days, null, {}, {}, {})
                    }
                }
            }
        }
        body(state)
    }

    private fun ComposeUiTest.scrollTo(index: Int) {
        onNode(hasScrollToIndexAction()).performScrollToIndex(index)
        waitForIdle()
    }

    /** Leaves the destination and comes back, bringing [loaded] as the rows (the controller reloads from empty). */
    private fun ComposeUiTest.reenter(state: State, loaded: List<DayEntry>) {
        state.shown = false
        waitForIdle()
        state.days = emptyList()
        state.shown = true
        waitForIdle()
        state.days = loaded
        waitForIdle()
    }

    @Test fun rowsLoadedAfterTheFirstFrameOpenAtTheCurrentDayWithContextAbove() = run(emptyList()) { state ->
        state.days = days(200)
        waitForIdle()
        onNodeWithText("Day 200").assertIsDisplayed().assertIsSelected()
        onNodeWithText("Day 199").assertIsDisplayed()
        onNodeWithText("Day 196").assertDoesNotExist()
    }

    /** Ten readings a day at 200 % font in a landscape phone: the context above must not push the day off screen. */
    @Test fun aLargeFontInAShortViewportStillShowsTheCurrentDay() = runComposeUiTest {
        val readings = (1..10).joinToString("; ") { "Deuteronomy $it" }
        setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(
                LocalStrings provides iosStrings("en"),
                LocalDensity provides Density(density, fontScale = 2f),
            ) {
                Box(Modifier.size(640.dp, 320.dp)) {
                    DailyReadingListScreen("Plan", days(200).map { it.copy(secondary = readings) }, null, {}, {}, {})
                }
            }
        }
        waitForIdle()
        val list = onNode(hasScrollToIndexAction()).getUnclippedBoundsInRoot()
        val current = onNodeWithText("Day 200").getUnclippedBoundsInRoot()
        val contextAbove = current.top - list.top
        assertTrue(contextAbove >= 0.dp && contextAbove <= 97.dp, "current day starts $contextAbove below the list top")
    }

    @Test fun firstDay() = run(days(1)) {
        onNodeWithText("Day 1").assertIsDisplayed().assertIsSelected()
    }

    @Test fun lastDay() = run(days(365)) {
        onNodeWithText("Day 365").assertIsDisplayed().assertIsSelected()
    }

    @Test fun reloadAfterTheUserScrolledKeepsTheUsersPosition() = run(days(200)) { state ->
        scrollTo(20)
        state.days = days(200)
        waitForIdle()
        onNodeWithText("Day 21").assertIsDisplayed()
        state.days = days(201)
        waitForIdle()
        onNodeWithText("Day 21").assertIsDisplayed()
    }

    @Test fun comingBackWithTheSameCurrentDayKeepsTheUsersPosition() = run(days(200)) { state ->
        scrollTo(20)
        reenter(state, days(200))
        onNodeWithText("Day 21").assertIsDisplayed()
    }

    /** Plan switched while the list was stacked: the same day number of another plan is another position. */
    @Test fun comingBackWithAnotherPlanOnTheSameDayShowsItsCurrentDay() = run(days(200)) { state ->
        scrollTo(20)
        reenter(state, days(200).map { it.copy(planCode = "other") })
        onNodeWithText("Day 200").assertIsDisplayed().assertIsSelected()
    }

    @Test fun comingBackWithANewCurrentDayShowsIt() = run(days(200)) { state ->
        scrollTo(20)
        reenter(state, days(201))
        onNodeWithText("Day 201").assertIsDisplayed().assertIsSelected()
    }
}
