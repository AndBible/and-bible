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
package net.bible.service.device.speak

import android.content.BroadcastReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.bible.android.control.report.StartupCrashGuard
import net.bible.android.view.widget.finishAfter
import net.bible.service.common.CommonUtils
import net.bible.sharedcore.log.Log

private const val TAG = "Speak/SpeechStart"
private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

/**
 * Opens the app and runs [block] for something the user did that can start speech: a tap on a widget, a media button, Play
 * in the notification. In a new process the app opens for seconds before [block] can ask for speech, and Android allows the
 * speech foreground service only for about 10 s after the tap (#4378): the service comes up first, and goes away again when
 * nothing is going to speak. In an open app [block] itself brings it up at once.
 *
 * [asksLater]: [block] only passes the request on, and speech is asked for soon after it returns.
 */
internal suspend fun runSpeechStart(asksLater: Boolean = false, block: suspend () -> Unit) = withContext(Dispatchers.Main.immediate) {
    try {
        if (!CommonUtils.initialized && !StartupCrashGuard.safeMode) TextToSpeechNotificationManager.prepareStartBeforeAppOpens()
        if (CommonUtils.initializeAppForHeadlessEntry()) block()
    } finally {
        if (asksLater && CommonUtils.initialized) TextToSpeechNotificationManager.stopPreparingSoon()
        else TextToSpeechNotificationManager.stopPreparingUnlessStarting()
    }
}

/** [runSpeechStart] for a broadcast in a process that has yet to open the app; keeps the broadcast open meanwhile. */
internal fun BroadcastReceiver.startSpeechInNewProcess(asksLater: Boolean = false, block: () -> Unit) {
    // goAsync() is null when the receiver is not run by a broadcast (a direct call, a test).
    val pending = goAsync()
    val job = scope.launch {
        try {
            runSpeechStart(asksLater) { block() }
        } catch (e: Exception) {
            Log.e(TAG, "Speech could not be started", e)
        }
    }
    scope.finishAfter(job) { pending?.finish() }
}

/**
 * A copy of the "media buttons" setting for a process that has yet to open the app: the setting itself is in a database,
 * which is not open then, and a Play button must not bring up the speech service when it is off (#4378). Written whenever
 * the setting is, and corrected when the media controls are attached.
 */
internal object MediaButtonsStartCopy {
    private const val KEY = "media_buttons_enabled_copy"
    var enabled: Boolean
        get() = CommonUtils.realSharedPreferences.getBoolean(KEY, true)
        set(value) { if (value != enabled) CommonUtils.realSharedPreferences.edit().putBoolean(KEY, value).apply() }
}
