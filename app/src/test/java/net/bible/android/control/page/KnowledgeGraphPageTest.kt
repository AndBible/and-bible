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

package net.bible.android.control.page

import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.document.canDelete
import net.bible.android.control.link.LinkControl
import com.nhaarman.mockitokotlin2.any
import com.nhaarman.mockitokotlin2.anyOrNull
import net.bible.android.control.link.WindowMode
import net.bible.android.view.activity.nav.NavResultIntents
import net.bible.android.view.activity.page.KeyChooserResults
import net.bible.sharedcore.nav.KeyChooserResult
import com.nhaarman.mockitokotlin2.mock
import com.nhaarman.mockitokotlin2.whenever
import net.bible.android.control.page.window.Window
import net.bible.android.control.page.window.WindowView
import net.bible.android.control.page.window.WindowLayout.WindowState
import net.bible.android.control.page.window.WindowRepository
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.android.database.WorkspaceEntities
import net.bible.service.cloudsync.DocumentSyncProvider
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import net.bible.service.cloudsync.documents.isSyncableDocument
import net.bible.service.common.CommonUtils
import net.bible.service.history.HistoryItem
import net.bible.service.history.HistoryManager
import net.bible.service.history.HistoryPlatform
import net.bible.service.llm.tools.AiDocumentFilter
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookKey
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookManager
import net.bible.service.sword.knowledgegraph.KnowledgeGraphNames
import net.bible.service.sword.knowledgegraph.isKnowledgeGraph
import net.bible.android.view.activity.page.pageTitleText
import net.bible.sharedcore.cloud.DocumentSyncStarter
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedlogic.knowledgegraph.KgKey
import net.bible.sharedlogic.knowledgegraph.KgPage
import net.bible.sharedlogic.knowledgegraph.KgScope
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraphService
import net.bible.sharedlogic.platform.AddonCatalog
import net.bible.test.DatabaseResetter
import org.crosswire.common.util.KUri
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBookDriver
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBackend
import org.crosswire.jsword.book.sword.NullBackend
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.system.Versifications
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.book.sword.SwordGenBook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.dsl.module
import org.koin.java.KoinJavaComponent.get
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/** Knowledge graph pages in windows and history, with the graph installed as an add-on, removed and installed again. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class KnowledgeGraphPageTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var repo: WindowRepository
    private lateinit var previousRepo: WindowRepository
    private lateinit var scope: CoroutineScope
    /** The test's own watcher, so that its work can be waited for. */
    private val watcherScope = AppCoroutineScope()
    private val launcher = OrderedLauncher(watcherScope)
    /** Those of the application, which outlives a test: what one test read must not help the next. */
    private lateinit var previousNames: KnowledgeGraphNames
    private lateinit var watcher: BookInstallWatcher
    /** Of the files that are made; the clock of the file system may not move between two of them. */
    private var clock = 1_700_000_000_000
    private val history get() = get<HistoryManager>(HistoryManager::class.java)
    private val window: Window get() = repo.activeWindow
    private val page get() = window.pageManager.currentGeneralBook
    private val installed get() = Books.installed().getBook(KnowledgeGraphBookManager.INITIALS)
    private val alef = KnowledgeGraphBookKey(KgKey.Entity("person:alef"))

    private fun useNames(names: KnowledgeGraphNames) = GlobalContext.get().loadModules(listOf(module { single { names } }))

    @Before fun setUp() {
        previousNames = get(KnowledgeGraphNames::class.java)
        useNames(KnowledgeGraphNames { get(KnowledgeGraph::class.java) })
        Dispatchers.setMain(UnconfinedTestDispatcher())
        DatabaseResetter.resetDatabase()
        val starter = object : DocumentSyncStarter {
            override fun start(push: List<String>, download: List<String>, remove: List<String>, purge: List<String>, uninstall: List<String>) = Unit
            override fun stop() = Unit
            override fun pushDocuments(initials: List<String>) = Unit
        }
        watcher = BookInstallWatcher(launcher, starter, get(DocumentSyncProvider::class.java),
            get(DocumentSyncSettings::class.java), get(AddonCatalog::class.java), get(KnowledgeGraphService::class.java),
            get(KnowledgeGraphNames::class.java))
        watcher.startListening()
        previousRepo = CommonUtils.windowControl.windowRepository
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        repo = WindowRepository(scope)
        CommonUtils.windowControl.windowRepository = repo
        repo.initializeAtEdge()
        history.clear()
    }

    @After fun tearDown() {
        try {
            removeLanguage()
            removeAddon()
        } finally {
            try {
                // Hand the installed books back to the application's own watcher.
                Books.installed().removeBooksListener(watcher.listener)
                get<BookInstallWatcher>(BookInstallWatcher::class.java).startListening()
                watcherScope.coroutineContext[Job]!!.cancel()
                history.clear()
                repo.clear()
                scope.cancel()
                CommonUtils.windowControl.windowRepository = previousRepo
                DatabaseResetter.resetDatabase()
            } finally {
                useNames(previousNames)
                Dispatchers.resetMain()
            }
        }
    }

    private fun addonBook(): Book = SwordGenBook(SwordBookMetaData("""
        [KgAddon]
        Description=KgAddon
        ModDrv=RawGenBook
        Category=And Bible
        Lang=en
        AndBibleProvidesKnowledgeGraph=graph.sqlite3
    """.trimIndent().encodeToByteArray(), "KgAddon").apply { location = KUri(folder.root.toURI().toString()) }, NullBackend())

    private fun installAddon() {
        val file = File(folder.root, "graph.sqlite3")
        if (!file.exists()) {
            File("../sharedLogic/src/commonTest/resources/knowledge-graph/knowledge-graph.sqlite3").copyTo(file)
        }
        Books.installed().addBook(addonBook())
        awaitChange()
        assertNotNull(installed)
    }

    private fun removeAddon() {
        Books.installed().getBook("KgAddon")?.let { Books.installed().removeBook(it) }
        awaitChange()
        assertNull(installed)
    }

    /** Installs the language module of the fixture, whose language is `xx`, as one for the language that the app has here. */
    private fun installLanguage(nameOfAlef: String) {
        val directory = File(folder.root, "language").apply { mkdirs() }
        val file = File(directory, "xx.sqlite3")
        file.delete()
        File("../sharedLogic/src/commonTest/resources/knowledge-graph/knowledge-graph-xx.sqlite3").copyTo(file)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("UPDATE meta SET value = 'en' WHERE key = 'lang'")
            db.execSQL("UPDATE meta SET value = 'KgAddon' WHERE key = 'for'")
            db.execSQL("UPDATE name SET name = '$nameOfAlef' WHERE entity = 'person:alef' AND kind = 'primary'")
        }
        file.setLastModified(++clock)
        Books.installed().addBook(SwordGenBook(SwordBookMetaData("""
            [KgLanguage]
            Description=KgLanguage
            ModDrv=RawGenBook
            Category=And Bible
            Lang=en
            AndBibleProvidesKnowledgeGraphLanguage=xx.sqlite3
            AndBibleKnowledgeGraphFor=KgAddon
        """.trimIndent().encodeToByteArray(), "KgLanguage").apply { location = KUri(directory.toURI().toString()) }, NullBackend()))
        awaitChange()
    }

    private fun removeLanguage() {
        Books.installed().getBook("KgLanguage")?.let { Books.installed().removeBook(it) }
        awaitChange()
    }

    private fun awaitChange() {
        runBlocking { withTimeout(30_000) { launcher.joinAll() } }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun open(key: KnowledgeGraphBookKey) =
        window.pageManager.setCurrentDocumentAndKey(KnowledgeGraphBookManager.book, key)

    private fun shownPage(): KgPage = runBlocking { (page.currentPageContent() as KnowledgeGraphDocument).page }

    private fun saveAndReload() {
        val id = window.id
        repo.saveIntoDb(false)
        runBlocking { repo.persistence.awaitPersisted() }
        runBlocking { repo.loadFromDb(repo.id) }
        assertNotNull(repo.getWindow(id))
    }

    private fun historyEntity(key: String) = WorkspaceEntities.HistoryItem(
        window.id, net.bible.android.database.DbDate(1000), KnowledgeGraphBookManager.INITIALS, key, null)

    @Test fun `without the add-on there is no trace`() {
        assertNull(installed)
        history.restoreFrom(window, listOf(historyEntity(alef.getOsisRef())))
        assertEquals(emptyList<Any>(), history.getHistory(window.id))
        assertEquals("yet it is kept", listOf(alef.getOsisRef()), history.getEntities(window.id).map { it.key })
        assertFalse(Books.installed().getBooks().any { it.isKnowledgeGraph })
        assertFalse(page.currentDocument?.isKnowledgeGraph == true)
    }

    @Test fun `opening an entity gives its document`() {
        installAddon()
        open(alef)
        val document = runBlocking { page.currentPageContent() }
        val map = runBlocking { document.contentMap() }
        assertEquals("`knowledge-graph`", map["type"])
        assertEquals("`entity/person:alef`", map["key"])
        assertTrue(map["page"].toString().contains("person:alef"))
        assertEquals("Alef", (shownPage() as KgPage.Entity).name)
        assertEquals("Alef", page.key!!.getName())
        assertFalse(page.isSpeakable)
        assertFalse(window.pageManager.hasStrongs)
        assertFalse(page.isSearchable)
        assertFalse(page.isSyncable)
    }

    @Test fun `verses have the names of the window's Bible, as it was when the page was made`() {
        installAddon()
        assertNull(page.knowledgeGraphVersification)
        open(alef)
        val mentions = (shownPage() as KgPage.Entity).run { sections.single { it.id == "mentions" }.items.first().verses!! to mentionBooks.first() }
        val bible = window.pageManager.currentBible.versification
        assertEquals("Gen.1.1", mentions.first.osis)
        assertEquals(VerseRange(bible, Verse(bible, BibleBook.GEN, 1, 1)).abbreviated, mentions.first.name)
        assertEquals(bible.getShortName(BibleBook.GEN), mentions.second.name)
        assertEquals(bible, page.knowledgeGraphVersification)

        // A real module: the page asks the driver of its document, which a mock does not have.
        val german = Versifications.instance().getVersification("German")!!
        window.pageManager.currentBible.onlySetCurrentDocument(Books.installed().getBook("FinRK")!!)
        assertEquals(german, window.pageManager.currentBible.versification)
        assertEquals("the page is still the old one", bible, page.knowledgeGraphVersification)
        shownPage()
        assertEquals(german, page.knowledgeGraphVersification)
    }

    @Test fun `next and previous and scrolling do not move the page`() {
        installAddon()
        open(alef)
        runBlocking { page.next(); page.previous() }
        assertEquals(alef, page.key)
        assertEquals(alef, page.getKeyPlus(alef, 1, KnowledgeGraphBookManager.book))
        assertFalse(page.updateKeyFromScrolledOsisRef("Gen.1.1"))
        assertEquals(alef, page.key)
    }

    @Test fun `choosing the book shows the start page`() {
        installAddon()
        window.pageManager.setCurrentDocument(installed)
        assertTrue(window.pageManager.currentPage === page)
        assertEquals("start", page.key!!.getOsisRef())
        assertTrue(shownPage() is KgPage.Start)
    }

    @Test fun `choosing the book from an entity page opens the start page and records the entity`() {
        installAddon()
        open(alef)
        val recording = HistoryManager(CommonUtils.windowControl, object : HistoryPlatform {
            override fun screenHistoryItem(window: Window, screenToken: Any?): HistoryItem? = null
            override fun isOnReadingScreen() = true
            override fun leaveCurrentScreen() = Unit
        })
        try {
            window.pageManager.setCurrentDocument(installed)
            assertEquals("start", page.key!!.getOsisRef())
            assertEquals(listOf(alef.getOsisRef()), recording.getEntities(window.id).map { it.key })
        } finally {
            HistoryManager.resetInstanceForTest()
        }
    }

    @Test fun `choosing the book from a Bible opens the start page`() {
        installAddon()
        open(alef)
        window.pageManager.setCurrentDocument(window.pageManager.currentBible.currentDocument)
        assertTrue(window.pageManager.isBibleShown)
        window.pageManager.setCurrentDocument(installed)
        assertTrue(window.pageManager.currentPage === page)
        assertEquals("start", page.key!!.getOsisRef())
    }

    @Test fun `the book is never a default document`() {
        installAddon()
        // Nothing but the graph, whatever general books the test environment has.
        val others = Books.installed().getBooks { it.bookCategory == BookCategory.GENERAL_BOOK && !it.isKnowledgeGraph }
        others.forEach { Books.installed().removeBook(it) }
        val setting = "default-${BookCategory.GENERAL_BOOK.name}"
        val previous = CommonUtils.settings.getString(setting, null)
        try {
            assertNull(page.currentDocument)
            CommonUtils.settings.setString(setting, KnowledgeGraphBookManager.INITIALS)
            assertNull(page.currentDocument)
        } finally {
            CommonUtils.settings.setString(setting, previous)
            others.forEach { Books.installed().addBook(it) }
        }
    }

    @Test fun `a hidden window loads the changed page when it is shown`() {
        installAddon()
        open(alef)
        window.loadText()
        window.windowState = WindowState.MINIMISED
        val generation = window.contentLoadGeneration
        removeAddon()
        assertEquals("nothing is loaded while hidden", generation, window.contentLoadGeneration)
        window.windowState = WindowState.VISIBLE
        // A view that is up to date: only a forgotten document makes the window load again.
        window.bibleView = mock<WindowView>().also { whenever(it.lastUpdated).thenReturn(Long.MAX_VALUE) }
        window.updateOrScroll()
        assertTrue(window.contentLoadGeneration > generation)
    }

    @Test fun `a change during the first load loads the window again`() {
        installAddon()
        open(alef)
        val before = window.contentLoadGeneration
        window.loadText()
        val first = window.contentLoadGeneration
        assertTrue(first > before)
        removeAddon()
        assertTrue(window.contentLoadGeneration > first)
    }

    /** The documents that the open window gave its view, by what they show. */
    @Test fun `an open page is loaded again when a language module or the graph comes, changes or goes`() {
        val shown = CopyOnWriteArrayList<String>()
        val view = mock<WindowView>()
        runBlocking {
            whenever(view.loadDocument(any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())).thenAnswer { call ->
                val page = (call.getArgument<Any>(0) as KnowledgeGraphDocument).page
                shown += (page as? KgPage.Entity)?.name ?: page::class.simpleName!!
                Unit
            }
        }
        installAddon()
        window.bibleView = view
        open(alef)
        window.loadText()
        fun awaitShown(expected: String) {
            val end = System.nanoTime() + 20_000_000_000
            while (shown.lastOrNull() != expected && System.nanoTime() < end) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(expected, shown.lastOrNull())
        }
        awaitShown("Alef")
        installLanguage("First")
        awaitShown("First")
        installLanguage("Second")
        awaitShown("Second")
        removeLanguage()
        awaitShown("Alef")
        removeAddon()
        awaitShown("Unavailable")
        installAddon()
        awaitShown("Alef")
    }

    @Test fun `a chooser answer opens its page also when the add-on was removed meanwhile`() {
        val extras = NavResultIntents.forKeyChooser(
            KeyChooserResult(key = alef.getOsisRef(), book = KnowledgeGraphBookManager.INITIALS)
        ).extras
        fun choose() {
            window.pageManager.setCurrentDocument(window.pageManager.currentBible.currentDocument)
            assertTrue(KeyChooserResults.apply(window.pageManager, extras, null))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(window.pageManager.currentPage === page)
            assertEquals(KnowledgeGraphBookManager.INITIALS, page.currentDocument?.initials)
            assertTrue(page.currentDocument!!.isKnowledgeGraph)
            assertEquals(alef, page.key)
        }
        installAddon()
        choose()
        removeAddon()
        choose()
        // Another module can have its initials.
        val metadata = SwordBookMetaData(
            ("[${KnowledgeGraphBookManager.INITIALS}]\nDescription=Other\nCategory=Generic Books\nLang=en\nVersion=1.0\n" +
                "Encoding=UTF-8\nSourceType=OSIS\nModDrv=RawGenBook").encodeToByteArray(),
            KnowledgeGraphBookManager.INITIALS,
        ).also { it.setDriver(SwordBookDriver.instance()) }
        val other = SwordGenBook(metadata, KnowledgeGraphBackend(metadata))
        Books.installed().addBook(other)
        try {
            choose()
        } finally {
            Books.installed().removeBook(other)
        }
    }

    @Test fun `a page without a key shows the start page`() {
        installAddon()
        page.setCurrentDocument(installed)
        assertTrue(shownPage() is KgPage.Start)
    }

    @Test fun `a link opens the page`() {
        installAddon()
        val linkControl = get<LinkControl>(LinkControl::class.java)
        linkControl.openKnowledgeGraph(KgKey.Entity("person:alef"))
        shadowOf(Looper.getMainLooper()).idle()
        val pages = repo.windowList.map { it.pageManager.currentPage }.filter { it.currentDocument?.isKnowledgeGraph == true }
        assertEquals(listOf(alef.getOsisRef()), pages.map { it.key?.getOsisRef() })
    }

    @Test fun `a link without the add-on leaves no trace`() {
        val linkControl = get<LinkControl>(LinkControl::class.java)
        val strings = get<net.bible.sharedcore.platform.CoreStrings>(net.bible.sharedcore.platform.CoreStrings::class.java)
        fun windows() = repo.windowList.map { it.id to it.pageManager.currentPage.let { p -> p.currentDocument?.initials to p.key?.getOsisRef() } }
        val before = windows()
        val mode = linkControl.windowMode
        try {
            for (windowMode in WindowMode.entries) {
                org.robolectric.shadows.ShadowToast.reset()
                linkControl.windowMode = windowMode
                linkControl.openKnowledgeGraph(KgKey.Entity("person:alef"))
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("$windowMode", before, windows())
                assertEquals(strings.documentNotInstalled(strings.knowledgeGraphDocumentName),
                    org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
            }
        } finally {
            linkControl.windowMode = mode
        }
        assertEquals(emptyList<Any>(), history.getEntities(window.id))
    }

    @Test fun `a key with a colon and a slash survives the window and the history`() {
        installAddon()
        val key = KnowledgeGraphBookKey(KgKey.Entity("person:a/b"))
        open(key)
        history.restoreFrom(window, listOf(historyEntity(key.getOsisRef())))
        saveAndReload()
        assertEquals(key, page.key)
        assertEquals(KgPage.NotFound("entity/person:a/b"), shownPage())
        assertEquals(listOf("entity/person:a/b"), history.getEntities(window.id).map { it.key })
        assertEquals(1, history.getHistory(window.id).size)
    }

    @Test fun `the window is restored to the same page and the history item survives`() {
        installAddon()
        open(alef)
        history.restoreFrom(window, listOf(historyEntity(alef.getOsisRef())))
        saveAndReload()
        assertTrue(window.pageManager.currentPage === page)
        assertTrue(page.currentDocument!!.isKnowledgeGraph)
        assertEquals(alef, page.key)
        assertEquals("Alef", (shownPage() as KgPage.Entity).name)
        history.restoreFrom(window, history.getEntities(window.id))
        assertEquals(listOf(alef.getOsisRef()), history.getEntities(window.id).map { it.key })
        assertEquals(1, history.getHistory(window.id).size)
    }

    @Test fun `the views survive the window and have the name of what they are about`() {
        installAddon()
        for ((key, name) in listOf(
            "tree/person:alef" to "Family tree: Alef", "map/entity/event:long-walk" to "Map: The long walk",
            "timeline/entity/person:alef@event:long-walk" to "Timeline: Alef",
        )) {
            open(KnowledgeGraphBookKey(KgKey.parse(key)!!))
            saveAndReload()
            assertEquals(key, page.key!!.getOsisRef())
            val shown = shownPage()
            assertTrue("$shown", shown is KgPage.Tree || shown is KgPage.Map || shown is KgPage.Timeline)
            assertEquals(name, page.key!!.getName())
        }
        open(KnowledgeGraphBookKey(KgKey.Map(KgScope.Verses(1002001, 1002012))))
        assertEquals("Map: " + (shownPage() as KgPage.Map).verses!!.name, page.key!!.getName())
    }

    private fun historyTitles() = history.getHistory(window.id).map { it.description.toString().removeSuffix(" Bible Knowledge Graph") }

    private val walks = listOf(
        "entity/event:long-walk", "map/entity/event:long-walk", "timeline/entity/event:long-walk", "tree/person:alef-smith", "timeline/all",
        "start", "entity/theme:not-there",
    )
    private val titlesOfWalks = listOf(
        "The long walk", "Map: The long walk", "Timeline: The long walk", "Family tree: Alef the smith", "Timeline",
        "Bible Knowledge Graph", "Not there",
    )

    /** As after a restart: no page is loaded. */
    @Test fun `the restored history and window have the names of their pages before those are loaded`() {
        installAddon()
        open(KnowledgeGraphBookKey(KgKey.parse("tree/place:ford")!!))
        history.restoreFrom(window, walks.reversed().map { historyEntity(it) })
        val names = get<KnowledgeGraphNames>(KnowledgeGraphNames::class.java)
        assertEquals("not known yet", emptyList<String>(), listOf("event:long-walk", "person:alef-smith", "place:ford").mapNotNull { names[it] })
        saveAndReload()
        assertEquals(titlesOfWalks, historyTitles())
        assertEquals("Family tree: Reed Ford", pageTitleText(get(PageControl::class.java)))
    }

    /** The history of a workspace that was loaded without the graph, then the graph, a language module of it, and neither. */
    @Test fun `the names in the history follow the installed graph`() {
        history.restoreFrom(window, listOf(historyEntity("entity/place:tarn"), historyEntity("tree/person:alef")))
        saveAndReload()
        installAddon()
        assertEquals(listOf("Family tree: Alef", "Black Tarn"), historyTitles())
        installLanguage("Aalef")
        assertEquals(listOf("Family tree: Aalef", "Black Tarn"), historyTitles())
        val names = get<KnowledgeGraphNames>(KnowledgeGraphNames::class.java)
        removeLanguage()
        assertEquals("Alef", names["person:alef"])
        removeAddon()
        assertEquals("the last name stays for the window that is open", "Black Tarn", names["place:tarn"])
    }

    @Test fun `the open page stays when the add-on goes and comes back`() {
        installAddon()
        open(alef)
        shownPage()
        ShadowLog.clear()
        removeAddon()
        assertTrue(page.currentDocument!!.isKnowledgeGraph)
        assertEquals(KgPage.Unavailable("entity/person:alef"), shownPage())
        assertTrue("the window is loaded again", ShadowLog.getLogs().any { it.msg == "updateText ${window.hashCode()}" })
        ShadowLog.clear()
        installAddon()
        assertEquals("Alef", (shownPage() as KgPage.Entity).name)
        assertTrue(ShadowLog.getLogs().any { it.msg == "updateText ${window.hashCode()}" })
    }

    @Test fun `a saved key of a missing entity gives not found`() {
        installAddon()
        open(KnowledgeGraphBookKey(KgKey.Entity("person:nobody")))
        saveAndReload()
        assertEquals(KgPage.NotFound("entity/person:nobody"), shownPage())
    }

    @Test fun `the book may be registered after the window and the history are restored`() {
        installAddon()
        open(alef)
        repo.saveIntoDb(false)
        runBlocking { repo.persistence.awaitPersisted() }
        removeAddon()
        runBlocking { repo.loadFromDb(repo.id) }
        history.restoreFrom(window, listOf(historyEntity(alef.getOsisRef())))
        assertTrue(page.currentDocument!!.isKnowledgeGraph)
        assertEquals(alef, page.key)
        assertEquals(emptyList<Any>(), history.getHistory(window.id))
        installAddon()
        assertEquals("Alef", (shownPage() as KgPage.Entity).name)
        assertEquals(1, history.getHistory(window.id).size)
    }

    @Test fun `the book is not deleted, synced or offered to the AI tools`() {
        installAddon()
        val book = installed!!
        assertFalse(book.canDelete)
        assertFalse(book.isSyncableDocument)
        assertFalse(AiDocumentFilter.isAllowed(book.initials))
        assertFalse(AiDocumentFilter.filterAllowed(Books.installed().getBooks()).any { it.isKnowledgeGraph })
    }

    @Test fun `the book gets no row in the document backup database`() {
        installAddon()
        awaitChange()
        val dao = net.bible.service.db.DatabaseContainer.instance.repoDb.swordDocumentInfoDao()
        assertNull(runBlocking { dao.getBook(KnowledgeGraphBookManager.INITIALS) })
        assertNotNull(runBlocking { dao.getBook("KgAddon") })
    }
}
