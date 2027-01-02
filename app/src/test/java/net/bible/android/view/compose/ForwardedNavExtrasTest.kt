/*
 * Copyright (c) 2027 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */

package net.bible.android.view.compose

import android.content.Intent
import android.os.Looper
import androidx.navigation.NavHostController
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.view.activity.installzip.InstallZipEntryDecision
import net.bible.android.view.activity.installzip.installZipRedirectIntent
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.sharedcore.nav.NavRoutes
import net.bible.test.resetComposeUiDispatcher
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * What an exported entry forwards to the host must not steer its navigation: the host opens only the forwarded route.
 * A real host, so that this also fails if the navigation library starts to read other extras of its own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class ForwardedNavExtrasTest {

    private fun destinationOf(original: Intent, block: (NavHostController) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val target = installZipRedirectIntent(original, context, InstallZipEntryDecision.PickFile)!!
        resetComposeUiDispatcher()
        val controller = Robolectric.buildActivity(NavHostComposeActivity::class.java, target)
        try {
            controller.create().start().resume().visible()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
            block(
                NavHostComposeActivity::class.java.getDeclaredField("navController")
                    .apply { isAccessible = true }.get(controller.get()) as NavHostController
            )
        } finally {
            controller.close()
        }
    }

    @Test
    fun theSendersNavigationExtrasAreNotForwarded() {
        var ids = intArrayOf()
        destinationOf(Intent()) { nav ->
            ids = intArrayOf(nav.graph.id, nav.graph.first { it.route == NavRoutes.BACKUP }.id)
        }
        destinationOf(Intent().putExtra("android-support-nav:controller:deepLinkIds", ids)) { nav ->
            assertEquals(NavRoutes.INSTALL_ZIP_PATTERN, nav.currentDestination?.route)
        }
    }
}
