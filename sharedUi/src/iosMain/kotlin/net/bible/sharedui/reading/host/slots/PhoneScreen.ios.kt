package net.bible.sharedui.reading.host.slots

import androidx.compose.runtime.Composable
import platform.UIKit.UIDevice
import platform.UIKit.UIUserInterfaceIdiomPhone

/** An iPad, and the iPad app on a Mac, report another idiom. */
@Composable
internal actual fun isPhoneScreen(): Boolean = UIDevice.currentDevice.userInterfaceIdiom == UIUserInterfaceIdiomPhone
