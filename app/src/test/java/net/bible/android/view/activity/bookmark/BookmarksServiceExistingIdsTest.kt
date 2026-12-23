package net.bible.android.view.activity.bookmark

import kotlinx.coroutines.runBlocking
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.page.window.WindowControl
import net.bible.android.database.IdType
import net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmarkWithNotes
import net.bible.android.database.bookmarks.BookmarkEntities.GenericBookmarkWithNotes
import net.bible.sharedcore.platform.DateTimeFormats
import net.bible.test.DatabaseResetter.resetDatabase
import net.bible.test.testAppSettings
import net.bible.test.testCoreStrings
import net.bible.test.testOrderedLauncher
import org.crosswire.jsword.passage.VerseRangeFactory
import org.crosswire.jsword.versification.system.Versifications
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The bookmark list keeps a selected row the filter hides and drops a deleted one: the service tells them apart. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class BookmarksServiceExistingIdsTest {
    @After fun tearDown() = resetDatabase()

    @Test fun onlyTheIdsOfStoredBibleAndGenericBookmarksAreReturned() = runBlocking {
        val windowControl = mock(WindowControl::class.java)
        val control = BookmarkControl(windowControl, testAppSettings(), testCoreStrings(), testOrderedLauncher(), net.bible.android.platform.androidSaxTextPolicy())
        val service = BookmarksServiceImpl(control, windowControl, testAppSettings(), testCoreStrings(), mock(DateTimeFormats::class.java))
        val verse = VerseRangeFactory.fromString(Versifications.instance().getVersification("KJV"), "Gen 1:1")
        val bible = control.addOrUpdateBibleBookmark(BibleBookmarkWithNotes(verse, null, true, null))
        val generic = control.addOrUpdateGenericBookmark(
            GenericBookmarkWithNotes(key = "k", bookInitials = "Book", ordinalStart = 0, ordinalEnd = 0, startOffset = null, endOffset = null).apply { new = true },
        )
        val deleted = control.addOrUpdateBibleBookmark(BibleBookmarkWithNotes(verse, null, true, null))
        control.deleteBookmark(deleted)
        val ids = listOf(bible.id, generic.id, deleted.id, IdType()).map { it.toString() }.toSet()

        assertEquals(setOf(bible.id.toString(), generic.id.toString()), service.existingIds(ids))
    }
}
