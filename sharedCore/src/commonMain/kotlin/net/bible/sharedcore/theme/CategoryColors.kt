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

package net.bible.sharedcore.theme

import net.bible.service.common.DisplayColorMode

/**
 * How the default look of the "Choose passage" grid colours one book category: the theme's surface, blended [fraction] of
 * the way towards the hue of [base].
 *
 * [base] is first shaded to the surface's own luminance. That keeps the text readable whatever the workspace colour is:
 * blending towards the raw colour would leave almost no room before the text drops under 4.5:1. [contrast] above 1 moves
 * the cell that much further away from the text colour (lighter in a light theme, darker in a dark one); the more
 * saturated tints need a little of it to keep the contrast of the others.
 */
private class CategoryTint(val base: Int, val fraction: Float = 0.5f, val contrast: Double = 1.0)

private fun tint(base: Long, fraction: Float = 0.5f, contrast: Double = 1.0) = CategoryTint(base.toInt(), fraction, contrast)

/**
 * The soft category tints of a light theme, one per Bible-book category `0..9` and the last one for every other book.
 * Mostly the classic `getBookColorAndGroup` palette; the minor prophets and the gospels are tuned, because their classic
 * yellow and orange end up as almost the same cream here (#4470). `GridCategoryDifferenceTest` has the limits.
 *
 * Major prophets and Revelation become the same pink, and history and the gospels nearly the same peach (as they did
 * before). Neither pair is next to each other in a Bible order, only in the alphabetical one.
 */
private val TINTS_LIGHT = listOf(
    tint(0xFFCCCCFE), // 0 Pentateuch
    tint(0xFFFECC9B), // 1 History
    tint(0xFF99FF99), // 2 Wisdom
    tint(0xFFFF99FF), // 3 Major prophets
    tint(0xFFDDFF00, 0.17f, 1.04), // 4 Minor prophets: a clearer, slightly greener yellow than the classic #FFFECD
    tint(0xFFFF5E00, 0.6f, 1.01), // 5 Gospel: peach, redder than the classic #FF9703
    tint(0xFF0099FF), // 6 Acts
    tint(0xFFFFFF31), // 7 Pauline
    tint(0xFF67CC66), // 8 General epistles
    tint(0xFFFE33FF), // 9 Revelation
    tint(0xFF0099FF), // other: classic's OTHER_COLOR, the blue of Acts
)

/** [TINTS_LIGHT] for a dark theme, where history, the gospels and the general epistles are tuned. */
private val TINTS_DARK = listOf(
    tint(0xFFCCCCFE), // 0 Pentateuch
    tint(0xFFFF7700, 0.3f), // 1 History: a stronger brown than the classic #FECC9B gives
    tint(0xFF99FF99), // 2 Wisdom
    tint(0xFFFF99FF), // 3 Major prophets
    tint(0xFFFFFECD), // 4 Minor prophets
    tint(0xFFFF8800, 0.78f, 1.03), // 5 Gospel: the classic hue, stronger
    tint(0xFF0099FF), // 6 Acts
    tint(0xFFFFFF31), // 7 Pauline
    tint(0xFF00FF55, 0.44f), // 8 General epistles: a stronger, bluer green than the classic #67CC66 gives
    tint(0xFFFE33FF), // 9 Revelation
    tint(0xFF0099FF), // other
)

private fun softCategoryArgb(surfaceArgb: Int, dark: Boolean, tint: CategoryTint): Int {
    val own = relativeLuminance(surfaceArgb)
    val target = (if (dark) (own + 0.05) / tint.contrast else (own + 0.05) * tint.contrast) - 0.05
    val base = if (tint.contrast == 1.0) surfaceArgb else luminanceMatchedArgb(surfaceArgb, target.coerceIn(0.0, 1.0))
    return blendArgb(base, luminanceMatchedArgb(tint.base, relativeLuminance(base)), tint.fraction)
}

/**
 * The "High contrast" cell colours of the "Choose passage" grid, one per Bible-book category `0..9` and the last one for every other
 * book (the deuterocanonical ones).
 *
 * The hues are those of the classic `getBookColorAndGroup` palette; lightness and saturation were searched numerically
 * so that two categories which can be next to each other in a book order of the Bible differ by at least 15 in CIEDE2000
 * and still differ for a reader with red-green colour blindness, any two categories differ by at least 10, and the text
 * gets more contrast than `surfaceVariant` gives it (#4470). The colours therefore depend on each other: after changing
 * one, run `GridCategoryDifferenceTest` and `GridCategoryTintContrastTest`.
 *
 * The alphabetical order can put any two categories side by side, and there some pairs (History and Gospel, for
 * example) look alike to a colour-blind reader: eleven fills that carry dark text leave no room to avoid that.
 *
 * They are fixed colours and do not follow the workspace colour, unlike the default look ([CategoryTint]).
 */
