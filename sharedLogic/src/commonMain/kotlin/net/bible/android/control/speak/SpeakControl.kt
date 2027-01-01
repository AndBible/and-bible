/*
 * Copyright (c) 2020-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.android.control.speak

import net.bible.sharedlogic.util.currentTimeMillis
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.UserNotifier
import net.bible.sharedcore.util.formatHoursMinsSecs
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedcore.log.Log

import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.page.CurrentPageManager
import net.bible.service.common.AndRuntimeException
import net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmarkWithNotes
import net.bible.service.device.speak.TextToSpeechServiceManager

import net.bible.service.sword.SwordDocumentFacade
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.BooksEvent
import org.crosswire.jsword.book.BooksListener
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.passage.Key
import org.crosswire.jsword.passage.NoSuchKeyException
import org.crosswire.jsword.passage.RangedPassage
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch


import net.bible.android.control.page.CurrentCommentaryPage
import net.bible.android.control.page.OrdinalRange
import net.bible.android.control.page.window.WindowControl
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.android.database.bookmarks.SpeakSettings
import net.bible.android.control.speak.AdvancedSpeakSettings
import net.bible.service.sword.BookAndKey
import net.bible.service.sword.BookAndKeySerialized
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * @author Martin Denham [mjdenham at gmail dot com]
 */
