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

import fi.sykero.kdom.Element
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.bookmark.BookmarkChange
import net.bible.android.control.navigation.NavigationControl
import net.bible.android.control.page.BibleDocument
import net.bible.android.control.page.Document
import net.bible.android.control.page.MemorizeDocument
import net.bible.android.control.page.window.WindowChange
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.page.window.WorkspaceChange
import net.bible.android.database.IdType
import net.bible.android.database.LogEntry
import net.bible.android.database.LogEntryTypes
import net.bible.android.database.bookmarks.KJVA
import net.bible.android.database.progress.ChapterReadHistory
import net.bible.android.database.progress.GlobalReadingProgressSettings
import net.bible.android.database.progress.MemorizationTarget
import net.bible.android.database.progress.MemorizedVerse
import net.bible.android.misc.OsisFragment
import net.bible.android.view.activity.navigation.GridPassageControllerFactory
import net.bible.service.cloudsync.SyncableDatabaseDefinition
import net.bible.service.common.CommonUtils
import net.bible.service.db.DatabaseContainer
import net.bible.service.sword.SwordContentFacade
import net.bible.service.sword.mydocument.MyDocumentChange
import net.bible.sharedcore.bibleview.BibleViewJsChannel
import net.bible.sharedcore.bibleview.JsHost
import net.bible.sharedcore.event.EventSource
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedui.reading.bridge.ReadingNavigator
import net.bible.sharedui.reading.bridge.ReadingWindowSurface
import net.bible.sharedui.reading.session.BibleWindowSession
import net.bible.sharedui.reading.session.DocumentLoader
import net.bible.sharedui.reading.session.DocumentLoaderPlatform
import net.bible.sharedui.reading.session.SessionEventRelay
import net.bible.sharedui.reading.session.SessionEventRelayPlatform
import net.bible.test.DatabaseResetter
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.basic.AbstractPassageBook
import org.crosswire.jsword.book.sword.NullBackend
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.jsword.versification.BibleBook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #4356: reading progress that a cloud sync applies must reach the views that are already open. The rows are written as
 * a patch leaves them, then the real PROGRESS accessor's reaction runs, as `CloudSync` calls it after a pass.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class SyncedProgressReachesOpenViewTest {
    private class RecordingHost : JsHost {
        val js = CopyOnWriteArrayList<String>()
        override val isMainThread = true
        override val isAttached = true
        override val mainDispatcher: CoroutineDispatcher = Dispatchers.Unconfined
        override fun post(block: () -> Unit) = block()
        override fun evaluate(js: String, callback: ((String) -> Unit)?) {
            this.js += js
            callback?.invoke("null")
        }
    }

    private class PlatformCalls : SessionEventRelayPlatform {
        val calls = CopyOnWriteArrayList<String>()
        override fun onActiveWindowChanged(isThisWindowActive: Boolean) { calls += "active=$isThisWindowActive" }
        override fun updateOffsets(immediate: Boolean) { calls += "offsets=$immediate" }
        override fun markWindowsCheckNeeded() { calls += "check" }
        override fun updateConfig() { calls += "config" }
    }

    private val loaderPlatform = object : DocumentLoaderPlatform {
        override val lastUpdated = 0L
        override val topOffset = 0f
        override val bottomOffset = 0f
        override val hasActiveIndicator = false
        override fun configInputs(favouriteLabelIds: List<IdType>) = error("unused")
        override fun isCurrentView() = true
        override fun enableZoomForMap(isMap: Boolean) {}
    }

    private val surface = object : ReadingWindowSurface {
        override fun copyText(label: String?, text: String) {}
        override fun shareText(text: String, subject: String?) {}
        override fun shareHtml(html: String, title: String) {}
        override fun stopSelection(removeRanges: Boolean) {}
        override fun toast(text: String) {}
        override fun openWebSearch(query: String) {}
    }

    private val host = RecordingHost()
    private val platform = PlatformCalls()
    private val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val dao get() = DatabaseContainer.instance.progressDb.progressDao()
    private val book get() = Books.installed().getBook("FinRK") as SwordBook
    private lateinit var repo: net.bible.android.control.page.window.WindowRepository
    private lateinit var originalRepo: net.bible.android.control.page.window.WindowRepository
    private lateinit var session: BibleWindowSession
    private lateinit var relay: SessionEventRelay

    @Before fun setUp() {
        repo = net.bible.test.testWindowRepository()
        originalRepo = CommonUtils.windowControl.windowRepository
        CommonUtils.windowControl.windowRepository = repo
        repo.initializeAtEdge()
        val channel = BibleViewJsChannel(host) {}
        channel.markClientReady()
        session = BibleWindowSession(
            window = repo.activeWindow,
            jsChannel = channel,
            hostScope = { hostScope },
            surface = surface,
            navigator = java.lang.reflect.Proxy.newProxyInstance(
                ReadingNavigator::class.java.classLoader, arrayOf(ReadingNavigator::class.java),
            ) { _, m, _ -> error("unexpected navigator call ${m.name}") } as ReadingNavigator,
        )
        // progressChanges stays the real ProgressControl stream.
        relay = SessionEventRelay(
            session, DocumentLoader(session, loaderPlatform), platform,
            windowChanges = { EventSource<WindowChange>() },
            readingProgressSettingsChanged = EventSource<Unit>(),
            aiDocChanges = EventSource<MyDocumentChange>(),
            bookmarkChangeEvents = { EventSource<BookmarkChange>() },
            workspaceChanges = { EventSource<WorkspaceChange>() },
        )
    }

    @After fun tearDown() {
        try {
            relay.stop()
            session.dispose()
            DatabaseResetter.resetDatabase(repo.scope, hostScope)
        } finally {
            CommonUtils.windowControl.windowRepository = originalRepo
        }
    }

    private fun open(document: Document, chapters: IntRange) {
        session.firstDocument = document
        session.minChapter = chapters.first
        session.maxChapter = chapters.last
        relay.start()
    }

    private fun bible(bibleBook: BibleBook, chapter: Int): BibleDocument {
        val key = Verse(book.versification, bibleBook, chapter, 2)
        return BibleDocument(
            emptyList(), VerseRange(book.versification, key),
            OsisFragment(SwordContentFacade.readOsisFragment(book, key, strings = net.bible.test.testCoreStrings()), key, book),
            book, key,
        )
    }

    private fun syncApplied(vararg tables: String) {
        val accessor = DatabaseContainer.getDatabaseAccessorFactories(DatabaseContainer.instance)
            .map { it() }.single { it.category == SyncableDatabaseDefinition.PROGRESS }
        runBlocking {
            accessor.reactToUpdates(tables.map {
                LogEntry(it, IdType(), IdType.empty(), LogEntryTypes.UPSERT, 1L, "other-device")
            })
        }
    }

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!condition() && System.currentTimeMillis() < end) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        assertTrue("$what; JS: ${host.js}", condition())
    }

    private fun events(name: String) = host.js.filter { name in it }
    private fun ordinals(js: String, field: String) =
        Regex("\"$field\": \\[([^\\]]*)]").find(js)!!.groupValues[1].split(",").mapNotNull { it.trim().toIntOrNull() }

    @Test fun readsSyncedForSeveralChaptersUpdateEveryLoadedChapterOnce() {
        open(bible(BibleBook.GEN, 1), 1..3)
        runBlocking {
            repeat(2) { dao.insertChapterReadHistory(ChapterReadHistory(kjvBookOrdinal = BibleBook.GEN.ordinal, chapter = 2)) }
            repeat(50) { dao.insertChapterReadHistory(ChapterReadHistory(kjvBookOrdinal = BibleBook.EXOD.ordinal, chapter = 1)) }
        }
        syncApplied(*Array(52) { "ChapterReadHistory" })
        await("three loaded chapters") { events("update_chapter_read_status").size >= 3 }
        val counts = events("update_chapter_read_status").map { js ->
            Regex("\\d+").findAll(js.substringAfter("status")).map { it.value.toInt() }.toList()
        }
        assertEquals(listOf(listOf(1, 0), listOf(2, 2), listOf(3, 0)), counts)
        assertEquals("nothing else is sent: no reload, no config", 3, host.js.size)
        assertEquals(emptyList<String>(), platform.calls.toList())
    }

    @Test fun aSyncedCycleChangeUpdatesTheReadCountsAndSettings() {
        open(bible(BibleBook.GEN, 1), 1..1)
        runBlocking {
            dao.insertChapterReadHistory(ChapterReadHistory(kjvBookOrdinal = BibleBook.GEN.ordinal, chapter = 1, cycle = 1))
            DatabaseContainer.instance.progressDb.globalReadingProgressSettingsDao()
                .set(GlobalReadingProgressSettings(activeCycle = 2, memorizeTypeFullWords = true))
        }
        syncApplied("GlobalReadingProgressSettings")
        await("read status") { events("update_chapter_read_status").isNotEmpty() }
        assertTrue(events("update_chapter_read_status").single(), Regex("\"count\": 0|1, 0").containsMatchIn(events("update_chapter_read_status").single()))
        assertTrue("${host.js}", events("update_reading_progress_settings").single().contains(Regex("\"memorizeTypeFullWords\": *true")))
    }

    @Test fun syncedMarksReplaceTheMarksOfTheLoadedVerses() {
        open(bible(BibleBook.PS, 3), 3..3)
        val german = book.versification
        val kjv = Verse(KJVA, BibleBook.PS, 3, 1).ordinal
        val shown = Verse(german, BibleBook.PS, 3, 2).ordinal
        assertTrue("fixture must really differ", kjv != shown)
        runBlocking {
            dao.insertMemorizedVerse(MemorizedVerse(kjvOrdinal = kjv))
            dao.insertMemorizationTarget(MemorizationTarget(kjvOrdinalStart = kjv, kjvOrdinalEnd = kjv + 1))
        }
        syncApplied("MemorizedVerse", "MemorizationTarget")
        await("marks") { events("update_memorization_data").isNotEmpty() }
        val js = events("update_memorization_data").single()
        assertEquals(listOf(shown), ordinals(js, "addedMemorized"))
        assertEquals(listOf(shown, shown + 1), ordinals(js, "addedTargets"))
        val removed = ordinals(js, "removedMemorized")
        assertFalse(shown in removed)
        assertTrue("a verse unmarked elsewhere loses its mark", shown + 1 in removed)
        assertFalse(shown + 1 in ordinals(js, "removedTargets"))
    }

    /** Synodal Rom 14:24-26 is KJV Rom 16:25-27, after the end of the other loaded chapter. */
    @Test fun aSyncKeepsMarksOfVersesThatKjvHasInALaterChapter() {
        val synodal = SwordBook(SwordBookMetaData("""
            [SynTest]
            Description=SynTest
            Category=Biblical Texts
            ModDrv=RawText
            DataPath=./modules/texts/ztext/syntest/
            Encoding=UTF-8
            Lang=ru
            Version=1.0
            Versification=Synodal
        """.trimIndent().toByteArray(), "SynTest"), NullBackend())
        val v11n = synodal.versification
        assertEquals("Synodal", v11n.name)
        val key = Verse(v11n, BibleBook.ROM, 14, 1)
        open(BibleDocument(emptyList(), VerseRange(v11n, key), OsisFragment(Element("div"), key, synodal), synodal, key), 14..15)
        val verse = Verse(v11n, BibleBook.ROM, 14, 24)
        runBlocking { dao.insertMemorizedVerse(MemorizedVerse(kjvOrdinal = Verse(KJVA, BibleBook.ROM, 16, 25).ordinal)) }
        syncApplied("MemorizedVerse")
        await("marks") { events("update_memorization_data").isNotEmpty() }
        val js = events("update_memorization_data").single()
        assertEquals(listOf(verse.ordinal), ordinals(js, "addedMemorized"))
        assertFalse(verse.ordinal in ordinals(js, "removedMemorized"))
    }

    @Test fun anOpenMemorizeDocumentFollowsTheSync() {
        val start = Verse(book.versification, BibleBook.GEN, 1, 1).ordinal
        open(MemorizeDocument("Gen 1:1-2", emptyList(), null, bookInitials = book.initials, startOrdinal = start, endOrdinal = start + 1), -1..-1)
        runBlocking { dao.insertMemorizedVerse(MemorizedVerse(kjvOrdinal = Verse(KJVA, BibleBook.GEN, 1, 1).ordinal)) }
        syncApplied("MemorizedVerse")
        await("marks") { events("update_memorization_data").isNotEmpty() }
        val js = events("update_memorization_data").single()
        assertEquals(listOf(start), ordinals(js, "addedMemorized"))
        assertEquals(listOf(start + 1), ordinals(js, "removedMemorized"))
    }

    @Test fun theOpenBookChooserShowsTheSyncedProgress() {
        val koin = GlobalContext.get()
        repo.activeWindow.pageManager.currentBible.setCurrentDocumentAndKey(
            book as AbstractPassageBook, Verse(book.versification, BibleBook.GEN, 1, 1))
        val gridScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val grid = GridPassageControllerFactory(koin.get<NavigationControl>(), koin.get<WindowControl>(), koin.get<AppSettings>(), { "ws" }, { true })
                .create(gridScope, "Books", isScripture = true, navigateToVerse = false, onFinish = {})
            fun genesis() = grid.ui.value?.buttons?.firstOrNull { it?.id == BibleBook.GEN.ordinal }
            await("grid built") { genesis() != null }
            assertEquals(0f, genesis()!!.readProgress)
            runBlocking { dao.insertChapterReadHistory(ChapterReadHistory(kjvBookOrdinal = BibleBook.GEN.ordinal, chapter = 1)) }
            syncApplied("ChapterReadHistory")
            await("progress bar") { genesis()!!.readProgress > 0f }
        } finally {
            gridScope.cancel()
        }
    }
}
