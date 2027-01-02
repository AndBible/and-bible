/*
 * Copyright (c) 2027 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.sharedui.app.chooser

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import net.bible.android.view.activity.navigation.orderGridButtons
import net.bible.service.common.DisplayColorMode
import net.bible.sharedcore.navigation.GridButton
import net.bible.sharedcore.navigation.GridStep
import net.bible.sharedcore.navigation.GridUi
import net.bible.sharedcore.theme.contrastRatio
import net.bible.sharedcore.theme.hexOf
import net.bible.sharedcore.theme.hsvToArgb
import net.bible.sharedui.navigation.GridChoosePassageContent
import net.bible.sharedui.theme.AbTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** "High contrast": two groups that can be next to each other in the grid. */
private const val MIN_TOUCHING = 15.0

/** "High contrast": any two groups, as the alphabetical order can put every pair side by side. */
private const val MIN_ANY = 10.0

/** "High contrast": touching groups for a reader who sees no red-green difference at all. */
private const val MIN_TOUCHING_COLOR_BLIND = 6.0

/** The smallest difference between a progress bar and its cell with "High contrast" (WCAG, graphical objects). */
private const val MIN_BAR_CONTRAST = 3.0

/*
 * The soft default look. Its tints keep the surface's lightness, so they differ in hue only and the limits are lower.
 */

/** Two groups that follow each other in the common book order, so that they meet on every screen. */
private const val MIN_SOFT_SUCCESSIVE = 10.0

/** Malachi and Matthew, the pair that a reader could not tell apart (5.6 in the light theme, 9.6 in the dark one). */
private const val MIN_SOFT_MINOR_PROPHETS_GOSPELS = 12.0

/** Two groups that meet only with some column counts or book orders. Pairs of two untouched classic tints set this limit. */
private const val MIN_SOFT_TOUCHING = 5.9

/** `GridButton.colorGroup` -> its name; -1 is the deuterocanonical books. */
private val GROUP_NAMES = mapOf(
    0 to "Pentateuch", 1 to "History", 2 to "Wisdom", 3 to "Major prophets", 4 to "Minor prophets", 5 to "Gospels",
    6 to "Acts", 7 to "Pauline", 8 to "General epistles", 9 to "Revelation", -1 to "Deuterocanonical",
)
private val GROUPS = GROUP_NAMES.keys.toList()

/** The groups of the books in the Bible orders, as runs of (group, number of books). */
private val BOOK_ORDERS = listOf(
    // The common Protestant order.
    listOf(0 to 5, 1 to 12, 2 to 5, 3 to 5, 4 to 12, 5 to 4, 6 to 1, 7 to 13, 8 to 8, 9 to 1),
    // Synodal: the general epistles (all but Hebrews) come before Paul's.
    listOf(0 to 5, 1 to 12, 2 to 5, 3 to 5, 4 to 12, 5 to 4, 6 to 1, 8 to 7, 7 to 13, 8 to 1, 9 to 1),
    // LXX and Orthodox: the minor prophets come before the major ones, which are then next to the Gospels.
    listOf(0 to 5, 1 to 12, 2 to 5, 4 to 12, 3 to 5, 5 to 4, 6 to 1, 7 to 13, 8 to 8, 9 to 1),
    // The Hebrew Bible: Law, Prophets, Writings.
    listOf(0 to 5, 1 to 6, 3 to 3, 4 to 12, 1 to 2, 2 to 3, 1 to 1, 2 to 2, 3 to 1, 1 to 1, 3 to 1, 1 to 2),
).map { runs -> runs.flatMap { (group, size) -> List(size) { group } } }

private class Theme(val name: String, val seed: Int?, val dark: Boolean, val exact: Boolean = false)

/**
 * #4470: a reader tells the book groups of the "Choose passage" grid apart by the cells' colours alone, so the colours
 * as painted must differ clearly wherever two groups meet. Measured on the pixels of the real grid, in the default and
 * in seeded colour schemes, as a CIEDE2000 difference.
 */
@OptIn(ExperimentalTestApi::class)
class GridCategoryDifferenceTest {
    private val HEIGHT = 64

