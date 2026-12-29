package net.bible.sharedui.reading.host.slots

import androidx.compose.runtime.Composable

@Composable
internal actual fun isPhoneScreen(): Boolean = false

@Composable
internal actual fun sheetOfferedHeightPx(): Int = composeWindowOfferedHeightPx()
