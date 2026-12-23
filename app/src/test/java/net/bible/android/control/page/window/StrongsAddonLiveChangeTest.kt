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
package net.bible.android.control.page.window

import android.os.Looper
import androidx.sqlite.execSQL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.page.CurrentPageManager
import net.bible.android.control.page.window.WindowLayout.WindowState
import net.bible.android.control.versification.BibleTraverser
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.android.database.IdType
import net.bible.android.database.WorkspaceEntities
import net.bible.service.cloudsync.DocumentSyncProvider
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import net.bible.service.common.CommonUtils
import net.bible.service.db.openSqlite
import net.bible.service.device.speak.AbstractSpeakTests
import net.bible.sharedcore.cloud.DocumentSyncStarter
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedlogic.platform.AddonCatalog
import net.bible.sharedlogic.platform.AddonReadingPlan
import net.bible.sharedlogic.platform.StrongsAddonRef
import net.bible.test.DatabaseResetter
import net.bible.test.PassageTestData
import net.bible.test.testAppSettings
import net.bible.test.testCoreStrings
import net.bible.test.testOrderedLauncher
import okio.Path.Companion.toOkioPath
import org.crosswire.common.util.Language
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.BooksEvent
import org.crosswire.jsword.book.FeatureType
import org.crosswire.jsword.book.basic.DefaultBookMetaData
import org.crosswire.jsword.book.strongs.StrongsOverlayProvider
import org.crosswire.jsword.book.strongs.StrongsOverlays
import org.crosswire.jsword.index.IndexStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.koin.java.KoinJavaComponent
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File

