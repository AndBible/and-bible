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
package net.bible.sharedui.desktop.webview

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineDispatcher
import net.bible.sharedcore.bibleview.BibleBridge
import net.bible.sharedcore.bibleview.BridgeDispatcher
import net.bible.sharedcore.bibleview.JsHost
import net.bible.sharedcore.bibleview.parseBridgeMessage
import net.bible.sharedui.reading.session.LeavingPages
import net.bible.sharedui.app.ports.ClipboardText
import net.bible.sharedui.app.ports.ExternalLinks
import net.bible.sharedui.app.ports.TextShare
import net.bible.sharedui.desktop.assembly.DesktopFileShare
import net.bible.sharedui.desktop.webengine.DesktopWebEngine
import net.bible.sharedui.desktop.webengine.DesktopWebPane
import net.bible.sharedui.desktop.webengine.kcef.SwingMainDispatcher
import net.bible.sharedui.host.reading.ReadingPaneEngine
import net.bible.sharedui.reading.bridge.ReadingWindowSurface
import net.bible.sharedui.webview.HostReadingWindowSurface
import org.koin.core.Koin
import org.koin.mp.KoinPlatform
import java.nio.file.Files
import java.nio.file.Path
import net.bible.sharedui.assembly.HostStringTableHolder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * The desktop [ReadingPaneEngine]: one [DesktopWebPane] per reading window over a [DesktopWebEngine], cached by window id.
 *
 * Shape: [jsHostFor] must answer before the pane can exist (the pane needs the bridge's message handler at creation),
 * so it returns a per-window [JsHost] that queues work until [attach] creates the pane (first composition of the pane
 * factory for an open window). [attach] also flushes the session's JS channel, as Android's and iOS's attach does.
 *
 * - Background: [applyBackground] is remembered per window and re-applied to a recreated pane; the pane itself
 *   re-applies it after each page load.
 * - Active languages: handed to the engine ([DesktopWebEngine.setActiveLanguages]) for the creation-time shim answer;
 *   the per-load `window.__activeLanguages__` refresh of the hoisted assembly is honoured live by the shim.
 * - Crash: a pane whose renderer died is disposed. With an [onRendererGone] owner (the real wiring) the owner rebuilds the
 *   window's session and the pane factory then attaches a fresh pane; a session that outlived its page is not
 *   re-initialised by the client-ready handshake alone. Without an owner the pane is recreated at the same URL (page
 *   reload only). After [MAX_RENDERER_DEATHS] deaths of one window it is parked as failed.
 * - Readiness: the first `setClientReady` of each pane is logged as `[desktop] reading ready <windowId>`.
 * - Reading input: the [DesktopReadingInput] given to [attach] adds document-start scripts, may consume page messages
 *   before the bridge, and hears every pane's creation and disposal (D3a's gestures and selection menu).
 * - Sharing and clipboard ([surfaceFor]): the Koin-bound [TextShare], [ClipboardText] and [DesktopFileShare] (D3b),
 *   resolved on each use.
 *
 * Main (Swing event) thread, except [applyBackground] and the [JsHost] of a window.
 */
