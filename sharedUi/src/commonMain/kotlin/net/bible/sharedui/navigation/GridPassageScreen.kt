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

import net.bible.sharedcore.docs.DocsLink
import net.bible.sharedui.components.AbHelpMenuItem
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.SortByAlpha
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.bible.sharedcore.navigation.GridButton
import net.bible.sharedcore.navigation.GridOption
import net.bible.sharedcore.navigation.GridOptions
import net.bible.sharedcore.navigation.GridStep
import net.bible.sharedcore.navigation.GridUi
import net.bible.sharedui.components.AbMenuItem
import net.bible.sharedui.components.AbOverflowMenu
import net.bible.sharedui.components.sheetUserScrollEnabled
import net.bible.sharedui.components.toggleStateSemantics
import net.bible.sharedui.components.volumeScrollTarget
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.theme.monoBorder
import net.bible.sharedui.theme.LocalDisplayColorMode

/**
 * The long-name autosize floor, as a fraction of the long-name line's own [MaterialTheme]
 * `labelSmall` size rather than a hard-coded sp literal — so the floor cannot drift out of sync if
 * the typography changes. Comparable to classic's smallest `<small>` step (0.512x) and still
 * legible; at today's Material3 default (labelSmall = 11.sp) this works out to 7.15.sp, close to
 * the earlier literal 7.sp so the goldens do not shift for this reason alone.
 */
internal const val LONG_NAME_MIN_FONT_SIZE_FRACTION = 0.65f

/** A content-fitted grid's preferred cell height: a 48dp row pitch with the cell's 2dp padding. */
private val FITTED_CELL_HEIGHT = 44.dp

/** The lowest cell height; below it the grid scrolls instead. */
private val MIN_CELL_HEIGHT = 40.dp

/** [GridCell]'s padding on each side; part of the row pitch. */
private val CELL_PADDING = 2.dp

/** The same in the full screen, where every dp of a button counts. */
internal val FILLED_CELL_PADDING = 1.dp

/** The grid's content padding on each side. */
internal val GRID_PADDING = 4.dp

/** One progress bar, where the cell has room for it. */
private val BAR_HEIGHT = 3.dp

/** The space kept between a filled cell's text and its bars. */
private val BAR_GAP = 1.dp

/** How far below the baseline a letter's descender reaches, as a fraction of the font size. */
private const val DESCENT_FRACTION = 0.22f

/** Test tag of each of a cell's progress bars. */
internal const val GRID_PROGRESS_BAR_TAG = "gridProgressBar"

/** The full-span spacer between grouped sections. */
private val SPACER_HEIGHT = 8.dp

/**
 * The lazy-grid item index to scroll to when [ui] is shown in a viewport of [visibleRows] whole
 * rows (#4143): 0 when the grid has no current cell or the current cell is on the first page,
 * otherwise the first item of the row that puts the current cell's row in the middle of the
 * viewport (no further than the last page). A grouped grid's section spacers are rows of their
 * own here, as they are items of their own in the lazy grid; counting them at a full row's
 * height only errs towards scrolling.
 */
internal fun currentCellScrollIndex(ui: GridUi, visibleRows: Int): Int {
    val cols = ui.columns.coerceAtLeast(1)
    val rowStarts = mutableListOf<Int>()
    var currentRow = -1
    val sections = ui.sections
    if (sections != null) {
        var lazyIndex = 0
        sections.forEachIndexed { i, section ->
            section.forEachIndexed { j, button ->
                if (j % cols == 0) rowStarts += lazyIndex
                if (button.isCurrent) currentRow = rowStarts.lastIndex
                lazyIndex++
            }
            if (i < sections.lastIndex) { rowStarts += lazyIndex; lazyIndex++ }
        }
    } else {
        ui.buttons.forEachIndexed { index, button ->
            if (index % cols == 0) rowStarts += index
            if (button?.isCurrent == true) currentRow = rowStarts.lastIndex
        }
    }
    if (currentRow < visibleRows) return 0
    val firstRow = (currentRow - (visibleRows - 1) / 2).coerceIn(0, (rowStarts.size - visibleRows).coerceAtLeast(0))
    return rowStarts[firstRow]
}

