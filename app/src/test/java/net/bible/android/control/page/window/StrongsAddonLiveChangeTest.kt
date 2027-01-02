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
import fi.sykero.kdom.Element
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.page.CurrentPageManager
import net.bible.android.control.page.window.WindowLayout.WindowState
import net.bible.android.control.search.FtsTestSupport
import net.bible.android.control.versification.BibleTraverser
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.android.database.IdType
import net.bible.android.platform.AndroidAddonCatalog
import net.bible.android.database.WorkspaceEntities
import net.bible.service.cloudsync.DocumentSyncProvider
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import net.bible.service.common.CommonUtils
import net.bible.service.db.openSqlite
import net.bible.service.device.speak.AbstractSpeakTests
import net.bible.service.sword.DocumentNotFound
import net.bible.service.sword.SwordContentFacade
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
import org.crosswire.common.util.KUri
import org.crosswire.common.util.Language
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.BooksEvent
import org.crosswire.jsword.book.FeatureType
import org.crosswire.jsword.book.basic.DefaultBookMetaData
import org.crosswire.jsword.book.strongs.StrongsOverlayProvider
import org.crosswire.jsword.book.strongs.StrongsOverlays
import org.crosswire.jsword.book.strongs.StrongsTokenizer
import org.crosswire.jsword.book.strongs.verseCheck
import org.crosswire.jsword.book.sword.NullBackend
import org.crosswire.jsword.book.sword.SwordBookDriver
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.book.sword.SwordGenBook
import org.crosswire.jsword.index.IndexStatus
import org.crosswire.jsword.index.IndexStatusEvent
import org.crosswire.jsword.index.IndexStatusListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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
    private var onCatalogClear: () -> Unit = {}
    private var taggedVerses = 0
    private lateinit var watcher: BookInstallWatcher
    private lateinit var onTarget: Window
    private lateinit var onOther: Window
    private var savedProvider: StrongsOverlayProvider? = null
    private var savedStatus = emptyList<Pair<Book, IndexStatus>>()

    @Before fun setUp() {
        savedProvider = StrongsOverlays.provider
        savedStatus = listOf(target, other).map { it to it.indexStatus }
        watch(object : AddonCatalog {
            override fun clearCaches() = onCatalogClear()
            override val readingPlans = emptyMap<String, AddonReadingPlan>()
            override val strongsAddons get() = addons
            override val knowledgeGraphLanguages = emptyList<net.bible.sharedlogic.platform.KnowledgeGraphLanguageAddon>()
        })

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

    private fun watch(catalog: AddonCatalog) {
        val starter = object : DocumentSyncStarter {
            override fun start(push: List<String>, download: List<String>, remove: List<String>, purge: List<String>, uninstall: List<String>) = Unit
            override fun stop() = Unit
            override fun pushDocuments(initials: List<String>) = Unit
        }
        watcher = BookInstallWatcher(launcher, starter, KoinJavaComponent.get(DocumentSyncProvider::class.java),
            KoinJavaComponent.get(DocumentSyncSettings::class.java), catalog)
        watcher.startListening()
    }

    /** For cleaning up: waits for the changes under way, but not for ever, and lets the rest of the cleaning go on. */
    private fun joinChange() = runBlocking { withTimeoutOrNull(30_000) { launcher.join("strongs-addon") } }

    @After fun tearDown() {
        joinChange() // it can still change the status that is restored below
        onTarget.destroy()
        onOther.destroy()
        // Hand the installed books back to the application's own watcher.
        Books.installed().removeBooksListener(watcher.listener)
        KoinJavaComponent.get<BookInstallWatcher>(BookInstallWatcher::class.java).startListening()
        StrongsOverlays.provider = savedProvider
        SwordContentFacade.clearCaches()
        savedStatus.forEach { (book, status) -> book.indexStatus = status }
        runBlocking { launcher.join("book-install"); launcher.join("book-install-auto-upload") }
        scope.coroutineContext[Job]!!.cancel()
        DatabaseResetter.resetDatabase()
    }

    /** What an event carries: only the conf values, because on removal the files are gone already. */
    private fun addonBook(target: String?, initials: String = "Addon"): Book {
        val meta = DefaultBookMetaData(null, initials, BookCategory.AND_BIBLE)
        target?.let { meta.setProperty("AndBibleStrongsFor", it) }
        return mock(Book::class.java).also {
            `when`(it.bookMetaData).thenReturn(meta)
            `when`(it.initials).thenReturn(initials)
            `when`(it.name).thenReturn(initials)
            `when`(it.abbreviation).thenReturn(initials)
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
            // The first word of each verse. The check comes from the installed text, so none of it is written here.
            for (verse in chapter) {
                val osis = (target.bookMetaData as SwordBookMetaData).filter.toOSIS(target, verse, target.getRawText(verse))
                val tokens = StrongsTokenizer.tokens(osis).map { token -> token.text }
                if (tokens.isEmpty()) continue
                it.execSQL("INSERT INTO verse VALUES ('${verse.getOsisID()}', ${verseCheck(tokens)}, '0=H1')")
                taggedVerses++
            }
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

    private val chapter get() = target.getKey("Gen.1")

    /** How many words of [chapter] have a number, read as the windows read it. */
    private fun numbersShown(): Int {
        fun count(element: Element): Int =
            element.children.sumOf { (if (it.getAttributeValue("lemma") == "strong:H01") 1 else 0) + count(it) }
        return count(SwordContentFacade.readOsisFragment(target, chapter, testCoreStrings()))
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
        watcher.listener.bookAdded(event(addonBook(null, "Fonts"), added = true))
        awaitChange()
        assertEquals(0 to 0, loads())
    }

    /** An add-on in JSword's own list, where installing it again replaces it. */
    private fun installedAddon(target: String): Book = SwordGenBook(SwordBookMetaData("""
        [Addon]
        Description=Addon
        ModDrv=RawGenBook
        Category=And Bible
        Lang=en
        AndBibleStrongsFor=$target
        AndBibleProvidesStrongs=strongs.sqlite3
    """.trimIndent().encodeToByteArray(), "Addon").apply { location = KUri(folder.root.toURI().toString()) }, NullBackend())

    /** JSword reports only the new add-on, whose conf has taken the place of the old one. */
    @Test fun anAddonThatMovesToAnotherBibleChangesBoth() {
        val third = Books.installed().getBook("ISV")!!
        val thirdStatus = third.indexStatus
        // Installed before the watcher listens, as at a start of the app.
        Books.installed().removeBooksListener(watcher.listener)
        Books.installed().addBook(installedAddon(target.initials), startupDiscovery = true)
        try {
            watcher.startListening()
            val bibles = listOf(target, other, third)
            bibles.forEach { it.indexStatus = IndexStatus.DONE } // without a usable file, so a check ends in UNDONE
            Books.installed().addBook(installedAddon(other.initials))
            awaitChange()
            assertEquals(1 to 1, loads())
            assertEquals(listOf(IndexStatus.UNDONE, IndexStatus.UNDONE, IndexStatus.DONE), bibles.map { it.indexStatus })

            Books.installed().addBook(installedAddon(other.initials))
            awaitChange()
            assertEquals("the first Bible is no longer concerned", 0 to 1, loads())
        } finally {
            third.indexStatus = thirdStatus
            Books.installed().removeBook(Books.installed().getBook("Addon")!!)
        }
    }

    @Test fun anAddonThatNoLongerNamesABibleChangesTheOldOne() {
        watcher.listener.bookAdded(event(addonBook(target.initials), added = true))
        awaitChange()
        assertEquals(1 to 0, loads())
        target.indexStatus = IndexStatus.DONE
        watcher.listener.bookAdded(event(addonBook(null), added = true))
        awaitChange()
        assertEquals(1 to 0, loads())
        assertEquals(IndexStatus.UNDONE, target.indexStatus)
        watcher.listener.bookRemoved(event(addonBook(null), added = false))
        awaitChange()
        assertEquals("it served no Bible any more", 0 to 0, loads())
    }

    /** Keeps what follows an event from running until [block] is done. */
    private fun holdingTheChange(block: () -> Unit) {
        val gate = CompletableDeferred<Unit>()
        launcher.launch("strongs-addon") { gate.await() }
        try {
            block()
        } finally {
            gate.complete(Unit)
        }
        awaitChange()
    }

    /**
     * What was rendered before is cached. A window that reads between any two steps of the clearing must not bring it
     * back. The change is held, so that nothing but the clearing itself is tested.
     */
    @Test fun theCachedChapterGetsAndLosesTheNumbers() = holdingTheChange {
        assertEquals(0, numbersShown())
        addons = listOf(addonRef())
        assertEquals("cached", 0, numbersShown())
        onCatalogClear = { numbersShown() }
        watcher.betweenStrongsClears = { numbersShown() }
        watcher.listener.bookAdded(event(addonBook(target.initials), added = true))
        val installed = numbersShown()
        assertTrue("the add-on is in use, so its numbers could come back", targetHasStrongs)

        addons = emptyList()
        watcher.listener.bookRemoved(event(addonBook(target.initials), added = false))
        assertEquals("numbers after the install and after the removal", taggedVerses to 0, installed to numbersShown())
        assertTrue("$taggedVerses", taggedVerses > 20)
    }

    /**
     * The number of numbers a render shows when [event] comes just after it looked for the add-on, and the number the
     * next render shows. What follows the event is held, so nothing but the event itself can correct the second one.
     */
    private fun numbersShownAround(event: () -> Unit): Pair<Int, Int> {
        SwordContentFacade.evictBook(target.initials)
        val provider = StrongsOverlays.provider!!
        var pending: (() -> Unit)? = event
        StrongsOverlays.provider = StrongsOverlayProvider { book ->
            provider.overlayFor(book).also { pending?.let { pending = null; it() } }
        }
        try {
            return numbersShown() to numbersShown()
        } finally {
            StrongsOverlays.provider = provider
        }
    }

    /** The render under way during the change ends after the caches were cleared, and must not put its chapter there. */
    @Test fun aRenderUnderWayDuringTheChangeIsNotKept() = holdingTheChange {
        val ref = addonRef()
        val installed = numbersShownAround {
            addons = listOf(ref)
            watcher.listener.bookAdded(event(addonBook(target.initials), added = true))
        }
        assertEquals("install", 0 to taggedVerses, installed)
        val removed = numbersShownAround {
            addons = emptyList()
            watcher.listener.bookRemoved(event(addonBook(target.initials), added = false))
        }
        assertEquals("removal", taggedVerses to 0, removed)
    }

    @Test fun aFailingIndexCheckDoesNotStopTheReload() {
        val listener = object : IndexStatusListener {
            override fun statusChanged(ev: IndexStatusEvent?) = error("listener of the index status")
        }
        val bible = target
        bible.indexStatus = IndexStatus.DONE // without a usable file, so the check changes it
        bible.addIndexStatusListener(listener)
        try {
            addons = listOf(addonRef())
            watcher.listener.bookAdded(event(addonBook(bible.initials), added = true))
            awaitChange()
        } finally {
            bible.removeIndexStatusListener(listener)
        }
        assertEquals("the check ran", IndexStatus.UNDONE, bible.indexStatus)
        assertEquals(1 to 0, loads())
        assertEquals(taggedVerses, numbersShown())
    }

    /**
     * Runs [block] with neither the Bible nor the add-on installed, on JSword's own list and with the add-on catalogue
     * of the app. The block gets the Bible as an installation would make it, and its former self.
     */
    private fun withoutBibleAndAddon(block: (new: Book, old: Book) -> Unit) {
        addonRef() // the file of the add-on
        watch(AndroidAddonCatalog())
        val old = target
        val new = SwordBookDriver.instance().getBooks().first { it.initials == old.initials }
        Books.installed().removeBook(old)
        try {
            block(new, old)
        } finally {
            Books.installed().getBook("Addon")?.let { Books.installed().removeBook(it) }
            joinChange() // the removal has the index checked
            FtsTestSupport.dropIndex(new)
            Books.installed().addBook(old)
        }
    }

    /** An index of [bible] is current with the add-on and with nothing else. */
    private fun assertIndexNamesTheAddon(bible: Book) {
        assertFalse(FtsTestSupport.manager.needsReindexing(bible))
        val provider = StrongsOverlays.provider
        StrongsOverlays.provider = null
        try {
            assertTrue(FtsTestSupport.manager.needsReindexing(bible))
        } finally {
            StrongsOverlays.provider = provider
        }
    }

    /** The download page fetches both at the same time, and the add-on is much smaller. */
    @Test fun anAddonThatArrivesBeforeItsBibleIsUsedFromTheFirstRead() = withoutBibleAndAddon { bible, old ->
        Books.installed().addBook(installedAddon(old.initials))
        awaitChange()
        assertEquals(listOf("Addon"), AndroidAddonCatalog().strongsAddons.map { it.initials })
        assertFalse("not installed", old.hasFeature(FeatureType.STRONGS_NUMBERS))
        assertFalse("not installed", bible.hasFeature(FeatureType.STRONGS_NUMBERS))
        assertThrows(DocumentNotFound::class.java) {
            SwordContentFacade.readOsisFragment(old, old.getKey("Gen.1"), testCoreStrings())
        }

        Books.installed().addBook(bible)
        // Straight after the event, before anything that it launched.
        val hasStrongs = bible.hasFeature(FeatureType.STRONGS_NUMBERS)
        assertEquals("feature and numbers", true to taggedVerses, hasStrongs to numbersShown())
        FtsTestSupport.ensureIndexed(bible)
        assertIndexNamesTheAddon(bible)
    }

    @Test fun anAddonThatArrivesAfterItsBibleIsUsedFromTheNextRead() = withoutBibleAndAddon { bible, _ ->
        Books.installed().addBook(bible)
        assertFalse(bible.hasFeature(FeatureType.STRONGS_NUMBERS))
        assertEquals(0, numbersShown())
        FtsTestSupport.ensureIndexed(bible)

        Books.installed().addBook(installedAddon(bible.initials))
        val hasStrongs = bible.hasFeature(FeatureType.STRONGS_NUMBERS)
        assertEquals("feature and numbers", true to taggedVerses, hasStrongs to numbersShown())
        awaitChange()
        assertEquals(IndexStatus.UNDONE, bible.indexStatus)
        Books.installed().removeBook(Books.installed().getBook("Addon")!!)
        awaitChange()
        assertEquals("the first index fits again", IndexStatus.DONE, bible.indexStatus)

        Books.installed().addBook(installedAddon(bible.initials))
        awaitChange()
        FtsTestSupport.ensureIndexed(bible)
        assertIndexNamesTheAddon(bible)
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
