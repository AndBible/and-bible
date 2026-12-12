package net.bible.android.view.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import net.bible.android.TEST_SDK
import net.bible.sharedcore.search.BibleOption
import net.bible.sharedui.ProvideAppLocals
import net.bible.sharedui.search.BibleResultsActions
import net.bible.sharedui.search.SearchSheetContent
import net.bible.sharedui.theme.AbTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** #4303: with many translations selected the header must keep Close, the menu and the count on screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [TEST_SDK], application = android.app.Application::class)
class SearchSheetManyTranslationsTest {
    @get:Rule val compose = createComposeRule()

    private val abbreviations = listOf("KJV", "ESV", "NIV", "NASB", "BSB", "WEB", "ASV", "YLT", "NET", "CSB", "NLT", "RSV")

    @Test fun closeMenuAndCountStayVisibleWithManySelectedTranslations() {
        compose.setContent {
            ProvideAppLocals {
                AbTheme(disableAnimations = true) {
                    Box(Modifier.width(360.dp)) {
                        SearchSheetContent(
                            countLabel = "1234 verses", loading = false, error = null, empty = false,
                            listState = rememberLazyListState(), onDismissError = {}, onClose = {},
                            actionsTakeRemainingWidth = true,
                            actions = {
                                BibleResultsActions(
                                    candidates = abbreviations.map { BibleOption(it, it, false) },
                                    selectedIds = abbreviations,
                                    selectedAbbreviations = abbreviations,
                                    scriptureToggleVisible = true, scriptureShown = true,
                                    onToggleScripture = {}, onOpenInWindow = {}, onSelectTranslations = {},
                                )
                            },
                        ) {}
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Close").assertIsDisplayed()
        compose.onNodeWithContentDescription("Menu").assertIsDisplayed()
        compose.onNodeWithText("1234 verses").assertIsDisplayed()
        val close = compose.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
        assertTrue("Close must end within 360dp, was ${close.right}", close.right <= 360.dp)
        val menu = compose.onNodeWithContentDescription("Menu").getUnclippedBoundsInRoot()
        assertTrue("Menu must end within 360dp, was ${menu.right}", menu.right <= 360.dp)
            }
}
