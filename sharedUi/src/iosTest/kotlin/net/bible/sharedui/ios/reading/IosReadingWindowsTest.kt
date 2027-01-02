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
package net.bible.sharedui.ios.reading

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import net.bible.sharedui.assembly.awaitStartupOnMain
import kotlinx.coroutines.runBlocking
import net.bible.android.control.page.window.WindowChange
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.page.window.WindowLayout
import net.bible.android.control.page.window.WindowStateServiceImpl
import net.bible.android.database.IdType
import net.bible.service.startup.ReadingAppInit
import net.bible.sharedcore.bibleview.BibleViewEvents
import net.bible.sharedlogic.platform.NightModeState
import net.bible.sharedui.assembly.InMemorySecretStore
import net.bible.sharedui.assembly.IosAppConfig
import net.bible.sharedui.assembly.IosAppStartup
import net.bible.sharedui.assembly.IosAssemblyTest
import net.bible.sharedui.host.app.HostNavShell
import net.bible.sharedui.host.app.HostNavigator
import net.bible.sharedui.host.app.HostReadingReady
import net.bible.sharedui.reading.session.ReadingOffsets
import net.bible.sharedui.webview.IosReadingWebViews
import net.bible.sharedui.webview.activeLanguagesScript
import net.bible.sharedui.webview.attachReadingPane
import net.bible.sharedui.webview.bibleBundleUrl
import net.bible.sharedui.webview.IosReadingPaneEngine
import org.koin.mp.KoinPlatform
import platform.Foundation.NSDate
import platform.Foundation.NSRunLoop
import platform.Foundation.NSURL
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.Foundation.timeIntervalSinceDate
import platform.WebKit.WKScriptMessage
import platform.WebKit.WKScriptMessageHandlerProtocol
import platform.WebKit.WKUserContentController
import platform.darwin.NSObject
import net.bible.sharedui.host.app.HostWorkspaceSaver
import net.bible.sharedui.host.reading.HostDocumentLoaderPlatform
import net.bible.sharedui.host.reading.HostNightModeObserver
import net.bible.sharedui.host.reading.HostReadingHost
import net.bible.sharedui.host.reading.HostReadingKeyActions
import net.bible.sharedui.host.reading.HostReadingWindows

/** Per-window session assembly: caching, release (relay stop, dispose, handler removal), closed windows, night. */
class IosReadingWindowsTest {
    private object NoNavigator : HostNavigator {
        override fun navigate(route: String) = Unit
        override fun popBackStack(): Boolean = false
        override fun popBackStackTo(route: String, inclusive: Boolean): Boolean = false
    }

    private class FakeNight(var dark: Boolean) : NightModeState {
        override val nightMode: Boolean get() = dark
    }

    private class NoopHandler : NSObject(), WKScriptMessageHandlerProtocol {
        override fun userContentController(userContentController: WKUserContentController, didReceiveScriptMessage: WKScriptMessage) = Unit
    }

