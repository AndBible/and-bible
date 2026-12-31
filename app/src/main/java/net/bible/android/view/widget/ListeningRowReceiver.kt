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
package net.bible.android.view.widget

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import net.bible.android.control.widget.ListeningRow
import net.bible.service.device.speak.runSpeechStart
import net.bible.sharedcore.log.Log

/**
 * A tap on a Listening list row. The launcher sends the broadcast itself, straight from the tap, which is what lets a
 * process started by it start the speech foreground service (Android 12+).
 */
class ListeningRowReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val toggle = intent.getBooleanExtra(EXTRA_TOGGLE, false)
        val bookmarkId = intent.getStringExtra(EXTRA_BOOKMARK_ID)
        if (!toggle && bookmarkId == null) return // the footer of a shortened list
        // goAsync() is null when the receiver is not run by a broadcast (a direct call, a test).
        val pending = goAsync()
        val job = scope.launch {
            try {
                if (toggle) runSpeechStart { WidgetCommands.current.togglePlayPause() } else speakFromBookmark(bookmarkId!!)
            } catch (e: Exception) {
                Log.e(TAG, "Row tap failed", e)
            }
        }
        scope.finishAfter(job) { pending?.finish() }
    }

    companion object {
        private const val TAG = "ListeningRowReceiver"
        internal const val EXTRA_BOOKMARK_ID = "bookmarkId"
        internal const val EXTRA_TOGGLE = "toggle"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        /** The list's click template. Mutable, or the rows' [fillIn] extras would be dropped. */
        internal fun template(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, 0, Intent(context, ListeningRowReceiver::class.java).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0,
        )

        /** The row being read plays or pauses; any other row starts speaking from its bookmark. */
        internal fun fillIn(row: ListeningRow): Intent =
            if (row.current) Intent().putExtra(EXTRA_TOGGLE, true) else Intent().putExtra(EXTRA_BOOKMARK_ID, row.bookmarkId)
    }
}
