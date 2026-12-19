package net.bible.sharedui.desktop.assembly

import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertSame
import net.bible.sharedlogic.platform.desktop.misc.DesktopSystemAppearance
import net.bible.sharedlogic.platform.desktop.misc.PollingSystemAppearance

/** #4283: Windows must get a real system appearance (CI runs on Linux, where the answer is always light). */
class DesktopSystemAppearanceSelectionTest {
    @Test fun windowsAndMacFollowTheSystemLinuxStaysLight() {
        assertIs<PollingSystemAppearance>(desktopSystemAppearance("Windows 11"))
        assertIs<PollingSystemAppearance>(desktopSystemAppearance("Mac OS X"))
        assertSame(DesktopSystemAppearance.None, desktopSystemAppearance("Linux"))
    }
}
