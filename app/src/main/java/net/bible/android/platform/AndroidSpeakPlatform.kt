package net.bible.android.platform

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import net.bible.android.BibleApplication
import net.bible.android.activity.R
import net.bible.android.control.event.UserMessages
import net.bible.android.control.event.phonecall.PhoneCallMonitor
import net.bible.android.control.speak.*
import net.bible.sharedcore.platform.speak.SpeakEngine
import net.bible.sharedcore.platform.speak.SpeakEngineListener
import net.bible.android.view.activity.base.CurrentActivityHolder
import net.bible.android.view.activity.base.Dialogs
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.service.common.CommonUtils
import net.bible.service.device.speak.MediaButtonHandler
import net.bible.service.device.speak.MediaButtonsStartCopy
import net.bible.service.device.speak.TextToSpeechNotificationManager
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.nav.NavRoutes

class AndroidSpeakPlatform(private val context: Context) : SpeakPlatform {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    override val maxSpeechInputLength get() = android.speech.tts.TextToSpeech.getMaxSpeechInputLength()
    override val preferredEnginePackage: String?
        get() = try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.TTS_DEFAULT_SYNTH)
                ?.trim()?.takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            Log.w("Speak", "Unable to read preferred TTS engine from system settings", e)
            null
        }

    override fun createEngine(listener: SpeakEngineListener): SpeakEngine =
        AndroidSpeakEngine(context.applicationContext, preferredEnginePackage, listener)

    @RequiresApi(Build.VERSION_CODES.O)
    private fun newAudioFocusRequest(onFocusChange: (Boolean) -> Unit) =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setOnAudioFocusChangeListener { change ->
                Log.i("Speak", "Audio focus changed $change")
                when (change) {
                    AudioManager.AUDIOFOCUS_GAIN -> onFocusChange(true)
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> onFocusChange(false)
                }
            }.build()

    override fun requestAudioFocus(onFocusChange: (Boolean) -> Unit): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && audioFocusRequest == null) {
            val request = newAudioFocusRequest(onFocusChange)
            if (audioManager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
            audioFocusRequest = request
        }
        return true
    }
    override fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.also { audioManager.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
        }
    }
    override fun startPhoneCallMonitoring(onCallStateChanged: (Boolean) -> Unit) =
        PhoneCallMonitor.ensureMonitoringStarted(onCallStateChanged)
    override fun onPrepareForSpeaking() {
        // Discrete speech must not open system permission UI; playback works without notifications.
        CommonUtils.settings.setLong("speak-last-used", System.currentTimeMillis())
        CurrentActivityHolder.currentActivity?.volumeControlStream = AudioManager.STREAM_MUSIC
        TextToSpeechNotificationManager.prepareStart()
    }
    override fun onPlayIgnoredWhileStarting() = TextToSpeechNotificationManager.prepareStartUnlessPreparing()
    override fun attachMediaControls(control: SpeakControl) {
        // Until the app is initialized the setting answers its default.
        if (CommonUtils.initialized) MediaButtonsStartCopy.enabled = CommonUtils.settings.getBoolean(MediaButtonHandler.ENABLE_PREF, true)
        val session = AndroidMediaSession(context) { control.isSpeaking }
        // The test guard lives here (not in the common MediaButtonHandler): only the app knows it is under test.
        if (!BibleApplication.application.isRunningTests) MediaButtonHandler.initialize(control, session)
    }
    override fun detachMediaControls() = MediaButtonHandler.release()
    override fun bringReadingToFront() {
        val activity = CurrentActivityHolder.currentActivity
        val intent = NavHostComposeActivity.intentFor(activity ?: context, NavRoutes.READING).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        if (activity != null) {
            // -1 is a plain launch. Enter the host's graph interception before ActivityBase marks
            // an expected pause: in-graph navigation never pauses, so that mark would outlive it.
            activity.startActivityForResult(intent, -1)
        } else {
            context.startActivity(intent)
        }
    }
    override fun phrasesFor(languageCode: String): SpeakPhrases =
        BibleApplication.application.getLocalizedResources(languageCode).let { resources ->
            SpeakPhrases(resources.getString(R.string.speak_first), resources.getString(R.string.speak_second),
                resources.getString(R.string.speak_third), resources.getString(R.string.speak_fourth),
                resources.getString(R.string.speak_fifth), resources.getString(R.string.speak_book_changed),
                resources.getString(R.string.speak_chapter_changed),
                resources.getStringArray(R.array.speak_divinename_original).toList(),
                resources.getStringArray(R.array.speak_divinename_replace).toList())
        }

    override fun reportProblem(problem: SpeakSetupProblem) {
        when (problem) {
            SpeakSetupProblem.ENGINE_NOT_AVAILABLE -> showTtsSetupProblem(R.string.tts_engine_not_available)
            SpeakSetupProblem.LANGUAGE_NOT_AVAILABLE -> showTtsSetupProblem(R.string.tts_lang_not_available)
            SpeakSetupProblem.AUDIO_FOCUS_DENIED -> UserMessages.toast(R.string.tts_audio_focus_denied, long = true)
        }
    }

    private fun showTtsSetupProblem(msgId: Int) {
        Dialogs.showErrorMsgWithAction(msgId, R.string.open_settings) { openSystemTtsSettings() }
    }

    private fun openSystemTtsSettings() = openSystemTtsSettings(context)

}

private const val ACTION_TTS_SETTINGS = "com.android.settings.TTS_SETTINGS"

/**
 * Opens the system text-to-speech settings, or the general settings where that screen is missing.
 * Prefers the current activity over [fallbackContext]. Shared by [AndroidSpeakPlatform] and the
 * reading view's Speak sheet (`AndroidSpeakSettingsPlatform`).
 */
internal fun openSystemTtsSettings(fallbackContext: Context) {
    val context: Context = CurrentActivityHolder.currentActivity ?: fallbackContext
    val flags = if (context is Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK
    // Exception, not just ActivityNotFoundException: some OEM settings screens are not exported.
    try {
        context.startActivity(Intent(ACTION_TTS_SETTINGS).addFlags(flags))
    } catch (e: Exception) {
        Log.w("Speak", "No TTS settings screen, opening general settings", e)
        try {
            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(flags))
        } catch (e2: Exception) {
            Log.e("Speak", "No settings screen at all", e2)
        }
    }
}
