package net.bible.sharedui.reading.host.slots

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo

/**
 * True on a phone-sized screen (shortest side under 600dp). It looks at the screen, not at the app's window, so a
 * tablet in split screen is still a tablet. Always false on the desktop.
 */
@Composable
internal expect fun isPhoneScreen(): Boolean

/**
 * The height the app's window offers a bottom sheet: the window without the system bars and the cutout. The keyboard
 * is left out, as it closes when a sheet takes the focus. Zero or less while the window is not measured.
 */
@Composable
internal expect fun sheetOfferedHeightPx(): Int

/** [sheetOfferedHeightPx] as Compose itself reports the window. */
@Composable
internal fun composeWindowOfferedHeightPx(): Int {
    val density = LocalDensity.current
    val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    return LocalWindowInfo.current.containerSize.height - bars.getTop(density) - bars.getBottom(density)
}