class SpeakControl constructor(
    private val textToSpeechServiceManager: Lazy<TextToSpeechServiceManager>,
    private val windowControl: WindowControl,
    private val platform: SpeakPlatform,
    private val notifier: UserNotifier,
    private val strings: CoreStrings,
    private val settings: AppSettings,
    private val appScope: AppCoroutineScope,
    private val advancedSpeakSettings: AdvancedSpeakSettings,
    private val launcher: OrderedLauncher,
    internal val fakeBookFactory: net.bible.service.download.FakeBookFactory,
) : KoinComponent {

    val bookmarkControl: BookmarkControl by inject()
    private var sleepJob: Job? = null
    private var sleepAt: Long? = null
    private var _speakPageManager: CurrentPageManager? = null

    private var originalSettingsBeforeMemLoop: SpeakSettings? = null
    @kotlin.concurrent.Volatile
    private var ttsInitialized = false

    /** Whether the TTS service manager has been created. Observers (the home-screen widgets) must not be the ones to create it. */
    val ttsStarted: Boolean get() = ttsInitialized
    private val ttsServiceManager: TextToSpeechServiceManager get () {
        if(!ttsInitialized)
            ttsInitialized = true
        return textToSpeechServiceManager.value
    }
    

    val speakPageManager: CurrentPageManager
        get() = _speakPageManager ?: windowControl.activeWindowPageManager

    /** See [SpeakPlatform.isSupported]: the single gate for showing speak UI. */
    val isSupported: Boolean get() = platform.isSupported

    val isCurrentDocSpeakAvailable: Boolean
        get() {
            return try {
                val docLangCode = windowControl.activeWindowPageManager.currentPage.currentDocument?.language?.code
                if(docLangCode == null) return true else ttsServiceManager.isLanguageAvailable(docLangCode)
            } catch (e: Exception) {
                Log.e(TAG, "Error checking TTS lang available")
                false
            }
        }

    val isSpeaking: Boolean
        get() = booksAvailable && ttsServiceManager.isSpeaking

    val isPaused: Boolean
        get() = booksAvailable && ttsServiceManager.isPaused

    val isStopped: Boolean
        get() = !isSpeaking && !isPaused

    /** Speech goes on, or was asked for and is still starting ([TextToSpeechServiceManager.startPending]). */
    val isStartingOrSpeaking: Boolean
        get() = isStarting || (ttsInitialized && ttsServiceManager.isSpeaking)

    /** Speech was asked for but has not begun yet. Never creates the TTS service manager. */
    val isStarting: Boolean
        get() = ttsInitialized && ttsServiceManager.startPending

    private val currentBook: Book?
        get() = speakPageManager.currentPage.currentDocument

    /** Epoch milliseconds at which the sleep timer fires, or null when no timer is scheduled. */
    val sleepTimerActivationTime: Long?
        get() = if (sleepJob == null) null else sleepAt

    private val currentlyPlayingBook: Book?
        get() = if (!booksAvailable || !ttsInitialized) null else ttsServiceManager.currentlyPlayingBook

    private val currentlyPlayingKey: Key?
        get() = if (!booksAvailable || !ttsInitialized) null else ttsServiceManager.currentlyPlayingKey

    /**
     * Stops speech when the module being spoken is deleted. The listener can fire on any thread, so the work is
     * posted to Main. The reader's active document is deliberately not consulted: only the spoken module counts.
     */
    private val booksListener = object : BooksListener {
        override fun bookAdded(ev: BooksEvent) {}

        override fun bookRemoved(ev: BooksEvent) {
            val removed = ev.book ?: return
            appScope.launch(Dispatchers.Main) { onBookRemoved(removed) }
        }
    }

    private val changeSubscriptions = net.bible.sharedcore.event.Subscriptions()

    init {
        // Cancelled by [release], when the owning Koin container closes.
        changeSubscriptions.add(SpeakChanges.changes.subscribeOnMain { change ->
            val event = change as? SpeakChange.Progress ?: return@subscribeOnMain
            speakKey = event.key
            speakBook = event.book
            // Don't synchronize page during memorization loop — stay in memorize view
            if (!isMemorizationLoop && (advancedSpeakSettings.synchronize || event.forceFollow)) {
                val book = speakPageManager.currentPage.currentDocument
                speakPageManager.setCurrentDocumentAndKey(book, event.key,false)
            }
        })
        // Synchronous, as `on` was: save() pauses, applies and continues before it returns.
        changeSubscriptions.add(SpeakSettingsChanges.changes.subscribe { ev ->
            ttsServiceManager.updateSettings(ev)
            if (!isPaused && !isSpeaking) {
                // if playback is stopped, we want to update bookmark of the verse that we are currently reading (if any)
                if (ev.updateBookmark) {
                    val playback = ev.speakSettings.playbackSettings.copy()
                    val page = windowControl.activeWindowPageManager
                    if (page.currentPage.documentCategory == net.bible.android.control.page.DocumentCategory.BIBLE) {
                        val verse = page.currentBible.singleKey
                        launcher.launch(SPEAK_KEY) { bookmarkControl.updateBookmarkPlaybackSettings(verse, playback) }
                    }
                }
            } else if (isSpeaking) {
                pause(true)
                if (ev.sleepTimerChanged) {
                    enableSleepTimer(ev.speakSettings.sleepTimer)
                }
                continueAfterPause(true)
            }
        })
        platform.attachMediaControls(this)
        Books.installed().addBooksListener(booksListener)
    }

    internal fun onBookRemoved(removed: Book) {
        // Never initialize TTS for a removal. Query the manager directly: the last Bible is already absent
        // from Books, and a pending engine start has neither the speaking nor paused flag set yet.
        // An idle manager keeps its last book; stopping it would publish a spurious SILENT, so require an active session.
        if (ttsInitialized && ttsServiceManager.hasActiveSession &&
            ttsServiceManager.currentlyPlayingBook?.initials == removed.initials) {
            Log.i(TAG, "Spoken module ${removed.initials} removed, stopping speech")
            stop(force = true)
        }
    }

    /**
     * Unregisters the global installed-books listener and the speak event subscriptions; called when the owning
     * Koin container closes (or drops this single).
     */
    fun release() {
        Books.installed().removeBooksListener(booksListener)
        changeSubscriptions.cancelAll()
    }

    protected fun finalize() {
        // Allow timer threads to be stopped on GC (good for tests)
        stopTimer()
        platform.detachMediaControls()
    }

    private var speakBook: Book? = null
    private var speakKey: Key? = null
    val speakBookAndKey: BookAndKey? get() = speakKey?.let { it as? BookAndKey ?: BookAndKey(it, speakBook) }


    /** return a list of prompt ids for the speak screen associated with the current document type
     */
    private fun resetPassageRepeatIfOutsideRange() {
        val settings = SpeakSettings.load()
        val range = settings.playbackSettings.verseRange
        val page = windowControl.activeWindowPageManager.currentPage
        val currentVerse = page.singleKey as? Verse
        
        // If singleKey is null or we don't have range playback mode, nothing to reset
        if (currentVerse == null || range == null) {
            return
        }

        // If we have range playback mode set up, and user starts playback not from within the range,
        // let's cancel the range playback mode.
        if (!(range.start.ordinal <= currentVerse.ordinal
                && range.end.ordinal >= currentVerse.ordinal)) {
            settings.playbackSettings.verseRange = null
            settings.save()
            notifier.showInfo(strings.verseRangeModeDisabled, long = true)
        }

    }

    /** Toggle speech - prepare to speak single page OR if speaking then stop speaking
     */
    fun toggleSpeak(preferLast: Boolean = false) {
        Log.i(TAG, "Speak toggle current page")
        // Continue
        when {
            isPaused -> {
                continueAfterPause()
                //Pause
            }
            isSpeaking -> {
                pause()
                // Start Speak
            }
            else -> {
                if(preferLast)
                    continueLastPosition()
                else
                    startSpeakingFromDefault()
            }
        }
    }

    private fun startSpeakingFromDefault() {
        Log.i(TAG, "startSpeakingFromDefault")
        if (!booksAvailable) {
            notifier.showInfo(strings.speakNoBooksAvailable)
            return
        }
        try {
            val page = windowControl.activeWindowPageManager.currentPage
            if(!page.isSpeakable) {
                notifier.showInfo(strings.speakNoBooksAvailable)
                return
            }
            val fromBook = page.currentDocument
            if (fromBook?.bookCategory == BookCategory.BIBLE) {
                resetPassageRepeatIfOutsideRange()
                speakBible()
            } else {
                speakGeneric()
            }

        } catch (e: Exception) {
            Log.e(TAG, "Error getting chapters to speak", e)
            notifier.showInfo(strings.speakGeneralError)
            return
        }
    }

    fun speakAny() {
        val page = speakPageManager.currentPage
        if (!page.isSpeakable) {
            notifier.showInfo(strings.speakNoBooksAvailable)
            return
        }
        val fromBook = page.currentDocument
        if (fromBook?.bookCategory == BookCategory.BIBLE) {
            resetPassageRepeatIfOutsideRange()
            speakBible()
        } else {
            speakGeneric()
        }
    }

    // By this checking, try to avoid issues with isSpeaking and isPaused causing crash if window is not yet available
    // (such as headphone switching in the initial startup screen)
    private val booksAvailable: Boolean get() = SwordDocumentFacade.bibles.isNotEmpty()

    private fun speakGeneric() {
        val page = speakPageManager.currentPage
        val fromBook = page.currentDocument
        val key =
            if(page is CurrentCommentaryPage)
                page.displayKey!!
            else page.key!!

        val bookAndKey = BookAndKey(
            key,
            fromBook,
            page.anchorOrdinal ?: OrdinalRange(0)
        )
        speakGeneric(bookAndKey)
    }
    fun speakGeneric(bookAndKey: BookAndKey) {
        if (isPaused) {
            Log.i(TAG, "Clearing paused Speak text")
            stop(willContinueAfter = true)
        }

        startSpeech { ttsServiceManager.speakGeneric(bookAndKey) }
    }

    fun speakBible(book: SwordBook, verse: Verse, force: Boolean = false) {
        // Clear cached text without losing the window chosen for this request.
        if (isPaused) {
            stop(willContinueAfter = true)
        }

        startSpeech {
            if(advancedSpeakSettings.synchronize || force) {
                speakPageManager.setCurrentDocumentAndKey(book, verse,false)
            }
            try {
                ttsServiceManager.speakBible(book, verse)
            } catch (e: Exception) {
                Log.e(TAG, "Error getting chapters to speak", e)
                throw AndRuntimeException("Error preparing Speech", e)
            }
        }
    }

    val isMemorizationLoop: Boolean get() = originalSettingsBeforeMemLoop != null

    fun speakMemorizationLoop(book: SwordBook, startVerse: Verse, endVerse: Verse) {
        if (isPaused) {
            stop()
        }

        val originalSettings = SpeakSettings.load()
        originalSettingsBeforeMemLoop = originalSettings.makeCopy()

        val memSettings = originalSettings.makeCopy()
        memSettings.playbackSettings = memSettings.playbackSettings.copy(
            speakChapterChanges = false,
            speakTitles = false,
            speakFootnotes = false,
            verseRange = VerseRange(book.versification, startVerse, endVerse),
            isMemorizationLoop = true
        )
        memSettings.save()

        startSpeech {
            // Don't synchronize page — stay in memorize view
            try {
                ttsServiceManager.speakBible(book, startVerse)
            } catch (e: Exception) {
                Log.e(TAG, "Error starting memorization loop speak", e)
                originalSettingsBeforeMemLoop?.save()
                originalSettingsBeforeMemLoop = null
                throw AndRuntimeException("Error preparing memorization loop speech", e)
            }
        }
    }

    private fun speakBible() {
        val page = speakPageManager.currentPage
        if(!page.isSpeakable) {
            notifier.showInfo(strings.speakNoBooksAvailable)
            return
        }
        val verse = page.singleKey as? Verse
        if (verse == null) {
            Log.e(TAG, "Cannot speak Bible - no valid verse key available")
            notifier.showInfo(strings.speakGeneralError)
            return
        }
        speakBible(verse)
    }

    private fun speakBible(verse: Verse) {
        speakBible(currentBook as SwordBook, verse)
    }

    private fun speakAny(bookRef: String, osisRef: String) {
        try {
            val book = Books.installed().getBook(bookRef)
            if((book as? SwordBook)?.bookCategory == BookCategory.BIBLE) {
                val verse = (book.getKey(osisRef) as RangedPassage).getVerseAt(0)
                speakBible(book, verse)
            } else {
                val key = BookAndKeySerialized.fromJSON(osisRef).resolve(fakeBookFactory)
                speakGeneric(key)
            }
        } catch (e: NoSuchKeyException) {
            Log.e(TAG, "Key not found $osisRef in $bookRef", e)
            // Fall back to default behavior instead of crashing
            startSpeakingFromDefault()
        } catch (e: Exception) {
            Log.e(TAG, "Error restoring speaking position", e)
            startSpeakingFromDefault()
        }
    }

    fun speakKeyListLegacy(book: Book, keyList: List<Key>, queue: Boolean) {
        startSpeech {
            // speak current chapter or stop speech if already speaking
            Log.i(TAG, "Tell TTS to speak")
            ttsServiceManager.speakTextLegacy(book, keyList, queue)
        }
    }

    /**
     * Moves speech backwards. [toast] names the media command ("Rewind"); the one-verse Previous
     * step of the speak bar and notification passes false, as the toast would misname it (#4091).
     */
    fun rewind(amount: SpeakSettings.RewindAmount? = null, toast: Boolean = true) {
        if (isSpeaking || isPaused) {
            Log.i(TAG, "Rewind TTS speaking")
            ttsServiceManager.rewind(amount)
            if (toast) notifier.showInfo(strings.rewind)
        }
    }

    /** Moves speech forwards; [toast] as for [rewind] ("Forward"). */
    fun forward(amount: SpeakSettings.RewindAmount? = null, toast: Boolean = true) {
        if (isSpeaking || isPaused) {
            Log.i(TAG, "Forward TTS speaking")
            ttsServiceManager.forward(amount)
            if (toast) notifier.showInfo(strings.forward)
        }
    }

    fun pause() {
        pause(willContinueAfterThis = false, toast = true)
    }



    fun pause(willContinueAfterThis: Boolean, toast: Boolean = !willContinueAfterThis) {
        if (!willContinueAfterThis) {
            stopTimer()
        }
        if (isSpeaking || isPaused) {
            Log.i(TAG, "Pause TTS speaking")
            val tts = ttsServiceManager
            tts.pause(willContinueAfterThis)
            var pauseToastText = strings.pause

            val completedSeconds = tts.pausedCompletedSeconds
            val totalSeconds = tts.pausedTotalSeconds

            if (totalSeconds > 0) {
                val timeProgress = formatHoursMinsSecs(completedSeconds) + "/" + formatHoursMinsSecs(totalSeconds)
                pauseToastText += "\n" + timeProgress
            }

            if (!willContinueAfterThis && toast) {
                notifier.showInfo(pauseToastText)
            }
            saveCurrentPosition()
        }
    }

    private fun saveCurrentPosition() {
        val bookRef = currentlyPlayingBook?.initials
        val key = currentlyPlayingKey
        val osisRef = if(key is BookAndKey) {
            key.serialized
        } else {
            key?.getOsisRef()
        }
        if(bookRef != null && osisRef != null) {
            settings.setString("lastSpeakBook",bookRef);
            settings.setString("lastSpeakRef", osisRef);
        } else {
            settings.removeString("lastSpeakBook");
            settings.removeString("lastSpeakRef");
        }
    }

    fun continueAfterPause() {
        continueAfterPause(false)
    }

    /**
     * Goes on from where speech last stopped. Does nothing while other speech is starting: the last position is still that
     * of the speech before it, and a Play button may be in view meanwhile.
     */
    fun continueLastPosition() {
        if (isStarting) {
            Log.i(TAG, "Speech is already starting")
            platform.onPlayIgnoredWhileStarting()
            return
        }
        val bookRef = settings.getString("lastSpeakBook")
        val osisRef = settings.getString("lastSpeakRef")
        Log.i(TAG, "continueLastPosition $bookRef $osisRef")
        if(bookRef != null && osisRef != null) speakAny(bookRef, osisRef)
        else startSpeakingFromDefault()
    }

    private fun continueAfterPause(automated: Boolean) {
        Log.i(TAG, "Continue TTS speaking after pause")
        if (automated) resume(automated = true) else startSpeech { resume(automated = false) }
    }

    private fun resume(automated: Boolean) {
        if(!ttsServiceManager.initialized) {
            continueLastPosition()
        } else {
            ttsServiceManager.continueAfterPause(reloadBookmark = !automated)
        }
    }

    /** [toast] false stops without the "Stop" info toast (the speak bar's dismiss X). */
    fun stop(willContinueAfter: Boolean=false, force: Boolean=false, toast: Boolean=true) {
        if(!willContinueAfter) {
            _speakPageManager = null
        }

        val wasStopped = !isSpeaking && !isPaused
        if (!force && wasStopped) {
            ttsServiceManager.invalidatePendingStart()
        } else {
            Log.i(TAG, "Stop TTS speaking")
            ttsServiceManager.shutdown(willContinueAfter)
            saveCurrentPosition()
        }
        stopTimer()
        originalSettingsBeforeMemLoop?.let {
            // Clear the loop owner before save() synchronously notifies settings listeners.
            originalSettingsBeforeMemLoop = null
            it.save()
        }
        if(toast && !force && !wasStopped) {
            notifier.showInfo(strings.stop)
        }
    }

    /**
     * Prepares the platform and runs [start]. The platform may already show that speech is coming (Android's foreground
     * service), so a [start] that led to nothing (an error, nothing to speak) is announced with the current state.
     */
    private inline fun startSpeech(start: () -> Unit) {
        prepareForSpeaking()
        try {
            start()
        } finally {
            if (!isStartingOrSpeaking) {
                SpeakChanges.notifyState(if (isPaused) SpeakPlaybackState.PAUSED else SpeakPlaybackState.SILENT)
            }
        }
    }

    private fun prepareForSpeaking() {
        // Reading the source (for example to build a menu) must not lock a future playback request.
        if (_speakPageManager == null) _speakPageManager = windowControl.activeWindowPageManager
        platform.onPrepareForSpeaking()
        enableSleepTimer(SpeakSettings.load().sleepTimer)
    }



    fun getStatusText(showFlag: Int): String {
        return if (!isSpeaking && !isPaused) {
            "- " + strings.speakStatusStopped + " -"
        } else {
            ttsServiceManager.getStatusText(showFlag)
        }
    }

    private fun enableSleepTimer(sleepTimerAmount: Int) {
        stopTimer()
        if (sleepTimerAmount > 0) {
            Log.i(TAG, "Activating sleep timer")
            notifier.showInfo(strings.sleepTimerStarted(sleepTimerAmount))
            val delayMs = (sleepTimerAmount * 60000).toLong()
            sleepAt = currentTimeMillis() + delayMs
            sleepJob = appScope.launch {
                delay(delayMs)
                // pause -> stopTimer() cancels this very job; the reset below still runs because load/save never suspend.
                pause(false, false)
                val s = SpeakSettings.load()
                s.sleepTimer = 0
                s.save()
            }
        }
    }

    private fun stopTimer() {
        sleepJob?.cancel()
        sleepJob = null
        sleepAt = null
    }

    fun sleepTimerActive(): Boolean {
        return sleepJob != null
    }

    fun speakFromBookmark(dto: BookmarkEntities.BaseBookmarkWithNotes) {
        // Found before the stop, which announces that speech goes on from another place: a failure here leaves speech as it is.
        val start: () -> Unit = when(dto) {
            is BibleBookmarkWithNotes -> {
                val book = dto.speakBook as SwordBook? ?: currentBook as SwordBook
                val verse = dto.verseRange.start
                fun() = speakBible(book, verse)
            }
            is BookmarkEntities.GenericBookmarkWithNotes -> {
                val ordinalStart = dto.ordinalStart ?: return
                val bookAndKey = BookAndKey(dto.bookKey ?: dto.originalKey!!, dto.book, OrdinalRange(ordinalStart))
                fun() = speakGeneric(bookAndKey)
            }
            else -> return
        }
        if (isSpeaking || isPaused) {
            stop(true)
        }
        start()
    }

    companion object {
        private const val TAG = "SpeakControl"
    }
}