class DesktopReadingPaneEngine(
    private val engine: DesktopWebEngine,
    private val log: (String) -> Unit,
    /**
     * The UI language a new page loads its strings in (`index.html?lang=`): the app's current language (#4028, read
     * when each pane is created, so a page rebuilt after a language change follows it); the JVM locale only before
     * the app graph exists.
     */
    private val lang: () -> String = {
        KoinPlatform.getKoinOrNull()?.getOrNull<HostStringTableHolder>()?.current?.tag ?: Locale.getDefault().language.ifEmpty { "en" }
    },
    /**
     * Called (Swing thread) after a window's renderer died, once the dead pane is disposed, at most [MAX_RENDERER_DEATHS]
     * times per window. The owner rebuilds the window's session and asks it to load again (see [DesktopReadingRecovery]),
     * which ends in [release] and a fresh [attach]; a session that outlived its page cannot be re-initialised by the page's
     * client-ready handshake alone. Without a callback the engine only recreates the pane, which reloads the page but not
     * the session's document.
     */
    private val onRendererGone: ((windowId: String) -> Unit)? = null,
    /** The app graph that [surfaceFor]'s share and clipboard ports resolve from, on each use (a test seam). */
    private val koin: () -> Koin = { KoinPlatform.getKoin() },
    /** How long a released page may take to save its open editors; see [release]. */
    private val releaseTimeoutMs: Int = LeavingPages.TIMEOUT_MS.toInt(),
) : ReadingPaneEngine {
    private class Entry(@Volatile var windowId: String) {
        /** The current pane; state so that the pane composable follows a crash recreation. */
        var pane by mutableStateOf<DesktopWebPane?>(null)
        val pending = mutableListOf<() -> Unit>()
        var wiring: Wiring? = null

        @Volatile
        var background: Int? = null
        var failed = false
        var readyLogged = false

        /** One per save asked of the page, oldest first: each waits for its own [EDITORS_SAVED] message. */
        private val saveWaiters = ArrayDeque<() -> Unit>()

        /** Asks the page to save its open editors; [onSaved] runs once, on its answer or when the page is gone. */
        fun askToSave(onSaved: () -> Unit) {
            val p = pane ?: return onSaved()
            saveWaiters += onSaved
            p.evaluate(SAVE_EDITORS_JS, null)
        }

        fun editorsSaved() { saveWaiters.removeFirstOrNull()?.invoke() }

        /** The page is gone and answers nothing any more. */
        fun pageGone() { while (saveWaiters.isNotEmpty()) editorsSaved() }
    }

    private class Wiring(
        val dark: Boolean,
        val dispatcher: BridgeDispatcher,
        val onAttached: () -> Unit,
        val input: DesktopReadingInput,
        val openLink: (String) -> Boolean,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    /** Entries of released windows whose page still saves its open editors; see [release]. */
    private val leaving = mutableSetOf<Entry>()

    init {
        engine.setPaneWindowIdSource { paneId ->
            val owner = entries[paneId]
            val currentOwner: () -> String? = { owner?.windowId?.takeIf { entries[it] === owner } }
            currentOwner
        }
    }

    /** Renderer deaths per window; survives [release] (recovery releases the window) so a crash loop is capped. */
    private val deaths = mutableMapOf<String, Int>()

    /** Read by [paneFor] so that composables notice entries appearing and disappearing, not only pane changes. */
    private var entriesVersion by mutableStateOf(0)

    override fun setActiveLanguages(source: () -> String) = engine.setActiveLanguages(source)

    override fun jsHostFor(windowId: String): JsHost = DeferredJsHost(entry(windowId))

    override fun surfaceFor(host: JsHost, links: ExternalLinks): ReadingWindowSurface = HostReadingWindowSurface(
        host = host,
        links = links,
        // The ports are resolved on each use, so a surface built before the graph changed follows the bound ones.
        textShare = object : TextShare {
            override fun shareText(text: String, chooserTitle: String) = koin().get<TextShare>().shareText(text, chooserTitle)
        },
        shareFile = { path -> koin().get<DesktopFileShare>().shareFile(path) },
        canShare = { koin().get<DesktopFileShare>().canShare },
        tempDir = { System.getProperty("java.io.tmpdir") },
        copyToClipboard = { text -> koin().get<ClipboardText>().write("", text) },
        writeSharedHtml = { dir, path, html -> writeSharedHtml(dir, path, html) },
    )

    override fun applyBackground(windowId: String, argb: Int) {
        val e = entries[windowId] ?: return
        e.background = argb
        e.pane?.setBackground(argb)
    }

    override fun rekey(fromId: String, toId: String) {
        if (fromId == toId) return
        val e = entries.remove(fromId) ?: return
        check(!entries.containsKey(toId))
        e.pane?.let { e.wiring?.input?.onPaneDisposed(fromId, it) }
        e.windowId = toId
        entries[toId] = e
        e.pane?.let { e.wiring?.input?.onPaneCreated(toId, it) }
        entriesVersion++
    }

    /**
     * Takes the window's pane away at once. A page that is ready lives on out of sight until it has saved the note
     * editors open in it (#4417), for [releaseTimeoutMs] at most: they save by themselves only after a pause in the
     * typing. A save names its note, not the window, so it needs neither the window nor its workspace. The page acts on
     * nothing else meanwhile: its session is disposed, and its reading input and links are no longer followed.
     */
    override fun release(windowId: String, save: Boolean) {
        if (!save) leaving.toList().forEach(::finishRelease)
        val e = entries.remove(windowId) ?: return
        entriesVersion++
        e.pending.clear()
        val pane = e.pane
        if (pane != null) tellInputDisposed(e, pane)
        if (!save || pane == null || !e.readyLogged) return finishRelease(e)
        leaving += e
        val timer = Timer(releaseTimeoutMs) {
            if (e in leaving) log("reading pane ${e.windowId}: closed without an answer to the save of its open notes")
            finishRelease(e)
        }.apply { isRepeats = false; start() }
        try {
            e.askToSave { timer.stop(); finishRelease(e) }
        } catch (t: Throwable) {
            log("reading pane ${e.windowId}: saving its open notes failed: $t")
            timer.stop()
            finishRelease(e)
        }
    }

    private fun finishRelease(e: Entry) {
        leaving -= e
        val pane = e.pane
        e.pane = null
        e.wiring = null
        if (pane != null) disposePane(e, pane)
    }

    /** The window's current pane (null before [attach]); read in composition, it follows a crash recreation. */
    fun paneFor(windowId: String): DesktopWebPane? {
        entriesVersion
        return entries[windowId]?.pane
    }

    /** Whether [attach] failed for the window: its pane stays empty and is not retried. */
    fun hasFailed(windowId: String): Boolean {
        entriesVersion
        return entries[windowId]?.failed == true
    }

    /**
     * Creates the window's pane once, loads the bundle ([dark] is only the initial `night` URL parameter; live night
     * mode travels in `set_config`), wires the page's bridge messages to [bridge] and runs [onAttached] (the session's
     * `jsChannel.flush()`). A second call, or a call after a failure, does nothing; a failure is logged and parks the pane.
     * [respondNull] answers a deferred call whose handler threw. [input] is the window's reading input (D3a).
     * [openLink] opens a link the page navigates to (the window's `ReadingLinkHandler.handle`; false: not handled).
     */
    fun attach(
        windowId: String,
        dark: Boolean,
        bridge: BibleBridge,
        respondNull: (Long) -> Unit,
        onAttached: () -> Unit,
        input: DesktopReadingInput = DesktopReadingInput.None,
        openLink: (String) -> Boolean = { false },
    ) {
        val e = entry(windowId)
        if (e.pane != null) {
            e.wiring = Wiring(dark, BridgeDispatcher(bridge, respondNull, log), onAttached, input, openLink)
            return
        }
        if (e.failed) return
        val paneLog: (String) -> Unit = { msg -> log("bridge[$windowId]: $msg") }
        e.wiring = Wiring(dark, BridgeDispatcher(bridge, respondNull, paneLog), onAttached, input, openLink)
        try {
            create(e)
        } catch (t: Throwable) {
            e.failed = true
            e.wiring = null
            log("reading pane wiring failed for $windowId: $t")
        }
    }

    /** Parks the window's pane as failed (wiring threw before [attach]); the owner logs nothing else. */
    fun markFailed(windowId: String, cause: Throwable) {
        entry(windowId).failed = true
        log("reading pane wiring failed for $windowId: $cause")
    }

    /**
     * Makes every page save the note editors that are open in it, and calls [onDone] once each has sent its saves (at
     * once without a page). The pages that [release] waits for are asked too. A page that hangs never answers: the
     * caller bounds the wait. The saves have then reached the bridge, not yet the database.
     *
     * The note editors save on `pagehide` (`note-save.ts`, #4399). The answer goes through the page's bridge, behind the
     * saves; the result of an `evaluate` could overtake them.
     */
    fun saveOpenEditors(onDone: () -> Unit) {
        val asked = (entries.values + leaving).filter { it.readyLogged && it.pane != null }
        var left = asked.size
        if (left == 0) return onDone()
        asked.forEach { e -> e.askToSave { if (--left == 0) onDone() } }
    }

    private fun create(e: Entry) {
        val w = checkNotNull(e.wiring)
        e.readyLogged = false
        val scripts = w.input.documentStartScripts(e.windowId)
        val pane = engine.createPane(e.windowId, engine.bundleUrl(lang(), w.dark), scripts) { text -> onMessage(e, text) }
        pane.setOnRendererGone { rendererGone(e, pane) }
        pane.setOnLinkNavigation { url -> linkNavigation(e, pane, url) }
        // The pane is published before the remembered background is applied, so a concurrent applyBackground (any
        // thread) either sees the pane or is seen here.
        e.pane = pane
        e.background?.let(pane::setBackground)
        val queued = e.pending.toList()
        e.pending.clear()
        queued.forEach { pane.post(it) }
        try {
            w.input.onPaneCreated(e.windowId, pane)
        } catch (t: Throwable) {
            log("reading input failed on the pane of ${e.windowId}: $t")
        }
        w.onAttached()
    }

    /** Tells the window's reading input that [pane] is gone; must not throw out of here. */
    private fun tellInputDisposed(e: Entry, pane: DesktopWebPane) {
        try {
            e.wiring?.input?.onPaneDisposed(e.windowId, pane)
        } catch (t: Throwable) {
            log("reading input failed on disposing the pane of ${e.windowId}: $t")
        }
    }

    private fun disposePane(e: Entry, pane: DesktopWebPane) {
        runCatching { pane.dispose() }
        e.pageGone()
    }

    private fun onMessage(e: Entry, text: String) {
        try {
            if (text == EDITORS_SAVED) return e.editorsSaved()
            val message = parseBridgeMessage(text).getOrNull()
            if (message?.method == "setClientReady" && !e.readyLogged) {
                e.readyLogged = true
                log("[desktop] reading ready ${e.windowId}")
            }
            val wiring = e.wiring ?: return
            if (e in leaving) { if (message == null) return } else if (wiring.input.handleMessage(e.windowId, text)) return
            val dispatcher = wiring.dispatcher
            if (message != null) dispatcher.dispatch(message) else dispatcher.dispatch(text)
        } catch (t: Throwable) {
            log("bridge[${e.windowId}]: handler failure $t")
        }
    }

    /** A link the page navigated to (UI thread): opened through the window's link handler; a stale pane's is dropped. */
    private fun linkNavigation(e: Entry, from: DesktopWebPane, url: String) {
        if (e.pane !== from || entries[e.windowId] !== e) return
        val wiring = e.wiring ?: return
        try {
            if (!wiring.openLink(url)) log("bridge[${e.windowId}]: unhandled link $url")
        } catch (t: Throwable) {
            log("bridge[${e.windowId}]: link handler failure for $url: $t")
        }
    }

    private fun rendererGone(e: Entry, gone: DesktopWebPane) {
        if (e in leaving) return finishRelease(e)
        if (e.pane !== gone || entries[e.windowId] !== e) return
        log("reading pane ${e.windowId}: renderer process gone, recreating")
        tellInputDisposed(e, gone)
        disposePane(e, gone)
        e.pane = null
        val count = (deaths[e.windowId] ?: 0) + 1
        deaths[e.windowId] = count
        if (count > MAX_RENDERER_DEATHS) {
            e.failed = true
            entriesVersion++
            log("reading pane ${e.windowId}: renderer died $count times, giving up")
            return
        }
        val owner = onRendererGone
        if (owner != null) {
            try {
                owner(e.windowId)
            } catch (t: Throwable) {
                e.failed = true
                entriesVersion++
                log("reading pane ${e.windowId}: recovery failed $t")
            }
            return
        }
        try {
            create(e)
        } catch (t: Throwable) {
            e.failed = true
            log("reading pane ${e.windowId}: recreation failed $t")
        }
    }

    private fun entry(windowId: String): Entry = entries.getOrPut(windowId) { entriesVersion++; Entry(windowId) }

    /** The window's [JsHost]: the current pane once it exists; work posted before that is queued and run on creation. */
    private class DeferredJsHost(private val e: Entry) : JsHost {
        override val isMainThread: Boolean get() = SwingUtilities.isEventDispatchThread()
        override val isAttached: Boolean get() = e.pane?.isAttached == true
        override val mainDispatcher: CoroutineDispatcher get() = e.pane?.mainDispatcher ?: SwingMainDispatcher

        override fun post(block: () -> Unit) {
            val p = e.pane
            if (p != null) p.post(block) else SwingUtilities.invokeLater { e.pane?.post(block) ?: e.pending.add(block) }
        }

        override fun evaluate(js: String, callback: ((String) -> Unit)?) {
            val p = e.pane
            if (p != null) p.evaluate(js, callback) else SwingUtilities.invokeLater {
                e.pane?.evaluate(js, callback) ?: e.pending.add { e.pane?.evaluate(js, callback) }
            }
        }
    }

    companion object {
        /** After this many renderer deaths a window is parked as failed instead of being recovered again. */
        const val MAX_RENDERER_DEATHS = 3

        internal const val EDITORS_SAVED = "{\"__editorsSaved\":true}"
        internal const val SAVE_EDITORS_JS =
            LeavingPages.SAVE_JS + " window.androidBridge.postMessage('$EDITORS_SAVED');"

        private fun writeSharedHtml(dir: String, path: String, html: String): Boolean = try {
            Files.createDirectories(Path.of(dir))
            Files.writeString(Path.of(path), html)
            true
        } catch (_: Exception) {
            false
        }
    }
}
