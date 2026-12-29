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

@file:OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)

package net.bible.sharedui.host.reading

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import net.bible.android.view.activity.page.screen.readingBackgroundArgb
import net.bible.android.control.page.window.WindowChange
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.page.window.WindowLayout
import net.bible.android.control.page.window.WindowStateServiceImpl
import net.bible.android.control.page.ErrorDocument
import net.bible.android.control.page.ErrorSeverity
import net.bible.android.database.IdType
import net.bible.service.common.DisplayColorMode
import net.bible.service.sword.SwordContentFacade
import net.bible.service.sword.SwordDocumentFacade
import net.bible.android.control.link.LinkControl
import net.bible.sharedui.assembly.HostStartup
import net.bible.sharedui.strings.keyed.KeyedSelectionMenuStrings
import net.bible.sharedcore.bibleview.BibleBridge
import net.bible.android.view.activity.page.SwipeAction
import net.bible.sharedcore.bibleview.BibleViewEvents
import net.bible.sharedcore.bibleview.BibleViewJsChannel
import net.bible.sharedcore.event.Subscriptions
import net.bible.sharedcore.log.nsLog
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.EXACT_WORKSPACE_COLOR_KEY
import net.bible.sharedlogic.platform.NightModeState
import net.bible.sharedui.app.ports.ExternalLinks
import net.bible.sharedui.reading.bridge.ReadingBridge
import net.bible.sharedui.reading.session.BibleWindowSession
import net.bible.sharedui.reading.session.DocumentLoader
import net.bible.sharedui.reading.session.ReadingLinkHandler
import net.bible.sharedui.reading.session.SessionEventRelay
import net.bible.sharedui.reading.session.activeLanguagesJson
import net.bible.sharedui.reading.session.readingVerseChooser
import net.bible.sharedui.reading.session.watchSettingKeys
import net.bible.sharedui.webview.activeLanguagesScript
import org.koin.core.Koin

/**
 * Per-window reading session assembly on iOS (the counterpart of Android's `BibleView` constructor and
 * `listenEvents`): for each window id, once, a [BibleWindowSession] over the window's cached web view (from the bound
 * [ReadingPaneEngine]; iOS: a WKWebView) with its [DocumentLoader], [ReadingBridge], [ReadingLinkHandler] and a started
 * [SessionEventRelay].
 *
 * Main thread only (WebKit and the web-view cache are). Call [bind] once the window repository exists and before
 * the first [sessionFor]. A window that is closed is released on the next window change; [release] disposes the
 * session, stops its relay and drops the WebView (with its `"bridge"` handler), so a reopened window assembles anew.
 */
@kotlin.native.HiddenFromObjC
object HostReadingWindows {
    private class Assembly(
        val session: BibleWindowSession,
        val loader: DocumentLoader,
        val relay: SessionEventRelay,
        val bridge: ReadingBridge,
        val relayPlatform: HostSessionEventRelayPlatform,
        val platform: HostDocumentLoaderPlatform,
        val linkHandler: ReadingLinkHandler,
        val jsHost: net.bible.sharedcore.bibleview.JsHost,
    ) {
    }

    private class Binding(
        val host: HostReadingHost,
        val scope: CoroutineScope,
        val koin: Koin,
        val nightModeState: NightModeState,
    ) {
        val subscriptions = Subscriptions()
    }

    private val assemblies = mutableMapOf<String, Assembly>()
    private val spares = mutableMapOf<String, Assembly>()
    var switchGeneration by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    fun parkForWorkspaceSwitch() {
        for ((id, a) in assemblies.toMap()) {
            spares.remove(id)?.let { disposeAssembly(id, it) }
            a.relay.stop()
            a.session.windowOrNull?.let { window ->
                window.bibleView?.listenEvents = false
                window.bibleView = null
            }
            a.loader.forgetDocument()
            selectionMenu?.clear(id)
            spares[id] = a
        }
        assemblies.clear()
        switchGeneration++
    }

    /** Rebind existing transports before composition, including owners whose layout did not change. */
    fun adoptVisibleWindows() {
        val repository = binding?.koin?.get<WindowControl>()?.windowRepository ?: return
        val windows = repository.visibleWindows
        // Reserve matching identities before using any spare for a different window.
        windows.filter { spares.containsKey(it.id.toString()) }.forEach { assembly(it.id.toString()) }
        windows.filter { !assemblies.containsKey(it.id.toString()) && spares.isNotEmpty() }
            .forEach { assembly(it.id.toString()) }
    }