/** The content padding and the row-break spacers between grouped sections (classic group gaps). */
internal fun gridChromePx(ui: GridUi, density: Density): Int = with(density) {
    val spacerCount = ((ui.sections?.size ?: 1) - 1).coerceAtLeast(0)
    GRID_PADDING.roundToPx() * 2 + spacerCount * SPACER_HEIGHT.roundToPx()
}

/** The lowest height at which a content-fitted [GridChoosePassageContent] shows all of [ui] without scrolling. */
internal fun fittedGridMinHeightPx(ui: GridUi, density: Density): Int = with(density) {
    gridRows(ui, ui.columns, minRows = 1) * (MIN_CELL_HEIGHT.roundToPx() + CELL_PADDING.roundToPx() * 2) + gridChromePx(ui, density)
}

/**
 * The passage grid's options, as an overflow menu. "High contrast" is missing in the modes without category colours.
 *
 * Public and standalone because round 15b's grid QUICK SHEET puts the same items in
 * `AbQuickSheet`'s header actions slot (spec §4.6). Dropping them there would be a functional
 * regression, not a cosmetic one — [GridOption.DEUTEROCANONICAL] rebuilds the book list — and a
 * second copy in `:app` would have to duplicate this file's private `CheckItem` as well.
 * `AbOverflowMenu` is a `DropdownMenu`, i.e. a `Popup`, which renders above a sheet without
 * difficulty: the port's ban is on sheet-over-sheet, not popup-over-sheet.
 *
 * The "only at the BOOK step" guard is deliberately NOT here: it belongs to the host's own header.
 */
@Composable
fun GridOptionsOverflow(ui: GridUi, options: GridOptions, onToggle: (GridOption) -> Unit) {
    val strings = LocalStrings.current
    AbOverflowMenu(contentDescription = null) { close ->
        AbHelpMenuItem(DocsLink.NAVIGATION, close)
        if (ui.showDeutToggle) {
            AbMenuItem(
                text = if (options.showScripture) strings.deuterocanonical else strings.bible,
                onClick = { close(); onToggle(GridOption.DEUTEROCANONICAL) },
                icon = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null) },
            )
        }
        CheckItem(strings.menuAlphabetical, options.alphabetical, { Icon(Icons.Filled.SortByAlpha, contentDescription = null) }) { close(); onToggle(GridOption.ALPHABETICAL) }
        CheckItem(strings.menuRowOrder, options.ltr, { Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null) }) { close(); onToggle(GridOption.LTR) }
        CheckItem(strings.menuGroupByCategory, options.groupByCategory, { Icon(Icons.Filled.Category, contentDescription = null) }) { close(); onToggle(GridOption.GROUP_BY_CATEGORY) }
        CheckItem(strings.menuShowLongName, options.longNames, { Icon(Icons.Filled.TextFields, contentDescription = null) }) { close(); onToggle(GridOption.LONG_NAMES) }
        CheckItem(strings.menuShowProgressBars, options.showProgress, { Icon(Icons.Filled.BarChart, contentDescription = null) }) { close(); onToggle(GridOption.SHOW_PROGRESS) }
        if (!LocalDisplayColorMode.current.isGreyBase) {
            CheckItem(strings.menuHighContrast, options.highContrast, { Icon(Icons.Filled.Contrast, contentDescription = null) }) { close(); onToggle(GridOption.HIGH_CONTRAST) }
        }
        AbMenuItem(
            text = strings.menuFullScreen,
            onClick = { close(); onToggle(GridOption.FULL_SCREEN) },
            icon = { Icon(Icons.Filled.Fullscreen, contentDescription = null) },
            checkable = true,
            checked = options.fullScreen == true,
            modifier = Modifier.toggleStateSemantics(options.fullScreen == true),
        )
    }
}

