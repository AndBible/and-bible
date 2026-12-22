package net.bible.sharedui.reading.host.slots

import androidx.compose.ui.window.DialogProperties
import net.bible.sharedui.components.textPageDialogProperties

internal actual fun gridChooserDialogProperties(disableAnimations: Boolean): DialogProperties =
    textPageDialogProperties(dismissOnBackPress = true)
