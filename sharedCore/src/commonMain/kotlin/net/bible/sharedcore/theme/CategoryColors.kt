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
 * The cell colours of the "Choose passage" grid, one per Bible-book category `0..9` and the last one for every other
 * book (the deuterocanonical ones).
 *
 * The hues are those of the classic `getBookColorAndGroup` palette; lightness and saturation were searched numerically
 * so that two categories which can be next to each other in a book order of the Bible differ by at least 15 in CIEDE2000
 * and still differ for a reader with red-green colour blindness, any two categories differ by at least 10, and the text
 * gets more contrast than `surfaceVariant` gave it (#4470). The colours therefore depend on each other: after changing
 * one, run `GridCategoryDifferenceTest` and `GridCategoryTintContrastTest`.
 *
 * The alphabetical order can put any two categories side by side, and there some pairs (History and Gospel, for
 * example) look alike to a colour-blind reader: eleven fills that carry dark text leave no room to avoid that.
 *
 * They are fixed colours and not tints of the theme's surface. A tint (the earlier design) has to stay at the surface's
 * own lightness and close to its hue, which left some neighbours only 5 apart.
 */
private val CATEGORY_LIGHT = intArrayOf(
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

/** [CATEGORY_LIGHT] for a dark theme. */
private val CATEGORY_DARK = intArrayOf(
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

/**
 * The fill of a "Choose passage" grid cell whose theme's `surfaceVariant` is [surfaceArgb]: the colour of [colorGroup]
 * (`GridButton.colorGroup`; any unknown group, notably `-1`, is "other") for a light or a dark theme. The black-and-white
 * modes have no category colours: there every cell is the plain surface.
 */
fun categoryChipArgb(surfaceArgb: Int, colorGroup: Int, mode: DisplayColorMode): Int {
    if (mode.isGreyBase) return surfaceArgb
    val palette = if (relativeLuminance(surfaceArgb) < 0.18) CATEGORY_DARK else CATEGORY_LIGHT
    return palette.getOrElse(colorGroup) { palette.last() }
}
