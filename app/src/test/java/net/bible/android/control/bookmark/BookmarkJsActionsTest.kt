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

package net.bible.android.control.bookmark

import net.bible.test.testAppSettings
import net.bible.test.testCoreStrings

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.page.window.WindowControl
import net.bible.android.database.IdType
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmarkWithNotes
import net.bible.android.database.bookmarks.TextContentType
import net.bible.service.cloudsync.SyncableDatabaseDefinition
import net.bible.service.cloudsync.createTriggers
import net.bible.service.db.DatabaseContainer
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.log.LogLevel
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.test.DatabaseResetter.resetDatabase
import org.crosswire.jsword.passage.VerseRangeFactory
import org.crosswire.jsword.versification.system.Versifications
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Review Focus 1: JS bookmark writes for one window apply in call order even when an earlier one
 * suspends, and different windows do not wait for each other. A gated block is queued ahead of the
 * real write so that an implementation that merely launches each call fails.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [35]) // note writes use UPSERT, which SDK 33's SQLite lacks
class BookmarkJsActionsTest {
    private val appScope = AppCoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var control: BookmarkControl
    private lateinit var actions: BookmarkJsActions
    private val errors = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val warnings = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val dao get() = DatabaseContainer.instance.bookmarkDb.bookmarkDao()

    private var previousSink: ((LogLevel, String, String, Throwable?) -> Unit)? = null

    @Before fun setUp() {
        previousSink = Log.sinkOverride
        Log.sinkOverride = { level, tag, msg, tr ->
            if (level == LogLevel.ERROR) errors += "$tag: $msg ${tr ?: ""}"
            if (level == LogLevel.WARN) warnings += "$tag: $msg"
        }
        val launcher = OrderedLauncher(appScope)
        control = BookmarkControl(mock(WindowControl::class.java), testAppSettings(), testCoreStrings(), launcher, net.bible.android.platform.androidSaxTextPolicy())
        actions = BookmarkJsActions(launcher, control)
    }

    @After fun tearDown() {
        try {
            appScope.cancel()
            resetDatabase()
        } finally {
            Log.sinkOverride = previousSink
        }
    }

    private fun bookmark(): BibleBookmarkWithNotes = runBlocking {
        control.addOrUpdateBibleBookmark(BibleBookmarkWithNotes(
            VerseRangeFactory.fromString(Versifications.instance().getVersification("KJV"), "Ps 119:1"),
            null, true, null,
        ))
    }

    private fun genericBookmark(id: IdType) = BookmarkEntities.GenericBookmark(
        id = id, key = "key", bookInitials = "Book", ordinalStart = 1, ordinalEnd = 1, startOffset = null, endOffset = null, customIcon = null,
    )

    private fun note(b: BibleBookmarkWithNotes) = runBlocking { dao.bibleBookmarkById(b.id) }?.notes

