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

package net.bible.android.view.activity.bookmark

import net.bible.android.database.bookmarks.BookmarkEntities.GenericBookmarkWithNotes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.sharedcore.platform.DateTimeFormats
import net.bible.test.testAppSettings
import net.bible.test.testCoreStrings
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.page.window.WindowRepository
import net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmarkWithNotes
import net.bible.android.database.bookmarks.BookmarkSortOrder
import net.bible.service.db.DatabaseContainer
import net.bible.sharedcore.bookmark.BookmarkSortMode
import net.bible.test.DatabaseResetter
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.passage.VerseRangeFactory
import org.koin.core.context.GlobalContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class BookmarksServiceImplTest {

    /** The text of a bookmark is plain text of a document; only the `<b>` around the selection is markup. */
    @Test
    fun `highlightedText escapes the text of the document`() {
        val bookmark = GenericBookmarkWithNotes(
            key = "page", bookInitials = "MyDoc", ordinalStart = 0, ordinalEnd = 0,
            startOffset = null, endOffset = null, playbackSettings = null,
        ).apply {
            startText = "a <i>b</i> "
            text = "<b>x</b> &amp; 1 > 0"
            endText = " </b><br>"
        }
        assertEquals("a &lt;i&gt;b&lt;/i&gt; <b>&lt;b&gt;x&lt;/b&gt; &amp;amp; 1 &gt; 0</b> &lt;/b&gt;&lt;br&gt;", bookmark.highlightedText)
        val runs = htmlToStyledText(bookmark.highlightedText).runs
        assertEquals(listOf("a <i>b</i> " to false, "<b>x</b> &amp; 1 > 0" to true, " </b><br>" to false), runs.map { it.text to it.bold })
    }

    @Test
    fun `htmlToStyledText bolds only the b span`() {
        val result = htmlToStyledText("a<b>b</b>c")
        assertEquals("abc", result.plainText())
        assertEquals(3, result.runs.size)
        assertEquals("a" to false, result.runs[0].text to result.runs[0].bold)
        assertEquals("b" to true, result.runs[1].text to result.runs[1].bold)
        assertEquals("c" to false, result.runs[2].text to result.runs[2].bold)
    }

    @Test
    fun `htmlToStyledText unescapes basic entities outside bold`() {
        val result = htmlToStyledText("Adam &amp; Eve say &quot;hi&quot;<b>fast</b>")
        assertEquals("Adam & Eve say \"hi\"fast", result.plainText())
        assertTrue(result.runs.last().bold)
    }

    @Test
    fun `htmlToStyledText strips tags other than b`() {
        val result = htmlToStyledText("line1<br>line2<i>note</i>")
        assertEquals("line1\nline2note", result.plainText())
        assertFalse(result.runs.any { it.bold })
    }

    @Test
    fun `htmlToStyledText keeps list item boundaries (issue 4082)`() {
        val result = htmlToStyledText("<ul><li>do justice</li><li>love kindness</li><li>walk humbly with your God</li></ul>")
        assertEquals("do justice\nlove kindness\nwalk humbly with your God", result.plainText())
    }

    @Test
    fun `htmlToStyledText keeps paragraph and div boundaries without leading or trailing breaks`() {
        val result = htmlToStyledText("<p>first</p><p>second</p><div>third</div>fourth<h2>head</h2>")
        assertEquals("first\nsecond\nthird\nfourth\nhead", result.plainText())
    }

    @Test
    fun `htmlToStyledText keeps bold runs across block boundaries`() {
        val result = htmlToStyledText("<ol><li>a <b>b</b></li><li>c</li></ol>")
        assertEquals("a b\nc", result.plainText())
        assertTrue(result.runs.any { it.bold && it.text == "b" })
    }

    @Test
    fun `htmlToStyledText on plain text with no tags yields one unbolded run`() {
        val result = htmlToStyledText("just plain text")
        assertEquals("just plain text", result.plainText())
        assertTrue(result.runs.none { it.bold })
    }

    @Test
    fun `loading thousands of bookmark rows does not hydrate verse text`() = withWorkspaceLoading {
        val service: BookmarksServiceImpl = GlobalContext.get().get()
        val dao = DatabaseContainer.instance.bookmarkDb.bookmarkDao()
        val kjv = Books.installed().getBook("KJV") as SwordBook
        val range = VerseRangeFactory.fromString(kjv.versification, "Genesis 1:1")
        val count = 2_000
        runBlocking {
            // Seed Room directly: creating bookmarks through BookmarkControl would itself read text.
            repeat(count) { dao.insert(BibleBookmarkWithNotes(range, null, true, kjv).bookmarkEntity) }
            val rows = service.loadRows(0, BookmarkSortMode.BIBLE_ORDER, search = null, showNotes = true)
            assertEquals(count, rows.size)
            assertEquals("Rows hydrated during list load", 0, service.loadedBookmarks().count { it.text != null })

            val preview = checkNotNull(rows.first().loadContent).invoke()
            assertEquals("In the beginning God created the heaven and the earth.", preview.plainText())
            assertTrue(preview.runs.single().bold)
            assertEquals("Previews must not hydrate retained entities", 0, service.loadedBookmarks().count { it.text != null })
        }
    }

    /**
     * What is selected, assigned or deleted is looked up in the latest load's bookmarks, so an older load that ends
     * late must not replace them: the rows of the newer one are the ones on screen (issue #4365).
     */
    @Test
    fun `an older load that ends late does not replace the newer load's bookmarks`() = withWorkspaceLoading {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val dates = mock(DateTimeFormats::class.java)
        `when`(dates.pattern(anyString(), anyLong())).thenAnswer {
            if (entered.count > 0) {
                entered.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
            "date"
        }
        val control: BookmarkControl = GlobalContext.get().get()
        val service = BookmarksServiceImpl(control, GlobalContext.get().get(), testAppSettings(), testCoreStrings(), dates)
        val kjv = Books.installed().getBook("KJV") as SwordBook
        val verse = VerseRangeFactory.fromString(kjv.versification, "Genesis 1:1")
        runBlocking {
            val kept = control.addOrUpdateBibleBookmark(BibleBookmarkWithNotes(verse, null, true, kjv))
            val deleted = control.addOrUpdateBibleBookmark(BibleBookmarkWithNotes(verse, null, true, kjv))
            val older = launch(start = CoroutineStart.UNDISPATCHED) {
                service.loadRows(0, BookmarkSortMode.BIBLE_ORDER, search = null, showNotes = false)
            }
            assertTrue("the older load never got to its rows", entered.await(10, TimeUnit.SECONDS))
            control.deleteBookmark(deleted)
            service.loadRows(0, BookmarkSortMode.BIBLE_ORDER, search = null, showNotes = false)
            release.countDown()
            older.join()

            assertEquals(listOf(kept.id), service.loadedBookmarks().map { it.id })
        }
    }

    private fun withWorkspaceLoading(block: () -> Unit) {
        val windowControl: WindowControl = GlobalContext.get().get()
        val previous = windowControl.windowRepository
        val midLoad = WindowRepository(CoroutineScope(Dispatchers.Main))
        WindowRepository::class.java.getDeclaredField("loadingFromDb")
            .apply { isAccessible = true }.setBoolean(midLoad, true)
        try {
            windowControl.windowRepository = midLoad
            block()
        } finally {
            windowControl.windowRepository = previous
            DatabaseResetter.resetDatabase()
        }
    }

    /**
     * The list's reload is event-driven, and an event can arrive while the window repository is
     * reloading a workspace (`clear()` has run, no active window yet; re-entering the load is
     * guarded). Reading the active window's versification then threw NPE in the controller's
     * coroutine. Mid-load the rows fall back to each bookmark's own versification; the switch's
     * own notification reloads them with the real window afterwards.
     */
    @Test
    fun `loadRows during a workspace load uses the bookmark's own versification`() {
        val koin = org.koin.core.context.GlobalContext.get()
        val windowControl: net.bible.android.control.page.window.WindowControl = koin.get()
        val control: net.bible.android.control.bookmark.BookmarkControl = koin.get()
        val previous = windowControl.windowRepository
        val midLoad = net.bible.android.control.page.window.WindowRepository(
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main),
        )
        net.bible.android.control.page.window.WindowRepository::class.java.getDeclaredField("loadingFromDb")
            .apply { isAccessible = true }.setBoolean(midLoad, true)
        try {
            kotlinx.coroutines.runBlocking {
                control.addOrUpdateBibleBookmark(
                    net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmarkWithNotes(
                        org.crosswire.jsword.passage.VerseRangeFactory.fromString(
                            org.crosswire.jsword.versification.system.Versifications.instance().getVersification("KJV"),
                            "Psalms 119:1",
                        ),
                        null, true, null,
                    ),
                    null,
                )
            }
            windowControl.windowRepository = midLoad
            val service: BookmarksServiceImpl = koin.get()
            val rows = kotlinx.coroutines.runBlocking {
                service.loadRows(filterIndex = 0, sort = BookmarkSortMode.BIBLE_ORDER, search = null, showNotes = false)
            }
            assertEquals(1, rows.size)
            assertTrue(rows.single().title, rows.single().title.contains("119:1"))
        } finally {
            windowControl.windowRepository = previous
            net.bible.test.DatabaseResetter.resetDatabase()
        }
    }

    @Test
    fun `sort mode round-trips through the classic BookmarkSortOrder pref`() {
        for (mode in BookmarkSortMode.entries) {
            val order = mode.toClassicSortOrder()
            assertEquals(mode, order.toSortMode())
        }
    }

    @Test
    fun `unreachable classic sort orders fall back to BIBLE_ORDER`() {
        assertEquals(BookmarkSortMode.BIBLE_ORDER, BookmarkSortOrder.LAST_UPDATED.toSortMode())
        assertEquals(BookmarkSortMode.BIBLE_ORDER, BookmarkSortOrder.ORDER_NUMBER.toSortMode())
    }
}
