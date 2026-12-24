package net.bible.sharedcore.reading

import kotlin.test.Test
import kotlin.test.assertEquals

class ToolbarButtonFitTest {
    private fun state(
        showBible: Boolean = true, showCommentary: Boolean = true, showStrongs: Boolean = true,
        searchable: Boolean = true, speakable: Boolean = true, speakStopped: Boolean = true,
    ) = ToolbarState("Gen 1", "ESV", false, showBible, showCommentary, showStrongs, 0, searchable, speakable, speakStopped)

    // density 2.0 → each button ≈ 106px; width 1000 → maxWidth 500 → maxButtons = 500/106 = 4
    @Test fun fitsUpToBudgetInOrder() {
        val r = fitToolbarButtons(state(), screenWidthPx = 1000, density = 2f, searchMoreRecent = true)
        assertEquals(listOf(ToolbarButton.BIBLE, ToolbarButton.COMMENTARY, ToolbarButton.STRONGS, ToolbarButton.SEARCH), r)
    }

    @Test fun searchSpeakOrderedByRecency() {
        // narrow: only 1 slot after none of bible/comm/strongs (all hidden)
        val s = state(showBible = false, showCommentary = false, showStrongs = false)
        val searchFirst = fitToolbarButtons(s, screenWidthPx = 520, density = 2f, searchMoreRecent = true)
        val speakFirst = fitToolbarButtons(s, screenWidthPx = 520, density = 2f, searchMoreRecent = false)
        assertEquals(listOf(ToolbarButton.SEARCH), searchFirst)   // 260 dp: (260 - 96 - 112) / 48 = 1
        assertEquals(listOf(ToolbarButton.SPEAK), speakFirst)
    }

    @Test fun capabilityGatingHidesButtons() {
        val s = state(showStrongs = false, speakable = false)
        val r = fitToolbarButtons(s, screenWidthPx = 100000, density = 2f, searchMoreRecent = true)
        assertEquals(listOf(ToolbarButton.BIBLE, ToolbarButton.COMMENTARY, ToolbarButton.SEARCH, ToolbarButton.WORKSPACE), r)
    }

    @Test fun speakRequiresStopped() {
        val s = state(showBible = false, showCommentary = false, showStrongs = false, searchable = false, speakStopped = false)
        val r = fitToolbarButtons(s, screenWidthPx = 100000, density = 2f, searchMoreRecent = false)
        assertEquals(listOf(ToolbarButton.WORKSPACE), r) // speak excluded (not stopped), search excluded (not searchable)
    }

    private val all = listOf(
        ToolbarButton.BIBLE, ToolbarButton.COMMENTARY, ToolbarButton.STRONGS,
        ToolbarButton.SEARCH, ToolbarButton.SPEAK, ToolbarButton.WORKSPACE,
    )

    private fun fit(widthDp: Int, density: Float = 1f) =
        fitToolbarButtons(state(), (widthDp * density).toInt(), density, searchMoreRecent = true)

    // #4346: menu (48) + overflow (48) + title (112) are reserved before any quick button.
    @Test fun titleKeepsItsMinimumBelow320() = assertEquals(all.take(2), fit(319))

    @Test fun at320OnlyTwoButtonsFit() {
        assertEquals(all.take(2), fit(320))
        assertEquals(all.take(2), fit(320, density = 2f))
    }

    @Test fun at360ThreeButtonsFit() {
        assertEquals(all.take(3), fit(360))
        assertEquals(all.take(3), fit(360, density = 2.625f))
    }

    // Wide screens stay limited by the half-width rule (53 dp per button): 500 * 0.5 / 53 = 4.
    @Test fun wideScreenIsStillCappedAtHalfTheWidth() {
        assertEquals(all.take(4), fit(500))
        assertEquals(all, fit(1280))
    }

    @Test fun noButtonsWhenEvenOneWouldSqueezeTheTitle() = assertEquals(emptyList(), fit(250))
}
