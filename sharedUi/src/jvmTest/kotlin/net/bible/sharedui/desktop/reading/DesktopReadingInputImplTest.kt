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
package net.bible.sharedui.desktop.reading

import net.bible.sharedui.host.reading.FontSizeChange
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import net.bible.sharedui.components.abVerticalScroll
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedui.host.reading.HostReadingGestures
import net.bible.sharedui.reading.host.ReadingFullScreen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(androidx.compose.ui.InternalComposeUiApi::class)
class DesktopReadingInputImplTest {
    private class Rec : DesktopShortcutActions {
        val log = mutableListOf<String>()
        val modalChecks = mutableListOf<String?>()
        var fullScreen = false
        override fun isOnReadingScreen() = true
        override fun activeWindowId() = "active"
        override fun search(windowId: String) { log += "search:$windowId" }
        override fun goToReference(windowId: String) { log += "goto:$windowId" }
        override fun back(historyFallback: Boolean) { log += "back:$historyFallback" }
        override fun navigateBack(windowId: String?) { modalChecks += windowId; log += "back:true" }
        override fun bookmarkSelection(windowId: String, selectionJson: String) { log += "bookmark:$windowId" }
        override fun changeFontSize(change: FontSizeChange, steps: Int) { log += if (steps == 1) "font:$change" else "font:$change*$steps" }
        override fun focusNextWindow() { log += "next" }
        override fun focusPreviousWindow() { log += "prev" }
        override fun focusNextPart(forward: Boolean) { log += "part:$forward" }
        override fun toggleFullScreen() { log += "fs" }
        override fun leaveFullScreen(): Boolean {
            if (!fullScreen) return false
            fullScreen = false
            return true
        }
        override fun openSettings() { log += "settings" }
        override fun syncNow() { log += "sync" }
        override fun showHistory() { log += "history" }
        override fun escapeAllowed(windowId: String) = true
        override fun closePageModals(windowId: String?): Boolean { modalChecks += windowId; return false }
    }

    private val rec = Rec()
    private var installs = 0
    private var now = 1_000L
    private val input = DesktopReadingInputImpl(
        DesktopShortcuts(rec) { false }, DesktopReadingGestures({ null }), { installs++ }, x11Toolkit = false, clockMillis = { now },
    )

    private fun ev(key: Key, ctrl: Boolean = false, alt: Boolean = false) =
        KeyEvent(key, KeyEventType.KeyDown, isCtrlPressed = ctrl, isAltPressed = alt)

    private fun msg(body: String) = "{\"desktopInput\":$body}"

    @Test fun pressActivatesPaneBeforeReleaseAndPageAction() {
        val activated = mutableListOf<String>()
        val settings = java.lang.reflect.Proxy.newProxyInstance(
            AppSettings::class.java.classLoader, arrayOf(AppSettings::class.java),
        ) { _, method, args -> if (method.name.startsWith("get")) args[1] else null } as AppSettings
        val gestures = HostReadingGestures(
            ReadingFullScreen(), settings, { false }, { _, _, _ -> }, onPaneActivated = { activated += it },
        )
        val paneInput = DesktopReadingInputImpl(
            DesktopShortcuts(rec) { false }, DesktopReadingGestures({ gestures }), {}, x11Toolkit = false,
        )
        val webEngine = net.bible.sharedui.desktop.webengine.FakeWebEngine()
        val readingEngine = net.bible.sharedui.desktop.webview.DesktopReadingPaneEngine(webEngine, {})
        readingEngine.attach(
            "w2", false, object : net.bible.sharedcore.bibleview.UnimplementedBibleBridge({}, {}) {}, {}, {}, paneInput,
        )
        val pane = webEngine.pane("w2")
        // Execute the scripts installed on the real pane assembly and deliver the engine's messages in order.
        val harness = """
            const listeners = {};
            global.window = {
              addEventListener: (name, fn) => (listeners[name] ||= []).push(fn),
              androidBridge: { postMessage: text => console.log(text) }
            };
            global.document = { addEventListener: () => {} };
            ${pane.scripts.joinToString("\n")}
            for (const fn of listeners.mousedown || []) fn({button: 0});
            // Observe the held press before mouseup/click and any subsequent page action.
            console.log('PAGE_ACTION');
        """.trimIndent()
        val process = ProcessBuilder("node", "-e", harness).redirectErrorStream(true).start()
        val lines = process.inputStream.bufferedReader().readLines()
        assertEquals(0, process.waitFor(), lines.joinToString("\n"))
        try {
            for (line in lines) {
                if (line == "PAGE_ACTION") {
                    assertEquals(listOf("w2"), activated, "the pressed pane must be active before its page action")
                } else {
                    pane.onMessage(line)
                }
            }
        } finally {
            readingEngine.release("w2")
        }
    }

