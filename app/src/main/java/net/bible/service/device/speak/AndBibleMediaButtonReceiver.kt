/*
 * Copyright (c) 2022-2022 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.service.device.speak

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.core.content.IntentCompat
import androidx.media.session.MediaButtonReceiver
import net.bible.android.platform.AndroidMediaSession
import net.bible.android.control.speak.SpeakControl
import net.bible.service.common.CommonUtils
import net.bible.sharedcore.log.Log
import org.koin.mp.KoinPlatform

class AndBibleMediaButtonReceiver: BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        // #4176: with the calculator on, a button does not open the app to begin speech. In a process that has not opened
        // the app nothing plays that the button could control, unless a widget or the notification is starting it. A process
        // that a widget's redraw has opened counts as open: the button works there as before.
        if (!CommonUtils.initialized && CommonUtils.showCalculator && !TextToSpeechNotificationManager.isPreparing) {
            Log.i("MediaButtons", "Ignored in a new process while the calculator is on")
            return
        }
        // The release of the button follows its press at once, while the service of the press may still be on its way up.
        if (!CommonUtils.initialized && (intent.canStartSpeech || TextToSpeechNotificationManager.isPreparing)) {
            startSpeechInNewProcess(asksLater = true) { handle(intent) } // the session calls back a moment later
        } else if (CommonUtils.initializeAppForHeadlessEntry()) {
            handle(intent)
        }
    }

    private fun handle(intent: Intent?) {
        Log.i("MediaButtons", "MediaButtonReceiver onReceive")
        // The media session comes with the speech control, which nothing else may have created yet in a new process.
        KoinPlatform.getKoin().get<SpeakControl>()
        AndroidMediaSession.current?.let { MediaButtonReceiver.handleIntent(it.ms, intent) }
    }

    private val Intent?.canStartSpeech: Boolean get() {
        val event = this?.let { IntentCompat.getParcelableExtra(it, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) } ?: return false
        // With the media buttons switched off the press does nothing, so no service either.
        return event.action == KeyEvent.ACTION_DOWN && event.keyCode in START_KEYS && MediaButtonsStartCopy.enabled
    }

    private companion object {
        val START_KEYS = setOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK)
    }
}