    fun releaseSpares(generation: Int = switchGeneration) {
        if (generation != switchGeneration) return
        for ((id, a) in spares.toMap()) disposeAssembly(id, a)
        spares.clear()
    }

    /**
     * The text-selection menu of the bound host (one for all windows; it caches per window id); null while no host is
     * bound. Its AI action opens the host's prompt selector.
     */
    var selectionMenu: HostSelectionMenu? = null
        private set
    private var binding: Binding? = null

    /** The web engine of the last [bind]; kept after an unbind so a later [release] still drops the window's web view. */
    private var panes: ReadingPaneEngine? = null

    /**
     * Binds the assembly to the reading host. A second bind (a new host) drops the previous binding's window
     * subscription; sessions of the old host are released first. [panes] creates and drops the windows' web views
     * (iOS: `IosReadingPaneEngine`).
     */
    fun bind(host: HostReadingHost, scope: CoroutineScope, koin: Koin, nightModeState: NightModeState, panes: ReadingPaneEngine) {
        unbind()
        this.panes = panes
        val b = Binding(host, scope, koin, nightModeState)
        binding = b
        selectionMenu = HostSelectionMenu(
            windows = { id -> assemblies[id]?.let { HostSelectionMenuWindow(it.session, it.bridge) { koin.get<SwordContentFacade>() } } },
            environment = HostSelectionMenuEnvironment(
                settings = { koin.get<AppSettings>() },
                linkControl = { koin.get<LinkControl>() },
                links = { koin.get<ExternalLinks>() },
                openSearch = { host.openSearchWithSelection(it) },
                copyText = host.platform::copyToPasteboard,
                llmConfiguredSource = host::llmConfigured,
            ),
            strings = { KeyedSelectionMenuStrings(HostStartup.stringTable) },
            onLlmAction = host::openSelectionPromptSelector,
        )
        // The languages of the installed Bibles (Android's `getActiveLanguages`), read when each window's WebView is created.
        panes.setActiveLanguages(::installedLanguagesJson)
        b.subscriptions.add(koin.get<WindowStateServiceImpl>().windowChanges.subscribe { change ->
            if (change == WindowChange.WindowsChanged) {
                // Minimising or restoring a window shows or hides the restore row, which is an offsets term.
                scope.launch(Dispatchers.Main) { releaseClosedWindows(); b.host.offsets.refresh() }
            }
        })
        // The INITIAL CONTENT LOAD of the restored windows, exactly as Android runs it once when the reading host is
        // built (NavHostComposeActivity.readingViewHost: windowSync.reloadAllWindows(true) ->
        // Window.loadText). A window restored from the database has no page change to trigger its first load; without this its
        // BibleView gets the client-ready handshake and then stays blank. Plain-model work: loadText hands the rest to IO
        // and waits for the window's view, which the pane assembly assigns.
        koin.get<WindowControl>().windowSync.reloadAllWindows(true)
    }

    private fun installedLanguagesJson(): String =
        activeLanguagesJson(SwordDocumentFacade.bibles.map { it.bookMetaData.language.code })

    /** The document offsets changed (safe area, agent log, speak bar): re-send `set_offsets` to every window. */
    fun offsetsChanged() {
        for (a in assemblies.values) {
            a.session.emit(BibleViewEvents.setOffsets(a.platform.topOffset, a.platform.bottomOffset, true, false))
        }
    }

    private fun unbind() {
        for (id in assemblies.keys.toList()) release(id)
        releaseSpares()
        binding?.subscriptions?.cancelAll()
        binding = null
        selectionMenu = null
    }

    private fun requireBinding(): Binding = checkNotNull(binding) { "IosReadingWindows.bind has not been called" }

    /** The night parameter the next page load uses: the live [NightModeState], never a constant. */
    val nightMode: Boolean get() = binding?.nightModeState?.nightMode ?: false

