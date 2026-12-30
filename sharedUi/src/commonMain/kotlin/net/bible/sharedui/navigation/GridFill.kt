package net.bible.sharedui.navigation

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.bible.sharedcore.navigation.GridUi
import net.bible.sharedcore.navigation.gridCellRows
import net.bible.sharedcore.navigation.gridCellRowsForSections
import kotlin.math.min

/** A full-screen cell this high keeps the classic column count; a lower one lets [fillingColumns] look for a better one. */
private val COMFORTABLE_CELL_HEIGHT = 40.dp

/** The space around a cell's text. */
internal val CELL_TEXT_PADDING = 2.dp

/** Both progress bars at the bottom of a cell. */
private val PROGRESS_BARS_HEIGHT = 6.dp

/** The room a filled cell keeps below its text for the bars: a long name reaches the cell's bottom, a short one does not. */
internal fun progressBarRoom(ui: GridUi): Dp = if (ui.showProgress && ui.showLongNames) PROGRESS_BARS_HEIGHT else 0.dp

/**
 * The room a cell's text needs, in pixels with the text's own padding. [labelWidth] and [height] are what the label
 * (and one line of the long name) cannot do without; [wordWidth] also keeps every word of the long names whole at
 * their smallest size, which is worth a wider cell but not a smaller label.
 */
internal data class GridCellNeeds(val labelWidth: Int, val wordWidth: Int, val height: Int)

@Composable
internal fun rememberGridCellNeeds(ui: GridUi): GridCellNeeds {
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val density = LocalDensity.current
    val label = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
    val long = MaterialTheme.typography.labelSmall.scaled(LONG_NAME_MIN_FONT_SIZE_FRACTION)
    // The late progress bars change the buttons but not their texts.
    val labels = remember(ui.buttons) { ui.buttons.mapNotNull { it?.label } }
    val longNames = remember(ui.buttons, ui.showLongNames) {
        if (ui.showLongNames) ui.buttons.mapNotNull { it?.longLabel } else emptyList()
    }
    val barRoom = progressBarRoom(ui)
    return remember(labels, longNames, label, long, density, barRoom) {
        fun width(texts: Collection<String>, style: TextStyle) = texts.distinct().maxOfOrNull {
            measurer.measure(it, style, softWrap = false, maxLines = 1, density = density).size.width
        } ?: 0
        val padding = with(density) { CELL_TEXT_PADDING.roundToPx() } * 2
        // A number is as wide as its digits: three texts instead of the 176 of Psalm 119.
        val labelWidth = width(labels.map { if (it.all(Char::isDigit)) "8".repeat(it.length) else it }, label)
        // A name without spaces (Chinese, Thai) counts as one word although it can wrap: columns only as wide as the
        // labels cut and shrink more of these names.
        val wordWidth = width(longNames.flatMap { it.split(' ') }, long)
        val height = with(density) { label.lineHeight.toPx() + if (longNames.isEmpty()) 0f else long.lineHeight.toPx() + barRoom.toPx() }
        GridCellNeeds(labelWidth + padding, maxOf(labelWidth, wordWidth) + padding, height.toInt() + 1 + padding)
    }
}

/** The style at [scale] of its size, line height included. */
internal fun TextStyle.scaled(scale: Float): TextStyle =
    if (scale == 1f) this
    else copy(fontSize = fontSize * scale, lineHeight = lineHeight * scale, letterSpacing = letterSpacing * scale)

/**
 * [style] shrunk to the largest size, in half-sp steps down to [LONG_NAME_MIN_FONT_SIZE_FRACTION] of it, at which [name]
 * shows whole in the room: at most two lines and no word broken. The smallest one when none does.
 *
 * Measured here and drawn in exactly this style. `TextAutoSize` changes the font size alone (the letter spacing and
 * line height stay), and accepts a line taller than its room or a word broken over two lines.
 */
