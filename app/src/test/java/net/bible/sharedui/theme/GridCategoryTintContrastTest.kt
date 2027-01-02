package net.bible.sharedui.theme

import androidx.compose.ui.graphics.toArgb
import net.bible.service.common.DisplayColorMode
import net.bible.sharedcore.theme.blendArgb
import net.bible.sharedcore.theme.categoryChipArgb
import net.bible.sharedcore.theme.contrastRatio
import net.bible.sharedcore.theme.hexOf
import net.bible.sharedcore.theme.hsvToArgb
import net.bible.sharedcore.theme.relativeLuminance
import net.bible.sharedcore.theme.luminanceMatchedArgb
import net.bible.sharedui.navigation.onCategoryChip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The names in the "Choose passage" grid stay readable on every category colour (`categoryChipArgb`), in the soft default
 * look and with "High contrast". Both depend on the scheme, which is derived from the workspace colour, so no fixed
 * fixture covers them: this measures real schemes over the hue and saturation wheel.
 *
 * Two floors: WCAG AA for normal-size text (4.5:1; the grid's labels are small `labelMedium`), and what the cells had
 * before #4470: for a strong colour the scheme's own `surfaceVariant`/`onSurfaceVariant` contrast, for a soft one the
 * contrast on the classic tint of the same category.
 */
private const val AA_NORMAL = 4.5

/** The categories plus the OTHER fallback that deuterocanonical books land on. */
private val GROUPS = (0..9).toList() + listOf(-1)

/** The classic palette, which the soft look blended half-way into the surface for every category before #4470. */
private val CLASSIC = listOf(0xCCCCFE, 0xFECC9B, 0x99FF99, 0xFF99FF, 0xFFFECD, 0xFF9703, 0x0099FF, 0xFFFF31, 0x67CC66, 0xFE33FF)

private fun classicTint(surfaceVariant: Int, group: Int): Int {
    val base = 0xFF000000.toInt() or CLASSIC.getOrElse(group) { 0x0099FF }
    return blendArgb(surfaceVariant, luminanceMatchedArgb(base, relativeLuminance(surfaceVariant)), 0.5f)
}

private fun assertAllCategoriesReadable(
    what: String, seed: Int?, dark: Boolean, mode: DisplayColorMode,
) {
    for (exact in listOf(false, true)) for (highContrast in listOf(false, true)) {
        val scheme = abColorScheme(seed, dark, mode, exactWorkspaceColor = exact)
        val surfaceVariant = scheme.surfaceVariant.toArgb()
        val text = scheme.onCategoryChip(mode, highContrast).toArgb()
        for (group in GROUPS) {
            val before = if (highContrast || mode.isGreyBase) surfaceVariant else classicTint(surfaceVariant, group)
            val floor = maxOf(AA_NORMAL, contrastRatio(scheme.onSurfaceVariant.toArgb(), before))
            val chip = categoryChipArgb(surfaceVariant, group, mode, highContrast)
            val ratio = contrastRatio(text, chip)
            assertTrue(
                "$what${if (exact) " (exact)" else ""}${if (highContrast) " high contrast" else ""}, category $group: " +
                    "text #${hexOf(text)} on chip #${hexOf(chip)} is only $ratio:1, under $floor:1",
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

    /** #4470 tuned only the groups that were too close to a neighbour. */
    @Test
    fun `the soft look keeps the classic tint of every other category`() {
        for (dark in listOf(false, true)) for (seed in listOf(null, 0xFFFF0000.toInt(), 0xFF336699.toInt())) {
            val surfaceVariant = abColorScheme(seed, dark, DisplayColorMode.NORMAL).surfaceVariant.toArgb()
            val tuned = if (dark) setOf(1, 5, 8) else setOf(4, 5)
            for (group in GROUPS - tuned) assertEquals("dark=$dark, category $group",
                hexOf(classicTint(surfaceVariant, group)), hexOf(categoryChipArgb(surfaceVariant, group, DisplayColorMode.NORMAL)))
        }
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