    /** Reads the page colour without assembling a session, so a native pane can paint before its first frame. */
    fun pageBackgroundArgb(windowId: String): Int {
        val b = binding
        val colors = b?.koin?.get<WindowControl>()?.windowRepository
            ?.getWindow(IdType(windowId))?.pageManager?.actualTextDisplaySettings?.colors
        val colorMode = b?.koin?.get<AppSettings>()?.getString("display_color_mode", null)
            ?.let(DisplayColorMode::fromValue) ?: DisplayColorMode.NORMAL
        return readingBackgroundArgb(colors, nightMode, colorMode != DisplayColorMode.NORMAL)
    }

    /** The window's session, assembled on first use. */
    fun sessionFor(windowId: String): BibleWindowSession = assembly(windowId).session

    /** The window's bridge (the one `sessionFor` assembled), for the WebView's message handler. */
    fun bridgeFor(windowId: String): BibleBridge = assembly(windowId).bridge

    /**
     * Opens a link the window's page navigated to (BibleView-JS opens every link with `window.location.assign`; the
     * platform web view cancels that navigation and hands its URL here, as Android's `shouldOverrideUrlLoading` does).
     * Main thread. False when the window has no assembly or the link is not handled.
     */
    fun openLink(windowId: String, url: String): Boolean {
        val a = assemblies[windowId] ?: return false
        val handler = a.linkHandler
        // A link of a page that does not show the window's document neither activates the window nor opens (#3975).
        if (!a.session.pageShowsAdmittedDocument()) return handler.handle(url)
        val commands = binding?.koin?.get<net.bible.sharedcore.window.WindowCommands>()
        return openLinkInWindow(commands, windowId, handler::handle, url)
    }

    /**
     * The window's page is starting again on its existing session (iOS: WebKit killed the WebContent process and the
     * page reloads). Loads the window's text at its current position, as Android does after a renderer crash, so the
     * restarted page does not fall back to where the last load began (infinite scroll may have moved far from it).
     * Until the new page reports ready its JS channel drops calls (the old page is gone, the new one has no bridge
     * yet); the restarted page gets the document in any case (`DocumentLoader.setClientReady`). Main thread; a window
     * without an assembly is ignored.
     */
    fun pageRestarted(windowId: String) {
        val session = assemblies[windowId]?.session ?: return
        session.jsChannel.markPageRestarting()
        session.windowOrNull?.loadText()
    }

    /**
     * Replaces the window's page and session with new ones (iOS: the page is dead or hung and WebKit reported no
     * termination, so reloading the same web view cannot help, see `IosPaneLiveness`). Releases the assembly (session
     * disposed, web view dropped) and, when the window is still open, assembles it again and loads its text at the
     * current position; the pane factory then hosts the new web view. Desktop's renderer-crash recovery does the same.
     * Main thread; a window without an assembly is ignored. True when the window was rebuilt.
     */
    fun rebuild(windowId: String): Boolean {
        if (!assemblies.containsKey(windowId)) return false
        release(windowId)
        if (!isOpen(windowId)) return false
        val session = sessionFor(windowId)
        session.windowOrNull?.loadText()
        return true
    }

    /**
     * The app language changed (#4028): the BibleView pages took their UI language from their URL when they loaded,
     * so every assembled window is [rebuild]t and parked spares are dropped; the new pages load in the new language at
     * the current position. Main
     * thread.
     */
    fun languageChanged() {
        // Pages parked by a workspace switch hold the old language too: drop them, so no window adopts one.
        for ((id, a) in spares.toMap()) disposeAssembly(id, a)
        spares.clear()
        for (id in assemblies.keys.toList()) rebuild(id)
    }

    /** Toggles reading fullscreen independently of the double-tap preference. */
    fun toggleFullScreen() {
        binding?.host?.let { it.setFullScreen(!it.fullScreen.state.value) }
    }

    /** Whether the bound reading host's search bar (Find) is open; false while no host is bound. */
    val isSearchBarOpen: Boolean get() = binding?.host?.isSearchBarOpen ?: false

    /** Opens the navigation history sheet of the bound reading host. */
    fun showHistorySheet() {
        binding?.host?.hostState?.showHistorySheet()
    }

    /** Leaves fullscreen if it is active. */
    fun leaveFullScreen(): Boolean {
        val host = binding?.host ?: return false
        if (!host.fullScreen.state.value) return false
        host.setFullScreen(false)
        return true
    }