    /** #4355: a page key that no element consumed scrolls the open list; without a list it stays unhandled. */
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun anUnconsumedPageKeyScrollsTheOpenList() = runComposeUiTest {
        assertFalse(input.onKeyEvent(ev(Key.PageDown)))
        val state = androidx.compose.foundation.ScrollState(0)
        setContent {
            androidx.compose.foundation.layout.Column(Modifier.size(100.dp).abVerticalScroll(state)) {
                androidx.compose.foundation.layout.Spacer(Modifier.size(1000.dp))
            }
        }
        waitForIdle()
        assertTrue(runOnIdle { input.onKeyEvent(ev(Key.PageDown)) })
        assertTrue(runOnIdle { state.value } > 0)
        assertFalse(runOnIdle { input.onKeyEvent(ev(Key.DirectionDown)) })
    }

    @Test fun ctrlAndCommandSReachSyncButPlainAndAltGrSDoNot() {
        for (meta in listOf(false, true)) {
            val event = KeyEvent(Key.S, KeyEventType.KeyDown, isCtrlPressed = !meta, isMetaPressed = meta)
            assertEquals("s", DesktopReadingInputImpl.composeChord(event)?.key)
            assertTrue(input.onKeyEvent(event))
        }
        assertFalse(input.onKeyEvent(ev(Key.S)))
        assertFalse(input.onKeyEvent(ev(Key.S, ctrl = true, alt = true)))
        assertEquals(listOf("sync", "sync"), rec.log)
    }

    @Test fun ctrlAndCommandHAndYReachTheHistorySheet() {
        for (key in listOf(Key.H, Key.Y)) for (meta in listOf(false, true)) {
            val event = KeyEvent(key, KeyEventType.KeyDown, isCtrlPressed = !meta, isMetaPressed = meta)
            assertTrue(input.onKeyEvent(event))
        }
        assertFalse(input.onKeyEvent(ev(Key.H)))
        assertEquals(List(4) { "history" }, rec.log)
    }

