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

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import net.bible.sharedui.desktop.webengine.DesktopWebPane
import net.bible.sharedui.desktop.webengine.kcef.OsrFocus
import net.bible.sharedui.desktop.webengine.kcef.OsrKeyboardSink
import net.bible.sharedui.desktop.webengine.kcef.osrKeyboard
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import net.bible.sharedcore.bibleview.BibleViewJsChannel
import net.bible.sharedcore.bibleview.UnimplementedBibleBridge
import net.bible.sharedcore.window.WindowLayoutState
import net.bible.sharedcore.window.WindowSnapshot
import net.bible.sharedcore.window.WindowStateValue
import net.bible.sharedui.reading.SplitContent
import net.bible.sharedui.reading.bridge.ReadingNavigator
import net.bible.sharedui.reading.bridge.ReadingWindowSurface
import net.bible.sharedui.reading.session.BibleWindowSession
import kotlinx.coroutines.test.TestScope
import net.bible.sharedcore.platform.desktop.DesktopDeviceSettings
import net.bible.sharedui.desktop.webengine.FakeWebEngine
import net.bible.sharedui.desktop.webengine.androidBridgeShim
import net.bible.sharedui.webview.activeLanguagesScript
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DesktopReadingPaneEngineTest {
    private val fake = FakeWebEngine()
    private val logs = mutableListOf<String>()
    private val engine = DesktopReadingPaneEngine(fake, { logs += it }, lang = { "fi" })
    private val ready = mutableListOf<String>()
    private val attached = mutableListOf<String>()

    private val bridge = object : UnimplementedBibleBridge({}, {}) {
        override fun setClientReady() { ready += "ready" }
    }

    private fun attach(id: String, dark: Boolean = false) {
        engine.jsHostFor(id)
        engine.attach(id, dark, bridge, respondNull = {}, onAttached = { attached += id })
    }

    private val readyMessage = """{"method":"setClientReady","args":[]}"""

    @Test
    fun samePaneForSameWindowId() {
        attach("w1")
        val first = engine.paneFor("w1")
        attach("w1")
        attach("w2")
        assertEquals(2, fake.panes.size)
        assertSame(first, engine.paneFor("w1"))
        assertNotSame(engine.paneFor("w1"), engine.paneFor("w2"))
        assertEquals(listOf("w1", "w2"), attached, "the channel is flushed once per pane")
        assertTrue(fake.pane("w1").url.contains("lang=fi&night=false"), fake.pane("w1").url)
        engine.release("w1")
        assertTrue(fake.pane("w1").disposed)
        assertEquals(null, engine.paneFor("w1"))
    }

    @Test
    fun rekeyKeepsPaneAndRoutesToNewOwner() {
        val opened = mutableListOf<String>()
        val inputIds = mutableListOf<String>()
        val input = object : DesktopReadingInput {
            override fun onPaneCreated(windowId: String, pane: net.bible.sharedui.desktop.webengine.DesktopWebPane) { inputIds += "created:$windowId" }
            override fun onPaneDisposed(windowId: String, pane: net.bible.sharedui.desktop.webengine.DesktopWebPane) { inputIds += "disposed:$windowId" }
        }
        engine.attach("old", false, bridge, {}, {}, input, { opened += "old:$it"; true })
        val pane = fake.pane("old")
        val currentOwner = fake.windowOwnerSource("old")
        assertEquals("old", currentOwner())
        engine.rekey("old", "new")
        assertEquals("new", currentOwner(), "EPUB requests follow the adopted pane's owner")
        engine.attach("new", false, bridge, {}, {}, input, { opened += "new:$it"; true })
        assertSame(pane, engine.paneFor("new"))
        assertEquals(1, fake.panes.size)
        assertFalse(pane.disposed)
        pane.navigate("osis://test")
        pane.onMessage(readyMessage)
        assertEquals(listOf("new:osis://test"), opened)
        assertEquals(listOf("ready"), ready)
        assertEquals(listOf("created:old", "disposed:old", "created:new"), inputIds)
        engine.release("new")
        assertEquals(null, currentOwner(), "a released pane must not resolve another window's EPUB")
    }

    @Test
    fun eagerAdoptionComposesThroughSplitContent() = adoptionComposesThroughSplitContent(eager = true, osrLike = false)

    @Test
    fun lazyAdoptionComposesThroughSplitContent() = adoptionComposesThroughSplitContent(eager = false, osrLike = false)

    @Test
    fun eagerAdoptionComposesOsrLikePane() = adoptionComposesThroughSplitContent(eager = true, osrLike = true)

    @Test
    fun lazyAdoptionComposesOsrLikePane() = adoptionComposesThroughSplitContent(eager = false, osrLike = true)

    @Test
    fun eagerNewPaneComposesThroughSplitContent() = adoptionComposesThroughSplitContent(eager = true, osrLike = true, newPane = true)

    @Test
    fun lazyNewPaneComposesThroughSplitContent() = adoptionComposesThroughSplitContent(eager = false, osrLike = true, newPane = true)

    @OptIn(ExperimentalTestApi::class)
    private fun adoptionComposesThroughSplitContent(eager: Boolean, osrLike: Boolean, newPane: Boolean = false) = runComposeUiTest {
        val compositionFake = FakeWebEngine()
        val webEngine = object : net.bible.sharedui.desktop.webengine.DesktopWebEngine by compositionFake {
            override fun createPane(id: String, url: String, documentStartScripts: List<String>, onMessage: (String) -> Unit): DesktopWebPane {
                val delegate = compositionFake.createPane(id, url, documentStartScripts, onMessage)
                if (!osrLike) return delegate
                return object : DesktopWebPane by delegate {
                    private val focus = OsrFocus(object : OsrKeyboardSink {
                        override fun setFocus(focused: Boolean) {}
                        override fun sendKey(e: java.awt.event.KeyEvent) {}
                    })
                    private val frame = mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
                    @Composable override fun Content(modifier: Modifier) {
                        val scale = LocalDensity.current.density
                        val image by frame
                        DisposableEffect(scale) { onDispose {} }
                        val focusManager = LocalFocusManager.current
                        SideEffect { focus.clearFocus = { focusManager.clearFocus(force = true) } }
                        DisposableEffect(Unit) { onDispose { focus.release() } }
                        Canvas(modifier.onSizeChanged {}.onGloballyPositioned {}.pointerHoverIcon(PointerIcon.Default).osrKeyboard(focus).clipToBounds()) {
                            image?.let { drawImage(it) }
                        }
                    }
                }
            }
        }
        val compositionEngine = DesktopReadingPaneEngine(webEngine, {})
        val surface = object : ReadingWindowSurface {
            override fun copyText(label: String?, text: String) {}
            override fun shareText(text: String, subject: String?) {}
            override fun shareHtml(html: String, title: String) {}
            override fun stopSelection(removeRanges: Boolean) {}
            override fun toast(text: String) {}
            override fun openWebSearch(query: String) {}
        }
        val navigator = java.lang.reflect.Proxy.newProxyInstance(ReadingNavigator::class.java.classLoader, arrayOf(ReadingNavigator::class.java)) { _, _, _ -> null } as ReadingNavigator
        fun createSession(windowId: String) = BibleWindowSession(null, BibleViewJsChannel(compositionEngine.jsHostFor(windowId)) {}, { TestScope() }, surface, navigator)
        val sessions = mutableMapOf<String, BibleWindowSession>()
        var adopted = false
        val factory = desktopReadingPaneFactory(compositionEngine, { windowId ->
            if (!newPane && !eager && windowId == "new" && !adopted) {
                adopted = true
                compositionEngine.rekey("old", "new")
                sessions["new"] = sessions.getValue("old")
            }
            sessions.getOrPut(windowId) { createSession(windowId) }
        }, { bridge })
        val id = mutableStateOf("old")
        fun layout(value: String): WindowLayoutState {
            val window = WindowSnapshot(id = value, state = WindowStateValue.VISIBLE, weight = 1f, isVisible = true, isPinMode = true, isSynchronised = false, syncGroup = 0, isLinksWindow = false)
            return WindowLayoutState(listOf(window), value, null, false, true)
        }
        setContent {
            SplitContent(layout(id.value), {}, { _, _, _, _ -> }, pane = { factory(it, androidx.compose.ui.Modifier) })
        }
        waitForIdle()
        val pane = compositionEngine.paneFor("old")
        runOnIdle {
            if (newPane) {
                compositionEngine.release("old")
                if (eager) {
                    val session = createSession("new")
                    sessions["new"] = session
                    compositionEngine.attach("new", false, bridge, {}, { session.jsChannel.flush() })
                }
            } else if (eager) {
                compositionEngine.rekey("old", "new")
                sessions["new"] = sessions.getValue("old")
            }
            id.value = "new"
        }
        waitForIdle()
        if (newPane) {
            assertNotSame(pane, compositionEngine.paneFor("new"))
            assertEquals(2, compositionFake.panes.size)
        } else {
            assertSame(pane, compositionEngine.paneFor("new"))
            assertEquals(1, compositionFake.panes.size)
        }
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun repeatedWorkspaceSwitchesComposeDifferentPaneCounts() = runComposeUiTest {
        val compositionFake = FakeWebEngine()
        val compositionEngine = DesktopReadingPaneEngine(compositionFake, {})
        val ids = mutableStateOf(listOf("initial-a", "initial-b"))
        val generation = mutableStateOf(0)
        setContent {
            val windows = ids.value.map { id ->
                WindowSnapshot(id = id, state = WindowStateValue.VISIBLE, weight = 1f, isVisible = true,
                    isPinMode = true, isSynchronised = false, syncGroup = 0, isLinksWindow = false)
            }
            val layout = WindowLayoutState(windows, windows.first().id, null, false, true)
            val currentGeneration = generation.value
            val sharedFactory: @Composable (String, Modifier) -> Unit = { id, modifier ->
                if (!compositionEngine.hasFailed(id)) {
                    compositionEngine.jsHostFor(id)
                    compositionEngine.attach(id, false, bridge, {}, {})
                }
                compositionEngine.paneFor(id)?.Content(modifier.testTag("content-$id"))
            }
            val sharedPane: @Composable (String) -> Unit = { id -> sharedFactory(id, Modifier) }
            SplitContent(layout, {}, { _, _, _, _ -> }, pane = sharedPane,
                paneOverlay = { id -> androidx.compose.material3.Text("$currentGeneration:$id") })
        }
        waitForIdle()
        repeat(20) { step ->
            val outgoing = ids.value
            outgoing.forEach { id -> onNodeWithTag("content-$id").assertExists() }
            runOnIdle {
                outgoing.forEach(compositionEngine::release)
                ids.value = if (step % 2 == 0) listOf("single-$step") else listOf("left-$step", "right-$step")
                generation.value = step + 1
            }
            waitForIdle()
            outgoing.forEach { id -> onNodeWithTag("content-$id").assertDoesNotExist() }
            ids.value.forEach { id -> onNodeWithTag("content-$id").assertExists() }
            runOnIdle {
                outgoing.forEach { id ->
                    assertEquals(null, compositionEngine.paneFor(id))
                    assertTrue(compositionFake.pane(id).disposed)
                }
            }
        }
        runOnIdle {
            ids.value.forEach(compositionEngine::release)
            assertTrue(compositionFake.panes.all { it.disposed })
        }
    }

    @Test
    fun themeChangeSetsBackgroundAndResendsConfig() {
        val night = 0xFF121212.toInt()
        val host = engine.jsHostFor("w1")
        engine.applyBackground("w1", night) // before the pane exists: remembered
        attach("w1", dark = true)
        assertTrue(fake.pane("w1").url.endsWith("night=true"))
        assertEquals(listOf(night), fake.pane("w1").backgrounds, "a remembered background is applied at creation")
        // What the hoisted relay does on a theme change: paint through onPageBackground, then re-send set_config.
        val day = 0xFFFFFFFF.toInt()
        engine.applyBackground("w1", day)
        host.evaluate("bibleView.emit('set_config', {})", null)
        assertEquals(listOf(night, day), fake.pane("w1").backgrounds)
        assertEquals(listOf("bibleView.emit('set_config', {})"), fake.pane("w1").evaluated)
        engine.applyBackground("unknown", day) // ignored
    }

    @Test
    fun jsPostedBeforeThePaneExistsRunsOnceItDoes() {
        val host = engine.jsHostFor("w1")
        assertFalse(host.isAttached)
        host.evaluate("early()", null)
        host.post { fake.panes.firstOrNull()?.evaluated?.add("posted") }
        // Queued through invokeLater when off the event thread; drain the event queue.
        javax.swing.SwingUtilities.invokeAndWait {}
        attach("w1")
        assertTrue(host.isAttached)
        assertEquals(listOf("early()", "posted"), fake.pane("w1").evaluated)
    }

    @Test
    fun activeLanguagesReachThePageOnEveryLoad() {
        engine.setActiveLanguages { """["fi","en"]""" }
        assertEquals("""["fi","en"]""", fake.languagesSource!!.invoke())
        val host = engine.jsHostFor("w1")
        attach("w1")
        // The hoisted assembly evaluates this before each document load; the shim answers it live.
        host.evaluate(activeLanguagesScript("""["fi","sv"]"""), null)
        assertEquals("window.__activeLanguages__ = '[\"fi\",\"sv\"]';", fake.pane("w1").evaluated.single())
        val shim = androidBridgeShim("p", """["en"]""")
        assertTrue("window.__activeLanguages__" in shim && "[\"en\"]" in shim, "live global first, creation-time list as fallback: $shim")
        assertTrue(shim.contains("typeof window.__activeLanguages__ === 'string'"))
    }

    @Test
    fun crashedPaneIsRecreatedAndReloaded() {
        attach("w1")
        engine.applyBackground("w1", 0xFF000000.toInt())
        val crashed = fake.pane("w1")
        crashed.crash()
        assertTrue(crashed.disposed)
        assertEquals(2, fake.panes.size)
        val fresh = fake.live("w1")
        assertNotSame(crashed, fresh)
        assertEquals(crashed.url, fresh.url, "the same page is loaded again")
        assertSame(fresh, engine.paneFor("w1"))
        assertEquals(listOf(0xFF000000.toInt()), fresh.backgrounds)
        assertEquals(listOf("w1", "w1"), attached, "the channel is flushed for the new pane")
        // The new pane carries the bridge: its ready message reaches the bridge and is logged again.
        fresh.onMessage(readyMessage)
        assertEquals(listOf("ready"), ready)
        crashed.crash() // a stale notification of the disposed pane changes nothing
        assertEquals(2, fake.panes.size)
    }

    @Test
    fun readyLogLineIsWrittenOncePerPane() {
        attach("w1")
        fake.pane("w1").onMessage(readyMessage)
        fake.pane("w1").onMessage(readyMessage)
        assertEquals(listOf("[desktop] reading ready w1"), logs.filter { it.startsWith("[desktop]") })
        assertEquals(listOf("ready", "ready"), ready)
    }

    @Test
    fun linkNavigationsOfThePageReachTheWindowsLinkHandler() {
        // BibleView-JS opens every link (cross-reference, footnote, Strong's, web) with window.location.assign; the
        // engine cancels the navigation and reports it. Without this routing a link click did nothing (2026-11-03).
        val opened = mutableListOf<String>()
        engine.jsHostFor("w1")
        engine.attach("w1", false, bridge, respondNull = {}, onAttached = {}, openLink = { url -> opened += "w1:$url"; true })
        engine.jsHostFor("w2")
        engine.attach("w2", false, bridge, respondNull = {}, onAttached = {}, openLink = { url -> opened += "w2:$url"; url.startsWith("osis") })
        fake.pane("w1").navigate("osis://?osis=John.3.16&v11n=KJV")
        fake.pane("w2").navigate("ab-w://?strong=G2316")
        assertEquals(listOf("w1:osis://?osis=John.3.16&v11n=KJV", "w2:ab-w://?strong=G2316"), opened)
        assertTrue(logs.any { "unhandled link ab-w://?strong=G2316" in it }, logs.toString())

        // A recreated pane (renderer crash) keeps routing its links.
        fake.pane("w1").crash()
        fake.live("w1").navigate("multi://?osis=Gen.1.1&osis=Gen.1.2")
        assertEquals("w1:multi://?osis=Gen.1.1&osis=Gen.1.2", opened.last())

        // A handler that throws is logged, not propagated into the engine's callback thread.
        engine.jsHostFor("w3")
        engine.attach("w3", false, bridge, respondNull = {}, onAttached = {}, openLink = { error("boom") })
        fake.pane("w3").navigate("osis://?osis=Gen.1.1")
        assertTrue(logs.any { "boom" in it }, logs.toString())

        // After release the old pane's late navigation goes nowhere.
        val released = fake.pane("w2")
        engine.release("w2")
        released.navigate("osis://?osis=Rev.1.1")
        assertFalse(opened.any { "Rev.1.1" in it })
    }

    @Test
    fun aFailingPaneCreationParksTheWindow() {
        val failing = object : net.bible.sharedui.desktop.webengine.DesktopWebEngine by fake {
            override fun createPane(id: String, url: String, documentStartScripts: List<String>, onMessage: (String) -> Unit) =
                error("no natives")
        }
        val e = DesktopReadingPaneEngine(failing, { logs += it })
        e.attach("w1", false, bridge, {}, {})
        assertTrue(e.hasFailed("w1"))
        assertEquals(null, e.paneFor("w1"))
        assertTrue(logs.any { "no natives" in it }, logs.toString())
    }

    @Test
    fun displayModeSignalFiresOnNightModeStoreChange() {
        val settings = DesktopDeviceSettings(Files.createTempDirectory("night").resolve("prefs.properties"))
        val signals = DesktopDisplayModeSignals(net.bible.sharedui.desktop.assembly.DesktopNightModeAdapter(net.bible.sharedlogic.platform.desktop.misc.DesktopNightModeState(settings)), runOnMain = { it() })
        var fired = 0
        val stop = signals.observe { fired++ }
        try {
            settings.setString("night_mode_pref3", "manual")
            assertEquals(1, fired)
            settings.setString("night_mode_pref3", "manual") // same value
            settings.setString("unrelated", "x")
            assertEquals(1, fired)
            settings.setBoolean("night_mode_pref", true)
            assertEquals(2, fired)
        } finally {
            stop()
        }
        settings.setBoolean("night_mode_pref", false)
        assertEquals(2, fired, "stopped observers hear nothing")
    }

    @Test
    fun rendererDeathCallsTheOwnerOnceAndIgnoresStalePanes() {
        val gone = mutableListOf<String>()
        val e = DesktopReadingPaneEngine(fake, { logs += it }, lang = { "en" }, onRendererGone = { gone += it })
        e.attach("w1", false, bridge, {}, {})
        val first = fake.pane("w1")
        first.crash()
        assertEquals(listOf("w1"), gone)
        assertTrue(first.disposed)
        assertEquals(null, e.paneFor("w1"), "the owner decides when a new pane is attached")
        assertEquals(1, fake.panes.size, "the engine does not recreate on its own")
        first.crash() // the dead pane again
        assertEquals(listOf("w1"), gone)
    }

    @Test
    fun ownerRecoveryReleasesAndAttachesAFreshPane() {
        lateinit var e: DesktopReadingPaneEngine
        val recovery = DesktopReadingRecovery(
            release = { e.release(it) },
            isOpen = { true },
            assemble = { e.jsHostFor(it) },
            reload = { e.attach(it, false, bridge, {}, { attached += "re:$it" }) },
        )
        e = DesktopReadingPaneEngine(fake, { logs += it }, onRendererGone = recovery)
        e.attach("w1", false, bridge, {}, {})
        fake.pane("w1").crash()
        val fresh = fake.live("w1")
        assertSame(fresh, e.paneFor("w1"))
        assertEquals(listOf("re:w1"), attached)
    }

    @Test
    fun recoveryOfAClosedWindowOnlyReleases() {
        val calls = mutableListOf<String>()
        DesktopReadingRecovery({ calls += "release" }, { false }, { calls += "assemble" }, { calls += "reload" })("w1")
        assertEquals(listOf("release"), calls)
        calls.clear()
        DesktopReadingRecovery({ calls += "release" }, { true }, { calls += "assemble" }, { calls += "reload" })("w1")
        assertEquals(listOf("release", "assemble", "reload"), calls)
    }

    @Test
    fun aCrashLoopParksTheWindow() {
        var gone = 0
        lateinit var e: DesktopReadingPaneEngine
        e = DesktopReadingPaneEngine(fake, { logs += it }, onRendererGone = {
            gone++
            e.release(it)
            e.attach(it, false, bridge, {}, {})
        })
        e.attach("w1", false, bridge, {}, {})
        repeat(DesktopReadingPaneEngine.MAX_RENDERER_DEATHS + 1) { if (!e.hasFailed("w1")) fake.live("w1").crash() }
        assertEquals(DesktopReadingPaneEngine.MAX_RENDERER_DEATHS, gone)
        assertTrue(e.hasFailed("w1"))
        assertEquals(null, e.paneFor("w1"))
        assertTrue(logs.any { "giving up" in it })
    }

    @Test
    fun readingInputAddsScriptsConsumesMessagesAndHearsEveryPane() {
        val events = mutableListOf<String>()
        val input = object : DesktopReadingInput {
            override fun documentStartScripts(windowId: String) = listOf("selection($windowId)")
            override fun handleMessage(windowId: String, text: String) = (text == "selection").also { if (it) events += "consumed" }
            override fun onPaneCreated(windowId: String, pane: net.bible.sharedui.desktop.webengine.DesktopWebPane) { events += "created:$windowId" }
            override fun onPaneDisposed(windowId: String, pane: net.bible.sharedui.desktop.webengine.DesktopWebPane) { events += "disposed:$windowId" }
        }
        engine.jsHostFor("w1")
        engine.attach("w1", false, bridge, {}, {}, input)
        val first = fake.pane("w1")
        assertEquals(listOf("selection(w1)"), first.scripts)
        first.onMessage("selection")
        first.onMessage(readyMessage)
        assertEquals(listOf("ready"), ready, "only the unconsumed message reaches the bridge")
        first.crash() // no owner: the engine recreates the pane with the same input
        assertEquals(listOf("selection(w1)"), fake.live("w1").scripts)
        engine.release("w1")
        assertEquals(listOf("created:w1", "consumed", "disposed:w1", "created:w1", "disposed:w1"), events)
    }

    @Test
    fun aThrowingReadingInputDoesNotBreakThePane() {
        val input = object : DesktopReadingInput {
            override fun onPaneCreated(windowId: String, pane: net.bible.sharedui.desktop.webengine.DesktopWebPane) = error("hook")
            override fun onPaneDisposed(windowId: String, pane: net.bible.sharedui.desktop.webengine.DesktopWebPane) = error("hook")
        }
        engine.jsHostFor("w1")
        engine.attach("w1", false, bridge, {}, { attached += "w1" }, input)
        assertEquals(listOf("w1"), attached)
        assertFalse(engine.hasFailed("w1"))
        engine.release("w1")
        assertTrue(fake.pane("w1").disposed)
    }

    @Test
    fun surfaceSharesAndCopiesThroughTheKoinPorts() {
        val calls = mutableListOf<String>()
        var canShare = false
        val app = org.koin.dsl.koinApplication {
            modules(org.koin.dsl.module {
                single<net.bible.sharedui.app.ports.TextShare> {
                    object : net.bible.sharedui.app.ports.TextShare {
                        override fun shareText(text: String, chooserTitle: String) { calls += "share:$text" }
                    }
                }
                single<net.bible.sharedui.app.ports.ClipboardText> {
                    object : net.bible.sharedui.app.ports.ClipboardText {
                        override fun read(): String? = null
                        override fun write(label: String, text: String) { calls += "copy:$text" }
                    }
                }
                single<net.bible.sharedui.desktop.assembly.DesktopFileShare> {
                    object : net.bible.sharedui.desktop.assembly.DesktopFileShare {
                        override val canShare: Boolean get() = canShare
                        override fun shareFile(path: String) { calls += "file:" + java.nio.file.Path.of(path).fileName }
                    }
                }
            })
        }
        try {
            val e = DesktopReadingPaneEngine(fake, { logs += it }, koin = { app.koin })
            val links = object : net.bible.sharedui.app.ports.ExternalLinks {
                override val askBeforeOpening: Boolean get() = false
                override fun open(url: String) = Unit
            }
            val surface = e.surfaceFor(fake.createPane("w1", "u", emptyList()) {}, links)
            surface.copyText(null, "a")
            surface.shareText("b", null)
            surface.shareHtml("<p/>", "t")
            assertEquals(listOf("copy:a", "share:b"), calls, "no file share while the port says it cannot share")
            canShare = true
            surface.shareHtml("<p/>", "t")
            assertEquals(listOf("copy:a", "share:b", "file:t.html"), calls)
        } finally {
            app.close()
        }
    }

    private val saved = DesktopReadingPaneEngine.EDITORS_SAVED
    private fun askedToSave(id: String) = DesktopReadingPaneEngine.SAVE_EDITORS_JS in fake.pane(id).evaluated

    @Test
    fun openEditorsAreSavedWhenEveryReadyPageHasAnswered() {
        attach("w1"); attach("w2"); attach("loading")
        fake.pane("w1").onMessage(readyMessage)
        fake.pane("w2").onMessage(readyMessage)
        var done = 0
        engine.saveOpenEditors { done++ }
        assertTrue(askedToSave("w1") && askedToSave("w2"))
        assertTrue("new Event('pagehide')" in DesktopReadingPaneEngine.SAVE_EDITORS_JS, "what note-save.ts listens to")
        assertFalse(askedToSave("loading"), "a page without its script has no editor and would never answer")
        fake.pane("w1").onMessage(saved)
        fake.pane("w1").onMessage(saved)
        assertEquals(0, done, "one page answers for itself only")
        fake.pane("w2").onMessage(saved)
        assertEquals(1, done)
    }

    @Test
    fun savingOpenEditorsWithoutAPageEndsAtOnce() {
        attach("loading")
        var done = 0
        engine.saveOpenEditors { done++ }
        assertEquals(1, done)
    }

    @Test
    fun aPageThatIsGoneIsNotWaitedFor() {
        attach("w1")
        fake.pane("w1").onMessage(readyMessage)
        var done = 0
        engine.saveOpenEditors { done++ }
        assertEquals(0, done)
        fake.pane("w1").crash()
        assertEquals(1, done)
    }

    /** What the page sends when it is asked to save (#4417): the text of its open editor, then the answer. */
    private fun answerWithNote(pane: net.bible.sharedui.desktop.webengine.FakePane, note: String) {
        if (!pane.disposed) pane.onMessage("""{"method":"saveBookmarkNote","args":["b1","$note",null,null]}""")
        if (!pane.disposed) pane.onMessage(saved)
    }

    private val notes = mutableListOf<String>()
    private fun noteBridge(name: String) = object : UnimplementedBibleBridge({}, {}) {
        override fun saveBookmarkNote(bookmarkId: String, note: String?, madeFrom: String?, contentType: String?) { notes += "$name:$bookmarkId:$note" }
    }

    private fun attachReady(id: String, e: DesktopReadingPaneEngine = engine, input: DesktopReadingInput = DesktopReadingInput.None): net.bible.sharedui.desktop.webengine.FakePane {
        e.attach(id, false, noteBridge(id), {}, {}, input)
        return fake.live(id).also { it.onMessage(readyMessage) }
    }

    @Test
    fun aReleasedPageSavesItsOpenEditorsBeforeItIsDisposed() {
        val pane = attachReady("w1")
        engine.release("w1")
        assertEquals(null, engine.paneFor("w1"), "the window goes from the screen at once")
        assertTrue(DesktopReadingPaneEngine.SAVE_EDITORS_JS in pane.evaluated)
        answerWithNote(pane, "last")
        assertEquals(listOf("w1:b1:last"), notes)
        assertTrue(pane.disposed)
    }

    /** The database was replaced (#4423): a text typed into the old one must not reach the new one. */
    @Test
    fun aReleaseWithoutSavingEndsTheWaitOfEarlierPagesToo() {
        val leaving = attachReady("w1")
        val shown = attachReady("w2")
        engine.release("w1")
        assertFalse(leaving.disposed)
        engine.release("w2", save = false)
        assertTrue(leaving.disposed)
        assertTrue(shown.disposed)
        assertFalse(DesktopReadingPaneEngine.SAVE_EDITORS_JS in shown.evaluated)
    }

    @Test
    fun aReleasedPageThatNeverAnswersIsDisposedAfterTheTimeout() {
        val e = DesktopReadingPaneEngine(fake, { logs += it }, lang = { "fi" }, releaseTimeoutMs = 200)
        val pane = attachReady("w1", e)
        val start = System.nanoTime()
        javax.swing.SwingUtilities.invokeAndWait { e.release("w1") }
        assertFalse(pane.disposed)
        while (!pane.disposed && System.nanoTime() - start < 10_000_000_000) Thread.sleep(5)
        assertTrue(pane.disposed)
        assertTrue(System.nanoTime() - start >= 150_000_000, "it had its time")
    }

    @Test
    fun aReleasedPageWithoutAnEditorScriptOrWithADeadRendererIsDisposedAtOnce() {
        attach("loading")
        engine.release("loading")
        assertTrue(fake.pane("loading").disposed)
        val gone = mutableListOf<String>()
        val e = DesktopReadingPaneEngine(fake, { logs += it }, lang = { "fi" }, onRendererGone = { gone += it })
        val pane = attachReady("w1", e)
        e.release("w1")
        pane.crash()
        assertTrue(pane.disposed)
        assertEquals(emptyList(), gone, "a closed window is not recovered")
        assertEquals(1, fake.panes.count { it.id == "w1" })
    }

    @Test
    fun aWindowReopenedMeanwhileGetsItsOwnPageAndTheOldOneStillSaves() {
        val inputEvents = mutableListOf<String>()
        val input = object : DesktopReadingInput {
            override fun handleMessage(windowId: String, text: String) = (text == "gesture").also { if (it) inputEvents += "gesture" }
            override fun onPaneDisposed(windowId: String, pane: net.bible.sharedui.desktop.webengine.DesktopWebPane) { inputEvents += "disposed" }
        }
        val old = attachReady("w1", input = input)
        engine.release("w1")
        assertEquals(listOf("disposed"), inputEvents, "the reading input forgets the window at once")
        engine.attach("w1", false, noteBridge("reopened"), {}, {}, input)
        val new = engine.paneFor("w1") as net.bible.sharedui.desktop.webengine.FakePane
        assertNotSame(old, new)
        old.onMessage("gesture")
        old.navigate("osis://Gen.1.1")
        answerWithNote(old, "last")
        assertEquals(listOf("w1:b1:last"), notes)
        assertEquals(listOf("disposed"), inputEvents, "the old page does not act on the new window, nor is it told twice")
        assertTrue(old.disposed)
        assertFalse(new.disposed)
        assertSame(new, engine.paneFor("w1"))
    }

    @Test
    fun closingTheAppWaitsForAPageThatIsStillSaving() {
        val pane = attachReady("w1")
        engine.release("w1")
        var done = 0
        engine.saveOpenEditors { done++ }
        assertEquals(0, done)
        answerWithNote(pane, "last")
        assertEquals(1, done)
        assertEquals(listOf("w1:b1:last"), notes)
        engine.saveOpenEditors { done++ }
        assertEquals(2, done, "a disposed page is not asked again")
    }

    @Test
    fun aWindowClosedWhileTheAppIsSavingAnswersBothInOrder() {
        val pane = attachReady("w1")
        var done = 0
        engine.saveOpenEditors { done++ }
        engine.release("w1")
        answerWithNote(pane, "one")
        assertEquals(1, done)
        assertFalse(pane.disposed, "its answer to the release is still to come")
        answerWithNote(pane, "two")
        assertTrue(pane.disposed)
        assertEquals(listOf("w1:b1:one", "w1:b1:two"), notes)
        assertEquals(1, done)
    }
}
