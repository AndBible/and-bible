package net.bible.android.view.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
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
// w360dp: Robolectric's default screen is 320dp wide and would clamp the 360dp box.
@Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "w360dp-h640dp-mdpi")
class SearchSheetManyTranslationsTest {
    @get:Rule val compose = createComposeRule()

    private val abbreviations = listOf("KJV", "ESV", "NIV", "NASB", "BSB", "WEB", "ASV", "YLT", "NET", "CSB", "NLT", "RSV")

    private fun setSheet(widthDp: Int, selected: List<String>, fontScale: Float = 1f) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                ProvideAppLocals {
                    AbTheme(disableAnimations = true) {
                        Box(Modifier.width(widthDp.dp)) {
                            SearchSheetContent(
                                countLabel = "1234 verses", loading = false, error = null, empty = false,
                                listState = rememberLazyListState(), onDismissError = {}, onClose = {},
                                actionsTakeRemainingWidth = true,
                                actions = {
                                    BibleResultsActions(
                                        candidates = abbreviations.map { BibleOption(it, it, false) },
                                        selectedIds = selected,
                                        selectedAbbreviations = selected,
                                        scriptureToggleVisible = true, scriptureShown = true,
                                        onToggleScripture = {}, onOpenInWindow = {}, onSelectTranslations = {},
                                    )
                                },
                            ) {}
                        }
                    }
                }
            }
        }
    }

    private fun assertControlsOnScreen(widthDp: Int) {
        compose.onNodeWithContentDescription("Close").assertIsDisplayed()
        compose.onNodeWithContentDescription("Menu").assertIsDisplayed()
        compose.onNodeWithText("1234 verses").assertIsDisplayed()
        val close = compose.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
        assertTrue("Close must end within ${widthDp}dp, was ${close.right}", close.right <= widthDp.dp)
        val menu = compose.onNodeWithContentDescription("Menu").getUnclippedBoundsInRoot()
        assertTrue("Menu must end within ${widthDp}dp, was ${menu.right}", menu.right <= widthDp.dp)
    }

    @Test fun closeMenuAndCountStayVisibleWithManySelectedTranslations() {
        setSheet(360, abbreviations)
        assertControlsOnScreen(360)
    }

    /** At 360dp two translations fit whole: "KJV, ESV", not the shortened "KJV +1". */
    @Test fun twoTranslationsReadInFullAt360dp() {
        setSheet(360, listOf("KJV", "ESV"))
        compose.onNodeWithText("KJV, ESV").assertIsDisplayed()
        assertControlsOnScreen(360)
    }

    /** Largest system font scale: the header may shorten the chip but never pushes the controls out. */
    @Test fun controlsStayVisibleAtFontScale2() {
        setSheet(360, abbreviations, fontScale = 2f)
        assertControlsOnScreen(360)
    }
}