    /** The reading gestures of the bound host, for the pane factory; null while no host is bound. */
    fun gesturesFor(@Suppress("UNUSED_PARAMETER") windowId: String): HostReadingGestures? = binding?.host?.gestures

    /**
     * Carries out a decided swipe on [windowId]: chapter moves go through the window's [ReadingBridge] (the same stale-page
     * guard a JS-initiated chapter change has), page moves emit the scroll events Android's volume keys emit.
     */
    fun performSwipe(windowId: String, action: SwipeAction) {
        val a = assemblies[windowId] ?: return
        when (action) {
            SwipeAction.NextChapter -> a.bridge.goToNextChapter()
            SwipeAction.PreviousChapter -> a.bridge.goToPreviousChapter()
            SwipeAction.PageDown -> a.session.emit(BibleViewEvents.scrollDown())
            SwipeAction.PageUp -> a.session.emit(BibleViewEvents.scrollUp())
            SwipeAction.None -> {}
        }
    }

    /** Shows [text] in the window as a notice page (the "Regenerating…" placeholder while an AI page is rebuilt). */
    fun showNotice(windowId: String, text: String) {
        val a = assemblies[windowId] ?: return
        val scope = binding?.scope ?: return
        scope.launch {
            a.loader.loadDocument(ErrorDocument(text, ErrorSeverity.NORMAL), updateLocation = false, key = null, anchorOrdinal = null, htmlId = null, windowContentGeneration = null)
        }
    }

    /** The window's relay platform (test view of what the relay forwards); null when not assembled. */
    internal fun relayPlatformFor(windowId: String): HostSessionEventRelayPlatform? = assemblies[windowId]?.relayPlatform

    internal fun hasAssembly(windowId: String): Boolean = assemblies.containsKey(windowId)

    /** True when [windowId] names a window that exists and is not closed; only such windows get a session or a WebView. */
    fun isOpen(windowId: String): Boolean {
        val b = binding ?: return false
        val w = b.koin.get<WindowControl>().windowRepository.getWindow(IdType(windowId))
        return w != null && w.windowState != WindowLayout.WindowState.CLOSED
    }

    /** Re-sends the current config without reloading the page or changing its scroll position or offsets. */
    fun readingConfigChanged() {
        for (a in assemblies.values) a.relayPlatform.updateConfig()
    }

    fun nightModeChanged() = readingConfigChanged()

    /** Loads every window's text again (a hidden window's when it is shown next), at the current position. Main thread. */
    fun reloadAllWindows() {
        binding?.koin?.get<WindowControl>()?.forceResyncAndReloadAll()
    }

    private fun assembly(windowId: String): Assembly = assemblies.getOrPut(windowId) {
        val oldId = if (spares.containsKey(windowId)) windowId else spares.keys.firstOrNull()
        if (oldId == null) assemble(windowId) else {
            val a = checkNotNull(spares.remove(oldId))
            checkNotNull(panes).rekey(oldId, windowId)
            val window = checkNotNull(requireBinding().koin.get<WindowControl>().windowRepository.getWindow(IdType(windowId)))
            a.session.window = window
            // A modal of the old window's page (bookmark editor, note, help) must not survive into the new window, as on
            // Android (`BibleView.adoptWindow`, #3975 review A2).
            a.session.emit(BibleViewEvents.closeModals())
            a.session.modalOpen = false
            a.session.editingTextInJs = false
            a.session.lastPressInModal = false
            a.session.contentVisible = false
            attachView(a, window)
            a.relay.start()
            a.loader.updateConfig()
            a
        }
    }

    private fun attachView(a: Assembly, window: net.bible.android.control.page.window.Window) {
        val view = HostWindowView(a.session, a.loader, beforeLoad = {
            a.jsHost.post { a.jsHost.evaluate(activeLanguagesScript(installedLanguagesJson()), null) }
        }, isCurrent = { a.session.windowOrNull === window })
        window.bibleView = view
        if (window.takeLoadPending()) window.loadText()
    }

