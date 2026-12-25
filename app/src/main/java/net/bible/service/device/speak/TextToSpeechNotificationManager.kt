/*
 * Copyright (c) 2020-2022 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import net.bible.sharedcore.log.Log
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import net.bible.android.BibleApplication
import net.bible.android.BibleApplication.Companion.application
import net.bible.android.activity.R
import net.bible.android.control.speak.SpeakChange
import net.bible.android.control.speak.SpeakChanges
import net.bible.android.control.speak.SpeakControl
import net.bible.android.database.bookmarks.SpeakSettings
import net.bible.service.common.BuildVariant
import net.bible.service.common.CALC_NOTIFICATION_CHANNEL
import net.bible.service.common.CommonUtils
import net.bible.service.device.speak.BibleSpeakTextProvider.Companion.FLAG_SHOW_ALL
import net.bible.sharedcore.event.Subscriptions
import java.util.*
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

const val SPEAK_NOTIFICATIONS_CHANNEL="speak-notifications"

class TextToSpeechNotificationManager : KoinComponent {
    companion object {
        private const val ACTION_UPDATE_NOTIFICATION = "update_notification"
        private const val ACTION_SPEAK_OR_PAUSE="action_speak_or_pause"
        private const val ACTION_REWIND="action_rewind"
        private const val ACTION_PREVIOUS="action_previous"
        private const val ACTION_NEXT="action_next"
        private const val ACTION_FAST_FORWARD="action_fast_forward"
        private const val ACTION_STOP="action_stop"

        private const val TTS_NOTIFICATION_ID=1

        private const val WAKELOCK_TAG = "andbible:speak-wakelock"
        private const val TAG = "Speak/TTSService"
        /** How long the service waits in the foreground for speech that was asked for (a slow engine can take 10 s and more). */
        private const val PREPARING_LIMIT_MS = 60_000L
        /** How long a cold widget tap waits for the service before it goes on to open the app. */
        private const val SERVICE_UP_LIMIT_MS = 3_000L
        /** How long the service waits for a request that was passed on through the media session (which waits for a double press). */
        private const val PASSED_ON_LIMIT_MS = 3_000L

        /** Created on first use: the service can run before the app is opened and this manager exists. Never replaced, the service may hold it. */
        private val wakeLock: PowerManager.WakeLock by lazy {
            (application.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG)
        }

        private var foregroundNotification: Notification? = null

        /** The notification with the media controls, while one is up (speech goes on or is paused). */
        private var mediaNotification: Notification? = null

        private var instance: TextToSpeechNotificationManager? = null
        private var serviceRunning = false

        /** The system refused the last start of the service; tried again as speech goes on (allowed once the app is open). */
        private var startRefused = false

        /** Starts the foreground service; replaceable in tests, where the platform never refuses. */
        internal var startService: (Context, Intent) -> Unit = { context, intent ->
            ContextCompat.startForegroundService(context, intent)
        }

        /** [refreshForLocale] on the live instance, if one exists (F114). */
        fun refreshInstanceForLocale() {
            instance?.refreshForLocale() ?: showPreparing()
        }

        /** The service is in the foreground, or on its way there, for speech that has not begun yet. */
        private var preparing = false
        internal val isPreparing get() = preparing
        /** Completed when the service of the latest start is in the foreground. */
        private var serviceUp = CompletableDeferred<Unit>()
        private val mainHandler = Handler(Looper.getMainLooper())
        private val preparingLimit = Runnable {
            if (!preparing) return@Runnable
            val control = if (CommonUtils.initialized) instance?.speakControl else null
            if (control?.isStartingOrSpeaking == true && !control.isStarting) {
                endPreparing() // the event that says so is on its way
                return@Runnable
            }
            Log.w(TAG, "Speech did not start in time")
            // Gives up the request as well: an engine that answers later would speak in the background without the service.
            if (control?.isStarting == true) control.stop()
            if (preparing) stopPreparing()
        }

        /**
         * Speech was asked for: takes the service to the foreground at once, with a notification that says so, or with the
         * media notification when that is up: replacing it for a moment would take Android's player card away. Android 12+
         * allows that only for about 10 s after the user's tap, and the speech engine alone can take that long (#4378).
         * Does nothing when the service already runs. Main thread.
         *
         * The service goes on when speech begins, and is taken down when the start fails or is stopped (the
         * [SpeakChange.State] that follows), or after [PREPARING_LIMIT_MS].
         */
        fun prepareStart() {
            if (serviceRunning && !preparing) return
            foregroundNotification = mediaNotification ?: preparingNotification()
            startForeground()
            if (!serviceRunning) return // refused: tried again when speech begins
            preparing = true
            limitPreparing(PREPARING_LIMIT_MS)
        }

        /** [prepareStart] for a tap that asks for nothing new: a time limit that runs is not started again. */
        fun prepareStartUnlessPreparing() {
            // Not running: the app was swiped from Recents while preparing, so the limit that runs is for nothing.
            if (!preparing || !serviceRunning) prepareStart()
        }

        private fun limitPreparing(ms: Long) {
            mainHandler.removeCallbacks(preparingLimit)
            mainHandler.postDelayed(preparingLimit, ms)
        }

        /**
         * Speech stopped only to start again from another place: the running service waits for that with the notification it
         * has, as [prepareStart] does.
         */
        private fun prepareRestart() {
            preparing = true
            limitPreparing(PREPARING_LIMIT_MS)
        }

        /**
         * [prepareStart] for a process that has yet to open the app, which blocks the main thread for seconds. The service
         * needs that thread to reach the foreground, and the system crashes an app whose service does not get there soon, so
         * this waits for it first. Needs nothing of the opened app (no databases, no Koin).
         *
         * Does nothing before Android 12: a start is allowed there at any time, so the service can wait for the opened app
         * and not risk that crash.
         */
        suspend fun prepareStartBeforeAppOpens() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
            prepareStart()
            if (preparing) withTimeoutOrNull(SERVICE_UP_LIMIT_MS) { serviceUp.await() }
        }

        /** After an entry point that called [prepareStartBeforeAppOpens]: ends it when nothing is going to speak. */
        fun stopPreparingUnlessStarting() {
            if (CommonUtils.initialized && instance?.speakControl?.isStartingOrSpeaking == true) return
            if (preparing) stopPreparing()
            else if (!serviceRunning) startRefused = false // nothing speaks, so there is nothing to try again for
        }

        /** [stopPreparingUnlessStarting] after a moment, for a request that is still on its way; the request itself prolongs the time. */
        fun stopPreparingSoon() {
            if (preparing && instance?.speakControl?.isStartingOrSpeaking != true) limitPreparing(PASSED_ON_LIMIT_MS)
        }

        private fun stopPreparing() {
            endPreparing()
            startRefused = false
            stopForeground(true)
        }

        private fun endPreparing() {
            preparing = false
            mainHandler.removeCallbacks(preparingLimit)
        }

        /** Posts the preparing notification again (another language). */
        private fun showPreparing() {
            if (!preparing) return
            val notification = preparingNotification()
            foregroundNotification = notification
            (application.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(TTS_NOTIFICATION_ID, notification)
        }

        /**
         * Only Stop: the other commands do nothing until speech begins. Without the media session, because Android 13+ takes
         * the buttons of a session's notification from the session's state, which has no Stop button.
         */
        private fun preparingNotification(): Notification =
            baseNotification()
                .setStyle(MediaStyle().setShowActionsInCompactView(0))
                .addAction(generateAction(android.R.drawable.ic_menu_close_clear_cancel, application.getString(R.string.stop), ACTION_STOP))
                .setContentTitle(application.getString(if (CommonUtils.isDiscrete) R.string.speak else R.string.app_name_medium))
                .setContentText(application.getString(R.string.speak_preparing))
                .build()

        private fun mediaStyle() = MediaStyle().also { style ->
            if (!CommonUtils.isDiscrete) {
                net.bible.android.platform.AndroidMediaSession.current?.ms?.sessionToken?.let { style.setMediaSession(it) }
            }
        }

        /** What every notification of speech has: channel, icons and the intents of a tap and a swipe. */
        private fun baseNotification(): NotificationCompat.Builder {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
            val deletePendingIntent = PendingIntent.getBroadcast(application, 0,
                Intent(application, NotificationReceiver::class.java).apply { action = ACTION_STOP }, flags)
            val contentIntent = application.packageManager.getLaunchIntentForPackage(application.packageName)
            val contentPendingIntent = PendingIntent.getActivity(application, 0, contentIntent, flags)
            return NotificationCompat.Builder(application, if (BuildVariant.Appearance.isDiscrete) CALC_NOTIFICATION_CHANNEL else SPEAK_NOTIFICATIONS_CHANNEL)
                .setShowWhen(false)
                .setDeleteIntent(deletePendingIntent)
                .setContentIntent(contentPendingIntent)
                .setOnlyAlertOnce(true)
                .setSmallIcon(if (CommonUtils.isDiscrete) R.drawable.ic_baseline_headphones_24 else R.drawable.ic_ichtys)
                .setLargeIcon(artworkBitmap)
        }

        private val artworkBitmap by lazy { mediaNotificationArtwork(application) }

        private fun generateAction(icon: Int, title: String, command: String): NotificationCompat.Action {
            val intent = Intent(application, NotificationReceiver::class.java).apply {
                action = command
             }
            val pendingIntent = PendingIntent.getBroadcast(application, 0, intent, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
            return NotificationCompat.Action.Builder(icon, title, pendingIntent).build()
        }

        private fun startForeground()
        {
            if (serviceRunning) {
                Log.i(TAG, "Already foreground")
                return
            }
            val intent = Intent(application, ForegroundService::class.java)
            intent.action = ForegroundService.START_SERVICE
            serviceUp = CompletableDeferred()
            try {
                startService(application, intent)
            } catch (e: IllegalStateException) {
                // Android 12+ refuses it (ForegroundServiceStartNotAllowedException) when nothing the user did lets a
                // background app start one. Speech goes on; the next start has to try again, so the service is not running.
                if (startRefused) Log.w(TAG, "Foreground service start refused again") else Log.e(TAG, "Foreground service start refused", e)
                startRefused = true
                return
            }
            startRefused = false
            serviceRunning = true
            Log.i(TAG, "Foreground service started")
        }

        private fun stopForeground(removeNotification: Boolean = false)
        {
           if(!serviceRunning) return
           serviceRunning = false
           if (removeNotification) mediaNotification = null
           val intent = Intent(application, ForegroundService::class.java)
           intent.action = if(removeNotification) ForegroundService.STOP_FOREGROUND_REMOVE_NOTIFICATION
                           else ForegroundService.STOP_FOREGROUND
           application.startService(intent)
        }
    }

    class ForegroundService: Service() {
        companion object {
            const val START_SERVICE="action_start_service"
            const val STOP_FOREGROUND="action_stop_foreground"
            const val STOP_FOREGROUND_REMOVE_NOTIFICATION="action_stop_foreground_remove_notification"
        }

        override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
            when(intent?.action) {
                START_SERVICE -> start()
                STOP_FOREGROUND -> stop()
                STOP_FOREGROUND_REMOVE_NOTIFICATION -> stop(true)
                else -> {
                    Log.e(TAG, "Unknown action ${intent?.action} in intent $intent")
                }
            }

            return super.onStartCommand(intent, flags, startId)
        }

        @SuppressLint("WakelockTimeout")
        private fun start() {
            Log.i(TAG, "START_SERVICE")
            // The system crashes the app when a start is not answered with this, whatever has happened since the start.
            startForeground(TTS_NOTIFICATION_ID, foregroundNotification ?: preparingNotification())
            if (!serviceRunning) {
                // Stopped meanwhile, or a start that the system delivers again to a new process: nothing speaks.
                stop(true)
                if (CommonUtils.initialized) instance?.run { if (speakControl.isPaused) buildNotification(false) } // the same notification id
                return
            }
            wakeLock.acquire()
            // Posted: the tap that waits for this opens the app, which must not count as the run time of this command.
            val up = serviceUp
            mainHandler.post { up.complete(Unit) }
        }

        override fun onDestroy() {
            CommonUtils.prepareForDestruction()

            // If application is in background (no activity is active) and this service is not foreground either,
            // this service will be stopped by android some time (1 minute when I tested). App itself remains
            // running until OOM killer stops it. Because notification is bound to this service, it will be
            // removed. Thus we need to build notification again. This will be done
            // TextToSpeechNotificationManager via this intent.

            Log.i(TAG, "onDestroy")
            val intent = Intent(this, NotificationReceiver::class.java).apply {
                action = ACTION_UPDATE_NOTIFICATION
            }
            sendBroadcast(intent)
            stop()
        }

        override fun onTaskRemoved(rootIntent: Intent?) {
            Log.i(TAG, "Task removed")
            serviceRunning = false // the next speech has to start it again
            mediaNotification = null // goes with the service; onDestroy brings it back for paused speech
            stopSelf()
            super.onTaskRemoved(rootIntent)
        }

        private fun stop(removeNotification: Boolean = false) {
            Log.i(TAG, "STOP_SERVICE")
            if(wakeLock.isHeld) {
                wakeLock.release()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(if(removeNotification) STOP_FOREGROUND_REMOVE else STOP_FOREGROUND_DETACH)
            } else {
                stopForeground(removeNotification)
            }
        }

        override fun onBind(intent: Intent?): IBinder? {
            return null
        }
    }

    val speakControl: SpeakControl by inject()

    class NotificationReceiver: BroadcastReceiver() {
        val speakControl: SpeakControl by lazy { instance!!.speakControl }

        override fun onReceive(context: Context?, intent: Intent?) {
            if (!CommonUtils.initialized && intent?.action == ACTION_SPEAK_OR_PAUSE) startSpeechInNewProcess { handle(intent) }
            else if (CommonUtils.initializeAppForHeadlessEntry()) handle(intent)
        }

        private fun handle(intent: Intent?) {
            val action = intent?.action
            Log.i(TAG, "NotificationReceiver onReceive $intent $action")
            when (action) {
                ACTION_SPEAK_OR_PAUSE -> speakControl.toggleSpeak(preferLast = true)
                ACTION_FAST_FORWARD -> speakControl.forward()
                ACTION_REWIND -> speakControl.rewind()
                ACTION_PREVIOUS -> speakControl.rewind(SpeakSettings.RewindAmount.ONE_VERSE, toast = false)
                ACTION_NEXT -> speakControl.forward(SpeakSettings.RewindAmount.ONE_VERSE, toast = false)
                ACTION_STOP -> {
                    speakControl.stop()
                    stopPreparingUnlessStarting()
                }
                ACTION_UPDATE_NOTIFICATION -> {
                    if(speakControl.isPaused) {
                        instance!!.buildNotification(false)
                    }
                }
            }
        }
    }


    private val subscriptions = Subscriptions()
    private val app get() = BibleApplication.application
    /** null = the reset title, resolved live so a language change shows (F114). */
    private var currentTitle: String? = null
    private var notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private var headsetReceiver  = object: BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.getIntExtra("state", 0) == 0 && speakControl.isSpeaking) {
                    speakControl.pause()
                } else if (intent?.getIntExtra("state", 0) == 1 && speakControl.isPaused) {
                    speakControl.continueLastPosition()
                }
            }
        }

    private var currentText = ""

    private fun getString(id: Int): String {
        return app.getString(id)
    }

    init {
        Log.i(TAG, "Initialize")

        if(instance != null) {
            throw RuntimeException("This class is singleton!")
        }

        instance = this

        app.registerReceiver(headsetReceiver, IntentFilter(Intent.ACTION_HEADSET_PLUG))

        subscriptions.add(SpeakChanges.changes.subscribeOnMain { change ->
            when (change) {
                SpeakChange.Status -> refreshForLocale()
                is SpeakChange.State -> {
                    val ev = change
                    Log.i(TAG, "Speak state ${ev.speakState}")
                    // New speech is asked for right after this (or a stop is announced), so what is up now stays: the
                    // running service, or the media notification of paused speech.
                    if (ev.isTemporarilyStopped && (serviceRunning || mediaNotification != null)) {
                        currentTitle = null
                        currentText = ""
                        if (serviceRunning) prepareRestart()
                        return@subscribeOnMain
                    }
                    // Events arrive late: a pause or stop from before the start that is now under way must not end its service.
                    if (!ev.isSpeaking && speakControl.isStarting) return@subscribeOnMain
                    endPreparing()
                    if (!ev.isSpeaking) startRefused = false
                    if(!ev.isSpeaking && ev.isPaused) {
                        Log.i(TAG, "Stop foreground (pause)")
                        buildNotification(false)
                        stopForeground()
                    }
                    else if (ev.isSpeaking) {
                        buildNotification(true)
                        startForeground()
                    }
                    else {
                        shutdown()
                    }
                }
                is SpeakChange.Progress -> {
                    // Late progress of the speech before the start that is now under way, or of speech that was stopped.
                    // Paused speech has none after a restart of the process: rewind and forward bring it up.
                    val nothingUp = !serviceRunning && mediaNotification == null && !startRefused && !speakControl.isPaused
                    if ((preparing || nothingUp) && !speakControl.isSpeaking) return@subscribeOnMain
                    val ev = change
                    val speakCommand = ev.speakCommand
                    if(speakCommand is TextCommand) {
                        if(speakCommand.type == TextCommand.TextType.TITLE) {
                            currentTitle = speakCommand.text
                            if(currentTitle.isNullOrEmpty()) {
                                currentTitle = null
                            }
                        }
                        else {
                            currentText = speakCommand.text
                        }
                    }
                    buildNotification(speakControl.isSpeaking)
                    if (startRefused) startForeground()
                }
            }
        })
    }

    /** Re-posts the notification in the current language, only while it is showing (F114). */
    fun refreshForLocale() {
        when {
            !serviceRunning -> Unit
            preparing && mediaNotification == null -> showPreparing()
            else -> buildNotification(speakControl.isSpeaking)
        }
    }

    fun destroy() {
        subscriptions.cancelAll()
        app.unregisterReceiver(headsetReceiver)
        shutdown()
        instance = null
    }

    private fun shutdown() {
        Log.i(TAG, "Shutdown")
        endPreparing()
        currentTitle = null
        currentText = ""

        // In case service was no longer foreground, we need do this here.
        if(serviceRunning) {
            stopForeground(true)
        }
        else {
            mediaNotification = null
            notificationManager.cancel(TTS_NOTIFICATION_ID)
        }
    }

    private val rewindAction get() = generateAction(android.R.drawable.ic_media_rew, getString(R.string.rewind), ACTION_REWIND)
    private val prevAction get() = generateAction(android.R.drawable.ic_media_previous, getString(R.string.previous), ACTION_PREVIOUS)
    private val pauseAction get() = generateAction(android.R.drawable.ic_media_pause, getString(R.string.pause), ACTION_SPEAK_OR_PAUSE)
    private val playAction get() = run {
        val intent = Intent(app, NotificationReceiver::class.java).apply {
            action = ACTION_SPEAK_OR_PAUSE
        }
        val pendingIntent = PendingIntent.getBroadcast(app, 0, intent, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        NotificationCompat.Action.Builder(android.R.drawable.ic_media_play, getString(R.string.speak), pendingIntent).build()
    }
    private val nextAction get() = generateAction(android.R.drawable.ic_media_next, getString(R.string.next), ACTION_NEXT)
    private val forwardAction get() = generateAction(android.R.drawable.ic_media_ff, getString(R.string.forward), ACTION_FAST_FORWARD)

    private fun buildNotification(isSpeaking: Boolean) {
        val builder = baseNotification()
                .setStyle(mediaStyle().setShowActionsInCompactView(2))
                .addAction(rewindAction)
                .addAction(prevAction)
                .addAction(if(isSpeaking) pauseAction else playAction)
                .addAction(nextAction)
                .addAction(forwardAction)

        if(CommonUtils.isDiscrete) {
            builder.setContentTitle(getString(R.string.speak))
        } else {
            builder
                .setContentTitle(currentTitle ?: getString(R.string.app_name_medium))
                .setSubText(speakControl.getStatusText(FLAG_SHOW_ALL))
        }

        val sleepTime = speakControl.sleepTimerActivationTime
        if(sleepTime!=null) {
            val minutes = (sleepTime - Calendar.getInstance().timeInMillis) / 60000
            builder.setContentText(app.getString(R.string.sleep_timer_active_at, minutes.toString()))
        }
        else if(!CommonUtils.isDiscrete) {
            builder.setContentText(currentText)
        }

        val notification = builder.build()
        mediaNotification = notification
        Log.i(TAG, "Updating notification, isSpeaking: $isSpeaking")
        if(isSpeaking) {
            endPreparing()
            foregroundNotification = notification
        }
        notificationManager.notify(TTS_NOTIFICATION_ID, notification)
    }

}

/** Side length in pixels of the media notification artwork. */
internal const val MEDIA_NOTIFICATION_ARTWORK_SIZE = 512

/**
 * The large icon of the speech media notification: the AndBible artwork in the standard flavour, the calculator icon in
 * the discrete one. The drawable `media_notification_artwork` is defined per flavour (never in `main`), so the discrete
 * build cannot resolve the standard flavour's Bible image.
 */
internal fun mediaNotificationArtwork(context: Context): Bitmap =
    ContextCompat.getDrawable(context, R.drawable.media_notification_artwork)!!
        .toBitmap(MEDIA_NOTIFICATION_ARTWORK_SIZE, MEDIA_NOTIFICATION_ARTWORK_SIZE)
