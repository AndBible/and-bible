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

package net.bible.sharedlogic.knowledgegraph

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.bible.android.control.document.DocumentChanges
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.service.cloudsync.CloudSyncProvider
import net.bible.service.cloudsync.DocumentSyncProvider
import net.bible.service.cloudsync.documents.DocumentSync
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.DatabaseHost
import net.bible.service.db.FakeDatabaseHost
import net.bible.service.db.newTestDir
import net.bible.service.db.openSqliteImmutable
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookManager
import net.bible.sharedcore.cloud.DocumentSyncStarter
import net.bible.sharedcore.event.Subscription
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedlogic.platform.AddonCatalog
import net.bible.sharedlogic.platform.AddonReadingPlan
import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import net.bible.sharedlogic.platform.KnowledgeGraphLanguageAddon
import net.bible.sharedlogic.platform.StrongsAddonRef
import okio.Path
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.BooksEvent
import org.crosswire.jsword.book.strongs.StrongsOverlayProvider
import org.crosswire.jsword.book.strongs.StrongsOverlays
import org.crosswire.jsword.book.sword.NullBackend
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.book.sword.SwordGenBook
import java.io.File
import java.io.RandomAccessFile
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Installing, updating and removing a knowledge graph while the app runs, through the install watcher. */
class KnowledgeGraphLiveChangeTest {
    private val files = KgTestFiles()
    private val path = files.root / "graph.sqlite3"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val launcher = OrderedLauncher(scope)

    /** The installed add-ons. */
    @Volatile private var bases = emptyList<KnowledgeGraphAddon>()
    @Volatile private var languages = emptyList<KnowledgeGraphLanguageAddon>()
    private val languagePath = files.root / "language.sqlite3"
    private val listings = AtomicInteger()

    /** Lets whatever has been launched for the graph finish before the list of add-ons is dropped. */
    @Volatile private var settleBeforeClear = false

    /** Keeps its list until it is told to drop it, as the real catalogs do. */
    private val catalog = object : AddonCatalog {
        @Volatile private var cached: List<KnowledgeGraphAddon>? = null
        override fun clearCaches() {
            if (settleBeforeClear) runBlocking { withTimeout(30_000) { launcher.join("knowledge-graph-addon") } }
            cached = null
            cachedLanguages = null
        }
        override val readingPlans = emptyMap<String, AddonReadingPlan>()
        override val strongsAddons = emptyList<StrongsAddonRef>()
        override val knowledgeGraphBases: List<KnowledgeGraphAddon>
            get() {
                listings.incrementAndGet()
                return cached ?: bases.also { cached = it }
            }
        @Volatile private var cachedLanguages: List<KnowledgeGraphLanguageAddon>? = null
        override val knowledgeGraphLanguages get() = cachedLanguages ?: languages.also { cachedLanguages = it }
    }
    private val service = KnowledgeGraphService(languages = { catalog.knowledgeGraphLanguages }) { catalog.knowledgeGraphBases }

    /** The state that the subscribers of the change event saw, one for each event. */
    private val seen = CopyOnWriteArrayList<KgAvailability>()
    private lateinit var subscription: Subscription
    private lateinit var watcher: BookInstallWatcher

    /** A watcher like [watcher] that looks after another graph service. */
    private lateinit var watcherFor: (KnowledgeGraphService) -> BookInstallWatcher
    private var previousHost: DatabaseHost? = null
    private var savedProvider: StrongsOverlayProvider? = null
    private var clock = 1_700_000_000_000

    private inline fun <reified T : Any> unused(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ -> error("unexpected ${m.name}") } as T

    @BeforeTest
    fun setUp() {
        savedProvider = StrongsOverlays.provider
        previousHost = try { DatabaseContainer.host } catch (_: IllegalStateException) { null }
        DatabaseContainer.installHost(FakeDatabaseHost(newTestDir()))
        val container = runBlocking { DatabaseContainer.create() }
        DatabaseContainer.containerFactory = { container }
        DatabaseContainer.ready = true

        val env = unused<AppEnvironment>()
        val starter = unused<DocumentSyncStarter>()
        val settings = DocumentSyncSettings({ container.documentSyncDb.documentSyncPreferencesDao() },
            { container.documentSyncDb.cloudListingStateDao() }, { container.documentSyncDb.cloudDocumentSyncTimestampDao() },
            launcher, env)
        lateinit var documents: DocumentSync
        watcherFor = { BookInstallWatcher(launcher, starter, DocumentSyncProvider { documents }, settings, catalog, it) }
        watcher = watcherFor(service)
        documents = DocumentSync(env, CloudSyncProvider { error("no cloud") }, starter, watcher, settings, { error("no backup") })
        subscription = DocumentChanges.knowledgeGraphChanged.subscribe { seen += service.availability.value }
    }

