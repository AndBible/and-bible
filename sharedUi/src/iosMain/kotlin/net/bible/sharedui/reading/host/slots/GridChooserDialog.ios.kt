package net.bible.sharedui.reading.host.slots

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import net.bible.sharedui.components.textPageDialogProperties

@OptIn(ExperimentalComposeUiApi::class)
internal fun gridChooserDialogProperties(disableAnimations: Boolean): DialogProperties =
    if (!disableAnimations) textPageDialogProperties(dismissOnBackPress = true) else DialogProperties(
        dismissOnBackPress = true,
        dismissOnClickOutside = false,
        usePlatformDefaultWidth = false,
        animateTransition = false,
    )

@Composable
internal actual fun GridChooserDialog(
    disableAnimations: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit,
) = Dialog(onDismissRequest, gridChooserDialogProperties(disableAnimations), content)