    private fun assemble(windowId: String): Assembly {
        val b = requireBinding()
        val koin = b.koin
        val windowControl = koin.get<WindowControl>()
        // Refuse before creating anything: no WebView entry, no session, nothing cached for a closed or missing window.
        val window = windowControl.windowRepository.getWindow(IdType(windowId))
        check(window != null && window.windowState != WindowLayout.WindowState.CLOSED) { "window $windowId is closed or missing" }
        val panes = checkNotNull(panes)
        val host = panes.jsHostFor(windowId)
        val session = BibleWindowSession(
            window = window,
            jsChannel = BibleViewJsChannel(host) { nsLog("bridge[$windowId]: $it") },
            hostScope = { b.scope },
            surface = panes.surfaceFor(host, koin.get<ExternalLinks>()),
            navigator = b.host.navigator,
        )
        try {
            session.hostSheets = b.host.hostState
            val bridgeRef = arrayOfNulls<ReadingBridge>(1)
            session.keyActions = HostReadingKeyActions(
                hostState = b.host.hostState,
                openSearch = { b.host.openSearchFromShortcut() },
                openOverflow = { b.host.toolbarHost.openOverflowMenu() },
                copyCurrentSelection = { bridgeRef[0]?.copyCurrentSelection() },
            )
            session.verseChooser = readingVerseChooser(b.host.hostState)
            val settings = koin.get<AppSettings>()
            val platform = HostDocumentLoaderPlatform(
                window = { session.window },
                windowControl = { windowControl },
                settings = { settings },
                nightModeState = { b.nightModeState },
                llmConfigured = { b.host.llmConfigured() },
                offsets = { b.host.offsets },
                isPortrait = b.host.platform::isPortrait,
                onPageBackground = { panes.applyBackground(session.window.id.toString(), it) },
                speakSupported = { b.koin.get<net.bible.android.control.speak.SpeakControl>().isSupported },
            )
            // The loader is the session's paging seam: it must exist before the bridge can receive a call.
            val loader = DocumentLoader(session, platform).also { session.paging = it }
            val bridge = ReadingBridge(session, viewIsCurrent = { windowControl.activeWindow.id == session.window.id })
            bridgeRef[0] = bridge
            // The same steps Android takes (BibleView.openEpubLink): resolve the key off the main thread, then showLink.
            val linkHandler = ReadingLinkHandler(session) { book, backend, keyStr, idStr -> bridge.openEpubLink(book, backend, keyStr, idStr) }
            val relayPlatform = HostSessionEventRelayPlatform { loader.updateConfig() }
            val relay = SessionEventRelay(session, loader, relayPlatform)
            relay.start()
            val a = Assembly(session, loader, relay, bridge, relayPlatform, platform, linkHandler, host)
            attachView(a, window)
            return a
        } catch (t: Throwable) {
            // Nothing is in the map yet: dispose what was built so no scope or WebView entry outlives the failure.
            session.dispose()
            panes.release(windowId)
            throw t
        }
    }

    /**
     * Disposes the window's session, stops its relay and drops its WebView (removing the `"bridge"` handler); for [save]
     * see [ReadingPaneEngine.release].
     */
    fun release(windowId: String, save: Boolean = true) {
        val a = assemblies.remove(windowId)
        if (a != null) disposeAssembly(windowId, a, save) else panes?.release(windowId, save)
    }

    private fun disposeAssembly(windowId: String, a: Assembly, save: Boolean = true) {
        val w = a.session.windowOrNull
        if (w?.bibleView is HostWindowView) w.bibleView = null
        a.relay.stop()
        a.session.dispose()
        selectionMenu?.clear(windowId)
        panes?.release(windowId, save)
    }

    private fun releaseClosedWindows() {
        val b = binding ?: return
        val repository = b.koin.get<WindowControl>().windowRepository
        for (id in assemblies.keys.toList()) {
            val w = repository.getWindow(IdType(id))
            if (w == null || w.windowState == WindowLayout.WindowState.CLOSED) release(id)
        }
    }

    /** Unbinds and forgets the pane engine too, so a test's fake engine cannot reach the next test. */
    internal fun resetForTest() {
        unbind()
        panes = null
    }
}

/**
 * Follows the display modes that need a `set_config` and a theme refresh: night mode, colour mode and the animation
 * setting. Two signals, because the sources differ: night mode is a `UserDefaults` key ([signals]: on iOS
 * `NSUserDefaultsDidChange`, plus app-active), while colour mode and animations live in the database-backed [AppSettings], whose writes post no
 * platform notification; those arrive through [settingsChanges] (`SettingsStore.changes`). [dark] and [monochrome]
 * are Compose state for the theme and the reading host; [onChange] fires once per real change of any of the modes.
 */