    @Test fun pageHistoryChordsYieldToEditorsAndPassShiftThrough() {
        val harness = """
            const listeners = [];
            const posts = [];
            global.window = {
              addEventListener: (name, fn) => { if (name === 'keydown') listeners.push(fn); },
              androidBridge: {postMessage: text => posts.push(JSON.parse(text).desktopInput)}
            };
            ${DesktopInputScript.PREAMBLE}
            ${DesktopInputScript.KEY_PART}
            const out = [];
            for (const code of ['KeyH', 'KeyY']) {
              for (const tag of ['DIV', 'TEXTAREA', 'INPUT', 'CONTENTEDITABLE']) {
                for (const shift of [false, true]) {
                  const e = {
                    key: code.charAt(3).toLowerCase(), code, ctrlKey: true, metaKey: false, shiftKey: shift,
                    target: {nodeType: 1, tagName: tag, isContentEditable: tag === 'CONTENTEDITABLE'},
                    preventDefault() { this.prevented = true; }, stopPropagation() {},
                  };
                  const before = posts.length;
                  listeners.forEach(fn => fn(e));
                  out.push({code, tag, shift, prevented: !!e.prevented, posts: posts.length - before});
                }
              }
            }
            console.log(JSON.stringify(out));
            console.log(JSON.stringify(posts));
        """.trimIndent()
        val process = ProcessBuilder("node", "-e", harness).redirectErrorStream(true).start()
        val lines = process.inputStream.bufferedReader().readLines()
        assertEquals(0, process.waitFor(), lines.joinToString("\n"))
        val results = kotlinx.serialization.json.Json.parseToJsonElement(lines[lines.size - 2]) as kotlinx.serialization.json.JsonArray
        assertEquals(16, results.size)
        for (r in results) {
            val o = r as kotlinx.serialization.json.JsonObject
            val taken = o["tag"].toString() == "\"DIV\"" && o["shift"].toString() == "false"
            assertEquals(taken, o["prevented"].toString() == "true", "only a plain chord outside an editable is cancelled: $o")
            assertEquals(if (taken) 1 else 0, o["posts"].toString().toInt(), "posts for $o")
        }
        val messages = kotlinx.serialization.json.Json.parseToJsonElement(lines.last()) as kotlinx.serialization.json.JsonArray
        messages.forEach { input.handleMessage("w1", msg(it.toString())) }
        assertEquals(listOf("history", "history"), rec.log)
    }

    @Test fun pageSyncChordYieldsToEditorsForControlAndCommand() {
        val harness = """
            const listeners = [];
            const posts = [];
            global.window = {
              addEventListener: (name, fn) => { if (name === 'keydown') listeners.push(fn); },
              androidBridge: {postMessage: text => posts.push(JSON.parse(text).desktopInput)}
            };
            ${DesktopInputScript.PREAMBLE}
            ${DesktopInputScript.KEY_PART}
            for (const meta of [false, true]) {
              for (const tag of ['DIV', 'TEXTAREA', 'INPUT', 'CONTENTEDITABLE']) {
                const e = {
                  key: 's', code: 'KeyS', ctrlKey: !meta, metaKey: meta,
                  target: {nodeType: 1, tagName: tag, isContentEditable: tag === 'CONTENTEDITABLE'},
                  preventDefault() { this.prevented = true; }, stopPropagation() {},
                };
                const before = posts.length;
                listeners.forEach(fn => fn(e));
                console.log(JSON.stringify({tag, meta, prevented: !!e.prevented, posts: posts.length - before}));
              }
            }
            console.log(JSON.stringify(posts));
        """.trimIndent()
        val process = ProcessBuilder("node", "-e", harness).redirectErrorStream(true).start()
        val lines = process.inputStream.bufferedReader().readLines()
        assertEquals(0, process.waitFor(), lines.joinToString("\n"))
        for ((i, tag) in listOf("DIV", "TEXTAREA", "INPUT", "CONTENTEDITABLE").withIndex()) {
            for (meta in listOf(false, true)) {
                assertEquals(
                    "{\"tag\":\"$tag\",\"meta\":$meta,\"prevented\":${i == 0},\"posts\":${if (i == 0) 1 else 0}}",
                    lines[i + if (meta) 4 else 0],
                )
            }
        }
        // Feed the actual script payloads through the native dispatcher too.
        val messages = kotlinx.serialization.json.Json.parseToJsonElement(lines.last()) as kotlinx.serialization.json.JsonArray
        messages.forEach { input.handleMessage("w1", msg(it.toString())) }
        assertEquals(listOf("sync", "sync"), rec.log)
    }

    @Test fun onlyTheEnvelopeIsConsumed() {
        assertFalse(input.handleMessage("w", "{\"method\":\"x\"}"))
        assertFalse(input.handleMessage("w", "plain"))
        assertTrue(input.handleMessage("w", msg("{\"type\":\"click\"}")))
        assertTrue(input.handleMessage("w", msg("{\"type\":\"unknown\"}")))
        assertFalse(input.handleMessage("w", "{\"desktopInput\":")) // starts like ours but is not JSON
    }

