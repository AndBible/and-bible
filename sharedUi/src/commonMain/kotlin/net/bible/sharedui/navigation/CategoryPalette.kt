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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import net.bible.service.common.DisplayColorMode
import net.bible.sharedcore.theme.accentArgbFor
import net.bible.sharedcore.theme.categoryChipArgb
import net.bible.sharedui.theme.LocalDisplayColorMode
import net.bible.sharedui.theme.isPureMonochrome

/**
 * The "Choose passage" grid's inactive cell: the colour of the book's category, or the plain surface in the
 * black-and-white modes. See [categoryChipArgb].
 */
@Composable
fun categoryChipColor(colorGroup: Int): Color = when {
    isPureMonochrome() -> MaterialTheme.colorScheme.surface
    else -> Color(categoryChipArgb(MaterialTheme.colorScheme.surfaceVariant.toArgb(), colorGroup, LocalDisplayColorMode.current))
}

/**
 * The text on [categoryChipColor]. On a category colour it is the theme's strongest text colour: the names are small, and
 * `onSurfaceVariant` is only meant for `surfaceVariant`.
 */
fun ColorScheme.onCategoryChip(mode: DisplayColorMode): Color = if (mode.isGreyBase) onSurfaceVariant else onSurface

// Progress-bar hues (classic green/gold), also e-ink-aware.
@Composable
fun readingColor(): Color = if (isPureMonochrome()) MaterialTheme.colorScheme.onSurface else Color(accentArgbFor(0xFF4CAF50.toInt(), LocalDisplayColorMode.current))

@Composable
fun memorizationColor(): Color = if (isPureMonochrome()) MaterialTheme.colorScheme.onSurface else Color(accentArgbFor(0xFFFFD700.toInt(), LocalDisplayColorMode.current))
