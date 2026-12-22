package net.bible.sharedui.reading.host.slots

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import net.bible.sharedui.components.textPageDialogProperties

internal actual fun gridChooserDialogProperties(disableAnimations: Boolean): DialogProperties =
    textPageDialogProperties(dismissOnBackPress = true)

@Composable
internal actual fun GridChooserWindowAnimation(disableAnimations: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, disableAnimations) {
        val window = generateSequence(view.parent) { it.parent }
            .filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
        val previous = window?.attributes?.windowAnimations
        if (disableAnimations) window?.setWindowAnimations(0)
        onDispose {
            if (disableAnimations && previous != null) window?.setWindowAnimations(previous)
        }
    }
}