/**
 * The passage grid's body, without chrome, hosted by the quick sheets (the key chooser's passage
 * sheet and the Speak sheet's verse picker).
 *
 * [modifier] MUST supply a bounded height when this is hosted in a sheet: the cell size is
 * `maxHeight / rowCount` (with a 40dp floor, below which the grid scrolls), and a bottom sheet's
 * content column is height-unbounded, where a `LazyVerticalGrid` crashes outright.
 *
 * [state] is a parameter, not a private `remember`, for the sheet's sake -- same reason as
 * `KeyListBody`'s `listState`: the quick-sheet shell draws its bottom fade from a
 * `canScrollForward` lambda it is handed, so the host has to read the grid's OWN scroll state or
 * the fade can never appear. The full screen passes nothing, which is behaviour-identical to the
 * `LazyVerticalGrid` creating its own state internally (the previous default).
 *
 * [fitContentHeight] (sheets, #4133): instead of filling [modifier]'s height with a fixed
 * classic row count, the grid takes only the height its real rows need at a preferred cell
 * height, capped by the incoming max height (cells shrink to the 40dp floor before it scrolls).
 * A sheet then grows and shrinks with the step: a one-chapter book is one row, the book list
 * gets all its rows when the bound allows. Safe under an unbounded height, too.
 *
 * [fillExactly] (the full screen, #4411): the rows share the whole height of [modifier] to the last pixel and never
 * scroll, however low that makes them; the texts shrink with them. The caller picks the columns ([fillingColumns]).
 *
 * [highContrast]: the strong category colours of [GridOptions.highContrast].
 */
@Composable
fun GridChoosePassageContent(
    ui: GridUi?,
    onPick: (Int) -> Unit,
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    fitContentHeight: Boolean = false,
    shownIdentity: Array<Any?> = remember(state) { arrayOfNulls(1) },
    fillExactly: Boolean = false,
    highContrast: Boolean = false,
) {
    if (ui == null) {
        Box(modifier)
        return
    }
    val sections = ui.sections
    val cols = ui.columns.coerceAtLeast(1)
    // Content rows: each section starts on a fresh row (a full-span spacer forces the break),
    // so count rows per section, not across the whole list.
    // A content-fitted grid (sheet) counts only the rows it really has; the full screen keeps the
    // classic fixed row count (GridUi.minRows), so a short book gets normal-sized cells, not huge ones.
    val minRows = if (fitContentHeight) 1 else ui.minRows
    val contentRows = gridRows(ui, ui.columns, minRows)
    // A new grid (another step, or another book's chapters) opens at the top (#4117), or, when it
    // has a current cell (the chapter or verse being read, #4143), scrolled so that cell is in view.
    // The same LazyGridState survives the step change whenever the next step builds before the next
    // frame, and always in the quick sheet, which hoists it. The lazy grid would then keep "the
    // first visible item" by KEY, and the steps' keys collide: book cells are keyed by
    // BibleBook.ordinal (Genesis = 2), chapter and verse cells by their number, so the chapter grid
    // followed key 2 to chapter 2 -- the second row in portrait column order, hiding chapters 1, 11,
    // 21, ... requestScrollToItem resets the position AND forgets the remembered key; issued from a
    // SideEffect it lands before the grid's measure, so the wrong position is never drawn.
    // On first composition only a state still at the top moves (to the current cell), so a
    // restored (saveable) position survives.
    val gridIdentity = ui.step to ui.title
    BoxWithConstraints(modifier = modifier) {
        val density = LocalDensity.current
        // Fill the viewport height like the classic grid: divide the available height by the
        // row count. contentPadding is 4dp each side (=8dp) and each spacer is 8dp tall. Each
        // cell's own 2dp padding (GridCell) is part of the row pitch, so it is counted too, and
        // the arithmetic is in whole pixels as the layout rounds each cell and padding (#4143).
        val cellPadding = if (fillExactly) FILLED_CELL_PADDING else CELL_PADDING
        val cellPaddingPx = with(density) { cellPadding.roundToPx() } * 2
        val chromePx = gridChromePx(ui, density)
        val boundedPx = if (constraints.hasBoundedHeight) constraints.maxHeight else null
        val availablePx = boundedPx?.let { (it - chromePx).coerceAtLeast(0) }
        val minCell = MIN_CELL_HEIGHT // below this we stop shrinking and let long (verse) lists scroll instead
        val gridModifier: Modifier
        val cellHeight: Dp
        val viewportPx: Int?
        var rowHeights: List<Dp>? = null
        var textScale = 1f
        var barRoom = 0.dp
        var filledWidth: Int? = null
        if (fillExactly && availablePx != null) {
            val needs = rememberGridCellNeeds(ui)
            barRoom = progressBarRoom(ui)
            val rows = filledRows(ui, cols, availablePx, needs, density, cellPaddingPx / 2)
            val cells = filledRowHeights(availablePx, rows).map { (it - cellPaddingPx).coerceAtLeast(1) }
            rowHeights = with(density) { cells.map { it.toDp() } }
            cellHeight = rowHeights.last()
            val cellWidthPx = (constraints.maxWidth - with(density) { GRID_PADDING.roundToPx() } * 2) / cols - cellPaddingPx
            textScale = filledTextScale(cellWidthPx, cells.last(), needs)
            filledWidth = cellWidthPx
            viewportPx = boundedPx
            gridModifier = Modifier.fillMaxSize()
        } else if (fitContentHeight) {
            // Sized to the content (#4133): rows of FITTED_CELL_HEIGHT, shrunk towards minCell
            // when the bound is short, and scrolling only below that.
            val fitted = if (availablePx == null) FITTED_CELL_HEIGHT
                else with(density) { (availablePx / contentRows - cellPaddingPx).toDp() }
            cellHeight = fitted.coerceIn(minCell, FITTED_CELL_HEIGHT)
            val cellPx = with(density) { cellHeight.roundToPx() }
            val contentPx = (cellPx + cellPaddingPx) * contentRows + chromePx
            viewportPx = boundedPx?.let { contentPx.coerceAtMost(it) }
            gridModifier = Modifier.fillMaxWidth().height(with(density) { (viewportPx ?: contentPx).toDp() })
        } else {
            val cellPx = availablePx?.let { it / contentRows - cellPaddingPx }
            cellHeight = (cellPx?.let { with(density) { it.toDp() } } ?: minCell).coerceAtLeast(minCell)
            viewportPx = boundedPx
            gridModifier = Modifier.fillMaxSize()
        }
        val visibleRows = viewportPx?.let {
            val pitchPx = with(density) { cellHeight.roundToPx() } + cellPaddingPx
            ((it - chromePx) / pitchPx).coerceAtLeast(1)
        } ?: Int.MAX_VALUE
        val target = currentCellScrollIndex(ui, visibleRows)
        SideEffect {
            val firstComposition = shownIdentity[0] == null
            if (shownIdentity[0] != gridIdentity) {
                shownIdentity[0] = gridIdentity
                val atTop = state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0
                if (!firstComposition || (atTop && target != 0)) state.requestScrollToItem(target)
            }
        }
        fun heightOf(row: Int) = rowHeights?.getOrNull(row) ?: cellHeight
        LazyVerticalGrid(
            columns = GridCells.Fixed(cols),
            userScrollEnabled = sheetUserScrollEnabled(state),
            modifier = gridModifier.volumeScrollTarget(state),
            state = state,
            contentPadding = PaddingValues(GRID_PADDING),
        ) {
            if (sections != null) {
                var nextRow = 0
                sections.forEachIndexed { i, section ->
                    val firstRow = nextRow
                    nextRow += (section.size + cols - 1) / cols
                    items(section.size, key = { "s$i-${section[it].id}" }) { idx ->
                        GridCell(section[idx], ui, heightOf(firstRow + idx / cols), cellPadding, textScale, barRoom, filledWidth, highContrast, onPick)
                    }
                    if (i < sections.lastIndex) {
                        item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.height(SPACER_HEIGHT)) } // group row-break
                    }
                }
            } else {
                items(ui.buttons.size, key = { ui.buttons[it]?.id ?: "empty-$it" }) { idx ->
                    val button = ui.buttons[idx]
                    if (button == null) {
                        // Reserve the grid slot without painting or exposing a focus/click target.
                        Box(Modifier.padding(cellPadding).fillMaxWidth().height(heightOf(idx / cols)))
                    } else {
                        GridCell(button, ui, heightOf(idx / cols), cellPadding, textScale, barRoom, filledWidth, highContrast, onPick)
                    }
                }
            }
        }
    }
}

