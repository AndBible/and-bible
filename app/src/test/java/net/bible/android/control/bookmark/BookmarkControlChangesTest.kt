package net.bible.android.control.bookmark

import net.bible.test.testAppSettings
import net.bible.test.testCoreStrings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import net.bible.sharedcore.platform.OrderedLauncher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.runBlocking
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.page.window.WindowControl
import net.bible.android.database.IdType
import net.bible.android.database.LogEntry
import net.bible.android.database.LogEntryTypes
import net.bible.android.database.bookmarks.BookmarkEntities.BaseBookmarkWithNotes
import net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmarkToLabel
import net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmarkWithNotes
import net.bible.android.database.bookmarks.BookmarkEntities.GenericBookmarkToLabel
import net.bible.android.database.bookmarks.BookmarkEntities.GenericBookmarkWithNotes
import net.bible.android.database.bookmarks.BookmarkEntities.Label
import net.bible.android.database.bookmarks.TextContentType
import net.bible.android.database.bookmarks.UNLABELED_LABEL_ID
import net.bible.service.cloudsync.SyncableDatabaseDefinition
import net.bible.service.cloudsync.createTriggers
import net.bible.service.cloudsync.dropTriggers
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.exec
import net.bible.service.db.useWriterConnectionMarked
import net.bible.sharedcore.event.Subscription
import net.bible.test.DatabaseResetter.resetDatabase
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.passage.VerseRangeFactory
import org.crosswire.jsword.versification.system.Versifications
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class BookmarkControlChangesTest {
    private lateinit var control: BookmarkControl
    private lateinit var windowControl: WindowControl
    private lateinit var subscription: Subscription
    private val seen = mutableListOf<BookmarkChange>()
    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dao get() = DatabaseContainer.instance.bookmarkDb.bookmarkDao()

    @Before fun setUp() {
        windowControl = mock(WindowControl::class.java)
        control = BookmarkControl(windowControl, testAppSettings(), testCoreStrings(), OrderedLauncher(syncScope), net.bible.android.platform.androidSaxTextPolicy())
        subscription = control.changes.subscribe { seen += it }
    }

    @After fun tearDown() {
        subscription.cancel()
        syncScope.cancel()
        resetDatabase()
    }

    private fun bookmark(verse: Int = 1, labels: Set<IdType>? = null): BibleBookmarkWithNotes =
        runBlocking { control.addOrUpdateBibleBookmark(BibleBookmarkWithNotes(
            VerseRangeFactory.fromString(Versifications.instance().getVersification("KJV"), "Ps 119:$verse"),
            null, true, null,
        ), labels) }

    private fun label() = runBlocking { control.insertOrUpdateLabel(Label(new = true).apply { name = "X" }) }

    @Test fun addingABookmarkEmitsBookmarksUpserted() = runTest {
        val saved = bookmark()
        assertEquals(saved.id, seen.filterIsInstance<BookmarkChange.BookmarksUpserted>().single().bookmarks.single().id)
    }

    @Test fun deletingBookmarksEmitsBookmarksDeleted() = runTest {
        val b = bookmark()
        seen.clear()
        control.deleteBookmark(b)
        assertEquals(listOf(b.id), seen.filterIsInstance<BookmarkChange.BookmarksDeleted>().single().bookmarkIds)
        val b1 = bookmark(2)
        val b2 = bookmark(3)
        seen.clear()
        control.deleteBibleBookmarksById(listOf(b1.id, b2.id))
        assertEquals(setOf(b1.id, b2.id), seen.filterIsInstance<BookmarkChange.BookmarksDeleted>().single().bookmarkIds.toSet())
    }

    @Test fun insertingALabelEmitsLabelUpserted() = runTest {
        val saved = label()
        assertEquals(saved.id, seen.filterIsInstance<BookmarkChange.LabelUpserted>().single().label.id)
    }

    @Test fun specialLabelCreationEmitsOnlyWhenCreated() = runTest {
        assertNull(runBlocking { dao.labelById(UNLABELED_LABEL_ID) })
        val saved = control.labelUnlabelled()
        assertEquals(UNLABELED_LABEL_ID, saved.id)
        assertEquals(UNLABELED_LABEL_ID, seen.filterIsInstance<BookmarkChange.LabelUpserted>().single().label.id)
        assertNotNull(runBlocking { dao.labelById(UNLABELED_LABEL_ID) })
        seen.clear()
        control.labelUnlabelled()
        assertTrue(seen.isEmpty())
    }

    // SDK 33's native test SQLite does not support the DAO's UPSERT syntax.
    @Config(sdk = [35])
    @Test fun savingANoteEmitsNoteModified() = runTest {
        val b = bookmark()
        seen.clear()
        control.saveBibleBookmarkNote(b.id, "n")
        val event = seen.filterIsInstance<BookmarkChange.NoteModified>().single()
        assertEquals(b.id, event.bookmarkId)
        assertEquals("n", event.notes)
        assertEquals(TextContentType.HTML, event.contentType)
        assertEquals(runBlocking { dao.bibleBookmarkById(b.id) }!!.lastUpdatedOn.time, event.lastUpdatedOn)
        seen.clear()
        control.saveBibleBookmarkNote(b.id, null)
        seen.filterIsInstance<BookmarkChange.NoteModified>().single().let {
            assertNull(it.notes)
            assertNull(it.contentType)
        }
        assertNull(runBlocking { dao.bibleBookmarkById(b.id) }!!.notes)
    }

    @Config(sdk = [35])
    @Test fun savingAGenericNoteEmitsNoteModified() = runTest {
        val b = control.addOrUpdateGenericBookmark(GenericBookmarkWithNotes(
            key = "test-key", bookInitials = "missing-test-document", ordinalStart = null, ordinalEnd = null,
            startOffset = null, endOffset = null, playbackSettings = null, new = true,
        ))
        seen.clear()
        control.saveGenericBookmarkNote(b.id, "generic note")
        val event = seen.filterIsInstance<BookmarkChange.NoteModified>().single()
        assertEquals(b.id, event.bookmarkId)
        assertEquals("generic note", event.notes)
        assertEquals(TextContentType.HTML, event.contentType)
        assertEquals("generic note", runBlocking { dao.genericBookmarkById(b.id) }!!.notes)
        assertEquals(runBlocking { dao.genericBookmarkById(b.id) }!!.lastUpdatedOn.time, event.lastUpdatedOn)
        seen.clear()
        control.saveGenericBookmarkNote(b.id, null)
        seen.filterIsInstance<BookmarkChange.NoteModified>().single().let {
            assertNull(it.notes)
            assertNull(it.contentType)
        }
        assertNull(runBlocking { dao.genericBookmarkById(b.id) }!!.notes)
    }

    @Test fun deletingLabelDoesNotHydrateBookmarkTextInBulk() = runTest {
        val l = label()
        val kjv = Books.installed().getBook("KJV") as SwordBook
        // Unbound bookmarks ask for the active Bible on every addText call, even on a cache hit.
        `when`(windowControl.defaultBibleDoc(false)).thenReturn(kjv)
        val bookmarks = (1..30).map { verse ->
            BibleBookmarkWithNotes(
                VerseRangeFactory.fromString(Versifications.instance().getVersification("KJV"), "Ps 119:$verse"),
                null, true, null,
            ).apply { primaryLabelId = l.id }
        }
        bookmarks.forEach { dao.insert(it.bookmarkEntity) }
        dao.insertBookmarkToLabels(bookmarks.map { BibleBookmarkToLabel(bookmarkId = it.id, labelId = l.id) })
        seen.clear()

        control.deleteLabels(listOf(l.id))

        verify(windowControl, never()).defaultBibleDoc(false)
        assertEquals(BookmarkChange.LabelsDeleted(listOf(l.id)), seen.single())
        assertNull(dao.labelById(l.id))
        val kept = dao.bibleBookmarksByIds(bookmarks.map { it.id })
        assertEquals(bookmarks.size, kept.size)
        assertTrue(kept.all { it.primaryLabelId == null && dao.getBookmarkToLabelsForBookmark(it.id).isEmpty() })
    }

    @Test fun updateBookmarkToLabelEmitsBookmarkToLabelUpserted() = runTest {
        val l = label()
        val b = bookmark(labels = setOf(l.id))
        val link = control.getBibleBookmarkToLabel(b.id, l.id)!!.apply { indentLevel = 2 }
        seen.clear()
        control.updateBookmarkToLabel(link)
        assertEquals(link, seen.filterIsInstance<BookmarkChange.BookmarkToLabelUpserted>().single().bookmarkToLabel)
        assertEquals(2, control.getBibleBookmarkToLabel(b.id, l.id)!!.indentLevel)
    }

    @Test fun studyPadMutationsEmitStudyPadOrder() = runTest {
        val l = label()
        seen.clear()
        control.createStudyPadEntry(l.id, 0)
        val entry = runBlocking { dao.studyPadTextEntriesByLabelId(l.id) }.single()
        assertTrue(seen.filterIsInstance<BookmarkChange.StudyPadOrder>().any { it.labelId == l.id && it.newStudyPadTextEntry?.id == entry.id })
        seen.clear()
        control.updateStudyPadTextEntryText(entry.id, "t")
        assertEquals("t", seen.filterIsInstance<BookmarkChange.StudyPadOrder>().single().newStudyPadTextEntry!!.text)
        control.deleteStudyPadTextEntry(entry.id)
        assertEquals(entry.id, seen.filterIsInstance<BookmarkChange.StudyPadTextEntryDeleted>().single().studyPadTextEntryId)
        assertNull(runBlocking { dao.studyPadTextEntryById(entry.id) })
    }

    @Test fun updatingStudyPadEntryPersistsMetadataAndEmitsHydratedEntry() = runTest {
        val l = label()
        control.createStudyPadEntry(l.id, 0)
        val entry = runBlocking { dao.studyPadTextEntriesByLabelId(l.id) }.single()
        control.updateStudyPadTextEntryText(entry.id, "retained text")
        val updated = entry.studyPadTextEntryEntity.copy(orderNumber = 7, indentLevel = 2)
        seen.clear()

        control.updateStudyPadTextEntry(updated)

        val stored = runBlocking { dao.studyPadTextEntryById(entry.id) }!!
        assertEquals(7, stored.orderNumber)
        assertEquals(2, stored.indentLevel)
        assertEquals("retained text", stored.text)
        assertEquals("one StudyPad change must be emitted after persistence", 1, seen.size)
        val change = seen.single() as BookmarkChange.StudyPadOrder
        assertEquals(l.id, change.labelId)
        assertEquals(stored, change.newStudyPadTextEntry)
        assertTrue(change.bookmarkToLabelsOrderChanged.isEmpty())
        assertTrue(change.genericBookmarkToLabelsOrderChanged.isEmpty())
        assertTrue(change.studyPadOrderChanged.isEmpty())
    }

    @Test fun explicitStudyPadReorderPersistsAllKindsAndEmitsTheirNewOrders() = runTest {
        val l = label()
        val bible = bookmark(labels = setOf(l.id))
        val generic = control.addOrUpdateGenericBookmark(GenericBookmarkWithNotes(
            key = "reorder-key", bookInitials = "missing-test-document", ordinalStart = null, ordinalEnd = null,
            startOffset = null, endOffset = null, playbackSettings = null, new = true,
        ), setOf(l.id))
        control.createStudyPadEntry(l.id, 0)
        val entry = runBlocking { dao.studyPadTextEntriesByLabelId(l.id) }.single().copy(orderNumber = 0, indentLevel = 3)
        val bibleLink = control.getBibleBookmarkToLabel(bible.id, l.id)!!.apply { orderNumber = 2 }
        val genericLink = control.getGenericBookmarkToLabel(generic.id, l.id)!!.apply { orderNumber = 1 }
        seen.clear()

        control.updateOrderNumbers(l.id, listOf(bibleLink), listOf(genericLink), listOf(entry))

        assertEquals(2, control.getBibleBookmarkToLabel(bible.id, l.id)!!.orderNumber)
        assertEquals(1, control.getGenericBookmarkToLabel(generic.id, l.id)!!.orderNumber)
        assertEquals(entry, runBlocking { dao.studyPadTextEntryById(entry.id) })
        assertEquals("one StudyPad change must be emitted after persistence", 1, seen.size)
        val change = seen.single() as BookmarkChange.StudyPadOrder
        assertEquals(l.id, change.labelId)
        assertNull(change.newStudyPadTextEntry)
        assertEquals(listOf(bibleLink), change.bookmarkToLabelsOrderChanged)
        assertEquals(listOf(genericLink), change.genericBookmarkToLabelsOrderChanged)
        assertEquals(listOf(entry), change.studyPadOrderChanged)
    }

    @Test fun changeLabelsForBookmarksEmitsOnceWithHydratedLabels() = runTest {
        val l = label()
        val ids = listOf(bookmark().id, bookmark(2).id)
        val loaded = runBlocking { dao.bibleBookmarksByIds(ids) }
        assertTrue(loaded.all { it.labelIds == null })
        seen.clear()
        control.changeLabelsForBookmarks(loaded, listOf(l.id))
        val emitted = seen.filterIsInstance<BookmarkChange.BookmarksUpserted>().single().bookmarks
        assertEquals(2, emitted.size)
        assertEquals(ids.toSet(), emitted.map { it.id }.toSet())
        assertTrue(emitted.all { (it as BibleBookmarkWithNotes).labelIds == listOf(l.id) })
        assertTrue(loaded.all { control.labelsForBookmark(it).map { label -> label.id } == listOf(l.id) })
    }

    private suspend fun genericBookmark(key: String, labels: Set<IdType>) = control.addOrUpdateGenericBookmark(GenericBookmarkWithNotes(
        key = key, bookInitials = "missing-test-document", ordinalStart = null, ordinalEnd = null,
        startOffset = null, endOffset = null, playbackSettings = null, new = true,
    ), labels)

    /** Two Bible and two generic bookmarks with labels [a] and [b], [a] primary, each link with its own place. */
    private suspend fun placedBookmarks(a: Label, b: Label): List<BaseBookmarkWithNotes> {
        val labels = setOf(a.id, b.id)
        val bookmarks = listOf(bookmark(1, labels), bookmark(2, labels), genericBookmark("one", labels), genericBookmark("two", labels))
        bookmarks.forEachIndexed { i, bookmark ->
            assertEquals(a.id, bookmark.primaryLabelId)
            dao.getBookmarkToLabelsForBookmark(bookmark).forEach { link ->
                link.orderNumber = 5 + i
                link.indentLevel = if (link.labelId == a.id) 1 else 2
                link.expandContent = false
                dao.update(link)
            }
        }
        return bookmarks.map { reload(it) }
    }

    /** As the bookmark list holds it: without its labels. */
    private suspend fun reload(bookmark: BaseBookmarkWithNotes): BaseBookmarkWithNotes =
        dao.bibleBookmarkById(bookmark.id) ?: dao.genericBookmarkById(bookmark.id)!!

    private suspend fun links(bookmark: BaseBookmarkWithNotes) = dao.getBookmarkToLabelsForBookmark(bookmark).associateBy { it.labelId }

    @Test fun assigningOneMoreLabelKeepsThePlacesOfTheOthers() = runTest {
        val (a, b, c) = List(3) { label() }
        val bookmarks = placedBookmarks(a, b)
        // One Bible bookmark alone, one generic alone, and the two others together.
        for (selection in listOf(listOf(bookmarks[0]), listOf(bookmarks[2]), listOf(bookmarks[1], bookmarks[3]))) {
            val before = selection.map { links(it) }
            control.changeLabelsForBookmarks(selection, listOf(c.id, a.id, b.id))
            selection.zip(before).forEach { (bookmark, old) ->
                val now = links(bookmark)
                assertEquals(setOf(a.id, b.id, c.id), now.keys)
                assertEquals(old, now - c.id)
                assertEquals(a.id, reload(bookmark).primaryLabelId)
            }
        }
    }

    @Test fun removingALabelKeepsTheOtherLinksAndAValidPrimaryLabel() = runTest {
        val (a, b) = List(2) { label() }
        val bookmarks = placedBookmarks(a, b)
        for (selection in listOf(listOf(bookmarks[0]), listOf(bookmarks[2]), listOf(bookmarks[1], bookmarks[3]))) {
            val before = selection.map { links(it) }
            control.changeLabelsForBookmarks(selection, listOf(b.id))
            selection.zip(before).forEach { (bookmark, old) ->
                assertEquals(old - a.id, links(bookmark))
                assertEquals(b.id, reload(bookmark).primaryLabelId)
                assertEquals(b.id, bookmark.primaryLabelId) // the announced object
            }
            control.changeLabelsForBookmarks(selection, emptyList())
            selection.forEach {
                assertTrue(links(it).isEmpty())
                assertNull(reload(it).primaryLabelId)
            }
        }
    }

    /** The primary label may have changed after the list loaded its objects: the one in the database counts. */
    @Test fun thePrimaryLabelIsCheckedInTheDatabaseNotInAnOldObject() = runTest {
        val (a, b, c) = List(3) { label() }
        for (old in placedBookmarks(a, b).let { listOf(it[0], it[2]) }) {
            dao.setPrimaryLabel(old, b.id)
            control.changeLabelsForBookmarks(listOf(old), listOf(a.id, c.id)) // removes b; the object still says a
            assertEquals(a.id, reload(old).primaryLabelId)

            dao.setPrimaryLabel(old, c.id)
            control.changeLabelsForBookmarks(listOf(old), listOf(b.id, c.id)) // removes a, which the object names
            assertEquals(c.id, reload(old).primaryLabelId)
            assertEquals(c.id, old.primaryLabelId) // the announced object
        }
    }

    /** A document that is not installed is read as null: a new primary label must not write that back. */
    @Test fun aNewPrimaryLabelKeepsADocumentThatIsNotInstalled() = runTest {
        val (a, b) = List(2) { label() }
        val bookmark = placedBookmarks(a, b).first()
        dao.setBibleBookmarkDocument(bookmark.id, "REMOVED")
        control.changeLabelsForBookmarks(listOf(reload(bookmark)), listOf(b.id))
        assertEquals(b.id, reload(bookmark).primaryLabelId)
        assertEquals("REMOVED", dao.bibleBookmarkDocument(bookmark.id))
    }

    @Test fun assigningTheSameLabelsWritesAndAnnouncesNothing() = runTest {
        val (a, b) = List(2) { label() }
        val bookmarks = placedBookmarks(a, b)
        val accessor = DatabaseContainer.databaseAccessorsByCategory[SyncableDatabaseDefinition.BOOKMARKS]!!
        dropTriggers(accessor)
        createTriggers(accessor)
        val db = DatabaseContainer.instance.bookmarkDb
        db.useWriterConnectionMarked { it.exec("DELETE FROM LogEntry") }
        seen.clear()

        control.changeLabelsForBookmarks(bookmarks, listOf(b.id, a.id))
        assertEquals(emptyList<LogEntry>(), db.syncDao().allLogEntries())
        assertTrue(seen.isEmpty())

        // Only the bookmark that differs is written and announced.
        control.changeLabelsForBookmarks(bookmarks.take(1), listOf(a.id))
        db.useWriterConnectionMarked { it.exec("DELETE FROM LogEntry") }
        seen.clear()
        control.changeLabelsForBookmarks(bookmarks, listOf(a.id, b.id))
        assertEquals(listOf(bookmarks[0].id to b.id), db.syncDao().allLogEntries().map { it.entityId1 to it.entityId2 })
        assertEquals(listOf(bookmarks[0].id), seen.filterIsInstance<BookmarkChange.BookmarksUpserted>().single().bookmarks.map { it.id })
    }

    @Test fun notifyLabelChangedEmitsLabelUpserted() = runTest {
        val l = label()
        seen.clear()
        control.notifyLabelChanged(l)
        assertEquals(l.id, seen.filterIsInstance<BookmarkChange.LabelUpserted>().single().label.id)
    }

    @Test fun insertBookmarkToLabelWritesAndEmits() = runTest {
        val l = label()
        val b = bookmark()
        val link = BibleBookmarkToLabel(bookmarkId = b.id, labelId = l.id, orderNumber = 0, indentLevel = 0)
        seen.clear()
        control.insertBookmarkToLabel(link)
        assertEquals(link, seen.filterIsInstance<BookmarkChange.BookmarkToLabelUpserted>().single().bookmarkToLabel)
        assertEquals(link, control.getBibleBookmarkToLabel(b.id, l.id))
    }

    @Test fun insertGenericBookmarkToLabelWritesAndEmits() = runTest {
        val l = label()
        val b = control.addOrUpdateGenericBookmark(GenericBookmarkWithNotes(
            key = "test-key", bookInitials = "missing-test-document", ordinalStart = null, ordinalEnd = null,
            startOffset = null, endOffset = null, playbackSettings = null, new = true,
        ))
        val link = GenericBookmarkToLabel(bookmarkId = b.id, labelId = l.id, orderNumber = 3, indentLevel = 2)
        seen.clear()
        control.insertBookmarkToLabel(link)
        val emitted = seen.filterIsInstance<BookmarkChange.BookmarkToLabelUpserted>().single().bookmarkToLabel
        assertEquals(b.id, emitted.bookmarkId)
        assertEquals(l.id, emitted.labelId)
        val stored = control.getGenericBookmarkToLabel(b.id, l.id)!!
        assertEquals(3, stored.orderNumber)
        assertEquals(2, stored.indentLevel)
    }

    @Test fun syncEmitsInLabelDeleteStudyPadBookmarkOrder() = runTest {
        val l = label()
        val b = bookmark(labels = setOf(l.id))
        control.createStudyPadEntry(l.id, 0)
        val e = runBlocking { dao.studyPadTextEntriesByLabelId(l.id) }.single()
        val deletedBookmark = IdType()
        val deletedEntry = IdType()
        val entries = listOf(
            Triple("Label", l.id, LogEntryTypes.UPSERT),
            Triple("BibleBookmark", deletedBookmark, LogEntryTypes.DELETE),
            Triple("StudyPadTextEntry", deletedEntry, LogEntryTypes.DELETE),
            Triple("StudyPadTextEntry", e.id, LogEntryTypes.UPSERT),
            Triple("BibleBookmark", b.id, LogEntryTypes.UPSERT),
        ).map { (table, id, type) -> LogEntry(tableName = table, entityId1 = id,
            entityId2 = IdType.empty(), type = type, lastUpdated = 0L, sourceDevice = "other-device") }
        seen.clear()
        var emitterThread: Thread? = null
        val syncSubscription = DatabaseContainer.bookmarksSynced.subscribe { emitterThread = Thread.currentThread() }
        try {
            val accessor = DatabaseContainer.getDatabaseAccessorFactories(DatabaseContainer.instance)
                .map { it() }.single { it.category == SyncableDatabaseDefinition.BOOKMARKS }
            accessor._reactToUpdates!!.invoke(entries)
            // The sync notification is handled asynchronously, in order, by the control's OrderedLauncher.
            syncScope.coroutineContext[Job]!!.children.toList().joinAll()
        } finally {
            syncSubscription.cancel()
        }
        assertSame(Thread.currentThread(), emitterThread)
        val labelIndex = seen.indexOfFirst { it is BookmarkChange.LabelUpserted }
        val deleteIndex = seen.indexOfFirst { it is BookmarkChange.BookmarksDeleted }
        val entryDeleteIndex = seen.indexOfFirst { it is BookmarkChange.StudyPadTextEntryDeleted }
        val orderIndex = seen.indexOfFirst { it is BookmarkChange.StudyPadOrder }
        val bookmarkIndex = seen.indexOfLast { it is BookmarkChange.BookmarksUpserted }
        assertTrue(labelIndex >= 0 && labelIndex < deleteIndex && deleteIndex < entryDeleteIndex && entryDeleteIndex < orderIndex && orderIndex < bookmarkIndex)
        assertEquals(listOf(listOf(deletedBookmark), emptyList()), seen.filterIsInstance<BookmarkChange.BookmarksDeleted>().map { it.bookmarkIds })
        assertEquals(deletedEntry, seen.filterIsInstance<BookmarkChange.StudyPadTextEntryDeleted>().single().studyPadTextEntryId)
        val orders = seen.filterIsInstance<BookmarkChange.StudyPadOrder>()
        assertEquals(e.id, orders.first().newStudyPadTextEntry!!.id)
        assertTrue(orders.size >= 2)
        assertTrue(orders.all { it.labelId == l.id })
        assertEquals(b.id, seen.filterIsInstance<BookmarkChange.BookmarksUpserted>().single().bookmarks.single().id)
    }

    /** A synced text whose StudyPad entry this device deleted (a merge join, #4341): the rows after it are still reported. */
    @Test fun syncedStudyPadTextWithoutItsEntryDoesNotDropTheOtherChanges() = runTest {
        val b = bookmark()
        val entries = listOf(
            Triple("StudyPadTextEntryText", IdType(), LogEntryTypes.UPSERT),
            Triple("BibleBookmark", b.id, LogEntryTypes.UPSERT),
        ).map { (table, id, type) -> LogEntry(tableName = table, entityId1 = id,
            entityId2 = IdType.empty(), type = type, lastUpdated = 0L, sourceDevice = "other-device") }
        seen.clear()
        val accessor = DatabaseContainer.getDatabaseAccessorFactories(DatabaseContainer.instance)
            .map { it() }.single { it.category == SyncableDatabaseDefinition.BOOKMARKS }
        accessor._reactToUpdates!!.invoke(entries)
        syncScope.coroutineContext[Job]!!.children.toList().joinAll()
        assertEquals(b.id, seen.filterIsInstance<BookmarkChange.BookmarksUpserted>().single().bookmarks.single().id)
    }
}
