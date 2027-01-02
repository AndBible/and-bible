package net.bible.sharedui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font

/**
 * The font of the tests that assert on measured text: Latin subsets of Noto Sans in `test-fonts/` (licence beside them).
 * The default font is the machine's `sans-serif`, whose widths and heights differ from machine to machine (#4475).
 * A script outside the subsets still comes from the machine's fonts.
 */
private val TestFontFamily = FontFamily(
    listOf("Regular" to FontWeight.Normal, "Medium" to FontWeight.Medium, "Bold" to FontWeight.Bold)
        .map { (name, weight) -> Font("test-fonts/NotoSans-$name.ttf", weight) },
)

/** Every Material text style of [content] in [TestFontFamily]. Use inside [AbTheme]. */
@Composable
fun WithTestFont(content: @Composable () -> Unit) {
    val base = MaterialTheme.typography
    val typography = remember(base) {
        fun TextStyle.test() = copy(fontFamily = TestFontFamily)
        Typography(
            base.displayLarge.test(), base.displayMedium.test(), base.displaySmall.test(),
            base.headlineLarge.test(), base.headlineMedium.test(), base.headlineSmall.test(),
            base.titleLarge.test(), base.titleMedium.test(), base.titleSmall.test(),
            base.bodyLarge.test(), base.bodyMedium.test(), base.bodySmall.test(),
            base.labelLarge.test(), base.labelMedium.test(), base.labelSmall.test(),
        )
    }
    MaterialTheme(colorScheme = MaterialTheme.colorScheme, typography = typography, content = content)
}