    @AfterTest
    fun tearDown() {
        subscription.cancel()
        runBlocking { withTimeout(30_000) { launcher.joinAll() } }
        Books.installed().removeBooksListener(watcher.listener)
        // The watcher registers the graph's book, in the list that the whole JVM shares.
        KnowledgeGraphBookManager.syncRegistration { KgAvailability.Absent }
        StrongsOverlays.provider = savedProvider
        scope.cancel()
        runBlocking { DatabaseContainer.aiLifetime.replace { DatabaseContainer.resetOwned(it) } }
        DatabaseContainer.ready = false
        DatabaseContainer.forgetReplacesForTest()
        DatabaseContainer.detachInstanceForTest()
        previousHost?.let { DatabaseContainer.installHost(it) }
        files.delete()
    }

    /** A new database file in which the entity `person:x` is called [name]. */
    private fun database(name: String, datasetVersion: String = name): Path = files.database(
        "new-$name.sqlite3", mapOf("datasetVersion" to datasetVersion),
        sql = listOf(
            "INSERT INTO entity VALUES (1, 'person:x', 'person', NULL)",
            "INSERT INTO name VALUES (1, 'en', 'primary', '$name', NULL, 1)",
        ),
    ).also {
        // The clock of the file system may not have moved since the file before.
        File(it.toString()).setLastModified(++clock)
    }

    /** Puts a graph in the place of the add-on file and lists the add-on. */
    private fun putGraph(name: String) {
        files.fs.atomicMove(database(name), path)
        bases = listOf(KnowledgeGraphAddon("Graph", path.toString()))
    }

    private fun dropGraph() {
        bases = emptyList()
        files.fs.delete(path)
    }

    private fun book(initials: String, category: String = "And Bible"): Book = SwordGenBook(
        SwordBookMetaData("""
            [$initials]
            Description=$initials
            ModDrv=RawGenBook
            Category=$category
            Lang=en
        """.trimIndent().encodeToByteArray(), initials),
        NullBackend(),
    )

    private fun added(book: Book, startupDiscovery: Boolean = false) {
        watcher.listener.bookAdded(BooksEvent(Books.installed(), book, true, startupDiscovery))
        await()
    }

    private fun removed(book: Book) {
        watcher.listener.bookRemoved(BooksEvent(Books.installed(), book, false, false))
        await()
    }

    private fun await() = runBlocking { withTimeout(30_000) { launcher.joinAll() } }

    private fun available(version: String) = KgAvailability.Available(setOf("person", "theme"), setOf("times"), version)

    private fun shownName(lang: String = "en"): String? = (service.page(KgKey.Entity("person:x"), lang) as? KgPage.Entity)?.name

    private fun putLanguage(name: String) {
        val path = files.languageDatabase("new-language-$name.sqlite3", sql = listOf("INSERT INTO name VALUES ('person:x', 'primary', '$name')"))
        File(path.toString()).setLastModified(++clock)
        files.fs.atomicMove(path, languagePath)
        languages = listOf(KnowledgeGraphLanguageAddon("GraphXx", languagePath.toString(), "xx", "Graph"))
    }

    /** The state stays the same, but pages that are open have other texts now. */
    @Test fun aLanguageModuleAloneIsToldToo() {
        putGraph("one")
        added(book("Graph"))
        putLanguage("uno")
        assertEquals("one", shownName("xx"))
        added(book("GraphXx"))
        assertEquals(2, seen.size)
        assertEquals("uno", shownName("xx"))

        putLanguage("due")
        added(book("GraphXx"))
        assertEquals(3, seen.size)
        assertEquals("due", shownName("xx"))
        added(book("Fonts"))
        assertEquals(3, seen.size, "nothing changed")

        languages = emptyList()
        files.fs.delete(languagePath)
        assertEquals("one", shownName("xx"), "before it is told")
        removed(book("GraphXx"))
        assertEquals(List(4) { available("one") }, seen.toList())
        assertEquals("one", shownName("xx"))
        if (File("/proc/self/fd").isDirectory) assertEquals(emptyList(), openHandles())
    }

