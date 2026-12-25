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

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import android.view.KeyEvent
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.action.ActionCallback
import java.time.Duration
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.database.bookmarks.SpeakSettings
import net.bible.android.control.speak.SPEAK_KEY
import net.bible.android.control.speak.SpeakChange
import net.bible.android.control.speak.SpeakChanges
import net.bible.android.control.speak.SpeakPlatform
import net.bible.android.control.speak.SpeakPlaybackState
import net.bible.android.platform.AndroidSpeakPlatform
import net.bible.android.view.widget.PlayPauseAction
import net.bible.android.view.widget.VerseSpeakAction
import net.bible.android.view.widget.WidgetCommands
import net.bible.android.view.widget.WidgetSpeakCommands
import net.bible.service.common.CommonUtils
import net.bible.service.device.speak.TextToSpeechNotificationManager.ForegroundService
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedcore.platform.speak.SpeakEngine
import net.bible.sharedcore.platform.speak.SpeakEngineListener
import net.bible.sharedcore.platform.speak.SpeakLanguageResult
import org.crosswire.jsword.passage.RangedPassage
import org.crosswire.jsword.passage.Verse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The foreground service comes up when speech is asked for, not when the engine is ready, and never outlives a failed start (#4378). */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en", application = TestBibleApplication::class, sdk = [TEST_SDK])
class SpeakPreparingServiceTest : SpeakIntegrationTestBase() {
    private val originalStart = TextToSpeechNotificationManager.startService
    private val starts = mutableListOf<String?>()
    private var refuse = false
    private var engineFails = false
    private var listener: SpeakEngineListener? = null

    /** The engine reports ready only when a test says so; preparing for speech is the real platform's. */
    override fun configureSpeakPlatform() {
        val languages = listOf(Locale("fi", "FI"), Locale("fi"), Locale.UK, Locale.ENGLISH).associateWith { SpeakLanguageResult.AVAILABLE }
        val fake = FakeSpeakPlatform(FakeSpeakEngine(languages))
        val real = AndroidSpeakPlatform(app)
        loadKoinModules(module {
            single<SpeakPlatform> {
                object : SpeakPlatform by fake {
                    override fun createEngine(listener: SpeakEngineListener): SpeakEngine {
                        if (engineFails) throw IllegalStateException("no engine")
                        this@SpeakPreparingServiceTest.listener = listener
                        return fake.createEngine(listener)
                    }
                    override fun onPrepareForSpeaking() = real.onPrepareForSpeaking()
                    override fun onPlayIgnoredWhileStarting() = real.onPlayIgnoredWhileStarting()
                }
            }
        })
    }

    @Before fun recordServiceStarts() {
        CommonUtils.startPlatformServices()
        SpeakChanges.notifyState(SpeakPlaybackState.SILENT) // an earlier test of this JVM may have left the service running
        ShadowLooper.idleMainLooper()
        stops()
        TextToSpeechNotificationManager.startService = { _, intent: Intent ->
            if (refuse) throw ForegroundServiceStartNotAllowedException("refused")
            starts += intent.action
        }
    }

    @After fun restoreServiceStarts() {
        WidgetCommands.override = null
        speakControl.stop()
        SpeakChanges.notifyState(SpeakPlaybackState.SILENT)
        ShadowLooper.idleMainLooper()
        TextToSpeechNotificationManager.startService = originalStart
    }

    /** The stop commands sent to the service since the last call. */
    private fun stops(): List<String?> =
        generateSequence { shadowOf(app).nextStartedService }.map { it.action }
            .filter { it == ForegroundService.STOP_FOREGROUND || it == ForegroundService.STOP_FOREGROUND_REMOVE_NOTIFICATION }.toList()

    private fun verse(ref: String = "Rom.1.1"): Verse = (book.getKey(ref) as RangedPassage).getVerseAt(0)

    private fun settle() {
        repeat(2) {
            runBlocking { GlobalContext.get().get<OrderedLauncher>().join(SPEAK_KEY) }
            ShadowLooper.idleMainLooper()
        }
    }

    private fun engineReady(success: Boolean = true) { listener!!.onInit(success); settle() }

    private fun assertStoppedAndRemoved() {
        settle()
        assertEquals(listOf(ForegroundService.STOP_FOREGROUND_REMOVE_NOTIFICATION), stops())
    }

    /** What the service shows after the command of the last start. */
    private fun shownByTheService(): Notification {
        val service = Robolectric.buildService(ForegroundService::class.java, Intent(app, ForegroundService::class.java).setAction(starts.last()))
        service.create().startCommand(0, 1)
        return shadowOf(service.get()).lastForegroundNotification
    }

    @Test fun theServiceIsInTheForegroundBeforeTheEngineIsReady() {
        speakControl.speakBible(book, verse())
        assertEquals(listOf(ForegroundService.START_SERVICE), starts)
        assertTrue(speakControl.isStarting)
        val notification = shownByTheService()
        assertEquals("Preparing to speak…", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals("only Stop works yet", listOf("Stop"), notification.actions.map { it.title.toString() })

        engineReady()
        assertTrue(speakControl.isSpeaking)
        assertFalse(speakControl.isStarting)
        assertEquals("the running service is kept", 1, starts.size)
        assertEquals(emptyList<String>(), stops())
    }

    @Test fun aNewRequestWhileSpeakingStartsNoSecondService() {
        speakControl.speakBible(book, verse())
        engineReady()
        speakControl.speakBible(book, verse("Rom.2.1"))
        settle()
        assertTrue(speakControl.isSpeaking)
        assertEquals(1, starts.size)
        assertEquals(emptyList<String>(), stops())
    }

    /** Pausing closes the engine, so going on is as slow as the first start. */
    @Test fun continuingAfterAPauseStartsTheServiceBeforeTheEngine() {
        speakControl.speakBible(book, verse())
        engineReady()
        speakControl.pause()
        speakControl.toggleSpeak(preferLast = true)
        settle() // a late paused event must not take the service down again
        assertEquals(2, starts.size)
        assertEquals(listOf(ForegroundService.STOP_FOREGROUND), stops())
        engineReady()
        assertTrue(speakControl.isSpeaking)
        assertEquals(2, starts.size)
        assertEquals(emptyList<String>(), stops())
    }

    @Test fun aFailedEngineRemovesTheService() {
        speakControl.speakBible(book, verse())
        engineReady(success = false)
        assertStoppedAndRemoved()
    }

    @Test fun anEngineThatCannotBeCreatedRemovesTheService() {
        engineFails = true
        speakControl.speakBible(book, verse())
        assertEquals(1, starts.size)
        assertStoppedAndRemoved()
        assertFalse(speakControl.isStarting)
    }

    @Test fun stopWhileTheEngineStartsRemovesTheService() {
        speakControl.speakBible(book, verse())
        speakControl.stop()
        assertStoppedAndRemoved()
    }

    @Test fun anEngineThatNeverAnswersLosesTheServiceAfterATimeLimit() {
        speakControl.speakBible(book, verse())
        settle()
        ShadowLooper.idleMainLooper(30, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("a slow device gets its time", emptyList<String>(), stops())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        assertStoppedAndRemoved()
    }

    @Test fun theTimeLimitDoesNotTouchSpeechThatBegan() {
        speakControl.speakBible(book, verse())
        engineReady()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(120))
        assertEquals(emptyList<String>(), stops())
    }

    @Test fun aRefusedEarlyStartIsTriedAgainWhenSpeechBegins() {
        refuse = true
        speakControl.speakBible(book, verse())
        settle()
        assertEquals(emptyList<String>(), starts)
        refuse = false
        engineReady()
        assertEquals(listOf(ForegroundService.START_SERVICE), starts)
    }

    /** As after an automatic resume, or a start that the system refused: speech starts and there is no service. */
    private fun startWithoutService() {
        CommonUtils.settings.setString("lastSpeakBook", book.initials)
        CommonUtils.settings.setString("lastSpeakRef", "Rom.1.1")
        refuse = true
        speakControl.speakBible(book, verse("Rom.2.1"))
        settle()
        refuse = false
        assertEquals(emptyList<String>(), starts)
        assertTrue(speakControl.isStarting)
    }

    /** The tap allows the start of the service, so it must not be wasted. */
    @Test fun playWhileSpeechStartsWithoutTheServiceAsksForIt() {
        startWithoutService()
        speakControl.continueLastPosition()
        assertEquals(listOf(ForegroundService.START_SERVICE), starts)
        engineReady()
        assertTrue(speakControl.isSpeaking)
        speakControl.pause()
        assertEquals("the old place was not started", "Rom.2.1", CommonUtils.settings.getString("lastSpeakRef", null))
    }

    @Test fun playWhileSpeechStartsWithoutTheServiceLimitsAnEngineThatNeverAnswers() {
        startWithoutService()
        speakControl.continueLastPosition()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        assertFalse(speakControl.isStarting)
        assertStoppedAndRemoved()
    }

    @Test fun playWhileSpeechStartsDoesNotRestartTheTimeLimit() {
        speakControl.speakBible(book, verse())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(40))
        speakControl.continueLastPosition()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(21))
        assertFalse(speakControl.isStarting)
        assertStoppedAndRemoved()
    }

    /** A pause that was restored in a new process has no notification; rewind and forward bring it up. */
    @Test fun progressOfPausedSpeechWithoutANotificationPostsIt() {
        speakControl.speakBible(book, verse())
        engineReady()
        speakControl.pause()
        settle()
        SpeakChanges.notifyState(SpeakPlaybackState.SILENT) // takes the notification and the service down, not the pause
        ShadowLooper.idleMainLooper()
        assertTrue(speakControl.isPaused)
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        assertEquals(null, notifications.getNotification(1))
        speakControl.forward(SpeakSettings.RewindAmount.ONE_VERSE, toast = false)
        settle()
        assertTrue("Speak" in shown().buttons())
    }

    @Test fun playAfterTheServiceWasSwipedAwayWhileSpeechStartsAsksForIt() {
        speakControl.speakBible(book, verse())
        Robolectric.buildService(ForegroundService::class.java).create().get().onTaskRemoved(null)
        speakControl.continueLastPosition()
        assertEquals(2, starts.size)
    }

    private fun tapPlay(onCommand: () -> Unit) {
        WidgetCommands.override = object : WidgetSpeakCommands {
            override fun togglePlayPause() = onCommand()
            override fun prevVerse() {}
            override fun nextVerse() {}
            override fun rewind() {}
            override fun forward() {}
            override fun stop() {}
            override fun toggleSleepTimer() {}
            override fun speakFromBookmark(id: String) {}
        }
        tap(PlayPauseAction())
    }

    private fun tap(action: ActionCallback, parameters: ActionParameters = actionParametersOf()) {
        // Not runBlocking: the action waits for the service, and the time limit of that wait needs the main looper.
        val tap = CoroutineScope(Dispatchers.Main.immediate).launch { action.onAction(app, object : GlanceId {}, parameters) }
        repeat(10) { if (!tap.isCompleted) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1)) }
        assertTrue("the tap was handled", tap.isCompleted)
    }

    /** Opening the app takes seconds of the ten that the tap allows. */
    @Test fun aWidgetTapInANewProcessStartsTheServiceBeforeTheAppIsOpened() {
        CommonUtils.initialized = false
        val initializedAtStart = mutableListOf<Boolean>()
        TextToSpeechNotificationManager.startService = { _, intent ->
            initializedAtStart += CommonUtils.initialized
            starts += intent.action
        }
        tapPlay { speakControl.speakBible(book, verse()) }
        assertEquals(listOf(false), initializedAtStart)
        settle()
        assertEquals(emptyList<String>(), stops())
        engineReady()
        assertEquals(1, starts.size)
        assertEquals(emptyList<String>(), stops())
    }

    @Test fun aWidgetTapThatSpeaksNothingRemovesTheService() {
        CommonUtils.initialized = false
        tapPlay { } // no Bible installed, the bookmark was deleted...
        assertEquals(1, starts.size)
        assertStoppedAndRemoved()
    }

    @Test fun aWidgetTapThatPausesStartsNothing() {
        speakControl.speakBible(book, verse())
        engineReady()
        tapPlay { speakControl.pause() }
        settle()
        assertEquals(1, starts.size)
        assertEquals(listOf(ForegroundService.STOP_FOREGROUND), stops())
    }

    /** A tap on another row of the Listening list. */
    @Test fun speechThatGoesOnFromAnotherPlaceKeepsTheService() {
        speakControl.speakBible(book, verse())
        engineReady()
        speakControl.stop(willContinueAfter = true)
        speakControl.speakBible(book, verse("Rom.2.1"))
        settle()
        assertTrue(speakControl.isStarting)
        engineReady()
        assertTrue(speakControl.isSpeaking)
        assertEquals(1, starts.size)
        assertEquals(emptyList<String>(), stops())
    }

    @Test fun speechThatDoesNotGoOnFromAnotherPlaceLosesTheService() {
        speakControl.speakBible(book, verse())
        engineReady()
        speakControl.stop(willContinueAfter = true)
        speakControl.speakBible(book, verse("Rom.2.1"))
        settle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(120))
        assertStoppedAndRemoved()
    }

    /** Speech that began then would run in the background without the service. */
    @Test fun anEngineThatAnswersAfterTheTimeLimitDoesNotSpeak() {
        speakControl.speakBible(book, verse())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(120))
        assertFalse(speakControl.isStarting)
        engineReady()
        assertFalse(speakControl.isSpeaking)
        assertEquals(1, starts.size)
    }

    /** The service command has to return soon, and opening the app takes seconds. */
    @Test fun theAppIsOpenedAfterTheServiceCommandNotInsideIt() {
        CommonUtils.initialized = false
        WidgetCommands.override = null
        val tap = CoroutineScope(Dispatchers.Main.immediate).launch { runSpeechStart { speakControl.speakBible(book, verse()) } }
        assertEquals(1, starts.size)
        ShadowLooper.idleMainLooper()
        assertFalse("waits for the service", CommonUtils.initialized)
        // Called directly: Robolectric's startCommand also runs what the command posted.
        val service = Robolectric.buildService(ForegroundService::class.java).create().get()
        service.onStartCommand(Intent(app, ForegroundService::class.java).setAction(starts.last()), 0, 1)
        assertFalse("not inside the command", CommonUtils.initialized)
        ShadowLooper.idleMainLooper()
        assertTrue(CommonUtils.initialized && tap.isCompleted)
        assertTrue(speakControl.isStarting)
    }

    /** Android crashes the app when a start is not answered with startForeground, also when it was stopped meanwhile. */
    @Test fun aStartThatWasStoppedMeanwhileGoesToTheForegroundAndLeavesIt() {
        speakControl.speakBible(book, verse())
        speakControl.stop()
        settle()
        val service = Robolectric.buildService(ForegroundService::class.java, Intent(app, ForegroundService::class.java).setAction(starts.last()))
        service.create().startCommand(0, 1)
        shadowOf(service.get()).run {
            assertEquals("was in the foreground", 1, lastForegroundNotificationId)
            assertTrue(isForegroundStopped && notificationShouldRemoved)
        }
    }

    private fun pressMediaKey(code: Int) = AndBibleMediaButtonReceiver().onReceive(
        app, Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, code)))

    private fun recordInitializedAtStart() = mutableListOf<Boolean>().also { initialized ->
        CommonUtils.initialized = false
        TextToSpeechNotificationManager.startService = { _, intent ->
            initialized += CommonUtils.initialized
            starts += intent.action
        }
    }

    @Test fun aPlayButtonInANewProcessStartsTheServiceBeforeTheAppIsOpened() {
        val initializedAtStart = recordInitializedAtStart()
        pressMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        assertEquals(listOf(false), initializedAtStart)
        shownByTheService()
        ShadowLooper.idleMainLooper()
        assertTrue(CommonUtils.initialized)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        speakControl.speakBible(book, verse()) // the media session calls back a moment later
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertEquals(1, starts.size)
        assertEquals(emptyList<String>(), stops())
    }

    @Test fun aPlayButtonThatSpeaksNothingRemovesTheService() {
        CommonUtils.initialized = false
        pressMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertEquals(1, starts.size)
        assertStoppedAndRemoved()
    }

    @Test fun anotherMediaButtonInANewProcessStartsNoService() {
        CommonUtils.initialized = false
        pressMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        settle()
        assertEquals(emptyList<String>(), starts)
    }

    @Test fun playInTheNotificationInANewProcessStartsTheServiceBeforeTheAppIsOpened() {
        val initializedAtStart = recordInitializedAtStart()
        TextToSpeechNotificationManager.NotificationReceiver().onReceive(app, Intent("action_speak_or_pause"))
        assertEquals(false, initializedAtStart.firstOrNull())
        shownByTheService()
        ShadowLooper.idleMainLooper()
        assertTrue(CommonUtils.initialized)
    }

    /** Android 8-11 set no limit on the start, but crash an app whose service is slow, and opening the app blocks the main thread. */
    @Config(sdk = [30])
    @Test fun beforeAndroid12TheAppIsOpenedBeforeTheServiceStarts() {
        val initializedAtStart = recordInitializedAtStart()
        tapPlay { speakControl.speakBible(book, verse()) }
        assertEquals(listOf(true), initializedAtStart)
        settle()
        assertTrue(speakControl.isStarting)
        assertEquals(emptyList<String>(), stops())
    }

    /** The Speak button of the verse widget. */
    @Test fun theVerseWidgetInANewProcessStartsTheServiceBeforeTheAppIsOpened() {
        val initializedAtStart = recordInitializedAtStart()
        tap(VerseSpeakAction(), VerseSpeakAction.parameters(1, book.initials, book.versification.name, verse().ordinal))
        assertEquals(listOf(false), initializedAtStart)
        settle()
        assertTrue(speakControl.isStarting)
        engineReady()
        assertTrue(speakControl.isSpeaking)
        assertEquals(1, starts.size)
        assertEquals(emptyList<String>(), stops())
    }

    /** The Bible of the drawn verse was removed meanwhile. */
    @Test fun theVerseWidgetThatSpeaksNothingRemovesTheService() {
        CommonUtils.initialized = false
        tap(VerseSpeakAction(), VerseSpeakAction.parameters(1, "NoSuchBible", book.versification.name, verse().ordinal))
        assertEquals(1, starts.size)
        assertStoppedAndRemoved()
    }

    private fun shown(): Notification = shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(1)
    private fun Notification.buttons() = actions.map { it.title.toString() }

    /** Another notification without the media session would take the player card of Android 13+ away for that time. */
    @Test fun resumingKeepsTheMediaNotificationUntilSpeechBegins() = resume { speakControl.toggleSpeak(preferLast = true) }

    /** Play of the player card and of a media button: it stops the paused speech and asks for new speech. */
    @Test fun resumingFromTheMediaSessionKeepsTheMediaNotificationUntilSpeechBegins() = resume { speakControl.continueLastPosition() }

    private fun resume(play: () -> Unit) {
        speakControl.speakBible(book, verse())
        engineReady()
        speakControl.pause()
        settle()
        val paused = shown().buttons()
        assertEquals(5, paused.size)
        play()
        assertEquals("the service starts at once", 2, starts.size)
        assertEquals(paused, shownByTheService().buttons())
        settle()
        assertEquals(paused, shown().buttons())
        engineReady()
        assertTrue("Pause" in shown().buttons())
    }

    @Test fun speechThatGoesOnFromAnotherPlaceKeepsTheMediaNotification() {
        speakControl.speakBible(book, verse())
        engineReady()
        speakControl.stop(willContinueAfter = true)
        speakControl.speakBible(book, verse("Rom.2.1"))
        settle()
        assertTrue(speakControl.isStarting)
        assertEquals(5, shown().buttons().size)
    }

    /** The media notification that stays up has Play, and the last position is still the one of the old speech. */
    @Test fun playWhileOtherSpeechStartsDoesNotReplaceIt() {
        speakControl.speakBible(book, verse())
        engineReady()
        speakControl.pause()
        speakControl.speakBible(book, verse("Rom.2.1"))
        speakControl.toggleSpeak(preferLast = true) // the notification
        speakControl.continueLastPosition() // the media session
        settle()
        engineReady()
        assertTrue(speakControl.isSpeaking)
        speakControl.pause()
        assertEquals("Rom.2.1", CommonUtils.settings.getString("lastSpeakRef", null))
    }

    /** It would be taken for the notification of paused speech by the next start. */
    @Test fun lateProgressAfterAStopPostsNoNotification() {
        speakControl.speakBible(book, verse())
        engineReady()
        speakControl.stop()
        settle()
        SpeakChanges.notifyProgress(SpeakChange.Progress(book, verse(), TextCommand("old text")))
        ShadowLooper.idleMainLooper()
        speakControl.speakBible(book, verse())
        assertEquals(listOf("Stop"), shownByTheService().buttons())
    }

    @Test fun speechAfterAStopIsPreparedWithItsOwnNotification() {
        speakControl.speakBible(book, verse())
        engineReady()
        speakControl.stop()
        settle()
        speakControl.speakBible(book, verse())
        assertEquals(listOf("Stop"), shownByTheService().buttons())
    }

    /** The events of the old speech can arrive after a new start was asked for. */
    @Test fun lateProgressOfTheOldSpeechDoesNotReplaceThePreparingNotification() {
        speakControl.speakBible(book, verse())
        TextToSpeechNotificationManager.refreshInstanceForLocale() // posts it, as the service would
        assertEquals(listOf("Stop"), shown().buttons())
        SpeakChanges.notifyProgress(SpeakChange.Progress(book, verse(), TextCommand("old text")))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("Stop"), shown().buttons())
    }

    /** Swiped away from Recents: the service is gone, although the process may live on. */
    @Test fun speechAfterTheServiceWasSwipedAwayStartsItAgain() {
        speakControl.speakBible(book, verse())
        engineReady()
        Robolectric.buildService(ForegroundService::class.java).create().get().onTaskRemoved(null)
        speakControl.stop(willContinueAfter = true)
        speakControl.speakBible(book, verse("Rom.2.1"))
        settle()
        assertEquals(2, starts.size)
    }

    @Test fun aLateStartCommandKeepsThePausedNotification() {
        speakControl.speakBible(book, verse())
        engineReady()
        speakControl.pause()
        settle()
        val service = Robolectric.buildService(ForegroundService::class.java).create().get()
        service.onStartCommand(Intent(app, ForegroundService::class.java).setAction(ForegroundService.START_SERVICE), 0, 1)
        val shown = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
        assertTrue(shown.any { n -> n.actions?.any { it.title == "Speak" } == true })
    }
}