internal fun TextMeasurer.fittingStyle(name: String, style: TextStyle, maxWidth: Int, maxHeight: Int, density: Density): TextStyle {
    val smallest = style.scaled(LONG_NAME_MIN_FONT_SIZE_FRACTION)
    var size = style.fontSize.value
    while (size > smallest.fontSize.value) {
        val candidate = style.scaled(size / style.fontSize.value)
        val wordsFit = name.split(' ').filterNot { it.breaksAnywhere() }.all {
            measure(it, candidate, softWrap = false, maxLines = 1, density = density).size.width <= maxWidth
        }
        if (wordsFit) {
            val result = measure(name, candidate, constraints = Constraints(maxWidth = maxWidth), density = density)
            if (result.lineCount <= 2 && result.size.height <= maxHeight) return candidate
        }
        size -= 0.5f
    }
    return smallest
}

/** Chinese, Japanese, Korean, Thai, Lao, Myanmar and Khmer wrap inside what no space divides. */
private fun String.breaksAnywhere(): Boolean =
    any { it.code >= 0x2E80 || it in '\u0E00'..'\u0EFF' || it in '\u1000'..'\u109F' || it in '\u1780'..'\u17FF' }

/** The rows [ui] would have in [columns] columns, at least [minRows]. */
internal fun gridRows(ui: GridUi, columns: Int, minRows: Int): Int = ui.sections?.let { sections ->
    gridCellRowsForSections(sections.map { it.size }, columns, minRows)
} ?: gridCellRows(ui.buttons.count { it != null }, columns, minRows)

/**
 * The height of each of [rows] rows that together take exactly [available] pixels: the pixels that a whole division
 * leaves over go to the first rows, one each.
 */
internal fun filledRowHeights(available: Int, rows: Int): List<Int> =
    List(rows) { available / rows + if (it < available % rows) 1 else 0 }

/** The row count a filled grid divides its height by: a short list keeps normal cells ([GridUi.minRows]) while there is room. */
internal fun filledRows(ui: GridUi, columns: Int, available: Int, needs: GridCellNeeds, density: Density, cellPadding: Int): Int {
    val comfortable = maxOf(with(density) { COMFORTABLE_CELL_HEIGHT.roundToPx() }, needs.height) + cellPadding * 2
    return gridRows(ui, columns, minRows = min(ui.minRows, available / comfortable).coerceAtLeast(1))
}

/**
 * The column count for a grid that fills a [width] x [available] pixel room without scrolling (#4411).
 *
 * The classic [GridUi.columns] stay when their cells are [COMFORTABLE_CELL_HEIGHT] high and hold their text. Otherwise
 * the best count is searched: first the one where the text fits (or shrinks the least), then the one with the largest
 * shorter side of a cell, which is what makes a button easy to hit. [cellPadding] is one side of a cell's padding.
 */
internal fun fillingColumns(ui: GridUi, width: Int, available: Int, needs: GridCellNeeds, density: Density, cellPadding: Int): Int {
    val count = ui.buttons.count { it != null }
    if (count == 0 || width <= 0 || available <= 0) return ui.columns
    fun cell(columns: Int): Pair<Int, Int> {
        val rows = filledRows(ui, columns, available, needs, density, cellPadding)
        return (width / columns - cellPadding * 2) to (available / rows - cellPadding * 2)
    }
    fun textFit(cell: Pair<Int, Int>) =
        minOf(1f, cell.first.toFloat() / needs.wordWidth, cell.second.toFloat() / needs.height)
    val classic = cell(ui.columns)
    if (classic.second >= with(density) { COMFORTABLE_CELL_HEIGHT.roundToPx() } && textFit(classic) == 1f) return ui.columns
    return (1..count).maxWith(
        compareBy({ textFit(cell(it)) }, { cell(it).run { min(first, second) } }, { it == ui.columns }, { -it }),
    )
}

/** How much a cell's text must shrink to fit; 1 when it fits as it is. */
internal fun filledTextScale(cellWidth: Int, cellHeight: Int, needs: GridCellNeeds): Float {
    val fit = minOf(cellWidth.toFloat() / needs.labelWidth, cellHeight.toFloat() / needs.height)
    // A little less than the exact share: glyph widths do not scale quite linearly.
    return if (fit >= 1f) 1f else (fit * 0.96f).coerceAtLeast(0.1f)
}
