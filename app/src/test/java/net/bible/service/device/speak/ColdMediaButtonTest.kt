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

import android.content.Intent
import android.media.session.MediaController
import android.media.session.MediaSession
import android.os.Looper
import android.view.KeyEvent
import java.time.Duration
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.speak.SpeakChanges
import net.bible.android.control.speak.SpeakControl
import net.bible.android.control.speak.SpeakPlatform
import net.bible.android.control.speak.SpeakPlaybackState
import net.bible.android.platform.AndroidMediaSession
import net.bible.android.platform.AndroidSpeakPlatform
import net.bible.service.common.BuildVariant
import net.bible.service.common.CommonUtils
import net.bible.service.device.speak.TextToSpeechNotificationManager.ForegroundService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowMediaController
import org.robolectric.util.ReflectionHelpers

/** Robolectric has no media session service: hands a button straight to the callback of the app's session, as the service would. */
@Implements(MediaController::class)
class DeliveringMediaController : ShadowMediaController() {
    @Implementation
    fun dispatchMediaButtonEvent(event: KeyEvent): Boolean {
        val session = AndroidMediaSession.current!!.ms.mediaSession as MediaSession
        val handler = ReflectionHelpers.getField<Any>(session, "mCallback")
        val callback = ReflectionHelpers.getField<MediaSession.Callback>(handler, "mCallback")
        return callback.onMediaButtonEvent(Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, event))
    }
}

/** A media button that starts the process: only the receiver is there to create the speech control and its media session (#4378). */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en", application = TestBibleApplication::class, sdk = [TEST_SDK], shadows = [DeliveringMediaController::class])
class ColdMediaButtonTest : SpeakIntegrationTestBase() {
    private val originalStart = TextToSpeechNotificationManager.startService
    private val starts = mutableListOf<String?>()
    private var enginesCreated = 0

    override val createSpeakControl get() = false

    /** The engine never answers; the media session is the real one (the app itself leaves it out under test). */
    override fun configureSpeakPlatform() {
        val fake = FakeSpeakPlatform(FakeSpeakEngine(emptyMap()))
        val real = AndroidSpeakPlatform(app)
        loadKoinModules(module {
            single<SpeakPlatform> {
                object : SpeakPlatform by fake {
                    override fun createEngine(listener: net.bible.sharedcore.platform.speak.SpeakEngineListener) =
                        fake.createEngine(listener).also { enginesCreated++ }
                    override fun onPrepareForSpeaking() = real.onPrepareForSpeaking()
                    override fun attachMediaControls(control: SpeakControl) {
                        real.attachMediaControls(control)
                        MediaButtonHandler.initialize(control, AndroidMediaSession(app) { control.isSpeaking })
                    }
                    override fun detachMediaControls() = real.detachMediaControls()
                }
            }
        })
    }

    @Before fun newProcess() {
        CommonUtils.startPlatformServices()
        // No speech event here to clear an earlier test's state: its listeners would create the speech control.
        CommonUtils.settings.setString("lastSpeakBook", book.initials)
        CommonUtils.settings.setString("lastSpeakRef", "Rom.1.1")
        TextToSpeechNotificationManager.startService = { _, intent -> starts += intent.action }
        assertNull("nothing has created the session yet", AndroidMediaSession.current)
    }

    @After fun endSpeech() {
        CommonUtils.initialized = true
        CommonUtils.settings.setBoolean("enable_bluetooth_pref", null)
        CommonUtils.settings.setString("lastSpeakBook", null)
        CommonUtils.settings.setString("lastSpeakRef", null)
        GlobalContext.get().get<SpeakControl>().run { stop(); release() }
        MediaButtonHandler.release()
        SpeakChanges.notifyState(SpeakPlaybackState.SILENT)
        ShadowLooper.idleMainLooper()
        TextToSpeechNotificationManager.startService = originalStart
    }

    private fun pressPlay(newProcess: Boolean = true) {
        if (newProcess) CommonUtils.initialized = false
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            AndBibleMediaButtonReceiver().onReceive(app, Intent(Intent.ACTION_MEDIA_BUTTON)
                .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(action, KeyEvent.KEYCODE_MEDIA_PLAY)))
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
    }

    /** The stop commands sent to the service. */
    private fun stops(): List<String?> =
        generateSequence { shadowOf(app).nextStartedService }.map { it.action }
            .filter { it == ForegroundService.STOP_FOREGROUND || it == ForegroundService.STOP_FOREGROUND_REMOVE_NOTIFICATION }.toList()

    @Test fun playReachesTheSpeechControlThroughTheSessionThatTheReceiverCreated() {
        assumeCalculatorOff()
        pressPlay()
        assertTrue(CommonUtils.initialized)
        assertNotNull("the media session", AndroidMediaSession.current)
        assertEquals("speech was asked for once", 1, enginesCreated)
        assertTrue(GlobalContext.get().get<SpeakControl>().isStarting)
        assertEquals("the early service is kept for it", listOf(ForegroundService.START_SERVICE), starts)
        assertEquals("and not stopped", emptyList<String>(), stops())
    }

    @Test fun withMediaButtonsOffPlayStartsNoService() {
        CommonUtils.settings.setBoolean("enable_bluetooth_pref", false)
        pressPlay()
        assertEquals(emptyList<String>(), starts)
        assertEquals(0, enginesCreated)
    }

    /** The discrete flavour has the calculator always on, and then a button does not open the app. */
    private fun assumeCalculatorOff() = Assume.assumeFalse(BuildVariant.Appearance.isDiscrete)

    private fun withCalculator(block: () -> Unit) {
        CommonUtils.realSharedPreferences.edit().putBoolean("show_calculator", true).commit()
        try { block() } finally { CommonUtils.realSharedPreferences.edit().remove("show_calculator").commit() }
    }

    /** #4176 */
    @Test fun withTheCalculatorOnPlayInANewProcessStartsNothing() = withCalculator {
        pressPlay()
        assertEquals(emptyList<String>(), starts)
        assertEquals(0, enginesCreated)
        assertEquals("the app is not opened either", false, CommonUtils.initialized)
    }

    /** #4176: a widget or the notification is starting speech, so there is something for the button to control. */
    @Test fun withTheCalculatorOnPlayWorksWhileSpeechIsBeingPrepared() = withCalculator {
        CommonUtils.initialized = false
        TextToSpeechNotificationManager.prepareStart()
        assertTrue("speech is being prepared", TextToSpeechNotificationManager.isPreparing)
        pressPlay()
        assertTrue(CommonUtils.initialized)
        assertEquals("speech was asked for once", 1, enginesCreated)
    }

    @Test fun withTheCalculatorOnPlayStillWorksInAnOpenApp() = withCalculator {
        pressPlay(newProcess = false)
        assertEquals("speech was asked for once", 1, enginesCreated)
        assertEquals(listOf(ForegroundService.START_SERVICE), starts)
    }

    /** The copy that is read before the app opens is corrected from the real setting (a restored backup, an update of the app). */
    @Test fun aStaleCopyOfTheSettingIsCorrectedWhenTheAppOpens() {
        assumeCalculatorOff()
        CommonUtils.settings.setBoolean("enable_bluetooth_pref", false)
        MediaButtonsStartCopy.enabled = true
        pressPlay()
        assertEquals("the copy said that the buttons are on", 1, starts.size)
        assertEquals(false, MediaButtonsStartCopy.enabled)
        val stops = stops()
        assertTrue("the service is removed again: $stops", ForegroundService.STOP_FOREGROUND_REMOVE_NOTIFICATION in stops)
    }
}
