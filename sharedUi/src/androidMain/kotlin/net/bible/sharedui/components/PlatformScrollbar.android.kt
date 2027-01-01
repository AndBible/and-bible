package net.bible.sharedui.components

import androidx.compose.ui.input.key.Key
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

internal actual val platformDesktopScrolling: Boolean = false

internal actual val platformContextMenuKey: Key = Key.Menu

internal actual fun Modifier.platformScrollbar(
    state: ScrollableState,
    pageKeysWithoutFocus: Boolean,
    coversLists: Boolean,
): Modifier = this

internal actual fun Modifier.fingerDragSlop(orientation: Orientation): Modifier = this

@Composable
internal actual fun FingerTouchSlop(content: @Composable (Modifier) -> Unit) = content(Modifier)
