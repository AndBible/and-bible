package net.bible.android.view.compose.golden

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import net.bible.android.TEST_SDK
import net.bible.sharedcore.settings.SettingsItem
import net.bible.sharedui.components.AbListChoiceContent
import net.bible.sharedui.components.AbMultiSelectContent
import net.bible.sharedui.components.AbTextInputContent
import net.bible.sharedui.strings.LocalStrings
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The three generic settings editor page bodies.
 *
 * Captured **directly**, never inside `SettingsEditorSheet`: forcing a `ModalBottomSheet` open in a
 * capture hangs Roborazzi (see `SearchSheetGoldenTest`), and it is the page body — not the sheet
 * chrome — that needs proving. The wrapping `Column` stands in for the sheet's own `Column`.
 *
 * [listChoiceLong_matrix] additionally wraps the list-choice body in the same
 * `Box(Modifier.heightIn(max = 400.dp))` ancestor `GenericSettingsEditorSheet` uses in production
 * (fix round 1 finding: a bound passed via `AbListChoiceContent`'s own `modifier` parameter lands
 * inside its `verticalScroll` and does not work — see that composable's KDoc). Honest scope of what
 * a static capture can and cannot prove here: it shows the `Box` clamps to 400.dp and that rows past
 * the clamp are not drawn (i.e. the bound is applied and nothing overflows the sheet) — it CANNOT
 * prove the list is actually scrollable to reach those clipped rows, since a screenshot has no
 * gesture. That half (does dragging the list reveal the rest) needs the on-device checklist.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [TEST_SDK], application = android.app.Application::class)
class SettingsEditorSheetGoldenTest {

    private val choices = listOf(
        net.bible.sharedui.strings.keyed.genericFontChoice("sans-serif"),
        net.bible.sharedui.strings.keyed.genericFontChoice("serif"),
        net.bible.sharedui.strings.keyed.genericFontChoice("monospace"),
    )

    @Test fun listChoice_matrix() =
        captureMatrix("SettingsEditorSheet", "listChoice") {
            Column {
                AbListChoiceContent(choices = choices, selectedValue = "serif", onSelect = {})
            }
        }

    private val strongsChoices = listOf(
        SettingsItem.Choice("hidden", "Hidden Links"),
        SettingsItem.Choice("links", "Links"),
        SettingsItem.Choice("text", "Text and Links"),
    )

    private val colorModeChoices = listOf(
        SettingsItem.Choice("normal", "Normal"),
        SettingsItem.Choice("bw", "Black & white"),
        SettingsItem.Choice("monochrome", "Monochrome"),
        SettingsItem.Choice("color_eink", "Color e-ink"),
    )

    @Test fun strongsChoices_matrix() = captureMatrix("SettingsEditorSheet", "strongsChoices") {
        Column { AbListChoiceContent(strongsChoices, "links", onSelect = {}) }
    }

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "ar")
    fun strongsChoices_rtl() = captureRtl("SettingsEditorSheet", "strongsChoices") {
        Column { AbListChoiceContent(strongsChoices, "links", onSelect = {}) }
    }

    /** The Greek Strong's numbering (#3576): the explanation of the setting is above the choices. */
    @Composable private fun GreekNumbering() = Column {
        AbListChoiceContent(
            choices = listOf(
                SettingsItem.Choice("AS_IN_BIBLE", LocalStrings.current.strongsGreekNumberingAsInBible),
                SettingsItem.Choice("DICTIONARY_FORM", LocalStrings.current.strongsGreekNumberingDictionaryForm),
                SettingsItem.Choice("BOTH", LocalStrings.current.strongsGreekNumberingBoth),
            ),
            selectedValue = "AS_IN_BIBLE",
            onSelect = {},
            explanation = LocalStrings.current.strongsGreekNumberingSummary,
        )
    }

    @Test fun greekNumbering_matrix() = captureMatrix("SettingsEditorSheet", "greekNumbering") { GreekNumbering() }

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "ar")
    fun greekNumbering_rtl() = captureRtl("SettingsEditorSheet", "greekNumbering") { GreekNumbering() }

    @Test fun colorModeChoices_matrix() = captureMatrix("SettingsEditorSheet", "colorModeChoices") {
        Column { AbListChoiceContent(colorModeChoices, "normal", onSelect = {}) }
    }

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "ar")
    fun colorModeChoices_rtl() = captureRtl("SettingsEditorSheet", "colorModeChoices") {
        Column { AbListChoiceContent(colorModeChoices, "normal", onSelect = {}) }
    }

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "ar")
    fun listChoice_rtl() =
        captureRtl("SettingsEditorSheet", "listChoice") {
            Column {
                AbListChoiceContent(choices = choices, selectedValue = "serif", onSelect = {})
            }
        }

    @Test fun textInput_matrix() =
        captureMatrix("SettingsEditorSheet", "textInput") {
            Column { AbTextInputContent(initial = "https://example.com", onValueChange = {}) }
        }

    /** #4155: the trusted link domains editor page: every trusted host checked, unchecking removes it. */
    @Test fun trustedLinkDomains_matrix() =
        captureMatrix("SettingsEditorSheet", "trustedLinkDomains") {
            Column {
                AbMultiSelectContent(
                    options = listOf(SettingsItem.Choice("andbible.org", "andbible.org"), SettingsItem.Choice("www.youtube.com", "www.youtube.com")),
                    selectedIds = listOf("andbible.org", "www.youtube.com"),
                    idOf = { it.value },
                    labelOf = { it.label },
                    onCheckedChange = {},
                    selectAllText = "Select all",
                    selectNoneText = "Select none",
                )
            }
        }

    @Test fun multiSelect_matrix() =
        captureMatrix("SettingsEditorSheet", "multiSelect") {
            Column {
                AbMultiSelectContent(
                    options = choices,
                    selectedIds = listOf("sans-serif", "monospace"),
                    idOf = { it.value },
                    labelOf = { it.label },
                    onCheckedChange = {},
                    selectAllText = "Select all",
                    selectNoneText = "Select none",
                )
            }
        }

    // A realistic long list (e.g. font families) at the SAME Box-wrapped composition
    // GenericSettingsEditorSheet renders in production -- see the class kdoc for what this test
    // proves and what it does not.
    private val longChoices = (1..20).map { SettingsItem.Choice("font$it", "Font family $it") }

    @Test fun listChoiceLong_matrix() =
        captureMatrix("SettingsEditorSheet", "listChoiceLong") {
            Column {
                Box(modifier = Modifier.heightIn(max = 400.dp)) {
                    AbListChoiceContent(choices = longChoices, selectedValue = "font1", onSelect = {})
                }
            }
        }
}
