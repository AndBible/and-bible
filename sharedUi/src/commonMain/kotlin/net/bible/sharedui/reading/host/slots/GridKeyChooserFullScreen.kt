package net.bible.sharedui.reading.host.slots

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.LazyGridState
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.Dialog
import net.bible.sharedcore.navigation.GridChoosePassageController
import net.bible.sharedcore.navigation.GridStep
import net.bible.sharedui.PlatformBackHandler
import net.bible.sharedui.components.AbTopAppBar
import net.bible.sharedui.components.AbTopBarTitle
import net.bible.sharedui.components.DialogEdgeToEdge
import net.bible.sharedui.components.NoDialogDim
import net.bible.sharedui.components.OutsideSheetCap
import net.bible.sharedui.components.textPageDialogProperties
import net.bible.sharedui.navigation.GridChoosePassageContent
import net.bible.sharedui.navigation.GridOptionsOverflow
import net.bible.sharedui.theme.LocalSystemBarSync

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GridKeyChooserFullScreen(
    controller: GridChoosePassageController,
    fallbackTitle: String,
    onClose: () -> Unit,
    state: LazyGridState,
) {
    val ui by controller.ui.collectAsState()
    val options by controller.options.collectAsState()
    val rendered = ui
    val back = { if (!controller.back()) onClose() }
    Dialog(onDismissRequest = back, properties = textPageDialogProperties(dismissOnBackPress = true)) {
        OutsideSheetCap {
            NoDialogDim()
            DialogEdgeToEdge(darkIcons = TopAppBarDefaults.topAppBarColors().containerColor.luminance() > 0.5f)
            PlatformBackHandler(enabled = true, onBack = back)
            // The dialog owns its own window; its app bar must not recolour the activity's bars.
            CompositionLocalProvider(LocalSystemBarSync provides { _, _ -> }) {
                Surface(Modifier.fillMaxSize().testTag("gridKeyChooserFullScreen"), color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.fillMaxSize()) {
                        AbTopAppBar(
                            title = { AbTopBarTitle(rendered?.title ?: fallbackTitle) },
                            onNavigateUp = back,
                            actions = {
                                if (rendered?.step == GridStep.BOOK) {
                                    GridOptionsOverflow(rendered, options) { controller.toggle(it) }
                                }
                            },
                        )
                        GridChoosePassageContent(
                            rendered,
                            { id -> if (rendered != null) controller.pick(id, rendered) },
                            Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars),
                            state = state,
                            fitContentHeight = false,
                        )
                    }
                }
            }
        }
    }
}