    @Test fun `later note save for the same window wins even when the earlier one is slow`() {
        val b = bookmark()
        val gate = CompletableDeferred<Unit>()
        val first = actions.launch("w") { gate.await(); control.saveBibleBookmarkNote(b.id, "a") }
        val second = actions.saveBibleBookmarkNote("w", b.id, "b", null)
        runBlocking {
            delay(300) // a launch-per-call implementation has applied "b" by now
            gate.complete(Unit)
            withTimeout(10_000) { first.join(); second.join() }
        }
        assertEquals("b", note(b))
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Test fun `delete after a slow note save for the same window leaves the bookmark gone without errors`() {
        val b = bookmark()
        val gate = CompletableDeferred<Unit>()
        val first = actions.launch("w") { gate.await(); control.saveBibleBookmarkNote(b.id, "a") }
        val second = actions.deleteBibleBookmarks("w", listOf(b.id))
        runBlocking {
            delay(300)
            gate.complete(Unit)
            withTimeout(10_000) { first.join(); second.join() }
        }
        assertNull(runBlocking { dao.bibleBookmarkById(b.id) })
        assertTrue("no ERROR expected, got $errors", errors.isEmpty())
    }

    /** An editor saves its text when it goes away, also when it goes because its bookmark or entry was deleted (#4367). */
    @Test fun `a note saved after its bookmark was deleted is skipped and does not bring it back`() {
        val b = bookmark()
        val generic = IdType()
        val label = BookmarkEntities.Label(name = "pad")
        val entry = IdType()
        runBlocking {
            // As at every start of the app, but not in tests: the log tells that the rows were deleted here.
            createTriggers(DatabaseContainer.databaseAccessorsByCategory.getValue(SyncableDatabaseDefinition.BOOKMARKS))
            dao.insert(genericBookmark(generic))
            dao.insert(label)
            dao.insert(BookmarkEntities.StudyPadTextEntry(id = entry, labelId = label.id, orderNumber = 0))
            dao.insert(BookmarkEntities.StudyPadTextEntryText(entry, "text"))
        }
        val jobs = listOf(
            actions.deleteBibleBookmarks("w", listOf(b.id)),
            actions.deleteGenericBookmarks("w", listOf(generic)),
            actions.deleteStudyPadEntry("w", entry),
            actions.saveBibleBookmarkNote("w", b.id, "late", null),
            actions.saveBibleBookmarkNote("w", b.id, null, null),
            actions.saveGenericBookmarkNote("w", generic, "late", null),
            actions.updateStudyPadTextEntryText("w", entry, "late", null),
        )
        runBlocking { withTimeout(10_000) { jobs.forEach { it.join() } } }
        assertNull(runBlocking { dao.bibleBookmarkById(b.id) })
        assertNull(runBlocking { dao.genericBookmarkById(generic) })
        assertTrue("no ERROR expected, got $errors", errors.isEmpty())
        assertEquals(warnings.toString(), 4, warnings.count { "no longer exists" in it })
    }

    /** Without sync or a copy, a text written on this device is replaced, also from a window that has an older one. */
    private fun assertEditedInPlace(save: (window: String, text: String, madeFrom: String) -> Job, stored: suspend () -> String?) {
        fun saveAndWait(window: String, text: String, madeFrom: String) = runBlocking {
            withTimeout(10_000) { save(window, text, madeFrom).join() }
            assertEquals(text, stored())
        }
        saveAndWait("a", "a", "")
        saveAndWait("a", "ab", "a")
        saveAndWait("a", "abc", "ab")
        saveAndWait("b", "from b", "a")
        val documents = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        assertEquals("nothing in Unsaved pages", emptyList<String>(), runBlocking { documents.allDocuments() }.map { it.name })
        assertTrue("no ERROR expected, got $errors", errors.isEmpty())
    }

    /** As at every start of the app, but not in tests: the log tells that this device wrote a text. */
    private fun createSyncTriggers() = runBlocking {
        createTriggers(DatabaseContainer.databaseAccessorsByCategory.getValue(SyncableDatabaseDefinition.BOOKMARKS))
    }

    @Test fun `a Bible note is edited in place`() {
        createSyncTriggers()
        val b = bookmark()
        assertEditedInPlace({ window, text, madeFrom -> actions.saveBibleBookmarkNote(window, b.id, text, madeFrom) }) {
            dao.bibleBookmarkById(b.id)?.notes
        }
    }

    @Test fun `a generic bookmark note is edited in place`() {
        createSyncTriggers()
        val id = IdType()
        runBlocking { dao.insert(genericBookmark(id)) }
        assertEditedInPlace({ window, text, madeFrom -> actions.saveGenericBookmarkNote(window, id, text, madeFrom) }) {
            dao.genericBookmarkById(id)?.notes
        }
    }

    @Test fun `a study pad text is edited in place`() {
        createSyncTriggers()
        val label = BookmarkEntities.Label(name = "pad")
        val entry = IdType()
        runBlocking {
            dao.insert(label)
            dao.insert(BookmarkEntities.StudyPadTextEntry(id = entry, labelId = label.id, orderNumber = 0))
            dao.insert(BookmarkEntities.StudyPadTextEntryText(entry, ""))
        }
        assertEditedInPlace({ window, text, madeFrom -> actions.updateStudyPadTextEntryText(window, entry, text, madeFrom) }) {
            dao.studyPadTextEntryById(entry)?.text
        }
    }

    private fun withNotesContentType(type: TextContentType, block: () -> Unit) {
        val settings = testAppSettings()
        val previous = settings.getString("notes_content_type", null)
        settings.setString("notes_content_type", type.name)
        try { block() } finally { settings.setString("notes_content_type", previous) }
    }

    /** #4400: an emptied note has no row, so its content type has to come from the editor that goes on writing it. */
    private fun assertKeepsTypeOfEditor(save: (text: String, madeFrom: String, type: TextContentType?) -> Job, storedType: suspend () -> TextContentType?) {
        fun saveAndWait(text: String, madeFrom: String, type: TextContentType?): TextContentType? = runBlocking {
            withTimeout(10_000) { save(text, madeFrom, type).join() }
            storedType()
        }
        for (editor in TextContentType.entries) {
            val setting = TextContentType.entries.first { it != editor }
            withNotesContentType(editor) { assertEquals("a new note follows the setting", editor, saveAndWait("a", "", null)) }
            withNotesContentType(setting) {
                assertEquals("edited", editor, saveAndWait("ab", "a", editor))
                assertNull("emptied", saveAndWait("", "ab", editor))
                assertEquals("written again, the setting is $setting", editor, saveAndWait("abc", "", editor))
                assertNull(saveAndWait("", "abc", editor))
                assertEquals("a new note follows the setting", setting, saveAndWait("new", "", null))
                assertNull(saveAndWait("", "new", setting))
            }
        }
        assertTrue("no ERROR expected, got $errors", errors.isEmpty())
    }

    @Test fun `a Bible note emptied and written again keeps the content type of its editor`() {
        val b = bookmark()
        assertKeepsTypeOfEditor({ text, madeFrom, type -> actions.saveBibleBookmarkNote("w", b.id, text, madeFrom, type) }) {
            dao.bibleBookmarkById(b.id)?.notesContentType
        }
    }

    @Test fun `a generic bookmark note emptied and written again keeps the content type of its editor`() {
        val id = IdType()
        runBlocking { dao.insert(genericBookmark(id)) }
        assertKeepsTypeOfEditor({ text, madeFrom, type -> actions.saveGenericBookmarkNote("w", id, text, madeFrom, type) }) {
            dao.genericBookmarkById(id)?.notesContentType
        }
    }

    /** The text and its type go together: the last save counts, also when another window wrote the note in the other type. */
    @Test fun `a note is stored in the content type of the editor that wrote it last`() {
        val b = bookmark()
        val generic = IdType()
        runBlocking {
            dao.insert(genericBookmark(generic))
            withTimeout(10_000) {
                for (type in listOf(TextContentType.MARKDOWN, TextContentType.HTML)) {
                    actions.saveBibleBookmarkNote("w", b.id, "text $type", null, type).join()
                    actions.saveGenericBookmarkNote("w", generic, "text $type", null, type).join()
                    assertEquals(type, dao.bibleBookmarkById(b.id)?.notesContentType)
                    assertEquals(type, dao.genericBookmarkById(generic)?.notesContentType)
                }
            }
        }
    }

    /** #4422: an AI edit can change the type of an entry while its editor is open. */
    @Test fun `a study pad text is stored in the content type of the editor that wrote it last`() {
        val label = BookmarkEntities.Label(name = "pad")
        val entry = IdType()
        runBlocking {
            dao.insert(label)
            dao.insert(BookmarkEntities.StudyPadTextEntry(id = entry, labelId = label.id, orderNumber = 3, indentLevel = 1))
            dao.insert(BookmarkEntities.StudyPadTextEntryText(entry, ""))
            for (type in listOf(TextContentType.MARKDOWN, TextContentType.HTML, null)) {
                withTimeout(10_000) { actions.updateStudyPadTextEntryText("w", entry, "text $type", null, type).join() }
                val stored = dao.studyPadTextEntryById(entry)!!
                assertEquals("text $type", stored.text)
                assertEquals(type ?: TextContentType.HTML, stored.contentType)
                assertEquals(3 to 1, stored.orderNumber to stored.indentLevel)
            }
        }
    }

    @Test fun `a different window does not wait for a stuck one`() {
        val b = bookmark()
        val gate = CompletableDeferred<Unit>()
        val stuck = actions.launch("w") { gate.await() }
        val other = actions.saveBibleBookmarkNote("w2", b.id, "x", null)
        runBlocking { withTimeout(10_000) { other.join() } }
        assertFalse("window w is still gated", stuck.isCompleted)
        assertEquals("x", note(b))
        gate.complete(Unit)
        runBlocking { withTimeout(10_000) { stuck.join() } }
    }

    /** Fix round 1, finding 2: "save note, then open StudyPad/MyNotes" must open on the saved note. */
    @Test fun `an open after a slow note save of the same window runs only after the save landed`() {
        val b = bookmark()
        val gate = CompletableDeferred<Unit>()
        val save = actions.launch("w") { gate.await(); control.saveBibleBookmarkNote(b.id, "saved") }
        val seen = CompletableDeferred<String?>()
        val callerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val open = actions.afterQueuedWrites("w", callerScope, Dispatchers.Default) {
                seen.complete(dao.bibleBookmarkById(b.id)?.notes)
            }
            runBlocking {
                delay(300) // an open that does not wait for the queue has run by now
                assertFalse("the open ran before the queued save", seen.isCompleted)
                gate.complete(Unit)
                withTimeout(10_000) { save.join(); open.join() }
            }
            assertEquals("saved", runBlocking { seen.await() })
        } finally {
            callerScope.cancel()
        }
    }

    /** The open runs OUTSIDE the window's queue: it may queue (and wait for) writes of its own. */
    @Test fun `an open that itself waits for a write of the same window does not deadlock`() {
        val b = bookmark()
        val callerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val open = actions.afterQueuedWrites("w", callerScope, Dispatchers.Default) {
                actions.saveBibleBookmarkNote("w", b.id, "inner", null).join()
            }
            runBlocking { withTimeout(10_000) { open.join() } }
            assertEquals("inner", note(b))
        } finally {
            callerScope.cancel()
        }
    }

    /** Minor (a): a write naming an entry deleted meanwhile is skipped with a warning, not an ERROR. */
    @Test fun `a study pad entry after a vanished entry is skipped with a warning`() {
        val label = runBlocking { control.insertOrUpdateLabel(BookmarkEntities.Label(new = true).apply { name = "Pad" }) }
        val missing = IdType()
        runBlocking { withTimeout(10_000) { actions.createStudyPadEntry("w", label.id, "journal", missing).join() } }
        assertTrue("no ERROR expected, got $errors", errors.isEmpty())
        assertTrue(warnings.toString(), warnings.any { it.startsWith("BookmarkJsActions:") && it.contains(missing.toString()) })
    }
}
