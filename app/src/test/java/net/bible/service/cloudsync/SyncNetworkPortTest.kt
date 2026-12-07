/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
package net.bible.service.cloudsync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkInfo
import androidx.test.core.app.ApplicationProvider
import net.bible.android.TestBibleApplication
import net.bible.android.view.activity.page.SyncNetworkState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkInfo

/**
 * #4272: the sync network gate reads the device's current connectivity, not the reading host's callback flag. The flag
 * is only as fresh as the last callback a live host received; on screen off a leave pass that read a stale `false` was
 * dropped without a trace while the device was online.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [35])
class SyncNetworkPortTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private fun withNetwork(flag: Boolean, connected: Boolean, check: (SyncNowPorts) -> Unit) {
        val state = GlobalContext.get().get<SyncNetworkState>()
        val ports = GlobalContext.get().get<SyncNowPorts>()
        val shadow = shadowOf(manager)
        @Suppress("DEPRECATION") val originalInfo = manager.activeNetworkInfo
        val originalFlag = state.available
        try {
            state.available = flag
            shadow.setActiveNetworkInfo(
                if (connected) ShadowNetworkInfo.newInstance(
                    NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, true,
                ) else null
            )
            check(ports)
        } finally {
            shadow.setActiveNetworkInfo(originalInfo)
            state.available = originalFlag
        }
    }

    @Test fun staleOfflineFlagDoesNotHideAConnectedNetwork() = withNetwork(flag = false, connected = true) { ports ->
        assertTrue("device is online: a stale offline callback flag must not skip the sync", ports.networkAvailable())
    }

    @Test fun staleOnlineFlagDoesNotAllowSyncWhileDisconnected() = withNetwork(flag = true, connected = false) { ports ->
        assertFalse("device is offline: a stale online callback flag must not start a sync", ports.networkAvailable())
    }
}
