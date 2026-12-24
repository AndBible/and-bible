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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import net.bible.android.control.PageChange
import net.bible.android.control.PassageChangeMediator
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.page.CurrentPageManager
import net.bible.android.control.page.GlobalTextDisplaySettingsSource
import net.bible.android.control.page.DocumentCategory
import net.bible.service.common.RecentDocumentsStore
import net.bible.android.control.page.window.WindowLayout.WindowState
import net.bible.android.control.versification.BibleTraverser
import net.bible.android.database.IdType
import net.bible.android.database.WorkspaceEntities
import net.bible.service.download.FakeBookFactory
import net.bible.sharedcore.event.Subscription
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedlogic.platform.NightModeState
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.system.Versifications
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #4265: a sync pass must cost the same host work however many windows the workspace holds. Each window's key used
 * to be set with its own `PageChange.BibleVerseChanged`, and the reading host rebuilds the toolbar and invalidates
 * the window rail on every one of them, so one scroll tick did that work once per window (minimised ones included),
 * even when no window's verse changed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WindowSyncScalingTest {
    private val job = SupervisorJob()
    private val kjv get() = Versifications.instance().getVersification("KJV")
    private lateinit var repo: WindowRepository
    private lateinit var control: WindowControl
    private lateinit var bible: Book
    private lateinit var fakeBooks: FakeBookFactory
    private lateinit var source: Window
    private lateinit var shown: List<Window>
    private lateinit var hidden: List<Window>
    private val scrolls = mutableMapOf<Window, MutableList<Verse>>()
    private val changes = mutableListOf<PageChange>()
    private var subscription: Subscription? = null

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val settings = proxy<AppSettings> { method, args ->
            when (method) {
                "getString", "getStringSet", "getBoolean", "getInt", "getLong" -> args.getOrNull(1)
                else -> null
            }
        }
        fakeBooks = FakeBookFactory(proxy<CoreStrings> { method, _ -> method })
        startKoin {
            modules(module {
                single { settings }
                single { RecentDocumentsStore(settings) }
                single { WindowStateServiceImpl() }
                single { WorkspacePersistence(OrderedLauncher(CoroutineScope(Job().apply { cancel() }))) { error("no database") } }
                single { fakeBooks }
                single<GlobalTextDisplaySettingsSource> { object : GlobalTextDisplaySettingsSource {
                    override val current = WorkspaceEntities.TextDisplaySettings.default
                } }
                single<NightModeState> { object : NightModeState { override val nightMode = false } }
            })
        }
        bible = fakeBooks.createFakeRepoBook(
            "TestBible", "[TestBible]\nDescription=TestBible\nCategory=Biblical Texts\nVersification=KJV\nAndBibleSpecial=1", "",
        )
        control = WindowControl()
        repo = WindowRepository(CoroutineScope(Dispatchers.Unconfined + job))
        control.windowRepository = repo
        source = window(WindowState.VISIBLE)
        // Two windows shown beside the source, eight minimised: the reporter's workspace had nine Bibles.
        shown = List(2) { window(WindowState.VISIBLE).also { it.bibleView = loadedView(it) } }
        hidden = List(8) { window(WindowState.MINIMISED) }
        repo.windowList.addAll(listOf(source) + shown + hidden)
        repo.activeWindow = source
        (listOf(source) + shown + hidden).forEach { it.pageManager.currentBible.doSetKey(verse(5, 13)) }

        subscription = PassageChangeMediator.changes.subscribe { changes.add(it) }
    }

    @AfterTest
    fun tearDown() {
        subscription?.cancel()
        repo.windowList.forEach { it.destroy(destroyView = false) }
        runBlocking { job.cancelAndJoin() }
        stopKoin()
        Dispatchers.resetMain()
    }

    private fun verse(chapter: Int, verse: Int) = Verse(kjv, BibleBook.JAS, chapter, verse)

    private fun window(state: WindowState) = Window(
        WorkspaceEntities.Window(
            workspaceId = IdType(), isSynchronized = true, isPinMode = false, isLinksWindow = false,
            windowLayout = WorkspaceEntities.WindowLayout(state.name), id = IdType(),
        ),
        CurrentPageManager(blank<BibleTraverser>(), blank<BookmarkControl>(), control).also {
            it.currentBible.onlySetCurrentDocument(bible)
        },
        repo,
    )

    /** A view that already shows the whole chapter, so following a verse only scrolls it. */
    private fun loadedView(window: Window): WindowView = Proxy.newProxyInstance(
        WindowView::class.java.classLoader, arrayOf(WindowView::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getLastUpdated" -> Long.MAX_VALUE
            "getListenEvents", "hasChapterLoaded" -> true
            "scrollOrJumpToVerse" -> { scrolls.getOrPut(window) { mutableListOf() }.add(args!![0] as Verse); Unit }
            else -> when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Long.TYPE -> 0L
                java.lang.Integer.TYPE -> 0
                else -> null
            }
        }
    } as WindowView

    private fun scrollSourceTo(target: Verse) {
        source.pageManager.currentBible.doSetKey(target)
        changes.clear()
        repo.windowSync.synchronizeWindows(source, noDelay = true)
    }

    private val bibleVerseChanges get() = changes.count { it == PageChange.BibleVerseChanged }

    @Test
    fun aSyncPassThatMovesEveryWindowNotifiesTheHostOnce() {
        scrollSourceTo(verse(5, 14))

        assertEquals(1, bibleVerseChanges, "one host refresh per sync pass, not one per window (${shown.size + hidden.size} windows)")
    }

    @Test
    fun aSyncPassThatMovesNoWindowDoesNotNotifyTheHost() {
        scrollSourceTo(verse(5, 13))

        assertEquals(0, bibleVerseChanges, "no window's verse changed")
    }

    @Test
    fun synchronisedWindowsStillFollowTheSourceIncludingMinimisedOnes() {
        scrollSourceTo(verse(5, 14))

        (shown + hidden).forEach { assertEquals<Verse>(verse(5, 14), it.pageManager.currentBible.singleKey, "$it follows") }
        shown.forEach { assertEquals<List<Verse>?>(listOf(verse(5, 14)), scrolls[it], "$it scrolls to the new verse") }
    }

    /**
     * #4274: a Bible with deuterocanon (KJVA) at Sus 1:2 synchronised to windows whose Bible has no such book. The
     * converted key does not exist there; those windows must keep their position (no error document), while a
     * window whose Bible has the book still follows.
     */
    @Test
    fun aWindowWhoseBibleLacksTheTargetBookKeepsItsPosition() {
        val kjva = Versifications.instance().getVersification("KJVA")
        val bibleA = fakeBooks.createFakeRepoBook(
            "TestKjva", "[TestKjva]\nDescription=TestKjva\nCategory=Biblical Texts\nVersification=KJVA\nAndBibleSpecial=1", "",
        )
        source.pageManager.currentBible.onlySetCurrentDocument(bibleA)
        val withBook = shown[0].also { it.pageManager.currentBible.onlySetCurrentDocument(bibleA) }
        val without = shown[1]
        val before = without.pageManager.currentBible.singleKey

        scrollSourceTo(Verse(kjva, BibleBook.SUS, 1, 2))

        assertEquals<Verse>(before, without.pageManager.currentBible.singleKey, "keeps its position")
        assertEquals(null, scrolls[without], "no reload or scroll towards the missing book")
        assertEquals(BibleBook.SUS, withBook.pageManager.currentBible.singleKey.book, "a Bible with the book still follows")
        assertEquals<Verse>(before, hidden[0].pageManager.currentBible.singleKey, "minimised window keeps its position too")
    }

    /** The skipped window comes FIRST: the windows after it must still be synced to the source's verse (#4274). */
    @Test
    fun aSkippedWindowDoesNotChangeTheTargetOfTheWindowsAfterIt() {
        val kjva = Versifications.instance().getVersification("KJVA")
        val bibleA = fakeBooks.createFakeRepoBook(
            "TestKjva", "[TestKjva]\nDescription=TestKjva\nCategory=Biblical Texts\nVersification=KJVA\nAndBibleSpecial=1", "",
        )
        source.pageManager.currentBible.onlySetCurrentDocument(bibleA)
        val without = shown[0]
        val withBook = shown[1].also { it.pageManager.currentBible.onlySetCurrentDocument(bibleA) }
        val before = without.pageManager.currentBible.singleKey

        scrollSourceTo(Verse(kjva, BibleBook.SUS, 1, 2))

        assertEquals<Verse>(before, without.pageManager.currentBible.singleKey, "skipped window keeps its position")
        assertEquals(Verse(kjva, BibleBook.SUS, 1, 2), withBook.pageManager.currentBible.singleKey, "later window follows the source")
    }

    /**
     * #4274: a synchronised commentary shares the window's verse; its own versification (KJVA) has the book even
     * though the window's Bible slot (KJV) does not, so the window must still follow.
     */
    @Test
    fun aCommentaryWindowWhoseVersificationHasTheBookStillFollows() {
        val kjva = Versifications.instance().getVersification("KJVA")
        val bibleA = fakeBooks.createFakeRepoBook(
            "TestKjva", "[TestKjva]\nDescription=TestKjva\nCategory=Biblical Texts\nVersification=KJVA\nAndBibleSpecial=1", "",
        )
        val commentary = fakeBooks.createFakeRepoBook(
            "TestCmt", "[TestCmt]\nDescription=TestCmt\nCategory=Commentaries\nVersification=KJVA\nAndBibleSpecial=1", "",
        )
        source.pageManager.currentBible.onlySetCurrentDocument(bibleA)
        val cmtWindow = shown[0]
        cmtWindow.pageManager.setCurrentDocument(commentary)
        assertEquals(DocumentCategory.COMMENTARY, cmtWindow.pageManager.currentPage.documentCategory)

        scrollSourceTo(Verse(kjva, BibleBook.SUS, 1, 2))

        assertEquals(BibleBook.SUS, cmtWindow.pageManager.currentBible.singleKey.book, "commentary window follows to Sus")
    }

    /**
     * #3576: a load that started before a forced reload and finishes just after it gives the view a later [Window.lastUpdated]
     * than the reload asked for. The window then looks up to date but shows the old text, so force must load regardless.
     */
    @Test
    fun aForcedReloadLoadsAWindowThatLooksUpToDate() {
        fun loadsOf(reload: () -> Unit): List<Long> {
            val before = shown.map { it.contentLoadGeneration }
            reload()
            return shown.mapIndexed { i, window -> window.contentLoadGeneration - before[i] }
        }
        // The first load records what the window displays; from then on only force or an old lastUpdated can load it.
        shown.forEach { it.loadText() }

        assertEquals(listOf(0L, 0L), loadsOf { repo.windowSync.reloadAllWindows(force = false) }, "not forced: up to date")
        assertEquals(listOf(1L, 1L), loadsOf { repo.windowSync.reloadAllWindows(force = true) }, "forced")
        shown.forEach { assertTrue(it.lastUpdated > repo.windowSync.lastForceSyncAll, "sanity: $it looks up to date") }
    }

    private inline fun <reified T> proxy(crossinline call: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args -> call(method.name, args ?: emptyArray()) } as T

    private inline fun <reified T> blank(): T {
        val type = Class.forName("sun.misc.Unsafe")
        val field = type.getDeclaredField("theUnsafe").apply { isAccessible = true }
        return type.getMethod("allocateInstance", Class::class.java).invoke(field.get(null), T::class.java) as T
    }
}
