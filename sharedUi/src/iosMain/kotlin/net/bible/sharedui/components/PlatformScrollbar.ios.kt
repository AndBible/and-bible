package net.bible.sharedui.components

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.ui.Modifier

internal actual val platformDesktopScrolling: Boolean = false

internal actual fun Modifier.platformScrollbar(
    state: ScrollableState,
    pageKeysWithoutFocus: Boolean,
    coversLists: Boolean,
): Modifier = this
