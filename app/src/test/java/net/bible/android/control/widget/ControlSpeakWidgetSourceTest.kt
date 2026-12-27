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
package net.bible.android.control.widget

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.speak.AdvancedSpeakSettings
import net.bible.android.control.speak.SpeakChange
import net.bible.android.control.speak.SpeakChanges
import net.bible.android.control.versification.BibleTraverser
import net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmarkWithNotes
import net.bible.android.database.bookmarks.BookmarkEntities.GenericBookmarkWithNotes
import net.bible.android.database.bookmarks.PlaybackSettings
import net.bible.android.database.mydocument.MyDocument
import net.bible.android.database.mydocument.MyDocumentPage
import net.bible.android.platform.AndroidWidgetStrings
import net.bible.android.platform.androidSaxTextPolicy
import net.bible.service.db.DatabaseContainer
import net.bible.service.sword.mydocument.MyDocumentBookManager
import net.bible.service.sword.mydocument.createMyDocumentBook
import net.bible.service.device.speak.TextCommand
import net.bible.test.DatabaseResetter.resetDatabase
import net.bible.test.testAppSettings
import net.bible.test.testCoreStrings
import net.bible.test.testOrderedLauncher
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.system.Versifications
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The real [ControlSpeakWidgetSource]: speak events, saved resume position and speak bookmarks over the test modules. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class ControlSpeakWidgetSourceTest {
    private val settings = testAppSettings()
    private var speakingNow = false
    private var pausedNow = false
    private lateinit var bookmarkControl: BookmarkControl
    private lateinit var source: ControlSpeakWidgetSource
    private val kjv get() = Books.installed().getBook("KJV") as SwordBook
    private val v11n get() = Versifications.instance().getVersification(kjv.versification.name)
    private var originalBook: String? = null
    private var originalRef: String? = null

    @Before fun setUp() {
        bookmarkControl = BookmarkControl(mock(WindowControl::class.java), settings, testCoreStrings(), testOrderedLauncher(), androidSaxTextPolicy())
        originalBook = settings.getString("lastSpeakBook", null)
        originalRef = settings.getString("lastSpeakRef", null)
        settings.setString("lastSpeakBook", null)
        settings.setString("lastSpeakRef", null)
        source = ControlSpeakWidgetSource(
            { speakingNow }, { pausedNow }, { null }, bookmarkControl, AdvancedSpeakSettings(settings), GlobalContext.get().get<BibleTraverser>(),
            settings, testCoreStrings(), androidSaxTextPolicy(),
        )
    }

    @After fun tearDown() {
        source.close()
        settings.setString("lastSpeakBook", originalBook)
        settings.setString("lastSpeakRef", originalRef)
        resetDatabase()
    }

    private fun speaking() { speakingNow = true }
    private fun paused() { pausedNow = true }
    private fun progress(verse: Verse, command: TextCommand? = null) =
        SpeakChanges.notifyProgress(SpeakChange.Progress(kjv, verse, command))
    private fun ps(chapter: Int, verse: Int) = Verse(v11n, BibleBook.PS, chapter, verse)

    @Test fun progressWhileSpeakingGivesPositionPercentTextAndNextVerse() = runBlocking {
        speaking()
        progress(ps(23, 2), TextCommand("He maketh me to lie down", TextCommand.TextType.NORMAL))
        val f = source.facts()
        assertEquals(SpeakPhase.SPEAKING, f.phase)
        assertTrue(f.reference!!, f.reference!!.contains("23:2"))
        assertEquals("KJV", f.translation)
        assertNotNull(f.percent)
        assertTrue(f.percent!! in 1..99)
        assertEquals("He maketh me to lie down", f.verseText)
        assertTrue("next verse is Psalm 23:3: ${f.nextVerseText}", f.nextVerseText!!.contains("restoreth"))
    }

    /**
     * The widget state is read on the app scope at any time, also during a restore (and a test's `reset()`). Closing a
     * database under that read crashes the process, so the two must exclude each other.
     */
    @Test fun theBookmarksAreNotReadWhileTheDatabasesAreReplaced() = runBlocking {
        source.facts() // Books and the speak label exist: only the bookmark read is left to wait for
        val replacing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val replacement = launch(Dispatchers.Default) {
            DatabaseContainer.aiLifetime.replace { replacing.complete(Unit); release.await() }
        }
        replacing.await()
        val read = async(Dispatchers.Default) { source.facts() }
        try {
            assertNull("read the bookmarks during the replacement", withTimeoutOrNull(1_000) { read.join() })
        } finally {
            release.complete(Unit)
        }
        replacement.join()
        assertNotNull("the read goes on afterwards", withTimeoutOrNull(10_000) { read.await() })
    }

    @Test fun titleCommandSetsTheTitleAndNormalTextKeepsIt() = runBlocking {
        speaking()
        progress(ps(23, 1), TextCommand("Psalm 23", TextCommand.TextType.TITLE))
        progress(ps(23, 1), TextCommand("The LORD is my shepherd", TextCommand.TextType.NORMAL))
        val f = source.facts()
        assertEquals("Psalm 23", f.title)
        assertEquals("The LORD is my shepherd", f.verseText)
    }

    @Test fun startingToSpeakClearsTheTitleAndStoppingClearsTheText() = runBlocking {
        speaking()
        progress(ps(23, 1), TextCommand("Psalm 23", TextCommand.TextType.TITLE))
        progress(ps(23, 1), TextCommand("The LORD", TextCommand.TextType.NORMAL))
        SpeakChanges.notifyState(net.bible.android.control.speak.SpeakPlaybackState.SPEAKING)
        assertNull(source.facts().title)
        SpeakChanges.notifyState(net.bible.android.control.speak.SpeakPlaybackState.SILENT)
        assertEquals("", source.facts().verseText)
    }

    @Test fun pausedKeepsThePositionAndText() = runBlocking {
        paused()
        progress(ps(23, 4), TextCommand("Yea, though I walk", TextCommand.TextType.NORMAL))
        SpeakChanges.notifyState(net.bible.android.control.speak.SpeakPlaybackState.PAUSED)
        val f = source.facts()
        assertEquals(SpeakPhase.PAUSED, f.phase)
        assertTrue(f.reference!!.contains("23:4"))
        assertEquals("Yea, though I walk", f.verseText)
    }

    @Test fun stoppedResumesFromTheSavedSpeakPosition() = runBlocking {
        settings.setString("lastSpeakBook", "KJV")
        settings.setString("lastSpeakRef", "Ps.23.1")
        val f = source.facts()
        assertEquals(SpeakPhase.STOPPED, f.phase)
        assertTrue(f.reference!!, f.reference!!.contains("23:1"))
        assertEquals("KJV", f.translation)
        assertNotNull(f.percent)
        assertNull("nothing is being read: no next verse", f.nextVerseText)
    }

    @Test fun stoppedWithoutASavedPositionHasNoReference() = runBlocking {
        val f = source.facts()
        assertEquals(SpeakPhase.STOPPED, f.phase)
        assertNull(f.reference)
        assertNull(f.translation)
    }

    @Test fun stoppedWithAnUnparsableSavedRefHasNoReference() = runBlocking {
        settings.setString("lastSpeakBook", "KJV")
        settings.setString("lastSpeakRef", "not a verse at all")
        assertNull(source.facts().reference)
    }

    @Test fun nonBibleBookBeingSpokenShowsItsKeyNotContinueListening() = runBlocking {
        speaking()
        val dict = Books.installed().getBook("StrongsGreek")!!
        val key = dict.getKey("G1")
        SpeakChanges.notifyProgress(SpeakChange.Progress(dict, key, null))
        val f = source.facts()
        assertEquals(key.getName(), f.reference)
        assertEquals("StrongsGreek", f.translation)
        assertNull(f.percent)
    }

    @Test fun resetForgetsAnEarlierRunsTextAndPosition() = runBlocking {
        speaking()
        progress(ps(23, 1), TextCommand("The LORD", TextCommand.TextType.NORMAL))
        source.reset()
        val f = source.facts()
        assertEquals("", f.verseText)
        assertNull(f.reference)
    }

    private suspend fun speakBookmark(range: VerseRange, bookId: String?): BibleBookmarkWithNotes {
        val b = BibleBookmarkWithNotes(range, null, true, null).apply { playbackSettings = PlaybackSettings(bookId = bookId) }
        return bookmarkControl.addOrUpdateBibleBookmark(b, setOf(bookmarkControl.speakLabel().id))
    }

    @Test fun rowsComeFromTheSpeakLabelAndTheRowBeingReadIsCurrent() = runBlocking {
        val first = speakBookmark(VerseRange(v11n, Verse(v11n, BibleBook.GEN, 1, 1), Verse(v11n, BibleBook.GEN, 1, 3)), "KJV")
        val psalm = speakBookmark(VerseRange(v11n, ps(23, 1), ps(23, 6)), "KJV")
        val otherBible = speakBookmark(VerseRange(v11n, ps(23, 1), ps(23, 6)), "FinRK")
        speaking()
        progress(ps(23, 2), TextCommand("x", TextCommand.TextType.NORMAL))
        val f = source.facts()
        assertEquals(3, f.rows.size)
        assertTrue("rows are in verse order", f.rows.first().reference.contains("Genesis 1:1") || f.rows.first().reference.startsWith("Gen"))
        assertEquals("the Psalm row of KJV is the one being read", psalm.id.toString(), f.currentBookmarkId)
        assertFalse(f.rows.any { it.current })
        assertTrue(f.rows.all { it.translation.isNotEmpty() && it.percent != null && !it.repeats })
        assertTrue(f.rows.map { it.bookmarkId }.containsAll(listOf(first.id.toString(), otherBible.id.toString())))
    }

    @Test fun lateDocumentRegistrationPopulatesTheStoppedListWithoutPlayback() = runBlocking {
        val document = MyDocument(name = "Widget test document", initials = "MyDoc_WidgetLateRegistration")
        val manager = MyDocumentBookManager
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        val scopeJob = SupervisorJob()
        val producer = SpeakWidgetStateProducer(
            CoroutineScope(scopeJob + Dispatchers.Default), source,
            AndroidWidgetStrings(org.robolectric.RuntimeEnvironment.getApplication()),
        )
        manager.unregisterDocument(document.initials)
        try {
            dao.insert(document)
            dao.insertPageWithContent(MyDocumentPage(
                documentId = document.id, pageKey = "widget-page", title = "Widget test page", orderNumber = 0,
            ), "Synthetic widget content")
            val bookmark = bookmarkControl.addOrUpdateGenericBookmark(
                GenericBookmarkWithNotes(
                    key = "widget-page", bookInitials = document.initials, ordinalStart = null, ordinalEnd = null,
                    startOffset = null, endOffset = null, playbackSettings = null, new = true,
                ), setOf(bookmarkControl.speakLabel().id),
            )
            producer.start()
            val initial = withTimeoutOrNull(10_000) { producer.state.first { it.listening.size == 1 } }
            assertNotNull("the pre-registration row was not built", initial)
            assertEquals("", initial!!.listening.single().reference)

            manager.registerDocument(document)
            val populated = withTimeoutOrNull(10_000) {
                producer.state.first { it.listening.singleOrNull()?.reference == "Widget test page" }
            }
            assertNotNull("registering the document must redraw its blank row without a playback event", populated)
            assertEquals(bookmark.id.toString(), populated!!.listening.single().bookmarkId)
            assertEquals(document.initials, populated.listening.single().translation)
            assertEquals(SpeakPhase.STOPPED, populated.phase)

            manager.unregisterDocument(document.initials)
            val removed = withTimeoutOrNull(10_000) {
                producer.state.first { it.listening.singleOrNull()?.reference == "" }
            }
            assertNotNull("removing the document must clear the stale row label without playback", removed)
            assertEquals(bookmark.id.toString(), removed!!.listening.single().bookmarkId)
            assertEquals("", removed.listening.single().translation)
        } finally {
            producer.stop()
            scopeJob.cancelAndJoin()
            manager.unregisterDocument(document.initials)
            dao.deleteDocumentWithPages(document)
        }
    }

    @Test fun registrationDuringTheFirstWidgetReadPopulatesTheRow() = runBlocking {
        val document = MyDocument(name = "Widget early registration", initials = "MyDoc_WidgetEarlyRegistration")
        val manager = MyDocumentBookManager
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        val scopeJob = SupervisorJob()
        var initialFacts: SpeakFacts? = null
        val registeringSource = object : SpeakWidgetSource by source {
            override suspend fun facts(): SpeakFacts {
                val first = initialFacts
                if (first != null) {
                    initialFacts = null
                    // Return a captured read without yielding: registration beats the old producer's collectors.
                    val book = createMyDocumentBook(document)
                    Books.installed().addBook(book)
                    // Startup may discover it before the manager: this no-event branch must also resolve the row.
                    assertEquals(book, manager.registerDocument(document))
                    return first
                }
                return source.facts()
            }
        }
        val producer = SpeakWidgetStateProducer(
            CoroutineScope(scopeJob + Dispatchers.Unconfined), registeringSource,
            AndroidWidgetStrings(org.robolectric.RuntimeEnvironment.getApplication()),
        )
        manager.unregisterDocument(document.initials)
        try {
            dao.insert(document)
            dao.insertPageWithContent(MyDocumentPage(
                documentId = document.id, pageKey = "early-page", title = "Early widget page", orderNumber = 0,
            ), "Synthetic widget content")
            bookmarkControl.addOrUpdateGenericBookmark(
                GenericBookmarkWithNotes(
                    key = "early-page", bookInitials = document.initials, ordinalStart = null, ordinalEnd = null,
                    startOffset = null, endOffset = null, playbackSettings = null, new = true,
                ), setOf(bookmarkControl.speakLabel().id),
            )
            initialFacts = source.facts()
            assertEquals("", initialFacts!!.rows.single().reference)
            producer.start()
            val populated = withTimeoutOrNull(5_000) {
                producer.state.first { it.listening.singleOrNull()?.reference == "Early widget page" }
            }
            assertNotNull("registration during the initial facts read must not strand a blank row", populated)
            assertEquals(document.initials, populated!!.listening.single().translation)
        } finally {
            producer.stop()
            scopeJob.cancelAndJoin()
            Books.installed().getBook(document.initials)?.let { Books.installed().removeBook(it) }
            dao.deleteDocumentWithPages(document)
        }
    }

    @Test fun constructionDoesNotSubscribeToBooksAndClosePreventsLateSubscription() = runBlocking {
        val registry = Books.installed()
        val listeners = registry.javaClass.superclass.getDeclaredField("listeners").apply { isAccessible = true }
        fun listenerCount() = (listeners.get(registry) as List<*>).size
        source.close()
        val before = listenerCount()
        source = ControlSpeakWidgetSource(
            { false }, { false }, { null }, bookmarkControl, AdvancedSpeakSettings(settings),
            GlobalContext.get().get<BibleTraverser>(), settings, testCoreStrings(), androidSaxTextPolicy(),
        )
        assertEquals("construction must not subscribe to installed books", before, listenerCount())
        source.close()
        source.facts()
        assertEquals("a read after close must not resurrect its book listener", before, listenerCount())
    }

    @Test fun closeUnsubscribesFromInstalledBookChanges() = runBlocking {
        val document = MyDocument(name = "Widget listener test", initials = "MyDoc_WidgetListenerRemoval")
        val manager = MyDocumentBookManager
        manager.unregisterDocument(document.initials)
        source.facts() // Start book observation and create the speak label before observing invalidations.
        val changes = Channel<Unit>(Channel.UNLIMITED)
        val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            source.changes.collect { changes.send(it) }
        }
        try {
            manager.registerDocument(document)
            assertNotNull("registering a book should invalidate the source", withTimeoutOrNull(10_000) { changes.receive() })

            manager.unregisterDocument(document.initials)
            assertNotNull("removing a book should invalidate the source", withTimeoutOrNull(10_000) { changes.receive() })

            source.close()
            manager.registerDocument(document)
            manager.unregisterDocument(document.initials)
            assertNull("book changes after close must not invalidate the source", withTimeoutOrNull(100) { changes.receive() })
        } finally {
            collector.cancelAndJoin()
            changes.close()
            manager.unregisterDocument(document.initials)
        }
    }

    @Test fun noRowIsCurrentWhileStopped() = runBlocking {
        speakBookmark(VerseRange(v11n, ps(23, 1), ps(23, 6)), "KJV")
        settings.setString("lastSpeakBook", "KJV")
        settings.setString("lastSpeakRef", "Ps.23.2")
        assertNull(source.facts().currentBookmarkId)
    }

    @Test fun repeatingBookmarkIsMarkedAsRepeats() = runBlocking {
        val b = BibleBookmarkWithNotes(VerseRange(v11n, ps(1, 1), ps(1, 2)), null, true, null).apply {
            playbackSettings = PlaybackSettings(bookId = "KJV", verseRange = VerseRange(v11n, ps(1, 1), ps(1, 2)))
        }
        bookmarkControl.addOrUpdateBibleBookmark(b, setOf(bookmarkControl.speakLabel().id))
        assertTrue(source.facts().rows.single().repeats)
    }
}
