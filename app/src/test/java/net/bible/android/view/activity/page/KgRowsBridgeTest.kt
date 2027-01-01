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

package net.bible.android.view.activity.page

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.bible.android.control.page.knowledgeGraphVerseNames
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.service.common.AndBibleAddons
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookManager
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedlogic.knowledgegraph.KgAvailability
import android.os.Looper
import com.nhaarman.mockitokotlin2.mock
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.service.sword.knowledgegraph.knowledgeGraphLanguage
import net.bible.sharedcore.bibleview.BibleViewJsChannel
import net.bible.sharedcore.bibleview.JsHost
import net.bible.sharedlogic.knowledgegraph.KgVerseNames
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookKey
import net.bible.sharedlogic.knowledgegraph.KgItem
import net.bible.sharedlogic.knowledgegraph.KgKey
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraphService
import net.bible.sharedlogic.knowledgegraph.toJson
import net.bible.sharedui.reading.bridge.ReadingBridge
import net.bible.sharedui.reading.bridge.ReadingNavigator
import net.bible.sharedui.reading.bridge.ReadingWindowSurface
import net.bible.sharedui.reading.session.BibleWindowSession
import net.bible.test.testWindowRepository
import org.crosswire.common.util.KUri
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.NullBackend
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.book.sword.SwordGenBook
import org.junit.After
import org.junit.Assert.assertEquals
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

