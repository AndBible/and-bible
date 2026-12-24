package net.bible.sharedui.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.runBlocking
import net.bible.sharedcore.settings.BackgroundImageOption
import net.bible.sharedcore.settings.ColorField
import net.bible.sharedcore.settings.ColorSettingsUiState
import net.bible.sharedcore.settings.ColorsSnapshot
import net.bible.sharedcore.settings.InheritedFrom
import net.bible.sharedcore.settings.SettingsEditorPage
import net.bible.sharedui.components.LocalVolumeScrollRegistry
import net.bible.sharedui.components.VolumeScrollRegistry
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ColorSettingsEditorSheetScrollTest {
    private val colors = ColorSettingsLabels.forTest()
    private val chooser = BackgroundImageChooserLabels.forTest()
    private val state = ColorSettingsUiState(
        colors = ColorsSnapshot(
            title = "Colors",
            dayTextColor = 0xff000000.toInt(), dayBackground = -1, dayNoise = 0,
            nightTextColor = -1, nightBackground = 0xff000000.toInt(), nightNoise = 20,
            workspaceColor = 0, workspaceColorVisible = false,
            dayBackgroundImageInitials = null, dayBackgroundImageName = "None", dayBackgroundImageOpacity = 100,
            nightBackgroundImageInitials = null, nightBackgroundImageName = "None", nightBackgroundImageOpacity = 100,
            inheritedFrom = InheritedFrom.NONE,
        ),
        backgroundOptions = listOf(
            BackgroundImageOption("hills", "Hills", "hills"),
            BackgroundImageOption("sky", "Sky", "sky"),
        ),
    )

    @Test
    fun fittedBackgroundImageGridLetsBodySwipeDismissThePage() = runSkikoComposeUiTest(
        size = Size(320f, 1100f), density = Density(1f),
    ) {
        val pages = showSheet(listOf(SettingsEditorPage.Colors, SettingsEditorPage.BackgroundImage(night = false)))
        onNodeWithText("Sky").assertIsDisplayed()
        onNodeWithText(chooser.none).performTouchInput { swipeDown(endY = bottom + 260f, durationMillis = 150) }
        runOnIdle { assertEquals(listOf(SettingsEditorPage.Colors), pages()) }
        onNodeWithText("Sky").assertDoesNotExist()
        onNodeWithText(colors.dayMode).assertIsDisplayed()
    }

    @Test
    fun tappingTheScrimReturnsFromTheColorPickerToColorsThenClosesAtTheRoot() = runSkikoComposeUiTest(
        size = Size(400f, 1100f), density = Density(1f),
    ) {
        val pickerTitle = iosStrings("en").colorPickerTitle
        // Leave animations enabled here; the swipe test exercises the instant-motion path.
        val pages = showSheet(
            listOf(SettingsEditorPage.Colors, SettingsEditorPage.ColorPick(ColorField.WORKSPACE)),
            disableAnimations = false,
        )
        onNodeWithText(pickerTitle).assertIsDisplayed()
        tapScrim()
        runOnIdle { assertEquals(listOf(SettingsEditorPage.Colors), pages()) }
        onNodeWithText(colors.dayMode).assertIsDisplayed()
        onNodeWithText(pickerTitle).assertDoesNotExist()

        tapScrim()
        runOnIdle { assertTrue(pages().isEmpty()) }
        onNodeWithText(colors.dayMode).assertDoesNotExist()
        onNodeWithContentDescription("Close sheet").assertDoesNotExist()
    }

    @Test
    fun fittedColorsOnATallWindowLetBodySwipeDismissTheSheet() = runSkikoComposeUiTest(
        size = Size(400f, 2100f), density = Density(1f),
    ) {
        showSheet(listOf(SettingsEditorPage.Colors))
        onNodeWithText(colors.dayMode).performTouchInput { swipeDown(endY = bottom + 630f, durationMillis = 180) }
        onNodeWithText(state.colors.title).assertDoesNotExist()
    }

    @Test
    fun shortColorsSheetRetainsVolumePageScrolling() = runSkikoComposeUiTest(
        size = Size(400f, 600f), density = Density(1f),
    ) {
        val registry = VolumeScrollRegistry()
        showSheet(listOf(SettingsEditorPage.Colors), registry)
        onNodeWithText(colors.dayMode).assertIsDisplayed()
        val scroll = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .fetchSemanticsNode()
        val viewport = scroll.boundsInRoot.height
        val range = scroll.config[SemanticsProperties.VerticalScrollAxisRange]
        val before = runOnIdle {
            assertTrue(viewport > 0 && range.maxValue() - range.value() > viewport,
                "the fixture must have room to page down without hitting the end")
            range.value()
        }
        runBlocking { assertTrue(registry.scrollPage(down = true)) }
        val distance = runOnIdle { range.value() - before }
        assertTrue(distance in (viewport * 0.8f)..(viewport * 0.95f),
            "one volume page moved $distance px in a $viewport px viewport")
        onNodeWithText(colors.dayMode).assertIsNotDisplayed()
    }

    private fun SkikoComposeUiTest.showSheet(
        initialPages: List<SettingsEditorPage>,
        registry: VolumeScrollRegistry? = null,
        disableAnimations: Boolean = true,
    ): () -> List<SettingsEditorPage> {
        var pages by mutableStateOf(initialPages)
        setContent {
            CompositionLocalProvider(LocalStrings provides iosStrings("en"), LocalVolumeScrollRegistry provides registry) {
                AbTheme(darkTheme = false, disableAnimations = disableAnimations) {
                    ColorSettingsEditorSheet(
                        pages = pages, state = state, labels = colors, chooserLabels = chooser,
                        thumbnailFor = { null }, importVisible = true,
                        onColorChange = { _, _ -> }, onWorkspaceColorChange = {}, onWorkspaceColorReset = {},
                        onNoiseChange = { _, _ -> }, onOpacityChange = { _, _ -> },
                        onSelectBackgroundImage = { _, _ -> }, onImportBackgroundImage = {},
                        onRequestDeleteBackgroundImage = {}, onConfirmDeleteBackgroundImage = {}, onDismissDeleteConfirm = {},
                        onReset = {}, resetConfirmMessage = "Reset colors?", confirmLabel = "Reset", cancelLabel = "Cancel",
                        onPush = { pages = pages + it }, onPop = { pages = pages.dropLast(1) }, onClose = { pages = emptyList() },
                    )
                }
            }
        }
        waitForIdle()
        return { pages }
    }

    private fun SkikoComposeUiTest.tapScrim() {
        onNodeWithContentDescription("Close sheet").performTouchInput { click(Offset(10f, 10f)) }
    }
}