    /** Runs [block] on the main dispatcher while the main run loop keeps spinning (runBlocking would starve Main). */
    private fun <T> awaitOnMain(block: suspend () -> T): T {
        val scope = MainScope()
        try {
            val job = scope.async { block() }
            while (!job.isCompleted) NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.05))
            return job.getCompleted()
        } finally {
            scope.cancel()
        }
    }

    private var currentHost: HostReadingHost? = null

    private fun withWindows(night: FakeNight = FakeNight(false), body: (windowId: String) -> Unit) {
        try {
            awaitStartupOnMain { IosAppStartup.ensureStarted(
                IosAppConfig(
                    root = IosAssemblyTest.sharedRoot, uiLanguage = "en",
                    repositories = org.crosswire.common.util.PropertyMap(), secretStore = InMemorySecretStore(),
                ), extraModules = listOf(net.bible.sharedui.assembly.iosTestNotificationModule())) }
            awaitStartupOnMain { IosAppStartup.openDatabases() }
            // The production step (initialise, prepareData, window repository), not a hand-ordered copy of it.
            awaitOnMain { HostReadingReady.ensure(IosAppStartup.stringTable) }
            val scope: CoroutineScope = HostReadingReady.scope
            val koin = KoinPlatform.getKoin()
            val host = HostReadingHost(scope, HostNavShell(scope, NoNavigator), koin, IosReadingHostPlatform, night)
            currentHost = host
            HostReadingWindows.bind(host, scope, koin, night, IosReadingPaneEngine)
            IosReadingWebViews.bundleLoader = { _, _, _ -> }
            body(koin.get<WindowControl>().activeWindow.id.toString())
        } finally {
            currentHost?.dispose()
            currentHost = null
            HostReadingWindows.resetForTest()
            IosReadingWebViews.resetForTest()
            awaitOnMain { HostReadingReady.resetForTest() }
            ReadingAppInit.resetForTest()
            awaitStartupOnMain { IosAppStartup.resetForTest() }
        }
    }

    private fun attach(id: String, night: () -> Boolean = { false }) = attachReadingPane(
        id, HostReadingWindows::sessionFor, HostReadingWindows::bridgeFor, night, HostReadingWindows::isOpen,
    )

    @Test
    fun rekeyRetainsWebViewAndDoesNotReloadBundle() = withWindows { id ->
        var loads = 0
        IosReadingWebViews.bundleLoader = { _, _, _ -> loads++ }
        attach(id)
        val webView = IosReadingWebViews.webViewFor(id)
        IosReadingPaneEngine.rekey(id, "adopted")
        assertSame(webView, IosReadingWebViews.webViewFor("adopted"))
        assertEquals(1, IosReadingWebViews.bridgeHandlerCount("adopted"))
        assertEquals(1, loads)
        assertEquals("adopted", IosReadingWebViews.entry("adopted").navDelegate.windowId)
        IosReadingPaneEngine.release("adopted")
    }

    /** The loader platform reads the live [ReadingOffsets]: none at the top, the safe area at the bottom pane's foot. */
    @Test
    fun offsetsFollowTheToolbarAndSafeArea() = withWindows { _ ->
        val koin = KoinPlatform.getKoin()
        val windowControl = koin.get<WindowControl>()
        val offsets = ReadingOffsets()
        val platform = HostDocumentLoaderPlatform(
            window = { windowControl.activeWindow }, windowControl = { windowControl }, settings = { koin.get() },
            nightModeState = { FakeNight(false) }, offsets = { offsets }, isPortrait = { true },
        )
        assertEquals(0f, platform.topOffset)
        assertEquals(0f, platform.bottomOffset)
        offsets.setSystemBottomInset(34f)
        assertEquals(0f, platform.topOffset)
        assertEquals(34f, platform.bottomOffset)
    }

    /** The top safe-area inset (full screen) belongs to the topmost pane of a stacked split; side by side, to every pane. */
    @Test
    fun topOffsetOnlyForTheTopmostStackedPane() = withWindows { _ ->
        val koin = KoinPlatform.getKoin()
        val windowControl = koin.get<WindowControl>()
        val first = windowControl.windowRepository.activeWindow
        val second = windowControl.addNewWindow(first)
        val offsets = ReadingOffsets().also { it.setSystemTopInset(59f) }
        fun platform(window: net.bible.android.control.page.window.Window, portrait: Boolean) = HostDocumentLoaderPlatform(
            window = { window }, windowControl = { windowControl }, settings = { koin.get() },
            nightModeState = { FakeNight(false) }, offsets = { offsets }, isPortrait = { portrait },
        )
        try {
            assertEquals(59f, platform(first, portrait = true).topOffset)
            assertEquals(0f, platform(second, portrait = true).topOffset, "a lower stacked pane clears nothing at the top")
            assertEquals(59f, platform(second, portrait = false).topOffset, "side by side, every pane touches the top")
        } finally {
            // The window lives in the shared workspace database; leave it as found (a later test expects one window).
            windowControl.closeWindow(second)
        }
    }

    /** The WebViews get the installed Bibles' languages (whatever this test's module set holds), not a constant. */
    @Test
    fun activeLanguagesFromInstalledBooks() = withWindows { _ ->
        val languages = kotlinx.serialization.json.Json.decodeFromString<List<String>>(IosReadingWebViews.activeLanguages())
        val installed = net.bible.service.sword.SwordDocumentFacade.bibles.map { it.bookMetaData.language.code }.toSet()
        assertTrue(installed.isNotEmpty(), "the fixture installs at least one Bible")
        assertEquals(installed, languages.toSet(), "languages: $languages")
        assertEquals(languages.size, languages.toSet().size, "no duplicates: $languages")
        assertEquals("window.__activeLanguages__ = '[\"en\",\"fi\"]';", activeLanguagesScript("[\"en\",\"fi\"]"))
    }

    /** The session's key actions and verse chooser are the real ones: Alt+M opens the drawer, Ctrl+W the workspace sheet, and the chooser answers through the Grid sheet. */
    @Test
    fun sessionKeyActionsAndVerseChooserAreWired() = withWindows { id ->
        val session = HostReadingWindows.sessionFor(id)
        val hostState = currentHost!!.hostState
        val keys = session.keyActions
        assertTrue(keys is HostReadingKeyActions, "key actions: $keys")
        assertTrue(keys.showWorkspaceSheetIfHosted())
        keys.openDrawer()
        assertTrue(hostState.drawerOpen.value, "Alt+M opens the drawer")
        val answer = awaitOnMain {
            kotlinx.coroutines.coroutineScope {
            val pending = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { session.verseChooser!!.invoke() }
            hostState.onGridPassageChosen("Gen.1.1")
            pending.await()
            }
        }
        assertEquals("Gen.1.1", answer)
    }

    /** A fresh (empty) database gives exactly one visible window, like Android. */
    @Test
    fun freshWorkspaceHasExactlyOneVisibleWindow() = withWindows { _ ->
        val repository = KoinPlatform.getKoin().get<WindowControl>().windowRepository
        assertEquals(1, repository.visibleWindows.size, "visible windows: ${repository.visibleWindows}")
    }

    /** Closing a window through WindowControl reaches the WindowsChanged subscription, which releases its assembly. */
    @Test
    fun closingAWindowThroughWindowControlReleasesItsAssembly() = withWindows { firstId ->
        val windowControl = KoinPlatform.getKoin().get<WindowControl>()
        val second = windowControl.addNewWindow(windowControl.windowRepository.activeWindow)
        val secondId = second.id.toString()
        HostReadingWindows.sessionFor(secondId)
        assertTrue(HostReadingWindows.hasAssembly(secondId))
        windowControl.closeWindow(second)
        // The subscription posts the release to Main; keep the run loop spinning until it ran.
        var spins = 0
        while (HostReadingWindows.hasAssembly(secondId) && spins++ < 100) { // up to ~5 s
            NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.05))
        }
        assertFalse(HostReadingWindows.hasAssembly(secondId), "closing the window must release its assembly")
        assertFalse(IosReadingWebViews.hasEntry(secondId))
        assertTrue(firstId.isNotEmpty())
    }

    /**
     * Three windows, close the middle one, add a window again: each window has its own session and WebView with the
     * bridge registered once; the closed one is disposed and gone; the survivors keep their instances; the new window
     * is a different id with a fresh pair (the Kotlin side of the XCUITest "text appears once" scenario).
     */
    @Test
    fun splitThreeCloseMiddleReopenKeepsOneSessionPerWindow() = withWindows { firstId ->
        val windowControl = KoinPlatform.getKoin().get<WindowControl>()
        val second = windowControl.addNewWindow(windowControl.windowRepository.activeWindow)
        val third = windowControl.addNewWindow(second)
        val ids = listOf(firstId, second.id.toString(), third.id.toString())
        assertEquals(3, ids.toSet().size)
        val sessions = ids.map { id -> attach(id); HostReadingWindows.sessionFor(id) }
        assertEquals(3, sessions.toSet().size, "one session per window")
        assertEquals(3, ids.map { IosReadingWebViews.entry(it).webView }.toSet().size, "one WebView per window")
        ids.forEach { assertEquals(1, IosReadingWebViews.bridgeHandlerCount(it)) }
        val firstView = IosReadingWebViews.entry(ids[0]).webView
        val thirdView = IosReadingWebViews.entry(ids[2]).webView

        windowControl.closeWindow(second)
        var spins = 0
        while (HostReadingWindows.hasAssembly(ids[1]) && spins++ < 100) {
            NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.05))
        }
        assertFalse(HostReadingWindows.hasAssembly(ids[1]), "the closed middle window is released")
        assertFalse(IosReadingWebViews.hasEntry(ids[1]))
        assertTrue(sessions[1].isDisposed)
        assertFalse(sessions[0].isDisposed || sessions[2].isDisposed, "the other windows keep their sessions")
        assertSame(sessions[0], HostReadingWindows.sessionFor(ids[0]))
        assertSame(sessions[2], HostReadingWindows.sessionFor(ids[2]))
        assertSame(firstView, IosReadingWebViews.entry(ids[0]).webView)
        assertSame(thirdView, IosReadingWebViews.entry(ids[2]).webView)

        val reopened = windowControl.addNewWindow(windowControl.windowRepository.activeWindow)
        val reopenedId = reopened.id.toString()
        assertFalse(reopenedId in ids, "a reopened window is a new window")
        attach(reopenedId)
        assertEquals(1, IosReadingWebViews.bridgeHandlerCount(reopenedId))
        assertFalse(sessions.any { it === HostReadingWindows.sessionFor(reopenedId) })
        ids.filterNot { it == ids[1] }.forEach { assertEquals(1, IosReadingWebViews.bridgeHandlerCount(it)) }
    }

    /** The passage is written only by a save: after the save hook the database row holds the changed key. */
    @Test
    fun saveNowPersistsTheActivePassage() = withWindows { id ->
        val koin = KoinPlatform.getKoin()
        val windowControl = koin.get<WindowControl>()
        val pageManager = windowControl.activeWindowPageManager
        val key = org.crosswire.jsword.passage.PassageKeyFactory.instance()
            .getKey(net.bible.android.database.bookmarks.KJVA, "John.3.16")
        pageManager.setCurrentDocumentAndKey(null, key)
        val live = pageManager.entity.biblePage.verse
        val dao = net.bible.service.db.DatabaseContainer.instance.workspaceDb.workspaceDao()
        val before = runBlocking { dao.pageManager(IdType(id)) }?.biblePage?.verse
        assertTrue(before != live, "precondition: the stored passage differs from the changed one")
        runBlocking { HostWorkspaceSaver.saveNow(koin) }
        assertEquals(live, runBlocking { dao.pageManager(IdType(id)) }?.biblePage?.verse)
    }

    /**
     * A window restored from the database gets its first document load only from the reading host's initial
     * `reloadAllWindows(true)` (Android runs it when the host is built): binding must force a resync of all windows.
     * Without that call `lastForceSyncAll` keeps its construction-time value and a restored window stays blank.
     */
    @Test
    fun bindingTheReadingHostForcesTheInitialContentLoad() = withWindows { _ ->
        val koin = KoinPlatform.getKoin()
        val sync = koin.get<WindowControl>().windowSync
        val before = sync.lastForceSyncAll
        NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.05)) // let the clock advance
        val scope = HostReadingReady.scope
        val night = FakeNight(false)
        val host = HostReadingHost(scope, HostNavShell(scope, NoNavigator), koin, IosReadingHostPlatform, night)
        try {
            HostReadingWindows.bind(host, scope, koin, night, IosReadingPaneEngine)
            assertTrue(sync.lastForceSyncAll > before, "bind must call windowSync.reloadAllWindows(true)")
        } finally {
            host.dispose()
        }
    }

    @Test
    fun saveNowSkipsWhenReadingIsNotReady() = withWindows { id ->
        val koin = KoinPlatform.getKoin()
        val pageManager = koin.get<WindowControl>().activeWindowPageManager
        val key = org.crosswire.jsword.passage.PassageKeyFactory.instance()
            .getKey(net.bible.android.database.bookmarks.KJVA, "John.3.16")
        pageManager.setCurrentDocumentAndKey(null, key)
        val dao = net.bible.service.db.DatabaseContainer.instance.workspaceDb.workspaceDao()
        val before = runBlocking { dao.pageManager(IdType(id)) }?.biblePage?.verse
        runBlocking { HostWorkspaceSaver.saveNow(koin, ready = { false }) }
        assertEquals(before, runBlocking { dao.pageManager(IdType(id)) }?.biblePage?.verse, "not ready: nothing is saved")
    }

    /** WillResignActive and DidEnterBackground fire back to back: the two saves must never overlap. */
    @Test
    fun concurrentSaveNowCallsDoNotOverlap() = withWindows { _ ->
        val koin = KoinPlatform.getKoin()
        var active = 0
        var maxActive = 0
        var calls = 0
        val save: (net.bible.android.control.page.window.WindowRepository) -> Unit = {
            active++; calls++
            if (active > maxActive) maxActive = active
            platform.posix.usleep(100_000u) // long enough that an unserialised second call would overlap
            active--
        }
        runBlocking {
            val a = async(Dispatchers.Default) { HostWorkspaceSaver.saveNow(koin, { true }, save) }
            val b = async(Dispatchers.Default) { HostWorkspaceSaver.saveNow(koin, { true }, save) }
            a.await(); b.await()
        }
        assertEquals(2, calls)
        assertEquals(1, maxActive, "saveIntoDb must not run concurrently")
    }

    @Test
    fun sessionForIsCachedPerWindow() = withWindows { id ->
        val a = HostReadingWindows.sessionFor(id)
        assertSame(a, HostReadingWindows.sessionFor(id))
        HostReadingWindows.release(id)
        assertNotSame(a, HostReadingWindows.sessionFor(id))
    }

    /**
     * The relay is seen through what it forwards: a layout configuration change reaches the window's relay platform
     * while it runs (positive control) and must not after release. Without `relay.stop()` the second notify counts.
     */
    @Test
    fun releaseDisposesAndStopsTheRelay() = withWindows { id ->
        val session = HostReadingWindows.sessionFor(id)
        val platform = checkNotNull(HostReadingWindows.relayPlatformFor(id))
        val windowService = KoinPlatform.getKoin().get<WindowStateServiceImpl>()
        windowService.notify(WindowChange.LayoutConfigurationChanged)
        assertEquals(1, platform.windowsCheckMarks, "a live relay forwards the change")
        HostReadingWindows.release(id)
        windowService.notify(WindowChange.LayoutConfigurationChanged)
        assertEquals(1, platform.windowsCheckMarks, "a released window's relay must not forward")
        assertTrue(session.isDisposed)
        assertFalse(session.emit(BibleViewEvents.response(1L, null)))
    }

    /**
     * Against the real WKUserContentController: after release, registering "bridge" on the released WebView again must
     * not throw (WebKit raises an NSException, which aborts the test binary, if the name is still registered), so
     * deleting `removeScriptMessageHandlerForName` fails this test. The converse (adding while registered throws) cannot
     * be asserted: Kotlin/Native cannot catch the NSException.
     */
    @Test
    fun reattachAfterReleaseRegistersTheBridgeOnce() = withWindows { id ->
        attach(id)
        attach(id)
        assertEquals(1, IosReadingWebViews.bridgeHandlerCount(id))
        val released = IosReadingWebViews.entry(id).webView
        HostReadingWindows.release(id)
        val controller = released.configuration.userContentController
        val probe = NoopHandler()
        controller.addScriptMessageHandler(probe, "bridge")
        controller.removeScriptMessageHandlerForName("bridge")
        attach(id)
        assertEquals(1, IosReadingWebViews.bridgeHandlerCount(id))
        assertNotSame(released, IosReadingWebViews.entry(id).webView)
    }

    /**
     * Spins the main run loop until [done] and returns the seconds that took. The limit only keeps a broken test from hanging:
     * a CI simulator has needed more than ten seconds to load a page (#4478).
     */
    private fun pumpUntil(done: () -> Boolean): Double {
        val start = NSDate()
        fun elapsed() = NSDate().timeIntervalSinceDate(start)
        while (!done() && elapsed() < 90.0) NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.02))
        return elapsed()
    }

    /** Attaches a real page that answers `pagehide` with a note save, as an open note editor does, after [onPageHide]. */
    private fun attachEditorPage(id: String, saves: MutableList<String>, onPageHide: String = ""): net.bible.sharedui.webview.ReadingEntry {
        fun post(method: String, args: String) =
            "webkit.messageHandlers.bridge.postMessage({method: '$method', args: [$args], documentGeneration: 0});"
        IosReadingWebViews.bundleLoader = { webView, _, _ ->
            webView.loadHTMLString("<script>addEventListener('pagehide', () => { $onPageHide " +
                post("saveBookmarkNote", "'b1', 'last word', null, null") + " }); " + post("setClientReady", "") + "</script>", null)
        }
        val session = HostReadingWindows.sessionFor(id)
        val bridge = object : net.bible.sharedcore.bibleview.UnimplementedBibleBridge({}, {}) {
            override fun setClientReady() = session.jsChannel.markClientReady()
            override fun saveBookmarkNote(bookmarkId: String, note: String?, madeFrom: String?, contentType: String?) { saves += "$bookmarkId:$note" }
        }
        attachReadingPane(id, HostReadingWindows::sessionFor, { bridge }, { false }, HostReadingWindows::isOpen)
        val seconds = pumpUntil { !session.jsChannel.loading }
        assertFalse(session.jsChannel.loading, "the test page does not run after $seconds s")
        return IosReadingWebViews.entry(id)
    }

    /** #4423: a closed window's page keeps its bridge until it has saved the note editors open in it. */
    @Test
    fun aReleasedPageSavesItsOpenEditorsBeforeItsBridgeGoes() = withWindows { id ->
        val saves = mutableListOf<String>()
        val entry = attachEditorPage(id, saves)
        IosReadingWebViews.waitLongerForLeavingPages(60_000)
        HostReadingWindows.release(id)
        assertFalse(IosReadingWebViews.hasEntry(id), "the window has no web view any more")
        val next = IosReadingWebViews.webViewFor(id) // the same window, shown again meanwhile
        assertNotSame(entry.webView, next)
        val seconds = pumpUntil { entry.handlerCount == 0 }
        assertEquals(listOf("b1:last word"), saves, "after $seconds s")
        assertEquals(0, entry.handlerCount, "the bridge is still there after $seconds s")
        assertTrue(seconds < 60.0, "the page's answer did not end the wait, the timeout did: $seconds s")
    }

    /**
     * A page that hangs is dropped after the timeout all the same: not at once, and before it answers. No upper limit in
     * seconds (#4478): the page is busy for so long that the order of the two tells enough.
     */
    @Test
    fun aReleasedPageThatHangsLosesItsBridge() = withWindows { id ->
        val saves = mutableListOf<String>()
        val entry = attachEditorPage(id, saves, "const t = Date.now(); while (Date.now() - t < 30000);")
        HostReadingWindows.release(id)
        val seconds = pumpUntil { entry.handlerCount == 0 }
        assertEquals(0, entry.handlerCount, "the bridge is still there after $seconds s")
        assertEquals(emptyList(), saves, "dropped only after the page's own answer, after $seconds s")
        assertTrue(seconds >= 1.9, "dropped without waiting for the page: after $seconds s")
    }

    @Test
    fun nightParameterFollowsNightModeState() {
        val night = FakeNight(true)
        val seen = mutableListOf<Boolean>()
        withWindows(night) { id ->
            IosReadingWebViews.bundleLoader = { _, _, dark -> seen += dark }
            attach(id) { HostReadingWindows.nightMode }
            HostReadingWindows.release(id)
            night.dark = false
            attach(id) { HostReadingWindows.nightMode }
        }
        assertEquals(listOf(true, false), seen)
        val index = NSURL.fileURLWithPath("/x/index.html")
        assertTrue(bibleBundleUrl(index, "en", true).absoluteString!!.contains("night=true"))
        assertTrue(bibleBundleUrl(index, "en", false).absoluteString!!.contains("night=false"))
    }

    @Test
    fun nightObserverFollowsStateAndReportsChanges() {
        val night = FakeNight(false)
        var changes = 0
        val observer = HostNightModeObserver(night, IosDisplayModeSignals) { changes++ }
        assertFalse(observer.dark.value)
        night.dark = true
        assertTrue(observer.refresh())
        assertTrue(observer.dark.value)
        observer.refresh() // unchanged: no second report
        night.dark = false
        observer.refresh()
        assertEquals(2, changes)
    }

    /**
     * Issue #4004: a pane whose page is hung cannot be reloaded in place (the reload goes to the same hung process), so
     * rebuilding the window gives it a new web view (new content process) and a new session wired to it, and tells the
     * pane factory to recompose. A closed window is not rebuilt.
     */
    @Test
    fun rebuildGivesTheWindowANewWebViewAndSession() = withWindows { id ->
        var loads = 0
        IosReadingWebViews.bundleLoader = { _, _, _ -> loads++ }
        attach(id)
        val oldSession = HostReadingWindows.sessionFor(id)
        val oldView = IosReadingWebViews.webViewFor(id)
        val releases = IosReadingWebViews.releases
        assertEquals(1, loads)

        assertTrue(HostReadingWindows.rebuild(id))
        attach(id) // the pane factory's recomposition
        assertTrue(oldSession.isDisposed, "the old session is disposed")
        assertNotSame(oldSession, HostReadingWindows.sessionFor(id))
        assertNotSame(oldView, IosReadingWebViews.webViewFor(id), "a new web view, so a new content process")
        assertEquals(1, IosReadingWebViews.bridgeHandlerCount(id))
        assertEquals(2, loads, "the new web view loads the bundle")
        assertTrue(IosReadingWebViews.releases > releases, "the pane factory is told to host the new web view")

        val window = KoinPlatform.getKoin().get<WindowControl>().windowRepository.getWindow(IdType(id))!!
        val before = window.windowState
        try {
            window.windowState = WindowLayout.WindowState.CLOSED
            assertFalse(HostReadingWindows.rebuild(id))
            assertFalse(HostReadingWindows.hasAssembly(id))
        } finally {
            window.windowState = before
        }
        assertFalse(HostReadingWindows.rebuild(IdType().toString()), "a window without an assembly is ignored")
    }

    @OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
    @Test
    fun productionLivenessReportsRealWebViewEligibilityAndCorrelatesCallbacks() = withWindows { id ->
        val events = mutableListOf<net.bible.sharedui.host.diagnostics.RuntimeDiagnosticEvent>()
        IosReadingWebViews.diagnosticSink = { events += it }
        attach(id)
        val eligible = IosReadingWebViews.entry(id)
        val noHandler = IosReadingWebViews.entry("diagnostic-no-handler")
        val noUrl = IosReadingWebViews.entry("diagnostic-no-url")
        val noWindow = IosReadingWebViews.entry("diagnostic-no-window")
        noUrl.handlerCount = 1
        noWindow.handlerCount = 1
        val window = platform.UIKit.UIWindow(frame = platform.CoreGraphics.CGRectMake(0.0, 0.0, 320.0, 480.0))
        try {
            window.addSubview(eligible.webView)
            val base = NSURL.URLWithString("https://example.invalid/")!!
            eligible.webView.loadHTMLString("<html></html>", baseURL = base)
            noWindow.webView.loadHTMLString("<html></html>", baseURL = base)
            val deadline = NSDate.dateWithTimeIntervalSinceNow(5.0)
            while ((eligible.webView.URL == null || noWindow.webView.URL == null) && deadline.timeIntervalSinceDate(NSDate()) > 0) {
                NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.05))
            }
            assertTrue(eligible.webView.URL != null && eligible.webView.window != null)
            assertTrue(noWindow.webView.URL != null && noWindow.webView.window == null)
            eligible.handler!!.dispatchText("""{"method":"setClientReady","args":[]}""")
            IosReadingWebViews.checkLivenessForTest()
            val count = events.filterIsInstance<net.bible.sharedui.host.diagnostics.RuntimeDiagnosticEvent.PaneCandidates>().last()
            assertEquals(4, count.candidateCount)
            assertEquals(1, count.eligibleCount)
            val skips = events.filterIsInstance<net.bible.sharedui.host.diagnostics.RuntimeDiagnosticEvent.PaneSkipped>().associate { it.paneId to it.reason }
            assertEquals(net.bible.sharedui.host.diagnostics.DiagnosticReason.NO_HANDLER, skips[noHandler.diagnosticIdentity.paneId])
            assertEquals(net.bible.sharedui.host.diagnostics.DiagnosticReason.NO_URL, skips[noUrl.diagnosticIdentity.paneId])
            assertEquals(net.bible.sharedui.host.diagnostics.DiagnosticReason.NO_WINDOW, skips[noWindow.diagnosticIdentity.paneId])
            val context = events.filterIsInstance<net.bible.sharedui.host.diagnostics.RuntimeDiagnosticEvent.ProbeContext>().single()
            assertEquals(4, context.candidateCount)
            assertEquals(1, context.eligibleCount)
            assertEquals(eligible.diagnosticIdentity.paneId, context.paneId)
            assertEquals(eligible.diagnosticIdentity.webViewId, context.webViewId)
            val owner = events.filterIsInstance<net.bible.sharedui.host.diagnostics.RuntimeDiagnosticEvent.PaneOwnershipObserved>()
                .last { it.paneId == context.paneId && it.webViewId == context.webViewId }
            assertTrue(owner.attached)
            assertEquals(net.bible.sharedui.ios.diagnostics.NativeDiagnosticIdentities.identity(window), owner.windowId)
            assertEquals(net.bible.sharedui.ios.diagnostics.NativeDiagnosticIdentities.identity(window.windowScene), owner.sceneId)
            assertTrue(events.indexOf(owner) < events.indexOf(context))
            eligible.navDelegate.webViewWebContentProcessDidTerminate(eligible.webView)
            assertTrue(events.contains(net.bible.sharedui.host.diagnostics.RuntimeDiagnosticEvent.ClientReady(context.paneId)))
            assertTrue(events.contains(net.bible.sharedui.host.diagnostics.RuntimeDiagnosticEvent.ContentTerminated(context.webViewId)))
        } finally {
            noUrl.handlerCount = 0
            noWindow.handlerCount = 0
            eligible.webView.removeFromSuperview()
            IosReadingWebViews.release("diagnostic-no-handler")
            IosReadingWebViews.release("diagnostic-no-url")
            IosReadingWebViews.release("diagnostic-no-window")
        }
    }

    @Test
    fun productionCallbacksEmitCorrelatedReadyAndTermination() = withWindows { id ->
        val events = mutableListOf<net.bible.sharedui.host.diagnostics.RuntimeDiagnosticEvent>()
        IosReadingWebViews.diagnosticSink = { events += it }
        attach(id)
        val entry = IosReadingWebViews.entry(id)
        val identity = entry.diagnosticIdentity
        entry.handler!!.dispatchText("""{"method":"setClientReady","args":[]}""")
        entry.navDelegate.webViewWebContentProcessDidTerminate(entry.webView)
        assertTrue(events.contains(net.bible.sharedui.host.diagnostics.RuntimeDiagnosticEvent.ClientReady(identity.paneId)))
        assertTrue(events.contains(net.bible.sharedui.host.diagnostics.RuntimeDiagnosticEvent.ContentTerminated(identity.webViewId)))
    }

    /**
     * A late termination callback of the OLD web view (arriving after the window was rebuilt under the same id) must not
     * mark the NEW session's page as restarting, or its JS calls would be dropped for good.
     */
    @Test
    fun lateTerminationOfTheOldWebViewDoesNotTouchTheRebuiltSession() = withWindows { id ->
        attach(id)
        val oldView = IosReadingWebViews.webViewFor(id)
        val oldDelegate = oldView.navigationDelegate as net.bible.sharedui.webview.IosNavDelegate
        assertTrue(HostReadingWindows.rebuild(id))
        attach(id)
        val channel = HostReadingWindows.sessionFor(id).jsChannel
        channel.markClientReady()
        assertFalse(channel.loading)
        assertTrue(oldDelegate.released)
        oldDelegate.webViewWebContentProcessDidTerminate(oldView)
        assertFalse(channel.loading, "the old web view's termination must not mark the new page restarting")
    }

    /** A missing or closed window is never (re)assembled by the pane path: no session, no WebView entry. */
    @Test
    fun closedOrMissingWindowIsNotReassembled() = withWindows { id ->
        val missing = IdType().toString()
        attach(missing)
        assertFalse(IosReadingWebViews.hasEntry(missing))
        assertFalse(HostReadingWindows.hasAssembly(missing))
        assertFails { HostReadingWindows.sessionFor(missing) }
        assertFalse(IosReadingWebViews.hasEntry(missing))
        assertFalse(HostReadingWindows.hasAssembly(missing))

        HostReadingWindows.sessionFor(id)
        attach(id)
        val window = KoinPlatform.getKoin().get<WindowControl>().windowRepository.getWindow(IdType(id))!!
        val before = window.windowState
        try {
            window.windowState = WindowLayout.WindowState.CLOSED
            HostReadingWindows.release(id)
            attach(id) // a recomposition after the release
            assertFalse(IosReadingWebViews.hasEntry(id), "no WebView entry for a closed window")
            assertFalse(HostReadingWindows.hasAssembly(id), "no session for a closed window")
            assertFails { HostReadingWindows.sessionFor(id) }
            assertFalse(IosReadingWebViews.hasEntry(id))
        } finally {
            window.windowState = before
        }
    }

    @Test
    fun readyEnsureRunsTheStepsInOrderOnceAndRetriesAfterAFailure() {
        val order = mutableListOf<String>()
        val scopes = mutableListOf<CoroutineScope>()
        var failFirst = true
        try {
            awaitStartupOnMain { IosAppStartup.ensureStarted(
                IosAppConfig(
                    root = IosAssemblyTest.sharedRoot, uiLanguage = "en",
                    repositories = org.crosswire.common.util.PropertyMap(), secretStore = InMemorySecretStore(),
                ), extraModules = listOf(net.bible.sharedui.assembly.iosTestNotificationModule())) }
            HostReadingReady.initialise = { order += "initialise" }
            HostReadingReady.prepareData = { order += "prepareData" }
            HostReadingReady.createRepository = {
                order += "createRepository"
                scopes += it
                if (failFirst) { failFirst = false; error("boom") }
            }
            val table = IosAppStartup.stringTable
            assertFails { awaitOnMain { HostReadingReady.ensure(table) } }
            awaitOnMain { HostReadingReady.ensure(table) }
            awaitOnMain { HostReadingReady.ensure(table) } // once only
            assertEquals(
                listOf("initialise", "prepareData", "createRepository", "initialise", "prepareData", "createRepository"),
                order,
            )
            assertNotSame(scopes[0], scopes[1], "a retry builds its repository on a fresh scope")
            assertSame(scopes[1], HostReadingReady.scope)
        } finally {
            awaitOnMain { HostReadingReady.resetForTest() }
            awaitStartupOnMain { IosAppStartup.resetForTest() }
        }
    }
}