@Composable
private fun GridCell(
    b: GridButton, ui: GridUi, cellHeight: Dp, cellPadding: Dp, textScale: Float, barRoom: Dp,
    /** The cell's width in pixels in the filled grid, null elsewhere. */
    filledWidth: Int?,
    highContrast: Boolean,
    onPick: (Int) -> Unit,
) {
    // An inactive cell has its book's category colour; the current cell is a filled primary container, M3's accent,
    // because every other cell already carries a category hue.
    val container = when {
        b.isCurrent -> MaterialTheme.colorScheme.primaryContainer
        else -> categoryChipColor(b.colorGroup, highContrast)
    }
    val textColor = when {
        b.isCurrent -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onCategoryChip(LocalDisplayColorMode.current, highContrast)
    }
    val barColors = progressBarColors(container, textColor, highContrast)
    // A long-name cell has the abbreviation (bold) on top and the full name below; these are their sizes.
    val density = LocalDensity.current
    val abbrStyle = MaterialTheme.typography.labelMedium.scaled(textScale)
    val longStyle = MaterialTheme.typography.labelSmall.scaled(textScale)
    val abbrHeight = with(density) { abbrStyle.lineHeight.toDp() }
    // A fraction of maxFontSize, not a bare literal, so the two cannot drift apart if the typography
    // changes; ~0.65x keeps today's ~7sp value (11sp labelSmall * 0.65 = 7.15sp).
    val minFontSize = longStyle.fontSize * LONG_NAME_MIN_FONT_SIZE_FRACTION
    // abbrHeight scales with the user's font-scale setting while cellHeight does
    // not, so at the 40dp minCell floor with a large font scale the bound above
    // can collapse to a few dp — and since maxLines/width (not height) drive the
    // ellipsis, a tiny height bound clips the name away entirely instead of
    // ellipsizing it. Floor at one line rendered at minFontSize, computed from
    // the style's own lineHeight:fontSize ratio so it scales the same way.
    val lineHeightRatio = longStyle.lineHeight.value / longStyle.fontSize.value
    val oneLineAtMinFontSize = with(density) { (minFontSize.value * lineHeightRatio).sp.toDp() }
    // The bars' room is only for their thickness (they stay below the text either way): a name's one
    // line comes first in a low cell.
    val barPadding = minOf(barRoom, (cellHeight - 4.dp - abbrHeight - oneLineAtMinFontSize - 1.dp).coerceAtLeast(0.dp))
    val longNameMaxHeight = (cellHeight - 4.dp - barPadding - abbrHeight).coerceAtLeast(oneLineAtMinFontSize)
    // The filled grid picks the size itself (fittingStyle); the sheet lets the text do it.
    val name = b.longLabel?.takeIf { ui.showLongNames }
    val fitted = if (name == null || filledWidth == null) null else {
        val measurer = rememberTextMeasurer(cacheSize = 0)
        remember(name, longStyle, filledWidth, longNameMaxHeight, density) {
            with(density) {
                val room = (filledWidth - CELL_TEXT_PADDING.roundToPx() * 2).coerceAtLeast(0)
                measurer.fittingStyle(name, longStyle, room, longNameMaxHeight.roundToPx(), density)
            }
        }
    }
    Box(modifier = Modifier.padding(cellPadding)) {
        Surface(
            onClick = { onPick(b.id) },
            color = container,
            shape = RoundedCornerShape(6.dp),
            border = if (b.isCurrent) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
            modifier = Modifier.fillMaxWidth().height(cellHeight).monoBorder(RoundedCornerShape(6.dp)),
        ) {
            val label: @Composable () -> Unit = {
                if (ui.showLongNames) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(bottom = barPadding).padding(CELL_TEXT_PADDING),
                    ) {
                        Text(
                            text = b.label,
                            color = textColor,
                            textAlign = TextAlign.Center,
                            fontWeight = FontWeight.Bold,
                            style = abbrStyle,
                        )
                        b.longLabel?.let {
                            // Classic wraps a long name over multiple lines and shrinks it with nested
                            // <small> tags picked from the longest word (ButtonGrid.kt:220-267) — a
                            // heuristic that measures nothing. Compose Multiplatform measures for real:
                            // StepBased tries maxFontSize and steps down to minFontSize until the text
                            // fits. But StepBased only sees an "overflow" against constraints it is
                            // actually given — an unconstrained Column lets any font size "fit" by using
                            // more lines, so it never shrinks (verified: with no maxLines/height bound,
                            // the golden was pixel-identical to the unfixed original). So this needs its
                            // own real constraints: maxLines=2 (classic's practical wrap depth — enough
                            // to show most long names in full without letting a pathological one grow
                            // forever) and heightIn(max=...) sized from what's actually left in the cell
                            // after the abbreviation line and the Column's own padding, so the shrink
                            // search has a genuine vertical bound to solve against. minFontSize is
                            // derived from the label size (below) rather than a bare literal, comparable
                            // to classic's smallest step (0.512x) and still legible; overflow=Ellipsis is
                            // the last-resort floor for a name that still doesn't fit at minFontSize over
                            // 2 lines.
                            BasicText(
                                text = it,
                                style = (fitted ?: longStyle).copy(
                                    color = textColor,
                                    textAlign = TextAlign.Center,
                                ),
                                modifier = Modifier.heightIn(max = longNameMaxHeight),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                autoSize = if (fitted != null) null else TextAutoSize.StepBased(
                                    minFontSize = minFontSize,
                                    maxFontSize = longStyle.fontSize,
                                    stepSize = 0.5.sp,
                                ),
                            )
                        }
                    }
                } else {
                    Text(
                        text = b.label,
                        color = textColor,
                        textAlign = TextAlign.Center,
                        fontWeight = if (b.isCurrent) FontWeight.Bold else FontWeight.Normal,
                        style = MaterialTheme.typography.labelMedium.scaled(textScale),
                        modifier = Modifier.padding(CELL_TEXT_PADDING),
                    )
                }
            }
            val bars = ui.showProgress && (b.readProgress > 0f || b.memProgress > 0f)
            if (filledWidth != null && bars) {
                // The ink of digits ends at the baseline; a name can also have descenders.
                val lowest = when {
                    name != null -> (fitted ?: longStyle).fontSize
                    b.label.all(Char::isDigit) -> null
                    else -> abbrStyle.fontSize
                }
                val descent = lowest?.let { with(density) { (it * DESCENT_FRACTION).toDp() } }
                TextOverBars(
                    barCount = listOf(b.readProgress, b.memProgress).count { it > 0f },
                    descent = descent ?: 0.dp,
                    text = label,
                    bars = {
                        ProgressBars(b.readProgress, b.memProgress, Modifier, barColors,
                            { Modifier.weight(1f) })
                    },
                )
            } else {
                Box(contentAlignment = Alignment.Center) {
                    label()
                    if (bars) {
                        ProgressBars(b.readProgress, b.memProgress,
                            Modifier.align(Alignment.BottomStart).fillMaxWidth(), barColors)
                    }
                }
            }
        }
    }
}

