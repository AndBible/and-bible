package net.bible.sharedui.reading.host.slots

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.DialogProperties

internal expect fun gridChooserDialogProperties(disableAnimations: Boolean): DialogProperties

@Composable
internal expect fun GridChooserWindowAnimation(disableAnimations: Boolean)
