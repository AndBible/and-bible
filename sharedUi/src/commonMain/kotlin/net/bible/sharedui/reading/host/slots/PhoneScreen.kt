package net.bible.sharedui.reading.host.slots

import androidx.compose.runtime.Composable

/**
 * True on a phone-sized screen (shortest side under 600dp). It looks at the screen, not at the app's window, so a
 * tablet in split screen is still a tablet. Always false on the desktop.
 */
@Composable
internal expect fun isPhoneScreen(): Boolean
