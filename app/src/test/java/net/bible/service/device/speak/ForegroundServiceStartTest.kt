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
import android.content.Intent
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.speak.SpeakChange
import net.bible.android.control.speak.SpeakChanges
import net.bible.android.control.speak.SpeakPlaybackState
import net.bible.service.common.CommonUtils
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.passage.Key
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Android 12+ may refuse the speech foreground service; a later start must then not be skipped (#4345). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [TEST_SDK], application = TestBibleApplication::class)
class ForegroundServiceStartTest {
    private val original = TextToSpeechNotificationManager.startService
    private val starts = mutableListOf<String?>()
    private var refuse = true

    @Before fun setUp() {
        CommonUtils.startPlatformServices() // creates the notification manager when no earlier entry did
        speakState(speaking = false) // an earlier test of this JVM may have left the service running
        TextToSpeechNotificationManager.startService = { _, intent: Intent ->
            starts += intent.action
            if (refuse) throw ForegroundServiceStartNotAllowedException("refused")
        }
    }

    @After fun tearDown() {
        speakState(speaking = false)
        TextToSpeechNotificationManager.startService = original
    }

    private fun speakState(speaking: Boolean) {
        SpeakChanges.notifyState(if (speaking) SpeakPlaybackState.SPEAKING else SpeakPlaybackState.SILENT)
        ShadowLooper.idleMainLooper()
    }

    @Test fun aRefusedStartIsTriedAgainAndARunningServiceIsNot() {
        speakState(speaking = true)
        assertEquals("refused", 1, starts.size)
        refuse = false
        speakState(speaking = true)
        assertEquals("tried again", 2, starts.size)
        speakState(speaking = true)
        assertEquals("already running", 2, starts.size)
    }

    private fun progress() {
        SpeakChanges.notifyProgress(SpeakChange.Progress(mock(Book::class.java), mock(Key::class.java), speakCommand = null))
        ShadowLooper.idleMainLooper()
    }

    /** Uninterrupted speech sends no new state; the start is allowed again once the app is open. */
    @Test fun aRefusedStartIsTriedAgainAsSpeechGoesOn() {
        progress()
        assertEquals("nothing was refused", 0, starts.size)
        speakState(speaking = true)
        progress()
        assertEquals("tried again", 2, starts.size)
        refuse = false
        progress()
        progress()
        assertEquals("already running", 3, starts.size)
    }

    @Test fun aRefusedStartIsForgottenWhenSpeechPauses() {
        speakState(speaking = true)
        SpeakChanges.notifyState(SpeakPlaybackState.PAUSED)
        ShadowLooper.idleMainLooper()
        progress()
        assertEquals(1, starts.size)
    }
}