    @Test fun keyMessagesReachTheShortcuts() {
        input.handleMessage("w1", msg("{\"type\":\"key\",\"key\":\"l\",\"ctrl\":true}"))
        input.handleMessage("w1", msg("{\"type\":\"key\",\"key\":\"ArrowLeft\",\"alt\":true}"))
        input.handleMessage("w1", msg("{\"type\":\"key\",\"key\":\"Escape\"}"))
        input.handleMessage("w1", msg("{\"type\":\"key\",\"key\":\"a\",\"editable\":true}"))
        assertEquals(listOf("goto:w1", "back:true", "back:false"), rec.log)
    }

    /** The page script drops auto-repeat keydowns itself (a held Esc is one Back); no JS engine here, so pin the guard. */
    @Test fun theEscapeScriptIgnoresAutoRepeat() {
        assertTrue(DesktopInputScript.ESCAPE_PART.contains("e.repeat"))
    }

    @Test fun f6ReachesTheShortcutsFromThePageAndFromCompose() {
        input.handleMessage("w1", msg("{\"type\":\"key\",\"key\":\"F6\",\"code\":\"F6\",\"shift\":true,\"editable\":true}"))
        assertTrue(input.onKeyEvent(KeyEvent(Key.F6, KeyEventType.KeyDown)))
        assertEquals(listOf("part:false", "part:true"), rec.log)
        assertTrue(DesktopInputScript.KEY_PART.contains("k === 'F6'"), "the page script takes the key from the page")
    }

    @Test fun letterChordsAreDecodedByCodeOnAnyLayout() {
        // Cyrillic layout: key is "д", the physical key is KeyL.
        input.handleMessage("w1", msg("{\"type\":\"key\",\"key\":\"д\",\"code\":\"KeyL\",\"ctrl\":true}"))
        assertEquals(listOf("goto:w1"), rec.log)
    }

    // Compose's own AWT conversion is internal; its events are the same shape: key down/up by type, the KEY_TYPED as Unknown.
    private fun keyEv(type: KeyEventType, ctrl: Boolean) =
        KeyEvent(Key.Comma, type, codePoint = ','.code, isCtrlPressed = ctrl)

    @Test fun typedCharacterOfAConsumedChordIsConsumedToo() {
        val pressed = keyEv(KeyEventType.KeyDown, true)
        val typed = keyEv(KeyEventType.Unknown, true)
        val released = keyEv(KeyEventType.KeyUp, true)
        assertTrue(input.onPreviewKeyEvent(pressed))
        assertTrue(input.onPreviewKeyEvent(typed))
        assertFalse(input.onPreviewKeyEvent(released))
        // After the key-up a typed character is the user's again.
        assertFalse(input.onPreviewKeyEvent(typed))
        assertEquals(listOf("settings"), rec.log)
    }

    @Test fun plainTypedCommaIsNotConsumed() {
        assertFalse(input.onPreviewKeyEvent(keyEv(KeyEventType.KeyDown, false)))
        assertFalse(input.onPreviewKeyEvent(keyEv(KeyEventType.Unknown, false)))
        assertEquals(emptyList(), rec.log)
    }

    @Test fun awtBackAndForwardButtonsAcceptWindowsAndX11NumberingOnPressOnly() {
        fun ev(id: Int, button: Int) = id to button // headless AWT cannot build extra-button MouseEvents
        for (b in listOf(4)) input.onAwtMouse(ev(java.awt.event.MouseEvent.MOUSE_PRESSED, b).first, ev(java.awt.event.MouseEvent.MOUSE_PRESSED, b).second)
        for (b in listOf(5)) input.onAwtMouse(ev(java.awt.event.MouseEvent.MOUSE_PRESSED, b).first, ev(java.awt.event.MouseEvent.MOUSE_PRESSED, b).second)
        input.onAwtMouse(ev(java.awt.event.MouseEvent.MOUSE_RELEASED, 4).first, ev(java.awt.event.MouseEvent.MOUSE_RELEASED, 4).second)
        input.onAwtMouse(ev(java.awt.event.MouseEvent.MOUSE_CLICKED, 4).first, ev(java.awt.event.MouseEvent.MOUSE_CLICKED, 4).second)
        input.onAwtMouse(ev(java.awt.event.MouseEvent.MOUSE_PRESSED, 1).first, ev(java.awt.event.MouseEvent.MOUSE_PRESSED, 1).second)
        assertEquals(listOf("back:true"), rec.log)
    }