    @Test fun aLanguageModuleOfNoGraphOrAnotherOneIsNotTold() {
        putLanguage("uno")
        added(book("GraphXx"))
        assertEquals(KgAvailability.Absent, service.availability.value)
        putGraph("one")
        added(book("Graph"))
        assertEquals("uno", shownName("xx"), "the module was there before its graph")
        assertEquals(1, seen.size)
        languages = languages + languages.single().copy(initials = "OtherXx", forInitials = "Other")
        added(book("OtherXx"))
        assertEquals(1, seen.size)
    }

    @Test fun aLanguageModuleCanBeReplacedWhilePagesAreRead() {
        putGraph("one")
        putLanguage("uno")
        added(book("Graph"))
        val names = CopyOnWriteArraySet<String?>()
        whilePagesAreRead(lang = "xx", seenName = { names += it }) { round ->
            if (round % 3 == 2) files.fs.delete(languagePath) else putLanguage(if (round % 3 == 0) "uno" else "due")
        }
        assertTrue(setOf("one", "uno", "due").containsAll(names) && "uno" in names, "$names")
        if (File("/proc/self/fd").isDirectory) assertEquals(emptyList(), openHandles())
    }

    @Test fun installingUpdatingAndRemovingAreToldWithTheNewStateSet() {
        putGraph("one")
        added(book("Graph"))
        assertEquals(available("one"), service.availability.value)
        assertEquals(listOf<KgAvailability>(available("one")), seen.toList())

        putGraph("two")
        added(book("Graph"))
        assertEquals(listOf(available("one"), available("two")), seen.toList())
        assertEquals("two", shownName())

        dropGraph()
        removed(book("Graph"))
        assertEquals(KgAvailability.Absent, service.availability.value)
        assertEquals(listOf(available("one"), available("two"), KgAvailability.Absent), seen.toList())
    }

    /** A replacement is told only as the new book, whose conf may no longer name a graph. */
    @Test fun anAddonThatNoLongerHasAGraphIsNoticed() {
        putGraph("one")
        added(book("Graph"))
        bases = emptyList()
        added(book("Graph"))
        assertEquals(listOf(available("one"), KgAvailability.Absent), seen.toList())
    }

    @Test fun otherAddonsCauseNoEvent() {
        added(book("Fonts"))
        removed(book("Fonts"))
        assertEquals(0, seen.size)
        putGraph("one")
        added(book("Graph"))
        added(book("Fonts"))
        removed(book("Fonts"))
        assertEquals(1, seen.size)
    }

    @Test fun aBookThatIsNotAnAddonDoesNotLookForAGraph() {
        putGraph("one")
        added(book("Commentary", category = "Commentaries"))
        removed(book("Commentary", category = "Commentaries"))
        assertEquals(KgAvailability.Absent, service.availability.value)
        assertEquals(0, seen.size)
    }

    /** As when the Sword driver is registered again, which drops every book that it does not list. */
    @Test fun theBookComesBackWhenItIsRemovedWhileThereIsAGraph() {
        val writes = AtomicInteger()
        watcher.beforeWrite = { writes.incrementAndGet() }
        putGraph("one")
        watcher.startListening()
        val book = assertNotNull(Books.installed().getBook(KnowledgeGraphBookManager.INITIALS))
        Books.installed().removeBook(book)
        await()
        assertNotNull(Books.installed().getBook(KnowledgeGraphBookManager.INITIALS))
        assertEquals(0, writes.get(), "no backup database row is written for the book")
    }

    @Test fun theBookStaysGoneWhenTheGraphIsGone() {
        putGraph("one")
        watcher.startListening()
        val book = assertNotNull(Books.installed().getBook(KnowledgeGraphBookManager.INITIALS))
        dropGraph()
        catalog.clearCaches()
        Books.installed().removeBook(book)
        await()
        assertNull(Books.installed().getBook(KnowledgeGraphBookManager.INITIALS))
        assertEquals(KgAvailability.Absent, service.availability.value)
        val listed = listings.get()
        await()
        assertEquals(listed, listings.get(), "nothing keeps looking")
    }

