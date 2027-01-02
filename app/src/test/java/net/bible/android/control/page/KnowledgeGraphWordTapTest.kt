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
import com.nhaarman.mockitokotlin2.mock
import com.nhaarman.mockitokotlin2.whenever
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.link.LinkControl
import net.bible.android.control.link.WindowMode
import net.bible.android.control.page.window.Window
import net.bible.android.control.page.window.WindowRepository
import net.bible.android.control.page.window.WindowView
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.service.cloudsync.DocumentSyncProvider
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import net.bible.service.common.CommonUtils
import net.bible.service.download.FakeBookFactory
import net.bible.service.sword.BookAndKey
import net.bible.service.sword.BookAndKeyList
import net.bible.sharedcore.bibleview.BibleViewJsChannel
import net.bible.sharedcore.bibleview.JsHost
import net.bible.sharedcore.cloud.DocumentSyncStarter
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.OrderedLauncher
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import net.bible.sharedlogic.knowledgegraph.KgWordResult
import net.bible.sharedlogic.knowledgegraph.KgWordTap
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import net.bible.sharedlogic.knowledgegraph.knowledgeGraphReadLimit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraphService
import net.bible.sharedlogic.platform.AddonCatalog
import net.bible.sharedui.reading.bridge.ReadingNavigator
import net.bible.sharedui.reading.bridge.ReadingWindowSurface
import net.bible.sharedui.reading.session.BibleWindowSession
import net.bible.sharedui.reading.session.ReadingLinkHandler
import net.bible.test.DatabaseResetter
import org.crosswire.common.util.KUri
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.NullBackend
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.book.sword.SwordGenBook
import org.crosswire.jsword.passage.PassageKeyFactory
import org.crosswire.jsword.versification.system.Versifications
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.koin.java.KoinJavaComponent.get
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A tapped Strong's word with the knowledge graph: from the `ab-w` link to the document of the window. The graph is
 * the fixture (`expected-lookups.json` tells what its words lead to), installed as an add-on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class KnowledgeGraphWordTapTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var repo: WindowRepository
    private lateinit var previousRepo: WindowRepository
    private lateinit var scope: CoroutineScope
    /** The link handler's own, so that the end of its lookup can be waited for. */
    private val tapScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val watcherScope = AppCoroutineScope()
    private val launcher = OrderedLauncher(watcherScope)
    private lateinit var watcher: BookInstallWatcher
    private lateinit var handler: ReadingLinkHandler
    private lateinit var session: BibleWindowSession
    private val linkControl get() = get<LinkControl>(LinkControl::class.java)
    private lateinit var previousMode: WindowMode
    private val window: Window get() = repo.activeWindow
    private val page get() = window.pageManager.currentGeneralBook
    private val shownList get() = window.pageManager.currentPage.key as BookAndKeyList

    private val readLimit = knowledgeGraphReadLimit

    @Before fun setUp() {
        // The host can be slow.
        knowledgeGraphReadLimit = 1.minutes
        DatabaseResetter.resetDatabase()
        val starter = object : DocumentSyncStarter {
            override fun start(push: List<String>, download: List<String>, remove: List<String>, purge: List<String>, uninstall: List<String>) = Unit
            override fun stop() = Unit
            override fun pushDocuments(initials: List<String>) = Unit
        }
        watcher = BookInstallWatcher(launcher, starter, get(DocumentSyncProvider::class.java),
            get(DocumentSyncSettings::class.java), get(AddonCatalog::class.java), get(KnowledgeGraphService::class.java))
        watcher.startListening()
        previousRepo = CommonUtils.windowControl.windowRepository
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        repo = WindowRepository(scope)
        CommonUtils.windowControl.windowRepository = repo
        repo.initializeAtEdge()
        previousMode = linkControl.windowMode
        linkControl.windowMode = WindowMode.WINDOW_MODE_THIS
        session = BibleWindowSession(
            window, BibleViewJsChannel(mock<JsHost>()) {}, { tapScope },
            mock<ReadingWindowSurface>(), mock<ReadingNavigator>(),
            windowControlProvider = { CommonUtils.windowControl },
            linkControlProvider = { linkControl },
        )
        handler = ReadingLinkHandler(session) { _, _, _, _ -> }
    }

    @After fun tearDown() {
        knowledgeGraphReadLimit = readLimit
        try {
            removeAddon()
        } finally {
            Books.installed().removeBooksListener(watcher.listener)
            get<BookInstallWatcher>(BookInstallWatcher::class.java).startListening()
            watcherScope.coroutineContext[Job]!!.cancel()
            linkControl.windowMode = previousMode
            repo.clear()
            scope.cancel()
            tapScope.cancel()
            CommonUtils.windowControl.windowRepository = previousRepo
            DatabaseResetter.resetDatabase()
        }
    }

    private val graphFile get() = File(folder.root, "graph.sqlite3")

    private fun addonBook(): Book = SwordGenBook(SwordBookMetaData("""
        [KgAddon]
        Description=KgAddon
        ModDrv=RawGenBook
        Category=And Bible
        Lang=en
        AndBibleProvidesKnowledgeGraph=graph.sqlite3
    """.trimIndent().encodeToByteArray(), "KgAddon").apply { location = KUri(folder.root.toURI().toString()) }, NullBackend())

    /** [mentions]: extra rows `verse, strong, entity id, certainty` of naming mentions. */
    private fun installAddon(vararg mentions: Array<Any>) {
        if (!graphFile.exists()) {
            File("../sharedLogic/src/commonTest/resources/knowledge-graph/knowledge-graph.sqlite3").copyTo(graphFile)
        }
        if (mentions.isNotEmpty()) {
            SQLiteDatabase.openDatabase(graphFile.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                for (row in mentions) {
                    db.execSQL("INSERT INTO mention VALUES (?, ?, NULL, ?, 'name', ?, 2)", row)
                }
            }
        }
        Books.installed().addBook(addonBook())
        awaitChange()
    }

    private fun removeAddon() {
        Books.installed().getBook("KgAddon")?.let { Books.installed().removeBook(it) }
        awaitChange()
    }

    private fun awaitChange() {
        runBlocking { withTimeout(30_000) { launcher.joinAll() } }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private var generation = 0L

    private fun tap(query: String) {
        // The tap is on a page that shows what the window has now.
        session.admission.admitCurrentForTest(++generation, shown = true)
        assertTrue(handler.handle("ab-w://?$query"))
        val deadline = System.currentTimeMillis() + 10_000
        do {
            check(System.currentTimeMillis() < deadline) { "the tap did not end" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        } while (session.scope.coroutineContext[Job]!!.children.any())
    }

    private fun tapWord(verse: String, vararg strongs: String, v11n: String = "KJVA", occurrences: String = "") =
        tap(strongs.joinToString("&") { "strong=$it" } + "&kg-verse=$verse&kg-v11n=$v11n&kg-occ=$occurrences")

    private fun documentMap(): Map<String, Any> =
        runBlocking { page.currentPageContent().contentMap() } - "id"

    private fun tabs(): List<JsonObject> = documentMap()["knowledgeGraph"]
        ?.let { Json.parseToJsonElement(it.toString()).jsonArray.map { tab -> tab.jsonObject } }.orEmpty()

    private fun JsonObject.text(name: String) = get(name).let { if (it == JsonNull) null else it!!.jsonPrimitive.content }
    private val JsonObject.uncertain get() = get("uncertain")!!.jsonPrimitive.boolean
    private fun tabKeys() = tabs().map { it.text("key") }

    @Test fun `a padded number opens the entity of the verse as a tab`() {
        installAddon()
        tapWord("Gen.1.1", "H09001", occurrences = "1")
        assertEquals(KgWordTap(listOf(KgWordTap.Word(1001001, "H9001", 1))), shownList.wordTap)
        val tab = tabs().single()
        assertEquals("entity/person:alef", tab.text("key"))
        assertEquals("entity", tab["page"]!!.jsonObject.text("type"))
        assertEquals("Alef", tab["page"]!!.jsonObject.text("name"))
        assertEquals(false, tab.uncertain)
        assertNull(tab.text("choiceKey"))
        assertEquals("`strongs`", documentMap()["contentType"])
        assertNotNull(page.knowledgeGraphVersification)
    }

    @Test fun `a verse of a Bible with Hebrew numbering is converted`() {
        installAddon(arrayOf(1031055, "H9001", 8, "stated"))
        tapWord("Gen.32.1", "H9001", v11n = "Leningrad")
        assertEquals(listOf("entity/person:alef"), tabKeys())
        assertEquals(1031055, shownList.wordTap!!.words.single().verse)
    }

    @Test fun `a verse without exactly one counterpart finds nothing`() {
        installAddon(arrayOf(19051001, "H9001", 8, "stated"))
        // A psalm title in the German numbering: verse 0 in KJVA.
        tapWord("Ps.51.1", "H9001", v11n = "German")
        assertNull((window.pageManager.currentPage.key as? BookAndKeyList)?.wordTap)
        // The mention is there.
        tapWord("Ps.51.1", "H9001", v11n = "KJV")
        assertEquals(listOf("entity/person:alef"), tabKeys())
    }

    @Test fun `two numbers give two tabs`() {
        installAddon()
        tapWord("Gen.1.1", "H9001", "H9011")
        assertEquals(listOf("entity/person:alef", "entity/place:holm"), tabKeys())
    }

    @Test fun `two numbers of one entity give one tab`() {
        installAddon()
        tapWord("Gen.1.3", "H9001", "H9017")
        assertEquals(listOf("entity/person:alef-smith"), tabKeys())
    }

    @Test fun `the tab of one entity is certain when any of its words is`() {
        installAddon(arrayOf(1001010, "H9001", 8, "uncertain"), arrayOf(1001010, "H9011", 8, "stated"))
        tapWord("Gen.1.10", "H9001")
        assertTrue(tabs().single().uncertain)
        tapWord("Gen.1.10", "H9001", "H9011")
        assertEquals(false, tabs().single().uncertain)
        tapWord("Gen.1.10", "H9011", "H9001")
        assertEquals(false, tabs().single().uncertain)
    }

    @Test fun `a word that can mean others links to them, also in a merged tab`() {
        installAddon(arrayOf(1001004, "H9017", 9, "stated"))
        tapWord("Gen.1.4", "H9001", occurrences = "1")
        assertEquals("entity/person:alef-smith", tabs().single().text("key"))
        assertEquals("choice/1001004/H9001", tabs().single().text("choiceKey"))
        tapWord("Gen.1.4", "H9017", "H9001", occurrences = ",1")
        assertEquals("choice/1001004/H9001", tabs().single().text("choiceKey"))
    }

    @Test fun `a word of several entities gives the choice and a word of themes their page`() {
        installAddon()
        tapWord("Gen.1.4", "H9001")
        tabs().single().let {
            assertEquals("choice/1001004/H9001", it.text("key"))
            assertEquals("choice", it["page"]!!.jsonObject.text("type"))
            assertNull(it.text("choiceKey"))
        }
        tapWord("Gen.3.4", "H9031")
        tabs().single().let {
            assertEquals("word/H9031", it.text("key"))
            assertEquals("word", it["page"]!!.jsonObject.text("type"))
            assertNull(it.text("choiceKey"))
        }
    }

    @Test fun `a verb gives a tab that refers to its subject, also in a restored window`() {
        installAddon()
        tapWord("Gen.1.6", "H9021")
        fun check() = tabs().single().let {
            assertEquals("entity/person:alef", it.text("key"))
            assertTrue(it["referring"]!!.jsonPrimitive.boolean)
        }
        check()
        repo.saveIntoDb(false)
        runBlocking { repo.persistence.awaitPersisted() }
        runBlocking { repo.loadFromDb(repo.id) }
        check()
        tapWord("Gen.1.7", "H9021")
        tabs().single().let {
            assertEquals("choice/1001007/H9021", it.text("key"))
            assertTrue(it["page"]!!.jsonObject["referring"]!!.jsonPrimitive.boolean)
        }
    }

    @Test fun `a number that the text marks as unsure gives an uncertain tab, also in a restored window`() {
        installAddon()
        tap("strong=H09001&strong-unsure=H09001&strong-alt=H09001.H0935&kg-verse=Gen.1.1&kg-v11n=KJVA&kg-occ=1")
        assertTrue(tabs().single().uncertain)
        repo.saveIntoDb(false)
        runBlocking { repo.persistence.awaitPersisted() }
        runBlocking { repo.loadFromDb(repo.id) }
        assertTrue(tabs().single().uncertain)
        tap("strong=H9001&strong=H9011&strong-unsure=H9011&kg-verse=Gen.1.1&kg-v11n=KJVA&kg-occ=1,1")
        assertEquals(listOf(false, true), tabs().map { it.uncertain })
    }

    /** Runs [test] while each lookup of the graph takes until [end], or [seconds]. */
    private fun withSlowGraph(seconds: Long, test: () -> Unit) {
        val koin = org.koin.mp.KoinPlatform.getKoin()
        val graph = koin.get<KnowledgeGraph>()
        val end = CountDownLatch(1)
        koin.loadModules(listOf(org.koin.dsl.module { single<KnowledgeGraph> {
            object : KnowledgeGraph by graph {
                override fun lookupWord(verseCodes: List<Int>, strong: String, occurrence: Int?): KgWordResult {
                    end.await(seconds, TimeUnit.SECONDS)
                    return graph.lookupWord(verseCodes, strong, occurrence)
                }
            }
        } }))
        try {
            knowledgeGraphReadLimit = 200.milliseconds
            test()
        } finally {
            end.countDown()
            koin.loadModules(listOf(org.koin.dsl.module { single<KnowledgeGraph> { graph } }))
        }
    }

    @Test fun `tabs that cannot be read in time leave the dictionary`() {
        installAddon()
        tap("strong=H0430")
        val plain = documentMap()
        tapWord("Gen.1.1", "H0430", "H9001")
        withSlowGraph(seconds = 20) {
            val started = System.currentTimeMillis()
            val map = documentMap()
            assertTrue("given up in time", System.currentTimeMillis() - started < 15_000)
            assertNull(map["knowledgeGraph"])
            assertEquals(plain["type"], map["type"])
            assertTrue(map["osisFragments"].toString() != "[]")
        }
    }

    @Test fun `tabs are waited for longer when no dictionary has the word`() {
        installAddon()
        tapWord("Gen.1.1", "H9001")
        withSlowGraph(seconds = 1) { assertEquals(listOf("entity/person:alef"), tabKeys()) }
    }

    @Test fun `a number without a mention leaves the key and the document as without the graph`() {
        installAddon()
        tap("strong=H0430")
        val stored = shownList.storedRef
        val map = documentMap()
        tapWord("Gen.1.1", "H0430", occurrences = "1")
        assertNull(shownList.wordTap)
        assertEquals(stored, shownList.storedRef)
        assertEquals(map, documentMap())
    }

    @Test fun `a stored and restored window keeps the tab, also without the add-on`() {
        installAddon()
        tapWord("Gen.1.1", "H9001")
        val stored = shownList.storedRef
        repo.saveIntoDb(false)
        runBlocking { repo.persistence.awaitPersisted() }
        runBlocking { repo.loadFromDb(repo.id) }
        assertEquals(listOf("entity/person:alef"), tabKeys())
        removeAddon()
        runBlocking { repo.loadFromDb(repo.id) }
        assertEquals(stored, shownList.storedRef)
        assertNull(documentMap()["knowledgeGraph"])
        installAddon()
        assertEquals(listOf("entity/person:alef"), tabKeys())
    }

    @Test fun `removing the add-on gives the plain document and adding it again brings the tab back`() {
        installAddon()
        tap("strong=H0430")
        val plain = documentMap()
        tapWord("Gen.1.1", "H0430", "H9001")
        window.loadText()
        var generation = window.contentLoadGeneration
        removeAddon()
        assertTrue("loaded again", window.contentLoadGeneration > generation)
        assertNull(documentMap()["knowledgeGraph"])
        generation = window.contentLoadGeneration
        installAddon()
        assertTrue("loaded again", window.contentLoadGeneration > generation)
        assertEquals(listOf("entity/person:alef"), tabKeys())
        assertTrue(plain.isNotEmpty())
    }

    @Test fun `a tab without any dictionary entry gives a Strong's document with no error card`() {
        val missing = get<FakeBookFactory>(FakeBookFactory::class.java).giveDoesNotExist("NoSuchDictionary")
        val kjv = Versifications.instance().getVersification("KJV")!!
        val list = BookAndKeyList().apply {
            addAll(BookAndKey(PassageKeyFactory.instance().getKey(kjv, "Gen.1.1"), missing))
            wordTap = KgWordTap(listOf(KgWordTap.Word(1001001, "H9001", null)))
        }
        window.pageManager.setCurrentDocumentAndKey(get<FakeBookFactory>(FakeBookFactory::class.java).multiDocument, list)
        assertTrue("without the graph the card says what is missing", documentMap()["osisFragments"].toString() != "[]")
        installAddon()
        assertEquals("[]", documentMap()["osisFragments"])
        assertEquals("`strongs`", documentMap()["contentType"])
        window.pageManager.setCurrentDocumentAndKey(get<FakeBookFactory>(FakeBookFactory::class.java).multiDocument,
            BookAndKeyList().apply { wordTap = list.wordTap })
        assertEquals(listOf("entity/person:alef"), tabKeys())
        assertEquals("`strongs`", documentMap()["contentType"])
    }
    @Test fun `a list with only the tap says that nothing was found while the add-on is away`() {
        val list = BookAndKeyList().apply { wordTap = KgWordTap(listOf(KgWordTap.Word(1001001, "H9001", null))) }
        installAddon()
        window.pageManager.setCurrentDocumentAndKey(get<FakeBookFactory>(FakeBookFactory::class.java).multiDocument, list)
        assertEquals(listOf("entity/person:alef"), tabKeys())
        removeAddon()
        val map = documentMap()
        assertEquals("`error`", map["type"])
        assertTrue(map["errorMessage"].toString(), map["errorMessage"].toString().contains("not found"))
        assertEquals("the key stays", list, shownList)
        installAddon()
        assertEquals(listOf("entity/person:alef"), tabKeys())
    }
}
