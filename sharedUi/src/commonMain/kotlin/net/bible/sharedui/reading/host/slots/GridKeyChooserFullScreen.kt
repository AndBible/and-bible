package net.bible.sharedui.reading.host.slots

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import net.bible.android.view.activity.navigation.layoutGrid
import net.bible.android.view.activity.navigation.orderGridButtons
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import net.bible.sharedcore.navigation.GridChoosePassageController
import net.bible.sharedcore.navigation.GridOption
import net.bible.sharedcore.navigation.GridOptions
import net.bible.sharedcore.navigation.GridStep
import net.bible.sharedui.PlatformBackHandler
import net.bible.sharedui.components.AbTopAppBar
import net.bible.sharedui.components.LocalBarFontScaleCap
import net.bible.sharedui.components.AbTopBarTitle
import net.bible.sharedui.components.DialogEdgeToEdge
import net.bible.sharedui.components.NoDialogDim
import net.bible.sharedui.components.MirrorHostSystemBars
import net.bible.sharedui.components.OutsideSheetCap
import net.bible.sharedui.components.EscapeClosesDialog
import net.bible.sharedui.components.SilenceLayerHoverOnClose
import net.bible.sharedui.components.TrackOverlay
import net.bible.sharedui.components.rememberLayerHoverSnapshot
import net.bible.sharedui.theme.LocalDisableAnimations
import net.bible.sharedui.navigation.GridChoosePassageContent
import net.bible.sharedui.navigation.FILLED_CELL_PADDING
import net.bible.sharedui.navigation.GRID_PADDING
import net.bible.sharedui.navigation.GridOptionsOverflow
import net.bible.sharedui.navigation.fillingColumns
import net.bible.sharedui.navigation.gridChromePx
import net.bible.sharedui.navigation.rememberGridCellNeeds
import net.bible.sharedui.theme.LocalSystemBarSync

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GridKeyChooserFullScreen(
    controller: GridChoosePassageController,
    fallbackTitle: String,
    onClose: () -> Unit,
    state: LazyGridState,
    shownIdentity: Array<Any?>,
    portrait: Boolean?,
    options: GridOptions,
    onToggle: (GridOption) -> Unit,
) {
    TrackOverlay()
    val hoverBefore = rememberLayerHoverSnapshot()
    val ui by controller.ui.collectAsState()
    val rendered = ui
    val back = { if (!controller.back()) onClose() }
    GridChooserDialog(disableAnimations = LocalDisableAnimations.current, onDismissRequest = back) {
        OutsideSheetCap {
            EscapeClosesDialog()
            NoDialogDim()
            MirrorHostSystemBars()
            DialogEdgeToEdge(darkIcons = TopAppBarDefaults.topAppBarColors().containerColor.luminance() > 0.5f)
            PlatformBackHandler(enabled = true, onBack = back)
            // The dialog owns its own window; its app bar must not recolour the activity's bars.
            CompositionLocalProvider(LocalSystemBarSync provides { _, _ -> }) {
                Surface(
                    Modifier.fillMaxSize().testTag("gridKeyChooserFullScreen"),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Column(Modifier.fillMaxSize()) {
                        AbTopAppBar(
                            title = { AbTopBarTitle(rendered?.title ?: fallbackTitle) },
                            onNavigateUp = back,
                            actions = {
                                if (rendered?.step == GridStep.BOOK) {
                                    GridOptionsOverflow(rendered, options, onToggle)
                                }
                            },
                            height = lowBarHeight(),
                        )
                        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.navigationBars)
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
                            // Until the host is measured, keep the controller's layout rather than
                            // interpreting an empty window as landscape.
                            val adjusted = if (rendered != null && portrait != null) {
                                val oldColumns = rendered.columns.coerceAtLeast(1)
                                val rows = (rendered.buttons.size + oldColumns - 1) / oldColumns
                                val raw = if (options.ltr || rendered.sections != null) rendered.buttons.filterNotNull() else {
                                    (0 until oldColumns).flatMap { col ->
                                        (0 until rows).mapNotNull { row -> rendered.buttons.getOrNull(row * oldColumns + col) }
                                    }
                                }
                                val layout = layoutGrid(raw.size, portrait, rendered.step == GridStep.BOOK)
                                val classic = rendered.copy(columns = layout.columns, buttons = raw, minRows = layout.rows)
                                val density = LocalDensity.current
                                val columns = with(density) {
                                    fillingColumns(
                                        classic, constraints.maxWidth - GRID_PADDING.roundToPx() * 2,
                                        constraints.maxHeight - gridChromePx(classic, density),
                                        rememberGridCellNeeds(classic), density, FILLED_CELL_PADDING.roundToPx(),
                                    )
                                }
                                rendered.copy(columns = columns, minRows = layout.rows,
                                    buttons = orderGridButtons(raw, columns, options.ltr))
                            } else rendered
                            // The cells may be lower than Material's 48dp, which would shift them by its rounding.
                            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                                GridChoosePassageContent(
                                    adjusted,
                                    { id -> if (rendered != null) controller.pick(id, rendered) },
                                    Modifier.fillMaxSize(),
                                    state = state,
                                    fitContentHeight = false,
                                    shownIdentity = shownIdentity,
                                    fillExactly = true,
                                    highContrast = options.highContrast,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    SilenceLayerHoverOnClose(hoverBefore)
}

/** The lowest title bar that holds its icons and its title: the room it saves goes to the buttons. */
@Composable
private fun lowBarHeight(): Dp {
    // The bar draws its title under the host's font cap (CappedBarFontScale).
    val current = LocalDensity.current
    val density = Density(current.density, minOf(current.fontScale, LocalBarFontScaleCap.current))
    val title = with(density) { MaterialTheme.typography.titleLarge.lineHeight.toDp() }
    return maxOf(48.dp, title + 4.dp)
}