    @Test fun anAddonFoundAtStartupIsNoticedToo() {
        watcher.startListening()
        putGraph("one")
        added(book("Graph"), startupDiscovery = true)
        assertEquals(listOf<KgAvailability>(available("one")), seen.toList())
    }

    @Test fun aGraphThatIsThereAtStartIsAvailableWhenStartReturns() {
        putGraph("one")
        watcher.startListening()
        assertEquals(available("one"), service.availability.value)
        assertEquals(listOf<KgAvailability>(available("one")), seen.toList())
        watcher.startListening()
        assertEquals(1, seen.size, "nothing changed")
    }

    @Test fun startWithoutAGraphTellsNothing() {
        watcher.startListening()
        assertEquals(KgAvailability.Absent, service.availability.value)
        assertEquals(0, seen.size)
    }

    /** The catalog has its old list until it is cleared, so a look that came before that would see no change. */
    @Test fun theGraphIsLookedForAfterTheCachesAreCleared() {
        settleBeforeClear = true
        watcher.startListening() // the catalog now has the empty list
        putGraph("one")
        added(book("Graph"))
        assertEquals(available("one"), service.availability.value)
        dropGraph()
        removed(book("Graph"))
        assertEquals(KgAvailability.Absent, service.availability.value)
    }

    /** [Books] calls its listeners under its own lock, on the main thread too. */
    @Test fun theLookForTheGraphIsNotMadeInsideTheListener() {
        fun assertNothingLookedAtBeforeTheReturn(event: () -> Unit) {
            val gate = CompletableDeferred<Unit>()
            launcher.launch("knowledge-graph-addon") { gate.await() }
            val before = listings.get()
            val state = service.availability.value
            try {
                event()
                assertEquals(before, listings.get())
                assertEquals(state, service.availability.value)
            } finally {
                gate.complete(Unit)
            }
            await()
            assertEquals(before + 1, listings.get())
        }
        putGraph("one")
        assertNothingLookedAtBeforeTheReturn {
            watcher.listener.bookAdded(BooksEvent(Books.installed(), book("Graph"), true, false))
        }
        assertEquals(available("one"), service.availability.value)
        dropGraph()
        assertNothingLookedAtBeforeTheReturn {
            watcher.listener.bookRemoved(BooksEvent(Books.installed(), book("Graph"), false, false))
        }
        assertEquals(KgAvailability.Absent, service.availability.value)
    }

    @Test fun aFailingLookForTheGraphDoesNotStopTheStart() {
        putGraph("one")
        val looks = AtomicInteger()
        val failingOnce = KnowledgeGraphService {
            if (looks.incrementAndGet() == 1) throw AssertionError("broken catalog")
            bases
        }
        val other = watcherFor(failingOnce)
        val addon = book("AfterTheFailure")
        try {
            other.startListening()
            assertEquals(1, looks.get())
            assertEquals(KgAvailability.Absent, failingOnce.availability.value)
            Books.installed().addBook(addon)
            await()
            assertEquals(2, looks.get())
            assertEquals(available("one"), failingOnce.availability.value)
        } finally {
            Books.installed().removeBook(addon)
            await()
            Books.installed().removeBooksListener(other.listener)
        }
    }

    private fun openHandles(): List<String> = File("/proc/self/fd").listFiles().orEmpty()
        .mapNotNull { fd -> runCatching { Files.readSymbolicLink(Paths.get(fd.path)).toString() }.getOrNull() }
        .filter { it.startsWith(path.toString()) || it.startsWith(languagePath.toString()) } // also "<path> (deleted)"

    @Test fun afterAQueryTheFileCanBeDeletedAndIsNotOpen() {
        putGraph("one")
        added(book("Graph"))
        assertEquals("one", shownName())
        if (File("/proc/self/fd").isDirectory) {
            var during = 0
            assertNotNull(KgDatabase.open(path.toString())).read { during = openHandles().size }
            assertEquals(1, during, "the check sees an open file")
            assertEquals(emptyList(), openHandles())
        }
        files.fs.delete(path)
        assertTrue(!files.fs.exists(path))
    }