    @Test fun x11NumberingTakesOnlyButtons6And7() {
        val x11 = DesktopReadingInputImpl(DesktopShortcuts(rec) { false }, DesktopReadingGestures({ null }), {}, x11Toolkit = true)
        val p = java.awt.event.MouseEvent.MOUSE_PRESSED
        x11.onAwtMouse(p, 4) // horizontal scroll on X11
        x11.onAwtMouse(p, 5)
        assertEquals(emptyList(), rec.log)
        x11.onAwtMouse(p, 6)
        x11.onAwtMouse(p, 7)
        assertEquals(listOf("back:true"), rec.log)
    }

    @Test fun altGrChordsAreNotConsumedNorTheirTypedCharacter() {
        // Windows AltGr = Ctrl+Alt: AltGr+L (ł), AltGr+0 (}) must reach the text field.
        for (key in listOf(Key.L, Key.Zero)) {
            val down = KeyEvent(key, KeyEventType.KeyDown, isCtrlPressed = true, isAltPressed = true)
            val typed = KeyEvent(key, KeyEventType.Unknown, codePoint = 'ł'.code, isCtrlPressed = true, isAltPressed = true)
            assertFalse(input.onPreviewKeyEvent(down))
            assertFalse(input.onPreviewKeyEvent(typed))
        }
        assertEquals(emptyList(), rec.log)
    }

    @Test fun wheelFramesAreStampedWithTheKotlinClockNotThePageClock() {
        // Two panes with unrelated page clocks (a fresh document starts near 0) feed one gesture object. With the Kotlin
        // clock the 200 frames form one gesture (80 px, past the full screen threshold); with the page's `t` the
        // alternating clocks would restart the gesture every frame.
        val settings = java.lang.reflect.Proxy.newProxyInstance(
            AppSettings::class.java.classLoader, arrayOf(AppSettings::class.java),
        ) { _, m, a ->
            when (m.name) {
                "getBoolean" -> if (a[0] == "auto_fullscreen_pref") true else a[1]
                "getString", "getLong", "getInt", "getDouble", "getFloat" -> a[1]
                else -> null
            }
        } as AppSettings
        val fullScreen = ReadingFullScreen()
        val real = HostReadingGestures(fullScreen, settings, { false }, { _, _, _ -> }, onPaneTouched = {})
        val wheelInput = DesktopReadingInputImpl(
            DesktopShortcuts(rec) { false }, DesktopReadingGestures({ real }), {}, x11Toolkit = false, clockMillis = { now },
        )
        for (i in 0 until 200) {
            now = 10_000L + i * 4L
            val (id, pageClock) = if (i % 2 == 0) "w1" to 50_000.0 + i else "w2" to 100.0 + i
            wheelInput.handleMessage(id, msg("{\"type\":\"wheel\",\"dx\":0,\"dy\":0.4,\"t\":$pageClock}"))
        }
        assertTrue(fullScreen.state.value)
        assertFalse("performance.now" in DesktopInputScript.WHEEL_PART)
    }

    @Test fun zoomMessagesChangeFontSize() {
        input.handleMessage("w1", msg("{\"type\":\"zoom\",\"dy\":-100}"))
        input.handleMessage("w1", msg("{\"type\":\"zoom\",\"dy\":1,\"steps\":2}"))
        assertEquals(listOf("font:Larger", "font:Smaller*2"), rec.log)
    }

