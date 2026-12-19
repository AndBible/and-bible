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
package net.bible.android.platform

import android.content.Context
import android.net.ConnectivityManager
import net.bible.sharedcore.log.Log

/**
 * Whether the device has a connected network right now, read from [ConnectivityManager] at the moment a sync decides
 * (#4272). The network callback a reading host registers is kept for "network came back" edges only: its flag goes stale
 * once no live host receives callbacks, and a stale `false` silently dropped the screen-off sync.
 *
 * [fallback] answers if the query is refused (the manifest requests `ACCESS_NETWORK_STATE` with `minSdkVersion="24"`).
 */
fun currentNetworkAvailable(context: Context, fallback: () -> Boolean): Boolean = try {
    val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    // activeNetworkInfo also reports a network blocked for this app (background restrictions) as not connected.
    @Suppress("DEPRECATION")
    manager.activeNetworkInfo?.isConnected == true
} catch (e: SecurityException) {
    // Refused on every call where it is refused at all (API 23): say it once per process, not on every sync decision.
    if (networkQueryRefusalLogged.compareAndSet(false, true)) {
        Log.d("DeviceSync", "Network state query refused; using the network callback state")
    }
    fallback()
}

private val networkQueryRefusalLogged = java.util.concurrent.atomic.AtomicBoolean(false)
