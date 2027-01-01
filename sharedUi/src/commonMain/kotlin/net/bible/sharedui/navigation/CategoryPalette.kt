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
package net.bible.sharedui.navigation

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import net.bible.service.common.DisplayColorMode
import net.bible.sharedcore.theme.CLASSIC_PROGRESS_BARS
import net.bible.sharedcore.theme.accentArgbFor
import net.bible.sharedcore.theme.categoryChipArgb
import net.bible.sharedcore.theme.highContrastProgressBars
import net.bible.sharedui.theme.LocalDisplayColorMode
import net.bible.sharedui.theme.isPureMonochrome

/**
 * The "Choose passage" grid's inactive cell: the colour of the book's category, soft or with [highContrast] strong, or
 * the plain surface in the black-and-white modes. See [categoryChipArgb].
 *
 * `remember`ed because a soft tint searches for a luminance, and a grid recomposes on every scroll.
 */
@Composable
fun categoryChipColor(colorGroup: Int, highContrast: Boolean): Color {
    if (isPureMonochrome()) return MaterialTheme.colorScheme.surface
    val surface = MaterialTheme.colorScheme.surfaceVariant
    val mode = LocalDisplayColorMode.current
    return remember(surface, colorGroup, mode, highContrast) {
        Color(categoryChipArgb(surface.toArgb(), colorGroup, mode, highContrast))
    }
}

/**
 * The text on [categoryChipColor]. On a strong colour it is the theme's strongest text colour: the names are small, and
 * `onSurfaceVariant` is only meant for `surfaceVariant`, which the soft tints stay close to.
 */
fun ColorScheme.onCategoryChip(mode: DisplayColorMode, highContrast: Boolean): Color =
    if (highContrast && !mode.isGreyBase) onSurface else onSurfaceVariant

/** The colours of a grid cell's reading and memorization bars. */
internal class ProgressBarColors(val reading: Color, val memorization: Color)

/** The bars of a cell that is filled with [cell] and has text in [foreground], which is also the ink of the e-ink modes. */
@Composable
internal fun progressBarColors(cell: Color, foreground: Color, highContrast: Boolean): ProgressBarColors {
    if (isPureMonochrome()) return ProgressBarColors(foreground, foreground)
    val mode = LocalDisplayColorMode.current
    return remember(cell, mode, highContrast) {
        val bars = if (highContrast && !mode.isGreyBase) highContrastProgressBars(cell.toArgb()) else CLASSIC_PROGRESS_BARS
        ProgressBarColors(Color(accentArgbFor(bars.reading, mode)), Color(accentArgbFor(bars.memorization, mode)))
    }
}
