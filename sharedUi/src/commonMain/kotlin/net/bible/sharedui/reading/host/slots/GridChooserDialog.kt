package net.bible.sharedui.reading.host.slots

import androidx.compose.runtime.Composable

@Composable
internal expect fun GridChooserDialog(
    disableAnimations: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit,
)
