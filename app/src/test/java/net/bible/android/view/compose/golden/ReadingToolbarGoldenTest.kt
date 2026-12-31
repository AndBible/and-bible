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

package net.bible.android.view.compose.golden

import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeFontScaleOption
import net.bible.android.TEST_SDK
import net.bible.sharedcore.reading.ToolbarState
import net.bible.sharedui.reading.ReadingToolbar
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [TEST_SDK], application = android.app.Application::class)
class ReadingToolbarGoldenTest {

    // The icons and the no-op callbacks now live in ReadingToolbarGoldenFixtures.kt in this same
    // package, shared with ReadingToolbarSearchGoldenTest. Same values, so these goldens are
    // unchanged.

    // Requests only Bible + Search + Workspace (3 quick buttons): on a wide (land) render every requested
    // button is visible with room to spare. At the default 320dp only two fit (#4346).
    private val fullState = ToolbarState(
        pageTitle = "Genesis 1:1-3",
        documentTitle = "King James Version (KJV)",
        syncRunning = false,
        showBible = true,
        showCommentary = false,
        showStrongs = false,
        strongsMode = 1,
        searchable = true,
        speakable = false,
        speakStopped = true,
    )

    // Requests all 6 possible quick buttons (Bible/Commentary/Strongs/Search/Speak/Workspace).
    // At the default (narrow, portrait) 320dp viewport only two fit beside the title's reserved width
    // (#4346), so the row shows Bible + Commentary + the always-present overflow button.
    private val narrowState = ToolbarState(
        pageTitle = "Genesis 1:1-3, a longer page title to exercise ellipsis",
        documentTitle = "King James Version (KJV)",
        syncRunning = false,
        showBible = true,
        showCommentary = true,
        showStrongs = true,
        strongsMode = 1,
        searchable = true,
        speakable = true,
        speakStopped = true,
    )

    // Requests only Bible + Strongs + Search (3 quick buttons, comfortably fits) with
    // strongsMode=0 ("Strong's numbers off") — exercises QuickToolbarButton's
    // `alpha = if (state.strongsMode == 0) 0.5f else 1f` dimmed-icon branch, which `fullState`
    // (strongsMode=1, showStrongs=false) and `narrowState` (strongsMode=1) never hit.
    private val dimmedStrongsState = ToolbarState(
        pageTitle = "Genesis 1:1-3",
        documentTitle = "King James Version (KJV)",
        syncRunning = false,
        showBible = true,
        showCommentary = false,
        showStrongs = true,
        strongsMode = 0,
        searchable = true,
        speakable = false,
        speakStopped = true,
    )

    // A workspace colour the user actually chose. The toolbar no longer reads it from ToolbarState: it takes
    // primaryContainer/onPrimaryContainer from the AbTheme, which production seeds with the workspace colour
    // (currentWorkspaceThemeSeedArgb). So these cases seed the harness's AbTheme: tonal-spot in light and
    // dark; BW greyscales the stock scheme and mono/eink stay ink on paper (seed ignored there).
    private val workspaceColorSeed = 0xFF1B5E20.toInt()

    // #4200: Finnish title that overflows the default portrait width, so the toolbar shows the short
    // book name; `shortTitle_fits` renders the same state wide, where the full title is kept.
    private val shortTitleState = fullState.copy(
        pageTitle = "2. Mooseksen kirja 1:2", pageTitleShort = "2Moos 1:2",
    )