/** The bridge call `kgRows`, with the graph installed as an add-on. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class KgRowsBridgeTest {
    @get:Rule val folder = TemporaryFolder()

    private val graph get() = get<KnowledgeGraphService>(KnowledgeGraphService::class.java)
    private lateinit var hostScope: CoroutineScope
    private lateinit var session: BibleWindowSession
    private lateinit var bridge: ReadingBridge
    private val evaluated = CopyOnWriteArrayList<String>()
    private val alef = KgKey.Entity("person:alef")

    @Before fun setUp() {
        hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val host = object : JsHost {
            override val isMainThread = true
            override val isAttached = true
            override val mainDispatcher = Dispatchers.Unconfined
            override fun post(block: () -> Unit) = block()
            override fun evaluate(js: String, callback: ((String) -> Unit)?) {
                evaluated += js
                callback?.invoke("null")
            }
        }
        val channel = BibleViewJsChannel(host) {}
        channel.markClientReady()
        session = BibleWindowSession(
            testWindowRepository().apply { initializeAtEdge() }.activeWindow, channel, { hostScope },
            mock<ReadingWindowSurface>(), mock<ReadingNavigator>(),
        )
        bridge = ReadingBridge(session)
    }

    @After fun tearDown() {
        session.dispose()
        hostScope.cancel()
        Books.installed().getBook("KgAddon")?.let { Books.installed().removeBook(it) }
        AndBibleAddons.clearCaches()
        graph.refresh()
        awaitApplicationWatcher()
        // The application's install watcher registers the graph's book, in the list that the whole JVM shares.
        KnowledgeGraphBookManager.syncRegistration { KgAvailability.Absent }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** What the install events above launched. Its launcher is not the one that `get()` gives in this application. */
    private fun awaitApplicationWatcher() {
        val watcher = get<BookInstallWatcher>(BookInstallWatcher::class.java)
        val field = BookInstallWatcher::class.java.getDeclaredField("launcher").apply { isAccessible = true }
        runBlocking { withTimeout(30_000) { (field.get(watcher) as OrderedLauncher).joinAll() } }
    }

    private fun installAddon() {
        File("../sharedLogic/src/commonTest/resources/knowledge-graph/knowledge-graph.sqlite3")
            .copyTo(File(folder.root, "graph.sqlite3"))
        val metadata = SwordBookMetaData("""
            [KgAddon]
            Description=KgAddon
            ModDrv=RawGenBook
            Category=And Bible
            Lang=en
            AndBibleProvidesKnowledgeGraph=graph.sqlite3
        """.trimIndent().encodeToByteArray(), "KgAddon").apply { location = KUri(folder.root.toURI().toString()) }
        Books.installed().addBook(SwordGenBook(metadata, NullBackend()))
        graph.refresh()
    }

    /** The answer of one call, after the read on its background thread. */
    private fun answer(callId: Long, key: String, section: String, offset: Int, limit: Int): String {
        evaluated.clear()
        bridge.kgRows(callId, key, section, offset, limit)
        val deadline = System.currentTimeMillis() + 30_000
        while (evaluated.isEmpty()) {
            check(System.currentTimeMillis() < deadline) { "no answer" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        val js = evaluated.single()
        val prefix = "bibleView.response($callId, "
        check(js.startsWith(prefix) && js.endsWith(");")) { js }
        return js.removePrefix(prefix).removeSuffix(");")
    }

    private fun rows(offset: Int, limit: Int) = graph.rows(alef, "mentions", offset, limit, knowledgeGraphLanguage(),
        knowledgeGraphVerseNames(session.window.pageManager.currentBible.versification))

    @Test fun rowsOfALongSectionFromTheOffset() {
        installAddon()
        val expected = rows(10, 100)
        assertEquals(3, expected.size)
        assertTrue(expected.none { it.verses!!.name == it.verses!!.osis })
        assertEquals(expected.toJson(), answer(1, alef.toString(), "mentions", 10, 100))
        assertEquals(rows(0, 2).toJson(), answer(2, alef.toString(), "mentions", 0, 2))
    }

    @Test fun aRequestThatCannotHaveRowsAnswersAnEmptyList() {
        installAddon()
        assertEquals("[]", answer(1, "nonsense", "mentions", 0, 10))
        assertEquals("[]", answer(2, alef.toString(), "mentions", -1, 10))
        assertEquals("[]", answer(3, alef.toString(), "mentions", 0, 0))
        assertEquals("[]", answer(4, alef.toString(), "mentions", 0, -5))
        assertEquals("[]", answer(5, alef.toString(), "no-such-section", 0, 10))
    }

    @Test fun withoutAGraphTheListIsEmpty() {
        assertEquals("[]", answer(1, alef.toString(), "mentions", 0, 10))
    }

    /** Runs [block] with [fake] as the graph that the bridge reads. */
    private fun withGraph(fake: KnowledgeGraph, block: () -> Unit) {
        val koin = GlobalContext.get()
        koin.loadModules(listOf(module { single<KnowledgeGraph> { fake } }))
        try {
            block()
        } finally {
            // As SharedBindings binds it: the one service.
            koin.loadModules(listOf(module { single<KnowledgeGraph> { get<KnowledgeGraphService>() } }))
        }
    }

    @Test fun aFailingReadAnswersNull() {
        val failing = object : KnowledgeGraph by graph {
            override fun rows(key: KgKey, section: String, offset: Int, limit: Int, lang: String, names: KgVerseNames?): List<KgItem> =
                error("unreadable")
        }
        withGraph(failing) { assertEquals("null", answer(1, alef.toString(), "mentions", 0, 10)) }
    }

    @Test fun rowsHaveTheVersificationOfThePageAlsoWhenTheBibleHasChanged() {
        installAddon()
        val used = CopyOnWriteArrayList<String?>()
        val recording = object : KnowledgeGraph by graph {
            override fun rows(key: KgKey, section: String, offset: Int, limit: Int, lang: String, names: KgVerseNames?): List<KgItem> {
                used += names?.versification?.name
                return emptyList()
            }
        }
        val pages = session.window.pageManager
        val before = pages.currentBible.versification.name
        runBlocking { pages.currentGeneralBook.getPageContent(KnowledgeGraphBookKey(alef), KnowledgeGraphBookManager.book) }
        val bible = pages.currentBible.currentDocument
        pages.currentBible.onlySetCurrentDocument(Books.installed().getBook("FinRK")!!)
        try {
            assertEquals("fixture: another versification", "German", pages.currentBible.versification.name)
            withGraph(recording) { answer(1, alef.toString(), "mentions", 0, 10) }
        } finally {
            pages.currentBible.onlySetCurrentDocument(bible)
        }
        assertEquals(listOf(before), used)
    }

    @Test fun atMostFiveHundredRowsAreReadForOneCall() {
        val limits = CopyOnWriteArrayList<Int>()
        val recording = object : KnowledgeGraph by graph {
            override fun rows(key: KgKey, section: String, offset: Int, limit: Int, lang: String, names: KgVerseNames?): List<KgItem> {
                limits += limit
                return emptyList()
            }
        }
        withGraph(recording) {
            answer(1, alef.toString(), "mentions", 0, 499)
            answer(2, alef.toString(), "mentions", 0, 501)
            answer(3, alef.toString(), "mentions", 0, Int.MAX_VALUE)
        }
        assertEquals(listOf(499, 500, 500), limits.toList())
    }

    @Test fun aDisposedSessionAnswersNull() {
        installAddon()
        session.dispose()
        bridge.kgRows(7, alef.toString(), "mentions", 0, 10)
        assertEquals(listOf("bibleView.response(7, null);"), evaluated.toList())
    }
}