    @Test fun scriptKeepsFieldKeysFromThePageWithoutBlockingTheTarget() {
        val k = DesktopInputScript.KEY_PART
        assertTrue(k.contains("e.code"))
        assertTrue(k.contains("t.addEventListener('keydown', f)")) // one-shot target listener, after the target's own
        assertFalse(k.contains("e.stopPropagation(); return;")) // no window-level stop for field keys
        val z = DesktopInputScript.ZOOM_PART
        assertTrue(z.contains("preventDefault") && z.contains("passive: false") && z.contains("steps"))
    }

    @Test fun mouseButtonsMapToBackAndForward() {
        input.handleMessage("w1", msg("{\"type\":\"mouse\",\"button\":3}"))
        input.handleMessage("w1", msg("{\"type\":\"mouse\",\"button\":4}"))
        assertEquals(listOf("back:true"), rec.log)
    }

    @Test fun mouseBackPassesItsPaneToTheModalCheck() {
        input.handleMessage("w2", msg("{\"type\":\"mouse\",\"button\":3}"))
        assertEquals(listOf<String?>("w2"), rec.modalChecks)
    }

    @Test fun extensionsGetTheirMessages() {
        var got: String? = null
        input.extensions["contextmenu"] = { w, m -> got = w + m["x"].toString() }
        input.handleMessage("w9", msg("{\"type\":\"contextmenu\",\"x\":5}"))
        assertEquals("w95", got)
    }

    @Test fun scriptIsOneDocumentStartScriptWithAllParts() {
        val s = input.documentStartScripts("w1").single()
        for (p in DesktopInputScript.DEFAULT_PARTS) assertTrue(s.contains(p.trim()))
        input.scriptParts += "/* extra */"
        assertTrue(input.documentStartScripts("w1").single().contains("/* extra */"))
    }

    @Test fun mouseListenerIsInstalledOnce() {
        input.onPaneCreated("w1", noPane())
        input.onPaneCreated("w2", noPane())
        input.onPreviewKeyEvent(ev(Key.A))
        assertEquals(1, installs)
    }

    @Test fun composeKeysMapToChords() {
        val ctrlTab = DesktopReadingInputImpl.composeChord(ev(Key.Tab, ctrl = true))
        assertEquals(Chord("Tab", ctrl = true), ctrlTab)
        val altLeft = DesktopReadingInputImpl.composeChord(ev(Key.DirectionLeft, alt = true))
        assertEquals(Chord("ArrowLeft", alt = true), altLeft)
        assertTrue(input.onPreviewKeyEvent(ev(Key.Tab, ctrl = true)))
        assertTrue(input.onKeyEvent(ev(Key.DirectionLeft, alt = true)))
        assertFalse(input.onPreviewKeyEvent(ev(Key.C, ctrl = true)))
        assertFalse(input.onKeyEvent(ev(Key.Escape)))
        assertEquals(listOf("next", "back:true"), rec.log)
    }

    @Test fun composeEscapeExitsFullScreen() {
        rec.fullScreen = true
        assertTrue(input.onKeyEvent(ev(Key.Escape)))
        assertFalse(rec.fullScreen)
    }

    @Test fun backFallsBackToHistoryOnlyWhenAsked() {
        val log = mutableListOf<String>()
        val a = DesktopShortcutActionsImpl({ false }, { true }, { log += "history" }, maximisedBack = { false })
        a.back(historyFallback = false)
        assertEquals(emptyList(), log)
        a.back(historyFallback = true)
        assertEquals(listOf("history"), log)
        val consumed = DesktopShortcutActionsImpl({ true }, { true }, { log += "again" })
        consumed.back(historyFallback = true)
        assertEquals(listOf("history"), log)
    }

    private fun noPane(): net.bible.sharedui.desktop.webengine.DesktopWebPane =
        net.bible.sharedui.desktop.webengine.FakeWebEngine().createPane("p", "u", emptyList()) {}
}