/** Installing, updating and removing a Strong's add-on while its Bible is open. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class StrongsAddonLiveChangeTest {
    @get:Rule val folder = TemporaryFolder()

    /** A Bible without Strong's numbers of its own. */
    private val target: Book get() = Books.installed().getBook("FinRK")!!
    private val other: Book get() = Books.installed().getBook("KJV")!!

    private val scope = AppCoroutineScope()
    private val launcher = OrderedLauncher(scope)
    private var addons = emptyList<StrongsAddonRef>()
    private lateinit var watcher: BookInstallWatcher
    private lateinit var onTarget: Window
    private lateinit var onOther: Window
    private var savedProvider: StrongsOverlayProvider? = null
    private var savedStatus = emptyList<Pair<Book, IndexStatus>>()

    @Before fun setUp() {
        savedProvider = StrongsOverlays.provider
        savedStatus = listOf(target, other).map { it to it.indexStatus }
        val starter = object : DocumentSyncStarter {
            override fun start(push: List<String>, download: List<String>, remove: List<String>, purge: List<String>, uninstall: List<String>) = Unit
            override fun stop() = Unit
            override fun pushDocuments(initials: List<String>) = Unit
        }
        val catalog = object : AddonCatalog {
            override fun clearCaches() = Unit
            override val readingPlans = emptyMap<String, AddonReadingPlan>()
            override val strongsAddons get() = addons
        }
        watcher = BookInstallWatcher(launcher, starter, KoinJavaComponent.get(DocumentSyncProvider::class.java),
            KoinJavaComponent.get(DocumentSyncSettings::class.java), catalog)
        watcher.startListening()

        val windowControl = CommonUtils.windowControl
        windowControl.windowRepository = net.bible.test.testWindowRepository()
        windowControl.windowRepository.initializeAtEdge()
        // loadText's synchronous setup stays real; cancel only the background content fetch.
        val repository = WindowRepository(CoroutineScope(Dispatchers.Main + Job().apply { cancel() }))
        val bookmarkControl = BookmarkControl(AbstractSpeakTests.windowControl, testAppSettings(), testCoreStrings(),
            testOrderedLauncher(), net.bible.android.platform.androidSaxTextPolicy())
        fun window(book: Book) = Window(
            WorkspaceEntities.Window(
                workspaceId = IdType(), isSynchronized = false, isPinMode = false,
                windowLayout = WorkspaceEntities.WindowLayout(WindowState.VISIBLE.toString()),
            ),
            CurrentPageManager(mock(BibleTraverser::class.java), bookmarkControl, windowControl),
            repository,
        ).apply {
            pageManager.currentBible.setCurrentDocumentAndKey(book, PassageTestData.PS_139_2)
            loadText()
        }
        onTarget = window(target)
        onOther = window(other)
        ShadowLog.clear()
    }

    @After fun tearDown() {
        onTarget.destroy()
        onOther.destroy()
        // Hand the installed books back to the application's own watcher.
        Books.installed().removeBooksListener(watcher.listener)
        KoinJavaComponent.get<BookInstallWatcher>(BookInstallWatcher::class.java).startListening()
        StrongsOverlays.provider = savedProvider
        savedStatus.forEach { (book, status) -> book.indexStatus = status }
        runBlocking { launcher.join("book-install"); launcher.join("book-install-auto-upload") }
        scope.coroutineContext[Job]!!.cancel()
        DatabaseResetter.resetDatabase()
    }

    /** What an event carries: only the conf values, because on removal the files are gone already. */
    private fun addonBook(target: String?): Book {
        val meta = DefaultBookMetaData(null, "Addon", BookCategory.AND_BIBLE)
        target?.let { meta.setProperty("AndBibleStrongsFor", it) }
        return mock(Book::class.java).also {
            `when`(it.bookMetaData).thenReturn(meta)
            `when`(it.initials).thenReturn("Addon")
            `when`(it.name).thenReturn("Addon")
            `when`(it.abbreviation).thenReturn("Addon")
            `when`(it.language).thenReturn(Language("en"))
            `when`(it.bookCategory).thenReturn(BookCategory.AND_BIBLE)
        }
    }

    private fun addonRef(): StrongsAddonRef {
        val file = File(folder.root, "strongs.sqlite3")
        if (!file.exists()) openSqlite(file.path).use {
            it.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            it.execSQL("CREATE TABLE verse (osisId TEXT PRIMARY KEY, chk INTEGER NOT NULL, tags TEXT NOT NULL) WITHOUT ROWID")
            it.execSQL("INSERT INTO meta VALUES ('format', '1')")
        }
        return StrongsAddonRef("Addon", target.initials.lowercase(), "1.0", file.toOkioPath())
    }

    private fun event(book: Book, added: Boolean, startupDiscovery: Boolean = false) =
        BooksEvent(Books.installed(), book, added, startupDiscovery)

    private fun awaitChange() {
        runBlocking { withTimeout(30_000) { launcher.join("strongs-addon") } }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Loads of each window since the last call, as target window to other window. */
    private fun loads(): Pair<Int, Int> {
        val messages = ShadowLog.getLogs().map { it.msg }
        ShadowLog.clear()
        return messages.count { it == "updateText ${onTarget.hashCode()}" } to messages.count { it == "updateText ${onOther.hashCode()}" }
    }

    private val targetHasStrongs get() = target.hasFeature(FeatureType.STRONGS_NUMBERS)

    @Test fun installingAndRemovingReloadsOnlyTheWindowOnTheTarget() {
        assertFalse(targetHasStrongs)
        addons = listOf(addonRef())
        watcher.listener.bookAdded(event(addonBook(target.initials.lowercase()), added = true))
        assertTrue("known at once, before the windows reload", targetHasStrongs)
        awaitChange()
        assertEquals(1 to 0, loads())

        addons = emptyList()
        watcher.listener.bookRemoved(event(addonBook(target.initials.lowercase()), added = false))
        assertFalse(targetHasStrongs)
        awaitChange()
        assertEquals(1 to 0, loads())
    }

    @Test fun startupDiscoveryAndOtherAddonsReloadNothing() {
        addons = listOf(addonRef())
        watcher.listener.bookAdded(event(addonBook(target.initials), added = true, startupDiscovery = true))
        assertTrue(targetHasStrongs)
        watcher.listener.bookAdded(event(addonBook(null), added = true))
        awaitChange()
        assertEquals(0 to 0, loads())
    }

    /** The installed Bible that has the add-on is another object after any install, and it can be the last one to arrive. */
    @Test fun installingAnyBookLooksForTheAddonsAgain() {
        assertFalse(targetHasStrongs)
        addons = listOf(addonRef())
        assertFalse("the answer is kept", targetHasStrongs)
        watcher.listener.bookAdded(event(target, added = true))
        assertTrue(targetHasStrongs)
    }

    @Test fun theIndexStatusOfOnlyTheTargetIsCheckedAgain() {
        // Neither has a usable index file, so a check ends in UNDONE.
        val original = org.crosswire.jsword.index.IndexManagerFactory.getIndexManager()
        assertFalse(original.hasUsableIndex(target))
        listOf(target, other).forEach { it.indexStatus = IndexStatus.DONE }
        watcher.listener.bookAdded(event(addonBook(target.initials), added = true))
        awaitChange()
        assertEquals(listOf(IndexStatus.UNDONE, IndexStatus.DONE), listOf(target, other).map { it.indexStatus })
    }

    @Test fun aHiddenWindowReloadsWhenItIsShownAgain() {
        // The view says that it is up to date; otherwise showing the window reloads it in any case.
        onTarget.bibleView = mock(WindowView::class.java).also { `when`(it.lastUpdated).thenReturn(Long.MAX_VALUE) }
        onTarget.windowState = WindowState.MINIMISED
        watcher.listener.bookAdded(event(addonBook(target.initials), added = true))
        awaitChange()
        assertEquals(0 to 0, loads())
        onTarget.windowState = WindowState.VISIBLE
        onTarget.updateOrScroll()
        assertEquals(1 to 0, loads())
        onTarget.updateOrScroll()
        assertEquals("only once", 0 to 0, loads())
    }
}
