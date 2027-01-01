package net.bible.android.view.compose

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import net.bible.android.activity.R
import net.bible.sharedui.ProvideAppLocals
import net.bible.sharedui.components.HostSystemBars
import net.bible.sharedui.components.LocalHostSystemBars
import net.bible.sharedui.components.LocalTopCutoutRects
import net.bible.sharedui.components.LocalWindowControls
import net.bible.sharedui.components.WindowControlsInsets
import net.bible.sharedui.reading.host.SearchSheetFrame
import net.bible.sharedui.search.SearchSheetContent
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The top edge and header of the full-screen search results (#4434): the list starts where the app's toolbar does, its
 * header stays clear of the iOS-on-Mac window buttons and of a camera hole. The bottom sheet is not affected.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SearchSheetFrameInsetTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val count = "12 results"
    private val band = 28
    private val macControls = WindowControlsInsets(top = band.toDouble(), left = 78.0, right = 0.0)
    private val hole = IntRect(10, 5, 40, 35)

    private fun mount(
        fullScreen: Boolean = true,
        statusVisible: Boolean? = null,
        navVisible: Boolean = true,
        controls: WindowControlsInsets? = null,
        cutouts: List<IntRect> = emptyList(),
        direction: LayoutDirection = LayoutDirection.Ltr,
    ) = compose.setContent {
        ProvideAppLocals {
            CompositionLocalProvider(
                LocalHostSystemBars provides statusVisible?.let { HostSystemBars(it, navVisible) },
                LocalWindowControls provides controls,
                LocalTopCutoutRects provides cutouts,
                LocalLayoutDirection provides direction,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    SearchSheetFrame(fullScreen, Modifier.fillMaxWidth().testTag("sheet")) {
                        SearchSheetContent(
                            countLabel = count, loading = false, error = null, empty = true,
                            listState = rememberLazyListState(), onDismissError = {}, onClose = {},
                            requestResultsFocus = false, coversScreen = fullScreen,
                        ) {}
                    }
                }
            }
        }
    }

    private fun dispatch(statusTop: Int, cutoutTop: Int) {
        val root: ViewGroup = compose.activity.findViewById(android.R.id.content)
        compose.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(
                root,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, statusTop, 0, 0))
                    .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(0, cutoutTop, 0, 0))
                    .build(),
            )
        }
        compose.waitForIdle()
    }

    private fun sheetTop() = compose.onNodeWithTag("sheet").fetchSemanticsNode().boundsInRoot.top
    private fun countBounds() = compose.onNodeWithText(count).fetchSemanticsNode().boundsInRoot
    private fun closeBounds() = compose.onNodeWithContentDescription(compose.activity.getString(R.string.close))
        .fetchSemanticsNode().boundsInRoot

    /** The close button's 40 dp sits inside its 48 dp touch target, which is as tall as the header. */
    private fun buttonInset() = 4 * compose.density.density

    private fun headerTop() = closeBounds().top - buttonInset()

    private fun bandPx() = with(compose.density) { band * density }

    private fun checkBelowWindowButtons(direction: LayoutDirection) {
        mount(controls = macControls, direction = direction)
        assertEquals("the sheet covers the toolbar to the window's edge", 0f, sheetTop(), 1f)
        assertEquals(bandPx(), headerTop(), 1f)
    }

    @Test fun theHeaderStartsBelowTheWindowButtons() = checkBelowWindowButtons(LayoutDirection.Ltr)

    @Test fun theHeaderStartsBelowTheWindowButtonsRightToLeft() = checkBelowWindowButtons(LayoutDirection.Rtl)

    @Test fun withTheStatusBarHiddenTheListCoversTheCutoutBandTheToolbarIsIn() {
        mount(statusVisible = false)
        dispatch(0, 60)
        assertEquals(0f, sheetTop(), 1f)
    }

    @Test fun backFromFullScreenReadingLeavesNoStripAboveTheList() {
        mount(statusVisible = false, navVisible = false)
        dispatch(0, 60)
        assertEquals(0f, sheetTop(), 1f)
    }

    // A guard: unchanged behaviour.
    @Test fun withTheStatusBarShownTheListStartsBelowTheLargerOfStatusBarAndCutout() {
        mount(statusVisible = true)
        dispatch(24, 60)
        assertEquals(60f, sheetTop(), 1f)
    }

    @Test fun aHoleOverTheStartOfTheHeaderIsClearedSideways() {
        mount(statusVisible = false, cutouts = listOf(hole))
        dispatch(0, 35)
        // The hole ends at 40 px; the header's own 8 dp edge padding follows it.
        assertEquals(hole.right + 8 * compose.density.density, countBounds().left, 1f)
    }

    @Test fun aHoleOverTheCloseButtonIsClearedSidewaysRightToLeft() {
        mount(statusVisible = false, cutouts = listOf(hole), direction = LayoutDirection.Rtl)
        dispatch(0, 35)
        assertEquals(hole.right + 8 * compose.density.density, closeBounds().left - buttonInset(), 1f)
    }

    // A guard: the bottom sheet is nowhere near the top, so nothing of this applies to it.
    @Test fun theBottomSheetIgnoresWindowButtonsAndHoles() {
        mount(fullScreen = false, statusVisible = false, controls = macControls, cutouts = listOf(hole))
        dispatch(0, 35)
        assertEquals(sheetTop(), headerTop(), 1f)
        assertEquals(8 * compose.density.density, countBounds().left, 1f)
    }
}
