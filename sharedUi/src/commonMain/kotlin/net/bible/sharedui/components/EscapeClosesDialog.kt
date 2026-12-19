package net.bible.sharedui.components

import androidx.compose.runtime.Composable

/**
 * Issue #4202: a hardware Esc that nothing in a dialog window consumed acts as that dialog's Back (sheet or dialog
 * closes, honouring `dismissOnBackPress`). A Compose dialog is its own window: the activity's Esc handling never sees
 * its keys, and Android 16 maps Esc to nothing. Must be composed inside a dialog's content; inert elsewhere, and on
 * hosts whose dialogs already take Esc.
 */
@Composable
expect fun EscapeClosesDialog()
