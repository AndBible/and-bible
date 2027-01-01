package net.bible.sharedui.theme

import androidx.compose.ui.graphics.toArgb
import net.bible.service.common.DisplayColorMode
import net.bible.sharedcore.theme.categoryChipArgb
import net.bible.sharedcore.theme.contrastRatio
import net.bible.sharedcore.theme.hexOf
import net.bible.sharedcore.theme.hsvToArgb
import net.bible.sharedui.navigation.onCategoryChip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The names in the "Choose passage" grid stay readable on every category colour (`categoryChipArgb`). The colours are
 * fixed, but the text colour comes from the scheme, which depends on the workspace colour, so no single fixture covers
 * it: this sweeps the default scheme and real seeded schemes over the hue/saturation wheel.
 *
 * Two floors: WCAG AA for normal-size text (4.5:1; the grid's labels are small `labelMedium`), and the contrast that the
 * scheme's own `surfaceVariant`/`onSurfaceVariant` pair gives, which is what the cells had before #4470.
 */
private const val AA_NORMAL = 4.5

/** The categories plus the OTHER fallback that deuterocanonical books land on. */
private val GROUPS = (0..9).toList() + listOf(-1)

private fun assertAllCategoriesReadable(
    what: String, seed: Int?, dark: Boolean, mode: DisplayColorMode,
) {
    for (exact in listOf(false, true)) {
        val scheme = abColorScheme(seed, dark, mode, exactWorkspaceColor = exact)
        val surfaceVariant = scheme.surfaceVariant.toArgb()
        val text = scheme.onCategoryChip(mode).toArgb()
        val floor = maxOf(AA_NORMAL, contrastRatio(scheme.onSurfaceVariant.toArgb(), surfaceVariant))
        for (group in GROUPS) {
            val chip = categoryChipArgb(surfaceVariant, group, mode)
            val ratio = contrastRatio(text, chip)
            assertTrue(
                "$what${if (exact) " (exact)" else ""}, category $group: text #${hexOf(text)} on chip #${hexOf(chip)} " +
                    "is only ${(ratio * 100).toInt() / 100.0}:1, under ${(floor * 100).toInt() / 100.0}:1",
                ratio >= floor,
            )
        }
    }
}

class GridCategoryTintContrastTest {
    @Test
    fun `the default (#444444) light and dark schemes keep every category readable`() {
        assertAllCategoriesReadable("default light", null, dark = false, DisplayColorMode.NORMAL)
        assertAllCategoriesReadable("default dark", null, dark = true, DisplayColorMode.NORMAL)
    }

    /**
     * The case a fixed fixture cannot cover: a user-chosen workspace colour reshapes the whole
     * scheme, `surfaceVariant` included. Sweeping the wheel at two saturations and two values is not
     * exhaustive over 2^24 seeds, but it is 192 real MaterialKolor schemes rather than an assumption,
     * and `surfaceVariant` is a low-chroma neutral role so it moves little across seeds.
     */
    @Test
    fun `a seeded scheme keeps every category readable, across the hue wheel`() {
        for (hue in 0 until 360 step 15) {
            for (sat in listOf(0.4f, 1.0f)) {
                for (value in listOf(0.5f, 1.0f)) {
                    val seed = hsvToArgb(hue.toFloat(), sat, value)
                    for (dark in listOf(false, true)) {
                        assertAllCategoriesReadable(
                            "seed #${hexOf(seed)} ${if (dark) "dark" else "light"}",
                            seed, dark, DisplayColorMode.NORMAL,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `achromatic seeds keep every category readable under the fixed palette`() {
        for (seed in listOf(0xFF000000.toInt(), 0xFF444444.toInt(), 0xFFAAAAAA.toInt(), 0xFFFFFFFF.toInt()))
            for (dark in listOf(false, true))
                assertAllCategoriesReadable("seed #${hexOf(seed)} ${if (dark) "dark" else "light"}", seed, dark, DisplayColorMode.NORMAL)
    }

    @Test
    fun `COLOR_EINK keeps every category readable`() {
        assertAllCategoriesReadable("COLOR_EINK light", 0xFFFF8000.toInt(), false, DisplayColorMode.COLOR_EINK)
        assertAllCategoriesReadable("COLOR_EINK dark", 0xFFFF8000.toInt(), true, DisplayColorMode.COLOR_EINK)
    }

    /** AndBible's monochrome doctrine: no category colour, not even as a shade of grey. */
    @Test
    fun `BW leaves the chip at the plain surface`() {
        for (dark in listOf(false, true)) {
            val surfaceVariant = abColorScheme(null, dark, DisplayColorMode.BW).surfaceVariant.toArgb()
            for (group in GROUPS) assertEquals(hexOf(surfaceVariant), hexOf(categoryChipArgb(surfaceVariant, group, DisplayColorMode.BW)))
        }
    }
}