@kotlin.native.HiddenFromObjC
class HostNightModeObserver(
    private val state: NightModeState,
    /** The platform signals after which the night mode is re-read (iOS: [IosDisplayModeSignals]). */
    private val signals: DisplayModeSignals,
    private val settings: AppSettings? = null,
    private val settingsChanges: kotlinx.coroutines.flow.Flow<String>? = null,
    /** Fires after a database restore or sign-in replaced the databases (resolved on [start]); the modes are re-read then. */
    private val restored: () -> net.bible.sharedcore.event.Events<Unit>? = { net.bible.service.db.DatabaseContainer.databaseRestored },
    private val onChange: () -> Unit = {},
) {
    private val darkState = androidx.compose.runtime.mutableStateOf(state.nightMode)
    private val monochromeState = androidx.compose.runtime.mutableStateOf(readMonochrome())
    private var lastModes: List<Any?> = readModes()
    val dark: androidx.compose.runtime.State<Boolean> get() = darkState

    /** Colour mode other than NORMAL: the predicate `HostDocumentLoaderPlatform` sends as `monochromeMode`. */
    val monochrome: androidx.compose.runtime.State<Boolean> get() = monochromeState
    /** Stops the [signals] observation; non-null while started. */
    private var stopSignals: (() -> Unit)? = null
    private var settingsWatch: kotlinx.coroutines.Job? = null
    private var restoreWatch: kotlinx.coroutines.Job? = null

    private fun readMonochrome(): Boolean =
        settings != null && (DisplayColorMode.fromValue(settings.getString("display_color_mode", null)) ?: DisplayColorMode.NORMAL) != DisplayColorMode.NORMAL

    private fun readModes(): List<Any?> =
        listOf(
            settings?.getString("display_color_mode", null), settings?.getBoolean("disable_animations", false),
            settings?.getBoolean(EXACT_WORKSPACE_COLOR_KEY, false),
        )

    /** Re-reads the modes; returns the current night value. */
    fun refresh(): Boolean {
        val now = state.nightMode
        val modes = readModes()
        val changed = now != darkState.value || modes != lastModes
        lastModes = modes
        darkState.value = now
        monochromeState.value = readMonochrome()
        if (changed) onChange()
        return now
    }

    /**
     * Starts the notification observers and, when [settingsChanges] was given, the settings watch on [scope]. A settings
     * source without a scope would silently never fire, so that combination is refused.
     */
    fun start(scope: kotlinx.coroutines.CoroutineScope? = null) {
        require(scope != null || settingsChanges == null) { "IosNightModeObserver.start needs a scope when settingsChanges is given" }
        if (stopSignals != null) return
        stopSignals = signals.observe { refresh() }
        if (scope != null && settingsChanges != null) {
            settingsWatch = watchSettingKeys(settingsChanges, DISPLAY_MODE_KEYS, scope) { refresh() }
        }
        // A restore can replace the stored modes behind the observer's back, with no notification of its own.
        val restoredEvents = restored()
        if (scope != null && restoredEvents != null) {
            restoreWatch = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                restoredEvents.asFlow().collect { refresh() }
            }
        }
    }

    fun stop() {
        stopSignals?.invoke()
        stopSignals = null
        settingsWatch?.cancel()
        settingsWatch = null
        restoreWatch?.cancel()
        restoreWatch = null
    }

    private companion object {
        /** The [AppSettings] keys whose writes change a display mode. */
        val DISPLAY_MODE_KEYS = setOf("display_color_mode", "disable_animations", EXACT_WORKSPACE_COLOR_KEY)
    }
}

/**
 * Opens [url] from the window [windowId]'s page. Android's `BibleView.onTouchEvent` makes the touched window the active
 * one before its link is followed, and `WindowControl.showLink` picks the links window from the ACTIVE window; the host
 * web views swallow the touch, so the click's window is activated here. Without it, once a link had opened the links
 * window (which becomes active) every later link, also those of the normal window, was routed from the links window
 * and created yet another links window.
 */
internal fun openLinkInWindow(
    commands: net.bible.sharedcore.window.WindowCommands?,
    windowId: String,
    handle: (String) -> Boolean,
    url: String,
): Boolean {
    commands?.setActive(windowId)
    return handle(url)
}