/**
 * A filled cell's [text] in the middle and its [bars] along the bottom, the bars thinner than usual when the cell is so
 * low that [barCount] of them would reach the text ([descent] below its last baseline). Each keeps at least a pixel; the
 * text then moves up if it can.
 */
@Composable
private fun TextOverBars(
    barCount: Int,
    descent: Dp,
    text: @Composable () -> Unit,
    bars: @Composable () -> Unit,
) {
    Layout(contents = listOf(text, bars)) { (textMeasurables, barMeasurables), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val label = textMeasurables.single().measure(loose)
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val centered = (height - label.height) / 2
        val inkBottom = label[LastBaseline] + descent.roundToPx()
        val gap = BAR_GAP.roundToPx()
        // Every bar keeps a pixel; a text that leaves no room for that moves up, by no more than its own padding
        // beyond the cell's top.
        val barsHeight = (height - centered - inkBottom - gap).coerceIn(barCount, BAR_HEIGHT.roundToPx() * barCount)
        val highest = minOf(centered, -CELL_TEXT_PADDING.roundToPx())
        val top = minOf(centered, height - barsHeight - gap - inkBottom).coerceAtLeast(highest)
        val barsPlaceable = barMeasurables.single().measure(Constraints.fixed(width, barsHeight))
        layout(width, height) {
            label.place((width - label.width) / 2, top)
            barsPlaceable.place(0, height - barsHeight)
        }
    }
}

/** [barModifier] replaces each bar's usual height in a low filled cell. */
@Composable
private fun ProgressBars(
    reading: Float, memorization: Float, modifier: Modifier, colors: ProgressBarColors,
    barModifier: ColumnScope.() -> Modifier = { Modifier.height(BAR_HEIGHT) },
) {
    Column(modifier) {
        if (reading > 0f) Bar(reading, colors.reading, barModifier())
        if (memorization > 0f) Bar(memorization, colors.memorization, barModifier())
    }
}

@Composable
private fun Bar(fraction: Float, color: Color, modifier: Modifier) {
    Box(modifier.fillMaxWidth().testTag(GRID_PROGRESS_BAR_TAG)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().clip(RoundedCornerShape(1.dp)).background(color))
    }
}

@Composable
private fun CheckItem(text: String, checked: Boolean, icon: @Composable () -> Unit, onClick: () -> Unit) {
    AbMenuItem(text = text, onClick = onClick, icon = icon, checkable = true, checked = checked)
}