private val HIGH_CONTRAST_LIGHT = intArrayOf(
    0xFFCCD0F7.toInt(), // 0 Pentateuch: lavender
    0xFFE7C48B.toInt(), // 1 History: tan
    0xFFAFE8AE.toInt(), // 2 Wisdom: green
    0xFFFFE0EB.toInt(), // 3 Major prophets: pink
    0xFFF4F3D5.toInt(), // 4 Minor prophets: cream
    0xFFF8B88C.toInt(), // 5 Gospel: orange
    0xFFBFDFFB.toInt(), // 6 Acts: blue
    0xFFFAE37D.toInt(), // 7 Pauline: yellow
    0xFFABD0BA.toInt(), // 8 General epistles: grey-green
    0xFFDCB4D9.toInt(), // 9 Revelation: magenta
    0xFFD1EBE9.toInt(), // other: pale teal
)

/** [HIGH_CONTRAST_LIGHT] for a dark theme. */
private val HIGH_CONTRAST_DARK = intArrayOf(
    0xFF3C3F6B.toInt(), // 0 Pentateuch
    0xFF604A2A.toInt(), // 1 History
    0xFF185740.toInt(), // 2 Wisdom
    0xFF634054.toInt(), // 3 Major prophets
    0xFF2C271C.toInt(), // 4 Minor prophets
    0xFF5F351C.toInt(), // 5 Gospel
    0xFF1A4977.toInt(), // 6 Acts
    0xFF58500B.toInt(), // 7 Pauline
    0xFF263F33.toInt(), // 8 General epistles
    0xFF4C2C58.toInt(), // 9 Revelation
    0xFF194C51.toInt(), // other
)

/** Whether a theme with this surface is a dark one, for the choice of a category palette. */
private fun isDarkSurface(surfaceArgb: Int) = relativeLuminance(surfaceArgb) < 0.18

/**
 * The fill of a "Choose passage" grid cell whose theme's `surfaceVariant` is [surfaceArgb]: the colour of [colorGroup]
 * (`GridButton.colorGroup`; any unknown group, notably `-1`, is "other") for a light or a dark theme, as a soft tint of
 * the surface or, with [highContrast], as a strong fixed colour. The black-and-white modes have no category colours:
 * there every cell is the plain surface.
 */
fun categoryChipArgb(surfaceArgb: Int, colorGroup: Int, mode: DisplayColorMode, highContrast: Boolean = false): Int {
    if (mode.isGreyBase) return surfaceArgb
    val dark = isDarkSurface(surfaceArgb)
    if (highContrast) {
        val palette = if (dark) HIGH_CONTRAST_DARK else HIGH_CONTRAST_LIGHT
        return palette.getOrElse(colorGroup) { palette.last() }
    }
    val tints = if (dark) TINTS_DARK else TINTS_LIGHT
    return softCategoryArgb(surfaceArgb, dark, tints.getOrElse(colorGroup) { tints.last() })
}

/** The colours of a cell's two progress bars. */
data class ProgressBarArgb(val reading: Int, val memorization: Int)

/** Classic's green and gold. */
val CLASSIC_PROGRESS_BARS = ProgressBarArgb(0xFF4CAF50.toInt(), 0xFFFFD700.toInt())

private val PROGRESS_BARS_ON_LIGHT = ProgressBarArgb(0xFF14532D.toInt(), 0xFF965A00.toInt())
private val PROGRESS_BARS_ON_DARK = ProgressBarArgb(0xFF66D06A.toInt(), 0xFFFFD700.toInt())

/**
 * The "High contrast" progress bars on a cell of colour [cellArgb]: a dark or a light green and gold, whichever stands
 * out more. On every category colour that is at least 3:1, which the classic pair misses on the light ones (#4470).
 */
fun highContrastProgressBars(cellArgb: Int): ProgressBarArgb {
    fun weakest(bars: ProgressBarArgb) = minOf(contrastRatio(bars.reading, cellArgb), contrastRatio(bars.memorization, cellArgb))
    return if (weakest(PROGRESS_BARS_ON_LIGHT) >= weakest(PROGRESS_BARS_ON_DARK)) PROGRESS_BARS_ON_LIGHT else PROGRESS_BARS_ON_DARK
}
