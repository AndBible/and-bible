package net.bible.sharedui.navigation

import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import kotlin.test.Test
import kotlin.test.assertEquals

/** #4408: the line above the download list that names the repositories which could not be loaded. */
@OptIn(ExperimentalTestApi::class)
class FailedRepositoriesLineTest {
    private val strings = iosStrings("en")

    @Test fun namesTheRepositoriesAndRetries() = runComposeUiTest {
        var retries = 0
        setContent {
            CompositionLocalProvider(LocalStrings provides strings) {
                FailedRepositoriesLine(listOf("CrossWire", "Lockman (CrossWire)"), retryEnabled = true) { retries++ }
            }
        }
        onNodeWithText("Could not load: CrossWire, Lockman (CrossWire).").assertIsDisplayed()
        onNodeWithText(strings.tryAgain).performClick()
        assertEquals(1, retries)
    }

    @Test fun retryIsDisabledWhileALoadRuns() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalStrings provides strings) {
                FailedRepositoriesLine(listOf("CrossWire"), retryEnabled = false) {}
            }
        }
        onNodeWithText(strings.tryAgain).assertIsNotEnabled()
    }

    /** Every repository failing is a text of several lines: it and the action must both stay on the screen. */
    @Test fun aLongListOnANarrowPhoneShowsTextAndAction() = runComposeUiTest {
        val names = listOf(
            "AndBible", "AndBible Beta", "AndBible Extra", "CrossWire", "Crosswire Beta", "IBT",
            "Lockman (CrossWire)", "STEP Bible (Tyndale)", "Wycliffe (CrossWire)", "eBible",
        )
        setContent {
            CompositionLocalProvider(LocalStrings provides strings) {
                Box(Modifier.width(320.dp)) { FailedRepositoriesLine(names, retryEnabled = true) {} }
            }
        }
        onNodeWithText("Could not load: ${names.joinToString(", ")}.").assertIsDisplayed()
        onNodeWithText(strings.tryAgain).assertIsDisplayed()
    }
}