    private val themes = buildList {
        val seeds = (0 until 360 step 45).flatMap { hue ->
            listOf(hsvToArgb(hue.toFloat(), 1f, 1f), hsvToArgb(hue.toFloat(), 0.4f, 0.5f))
        } + listOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt())
        for (dark in listOf(false, true)) {
            val tone = if (dark) "dark" else "light"
            add(Theme("default $tone", null, dark))
            seeds.forEach { add(Theme("seed #${hexOf(it)} $tone", it, dark)) }
            seeds.forEach { add(Theme("exact seed #${hexOf(it)} $tone", it, dark, exact = true)) }
        }
    }

    /** The pixels of one cell: the fill, and the reading and memorization bars. */
    private class Painted(val cell: Int, val reading: Int, val memorization: Int)

    /** [forEachTheme] with the cell colours only. */
    private fun forEachTheme(mode: DisplayColorMode, highContrast: Boolean, check: (Theme, Map<Int, Int>) -> Unit) =
        forEachPaintedTheme(mode, highContrast) { theme, painted -> check(theme, painted.mapValues { it.value.cell }) }

    /** Calls [check] with the painted colours of every group's cell, by `colorGroup`, for each of [themes]. */
    private fun forEachPaintedTheme(mode: DisplayColorMode, highContrast: Boolean, check: (Theme, Map<Int, Painted>) -> Unit) {
        val cell = 40
        val padding = 4 // the grid's own content padding
        val width = GROUPS.size * cell + 2 * padding
        val buttons = GROUPS.mapIndexed { i, group -> GridButton(i, "$i", colorGroup = group, readProgress = 1f, memProgress = 1f) }
        val ui = GridUi(GridStep.BOOK, "Books", GROUPS.size, showLongNames = false, showProgress = true,
            showDeutToggle = false, buttons = buttons)
        runSkikoComposeUiTest(size = Size(width.toFloat(), HEIGHT.toFloat()), density = Density(1f)) {
            var theme by mutableStateOf(themes.first())
            setContent {
                AbTheme(seedArgb = theme.seed, darkTheme = theme.dark, colorMode = mode, disableAnimations = true,
                    exactWorkspaceColor = theme.exact) {
                    Box(Modifier.size(width.dp, HEIGHT.dp)) {
                        GridChoosePassageContent(ui, onPick = {}, fillExactly = true, highContrast = highContrast)
                    }
                }
            }
            themes.forEach {
                theme = it
                waitForIdle()
                val pixels = onRoot().captureToImage().toPixelMap()
                // Inside the cell, left of its text; the two 3-pixel bars are at the bottom of it.
                val bottom = HEIGHT - padding - 1 - 1
                check(it, GROUPS.withIndex().associate { (i, group) ->
                    val x = padding + i * cell + 8
                    group to Painted(pixels[x, HEIGHT / 2].toArgb(), pixels[x, bottom - 4].toArgb(), pixels[x, bottom - 1].toArgb())
                })
            }
        }
    }

    /**
     * The groups that are side by side or above each other in some layout: the Bible orders, by rows and by columns, with every column count
     * from a narrow phone to a wide window, the grid grouped by category, and the deuterocanonical view, where the
     * introductions (counted to the group of the book after them) can come before the other books.
     */
    private val touching: Set<Pair<Int, Int>> = buildSet {
        fun meet(a: GridButton?, b: GridButton?) {
            if (a != null && b != null && a.colorGroup != b.colorGroup) add(minOf(a.colorGroup, b.colorGroup) to maxOf(a.colorGroup, b.colorGroup))
        }
        fun scan(cells: List<GridButton?>, columns: Int) = cells.forEachIndexed { i, button ->
            if (i % columns < columns - 1) meet(button, cells.getOrNull(i + 1))
            meet(button, cells.getOrNull(i + columns))
        }
        fun books(groups: List<Int>) = groups.mapIndexed { i, group -> GridButton(i, "$i", colorGroup = group) }
        for (order in BOOK_ORDERS) for (columns in 3..22) for (ltr in listOf(true, false)) {
            scan(orderGridButtons(books(order), columns, ltr), columns)
        }
        // Grouped by category, across the gap between two sections: Acts ends the Gospels' section, below the minor
        // prophets, and Revelation ends the general epistles' section, below Paul's epistles.
        addAll(listOf(4 to 6, 7 to 9))
        addAll(listOf(-1 to 0, -1 to 5, -1 to 9))
    }

    @Test fun highContrast_everyTwoGroupsThatMeetAreClearlyDifferent() {
        assertTrue((0..8).all { it to it + 1 in touching }, "successive groups always meet: $touching")
        val failures = mutableListOf<String>()
        forEachTheme(DisplayColorMode.NORMAL, highContrast = true) { theme, painted ->
            for (a in GROUPS) for (b in GROUPS) if (a < b) {
                val meets = a to b in touching
                fun require(minimum: Double, difference: Double, what: String) {
                    if (difference < minimum) failures += "${theme.name}: ${GROUP_NAMES[a]} #${hexOf(painted.getValue(a))} / " +
                        "${GROUP_NAMES[b]} #${hexOf(painted.getValue(b))} differ by ${(difference * 10).toInt() / 10.0}, under $minimum ($what)"
                }
                require(if (meets) MIN_TOUCHING else MIN_ANY, colorDifference(painted.getValue(a), painted.getValue(b)), if (meets) "neighbours" else "any")
                if (meets) ColorBlindness.entries.forEach {
                    require(MIN_TOUCHING_COLOR_BLIND, colorDifference(painted.getValue(a), painted.getValue(b), it), it.name)
                }
            }
        }
        assertTrue(failures.isEmpty(), "${failures.size} too similar pairs:\n" + failures.joinToString("\n"))
    }

    @Test fun defaultLook_theGroupsThatMeetCanBeToldApart() {
        val failures = mutableListOf<String>()
        forEachTheme(DisplayColorMode.NORMAL, highContrast = false) { theme, painted ->
            for ((a, b) in touching) {
                val minimum = when {
                    a == 4 && b == 5 -> MIN_SOFT_MINOR_PROPHETS_GOSPELS
                    a >= 0 && b == a + 1 -> MIN_SOFT_SUCCESSIVE
                    else -> MIN_SOFT_TOUCHING
                }
                val difference = colorDifference(painted.getValue(a), painted.getValue(b))
                if (difference < minimum) failures += "${theme.name}: ${GROUP_NAMES[a]} #${hexOf(painted.getValue(a))} / " +
                    "${GROUP_NAMES[b]} #${hexOf(painted.getValue(b))} differ by ${(difference * 10).toInt() / 10.0}, under $minimum"
            }
        }
        assertTrue(failures.isEmpty(), "${failures.size} too similar pairs:\n" + failures.joinToString("\n"))
    }

    @Test fun highContrast_theProgressBarsStandOutOnEveryCell() {
        val failures = mutableListOf<String>()
        forEachPaintedTheme(DisplayColorMode.NORMAL, highContrast = true) { theme, painted ->
            for ((group, p) in painted) for ((name, bar) in listOf("reading" to p.reading, "memorization" to p.memorization)) {
                val ratio = contrastRatio(bar, p.cell)
                if (ratio < MIN_BAR_CONTRAST) failures += "${theme.name}: $name #${hexOf(bar)} on ${GROUP_NAMES[group]} #${hexOf(p.cell)} is $ratio:1"
            }
        }
        assertTrue(failures.isEmpty(), "${failures.size} faint bars:\n" + failures.joinToString("\n"))
    }

    @Test fun defaultLook_keepsTheClassicProgressBars() =
        forEachPaintedTheme(DisplayColorMode.NORMAL, highContrast = false) { theme, painted ->
            painted.values.forEach { assertEquals("4CAF50" to "FFD700", hexOf(it.reading) to hexOf(it.memorization), theme.name) }
        }

    @Test fun theBlackAndWhiteModesPaintEveryGroupAlike() {
        for (mode in DisplayColorMode.entries - DisplayColorMode.NORMAL) for (highContrast in listOf(false, true)) forEachTheme(mode, highContrast) { theme, painted ->
            assertEquals(1, painted.values.distinct().size, "$mode, ${theme.name}: ${painted.mapValues { hexOf(it.value) }}")
        }
    }
}