    /**
     * Calls [change] with 0, 1, 2 and so on while other threads keep asking for a page; every call must return a page or
     * nothing. The changes go on until there have been at least 100 of them and several hundred reads during them.
     * Returns how many of those reads gave the page of the entity.
     */
    private fun whilePagesAreRead(lang: String = "en", seenName: (String) -> Unit = {}, change: (round: Int) -> Unit): Int {
        val stop = AtomicBoolean()
        val calls = AtomicInteger()
        val entities = AtomicInteger()
        val failures = CopyOnWriteArrayList<Throwable>()
        val started = CountDownLatch(4)
        val readers = List(4) {
            thread(isDaemon = true) {
                try {
                    var isFirst = true
                    while (!stop.get()) {
                        val page = service.page(KgKey.Entity("person:x"), lang)
                        assertTrue(page is KgPage.Entity || page is KgPage.Unavailable || page is KgPage.NotFound, "$page")
                        if (page is KgPage.Entity) entities.incrementAndGet().also { seenName(page.name) }
                        calls.incrementAndGet()
                        if (isFirst) started.countDown().also { isFirst = false }
                    }
                } catch (e: Throwable) {
                    failures += e
                }
            }
        }
        var during = 0
        try {
            assertTrue(started.await(30, TimeUnit.SECONDS), "the readers did not start: $failures")
            val callsBefore = calls.get()
            val entitiesBefore = entities.get()
            val deadline = System.currentTimeMillis() + 60_000
            var round = 0
            while (round < 100 || calls.get() - callsBefore < 500 && failures.isEmpty()) {
                assertTrue(System.currentTimeMillis() < deadline, "${calls.get() - callsBefore} reads in $round changes")
                change(round++)
            }
            during = entities.get() - entitiesBefore
        } finally {
            stop.set(true)
            readers.forEach { it.join(30_000) }
        }
        assertEquals(emptyList(), failures.toList())
        assertTrue(readers.none { it.isAlive }, "every call returned")
        return during
    }

    @Test fun theFileCanBeReplacedWhilePagesAreRead() {
        putGraph("one")
        added(book("Graph"))
        val contents = listOf("two", "three").map { File(database(it).toString()).readBytes() }
        val entities = whilePagesAreRead { round ->
            val bytes = contents[round % 2]
            if (round % 4 < 2) {
                files.fs.delete(path)
                Thread.sleep(1)
                files.fs.write(path) { write(bytes) }
            } else {
                val next = files.root / "next.sqlite3"
                files.fs.write(next) { write(bytes) }
                files.fs.atomicMove(next, path)
            }
            File(path.toString()).setLastModified(++clock)
            if (round % 10 == 0) added(book("Graph"))
        }
        assertTrue(entities > 0, "no read found the graph between the replacements")
        putGraph("last")
        added(book("Graph"))
        assertEquals("last", shownName())
        assertEquals(available("last"), service.availability.value)
        if (File("/proc/self/fd").isDirectory) assertEquals(emptyList(), openHandles())
    }

    /** Writes [bytes] over the file as it is, so that a connection that is open sees them. */
    private fun overwriteInPlace(bytes: ByteArray) {
        RandomAccessFile(path.toString(), "rw").use {
            it.write(bytes)
            it.setLength(bytes.size.toLong())
        }
        File(path.toString()).setLastModified(++clock)
    }

    @Test fun aFileThatIsOverwrittenDuringAReadGivesNothing() {
        putGraph("one")
        val database = assertNotNull(KgDatabase.open(path.toString(), connect = ::openSqliteImmutable))
        val garbage = "not a database ".repeat(5000).encodeToByteArray()
        val name = database.read { db ->
            overwriteInPlace(garbage)
            db.prepare("SELECT name FROM name").use { it.step(); it.getText(0) }
        }
        assertNull(name)
    }

    @Test fun theFileCanBeOverwrittenInPlaceWhilePagesAreRead() {
        putGraph("one")
        added(book("Graph"))
        val good = File(database("two").toString()).readBytes()
        val garbage = "not a database ".repeat(5000).encodeToByteArray()
        whilePagesAreRead { round -> overwriteInPlace(if (round % 2 == 0) garbage else good) }
        overwriteInPlace(garbage)
        assertTrue(service.page(KgKey.Entity("person:x"), "en") is KgPage.Unavailable)
        overwriteInPlace(good)
        assertEquals("two", shownName())
    }
}
