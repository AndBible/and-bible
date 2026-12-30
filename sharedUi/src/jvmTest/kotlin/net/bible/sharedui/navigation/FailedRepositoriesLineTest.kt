package net.bible.sharedui.navigation

import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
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
import kotlin.test.assertTrue

/** #4408: the line above the download list that names the repositories which could not be updated. */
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
        onNodeWithText("Could not update: CrossWire, Lockman (CrossWire).").assertIsDisplayed()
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
        onNodeWithText("Could not update: ${names.joinToString(", ")}.").assertIsDisplayed()
        onNodeWithText(strings.tryAgain).assertIsDisplayed()
    }

    @Test fun screenReadersAnnounceTheText() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalStrings provides strings) {
                FailedRepositoriesLine(listOf("CrossWire"), retryEnabled = true) {}
            }
        }
        onNodeWithText("Could not update: CrossWire.")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    /** Beside the text when both fit, otherwise below it; at the right edge either way. */
    @Test fun theActionIsAtTheEndEdgeBesideOrBelowTheText() = runComposeUiTest {
        var width by mutableStateOf(900.dp)
        setContent {
            CompositionLocalProvider(LocalStrings provides strings) {
                Box(Modifier.width(width).testTag("line")) {
                    FailedRepositoriesLine(listOf("CrossWire", "Lockman (CrossWire)"), retryEnabled = true) {}
                }
            }
        }
        for ((lineWidth, below) in listOf(900.dp to false, 320.dp to true)) {
            width = lineWidth
            waitForIdle()
            val line = onNodeWithTag("line").getBoundsInRoot()
            val text = onNodeWithText("Could not update: CrossWire, Lockman (CrossWire).").getBoundsInRoot()
            val action = onNodeWithText(strings.tryAgain).getBoundsInRoot()
            assertEquals(8f, (line.right - action.right).value, 1f, "width $lineWidth")
            assertEquals(below, action.top >= text.bottom, "width $lineWidth: $text / $action")
            assertTrue(text.left >= 40.dp, "the icon is at the left of the text: $text")
        }
    }
}