    private fun screen(state: ToolbarState): @Composable () -> Unit = {
        ReadingToolbar(state = state, icons = goldenToolbarIcons(), callbacks = goldenToolbarCallbacks())
    }

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "land")
    fun full() = captureMatrix("ReadingToolbar", "full", content = screen(fullState))

    @Test
    fun narrow() = captureGolden("ReadingToolbar", "narrow", EDGE_MODE, content = screen(narrowState))

    // Default (narrow, portrait) viewport — proves the sync indicator is visible even in the
    // common-case squeezed title column. Fixed in ReadingToolbar.kt: the document-title Text now
    // carries `Modifier.weight(1f, fill = false)` inside the title Row, so it yields width to the
    // non-weighted trailing SyncIndicator instead of claiming the whole column (a Row measures
    // non-weighted children first and reserves their size before dividing the remainder among
    // weighted ones). Previously this case was re-recorded with `land` qualifiers to paper over the
    // squeeze rather than fix it — see fix wave 2.
    @Test
    fun syncing() = captureGolden("ReadingToolbar", "syncing", EDGE_MODE, content = screen(fullState.copy(syncRunning = true)))

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "land")
    fun dimmed_strongs() = captureGolden("ReadingToolbar", "dimmed_strongs", EDGE_MODE, content = screen(dimmedStrongsState))

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "ar")
    fun narrow_rtl() = captureRtl("ReadingToolbar", "narrow", content = screen(narrowState))

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "land")
    fun workspace_color() = captureMatrix("ReadingToolbar", "workspace_color", seedArgb = workspaceColorSeed, content = screen(fullState))

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "land")
    fun full_mono() {
        MONO_MODES.forEach { mode -> captureGolden("ReadingToolbar", "full", mode, content = screen(fullState)) }
    }

    @Test
    fun narrow_mono() {
        MONO_MODES.forEach { mode -> captureGolden("ReadingToolbar", "narrow", mode, content = screen(narrowState)) }
    }

    @Test
    fun syncing_mono() {
        MONO_MODES.forEach { mode -> captureGolden("ReadingToolbar", "syncing", mode, content = screen(fullState.copy(syncRunning = true))) }
    }

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "land")
    fun dimmed_strongs_mono() {
        MONO_MODES.forEach { mode -> captureGolden("ReadingToolbar", "dimmed_strongs", mode, content = screen(dimmedStrongsState)) }
    }

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "land")
    fun workspace_color_mono() {
        MONO_MODES.forEach { mode -> captureGolden("ReadingToolbar", "workspace_color", mode, seedArgb = workspaceColorSeed, content = screen(fullState)) }
    }

    // #4369: both title rows stay whole in the fixed-height bar at large system fonts.
    @OptIn(ExperimentalRoborazziApi::class)
    private fun largeFont(state: String, scale: Float, mode: GoldenMode) = captureGolden(
        "ReadingToolbar", state, mode, heightDp = 56,
        captureOptions = listOf(RoborazziComposeFontScaleOption(scale)), content = screen(fullState),
    )

    @Test
    fun largeFont16() = largeFont("font16", 1.6f, EDGE_MODE)

    @Test
    fun largeFont20() = largeFont("font20", 2f, EDGE_MODE)

    @Test
    fun largeFont20_dark() = largeFont("font20", 2f, GoldenMode.DARK)

    @Test
    fun largeFont20_mono() = MONO_MODES.forEach { mode -> largeFont("font20", 2f, mode) }

    // Scripts whose marks reach far above and below the line: stacked Burmese consonants and vowel signs, and
    // Urdu and Arabic with vowel marks. Naskh glyphs: the test runtime has no Nastaliq font.
    @Test
    fun largeFont20_burmese() = tallScript("font20_my", "ကမ္ဘာဦးကျမ်း ၁:၁", "မြန်မာ ကျမ်းစာ ကြို့ဣန္ဒြေ")

    @Test
    fun largeFont20_urdu() = tallScript("font20_ur", "پیدائش ۱:۱", "کِتابِ مُقدّس اُردُو")

    @Test
    fun largeFont20_arabic() = tallScript("font20_ar", "اَلتَّكْوِينُ ١:١", "ٱلْكِتَابُ ٱلْمُقَدَّسُ إِلَىٰ")

    @OptIn(ExperimentalRoborazziApi::class)
    private fun tallScript(state: String, page: String, document: String) = captureGolden(
        "ReadingToolbar", state, EDGE_MODE, heightDp = 56,
        captureOptions = listOf(RoborazziComposeFontScaleOption(2f)),
        content = screen(narrowState.copy(pageTitle = page, documentTitle = document)),
    )

    @Test
    fun shortTitle() = captureGolden("ReadingToolbar", "shortTitle", EDGE_MODE, content = screen(shortTitleState))

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "land")
    fun shortTitle_fits() = captureGolden("ReadingToolbar", "shortTitle_fits", EDGE_MODE, content = screen(shortTitleState))

    // The feature working: at 360dp the full title overflows but the short one fits whole.
    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "w360dp-h640dp")
    fun shortTitle_fallback360() = captureGolden("ReadingToolbar", "shortTitle_fallback360", EDGE_MODE, content = screen(shortTitleState))

    @Test
    fun shortTitle_mono() {
        MONO_MODES.forEach { mode -> captureGolden("ReadingToolbar", "shortTitle", mode, content = screen(shortTitleState)) }
    }
}
