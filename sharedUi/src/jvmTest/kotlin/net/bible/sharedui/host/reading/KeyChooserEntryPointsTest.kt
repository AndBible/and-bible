/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 * AndBible is free software under the GNU General Public License, version 3 or later.
 */
package net.bible.sharedui.host.reading

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.bible.android.control.page.KeyChooserLauncher
import net.bible.android.control.page.window.WindowControl
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.DatabaseHost
import net.bible.service.startup.ReadingAppInit
import net.bible.sharedcore.nav.NavRoutes
import net.bible.sharedcore.platform.desktop.DesktopPaths
import net.bible.sharedcore.nav.KeyChooserResult
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookKey
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookManager
import net.bible.service.sword.knowledgegraph.isKnowledgeGraph
import net.bible.sharedlogic.knowledgegraph.KgKey
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordGenBook
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.book.sword.SwordBookDriver
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBackend
import net.bible.sharedcore.reading.KeyChooserKind
import net.bible.sharedcore.reading.ReadingQuickSheet
import net.bible.sharedlogic.fixtures.StartupFixture
import net.bible.sharedlogic.platform.NightModeState
import net.bible.sharedui.assembly.HostStartup
import net.bible.sharedui.assembly.StartupPhase
import net.bible.sharedui.desktop.assembly.DesktopAppStartup
import net.bible.sharedui.desktop.assembly.DesktopReadingHostPlatform
import net.bible.sharedui.desktop.assembly.DesktopWindowHandle
import net.bible.sharedui.desktop.webengine.FakeWebEngine
import net.bible.sharedui.desktop.webengine.kcef.SwingMainDispatcher
import net.bible.sharedui.desktop.webview.DesktopReadingPaneEngine
import net.bible.sharedui.host.app.HostNavShell
import net.bible.sharedui.host.app.HostNavigator
import net.bible.sharedui.host.app.HostReadingReady
import net.bible.sharedui.host.app.HostRootLinks
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.theme.AbTheme
import org.crosswire.common.util.PropertyMap
import org.koin.mp.KoinPlatform
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * #4169: every Bible/commentary key-chooser entry point opens the compact passage quick sheet, the same one a title tap
 * opens, never a separate full-screen route. Runs the real desktop reading host: the page's Ctrl+B (desktop Ctrl+L, iOS
 * Cmd+B), the `KeyChooserLauncher` port `CurrentPageManager` uses after a document switch, and a chooser asked for by a
 * window that is not the active one (the sheet answers the active window, so that window is activated first).
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class KeyChooserEntryPointsTest {
    private object WindowHandle : DesktopWindowHandle {
        override val sizeDp = androidx.compose.ui.unit.IntSize(1200, 800)
        override val density = 1f
        override fun toFront() = Unit
    }

    private object Day : NightModeState {
        override val nightMode = false
    }

    private val routes = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val navigator = object : HostNavigator {
        override fun navigate(route: String) { routes += route }
        override fun popBackStack() = false
        override fun popBackStackTo(route: String, inclusive: Boolean) = false
    }

    private lateinit var root: Path
    private var previousHost: DatabaseHost? = null

    @BeforeTest fun setUp() {
        assertNull(KoinPlatform.getKoinOrNull(), "a Koin context leaked into this test")
        Dispatchers.setMain(SwingMainDispatcher)
        previousHost = runCatching { DatabaseContainer.host }.getOrNull()
        root = net.bible.sharedui.guardedTestRoot("key-chooser-entry-points")
    }

    @AfterTest fun tearDown() {
        try {
            HostRootLinks.reset()
            runBlocking { withContext(Dispatchers.Main) { HostReadingWindows.resetForTest() } }
            kotlinx.coroutines.runBlocking { HostReadingReady.resetForTest() }
            ReadingAppInit.resetForTest()
            DesktopAppStartup.resetForTest()
            net.bible.sharedui.requireNoSqliteViolations()
        } finally {
            previousHost?.let { DatabaseContainer.installHost(it) }
            root.toFile().deleteRecursively()
            Dispatchers.resetMain()
        }
    }

    private fun withHost(body: suspend (host: HostReadingHost, control: WindowControl) -> Unit) = runBlocking {
        val paths = DesktopPaths(
            { name -> when (name) {
                "XDG_DATA_HOME" -> root.resolve("data").toString()
                "XDG_CONFIG_HOME" -> root.resolve("config").toString()
                "XDG_CACHE_HOME" -> root.resolve("cache").toString()
                else -> null
            } }, "Linux", root.resolve("home"),
        )
        StartupFixture.files.forEach { (name, bytes) ->
            val target = paths.sword.resolve(name)
            Files.createDirectories(target.parent)
            Files.write(target, bytes)
        }
        assertEquals(StartupPhase.Ready, DesktopAppStartup.ensureStarted(paths, WindowHandle, "en", repositories = { PropertyMap() }, notifierSource = net.bible.sharedui.desktop.assembly.DesktopNotifierSource(net.bible.sharedcore.platform.desktop.dbus.DesktopDbus().supportedOs) { net.bible.sharedcore.platform.desktop.dbus.NoOpNativeNotifier }))
        HostReadingReady.ensure(HostStartup.stringTable)
        val koin = KoinPlatform.getKoin()
        val scope = HostReadingReady.scope
        val control = koin.get<WindowControl>()
        withContext(Dispatchers.Main) {
            val host = HostReadingHost(scope, HostNavShell(scope, navigator), koin, DesktopReadingHostPlatform(WindowHandle), Day)
            try {
                val book = checkNotNull(org.crosswire.jsword.book.Books.installed().getBook("K4RawText"))
                control.activeWindow.pageManager.setCurrentDocumentAndKey(book, book.getKey("John 3:16"))
                routes.clear()
                body(host, control)
            } finally {
                host.hostState.closeQuickSheet()
                host.dispose()
            }
        }
    }

    /** Waits until the chooser opened: a quick sheet, or a navigated route (the full-screen chooser). */
    private suspend fun awaitSheet(host: HostReadingHost): ReadingQuickSheet? = withTimeout(10_000) {
        while (host.hostState.quickSheet.value == null && routes.isEmpty()) delay(10)
        host.hostState.quickSheet.value
    }

    private fun assertGridSheet(host: HostReadingHost, sheet: ReadingQuickSheet?) {
        assertEquals(emptyList(), routes.toList(), "no full-screen chooser is navigated to")
        assertEquals(KeyChooserKind.Grid, (sheet as? ReadingQuickSheet.KeyChooser)?.kind, "the passage quick sheet: $sheet")
    }

    private fun pressCtrlKeyB(host: HostReadingHost, control: WindowControl) {
        val engine = DesktopReadingPaneEngine(FakeWebEngine(), {}, koin = { KoinPlatform.getKoin() })
        HostReadingWindows.bind(host, HostReadingReady.scope, KoinPlatform.getKoin(), Day, engine)
        val id = control.activeWindow.id.toString()
        val session = HostReadingWindows.sessionFor(id)
        engine.attach(id, false, HostReadingWindows.bridgeFor(id), {}, { session.jsChannel.flush() })
        session.jsChannel.markClientReady()
        HostReadingWindows.bridgeFor(id).onKeyDown("CtrlKeyB")
    }

    @Test fun pageCtrlKeyBOpensThePassageSheet() = withHost { host, control ->
        pressCtrlKeyB(host, control)
        assertGridSheet(host, awaitSheet(host))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun pageCtrlKeyBRendersTheFullScreenChooserWhenTheOptionIsOn() = withHost { host, control ->
        val settings = KoinPlatform.getKoin().get<net.bible.sharedcore.platform.AppSettings>()
        val previous = settings.getBoolean("book_grid_full_screen", false)
        settings.setBoolean("book_grid_full_screen", true)
        try {
            pressCtrlKeyB(host, control)
            assertGridSheet(host, awaitSheet(host))
            // Drive the test scene off the host's Swing EDT.
            withContext(Dispatchers.Default) {
                runDesktopComposeUiTest(width = 360, height = 640) {
                    setContent {
                        CompositionLocalProvider(LocalStrings provides net.bible.sharedui.strings.iosStrings("en")) {
                            AbTheme(darkTheme = false, disableAnimations = true) {
                                host.hostState.quickSheet.value?.let { host.slots.QuickSheet(it) }
                            }
                        }
                    }
                    onNodeWithTag("gridKeyChooserFullScreen").assertIsDisplayed()
                }
            }
        } finally {
            settings.setBoolean("book_grid_full_screen", previous)
        }
    }

    @Test fun keyChooserLauncherOpensThePassageSheet() = withHost { host, control ->
        HostRootLinks.attachReading(host.navigator, { _, _ -> false })
        val started = KoinPlatform.getKoin().get<KeyChooserLauncher>().startKeyChooser(control.activeWindow.pageManager.currentPage)
        assertEquals(true, started)
        assertGridSheet(host, awaitSheet(host))
    }

    @Test fun aChooserForAnInactiveWindowActivatesItAndOpensThePassageSheet() = withHost { host, control ->
        val asking = control.activeWindow
        val other = control.addNewWindow(asking)
        control.activeWindow = other
        assertSame(other, control.activeWindow)
        host.navigator.startKeyChooser(asking.pageManager.currentPage)
        assertGridSheet(host, awaitSheet(host))
        assertSame(asking, control.activeWindow, "the sheet answers the active window, so the asking window is activated")
    }

    private val graphBook get() = KnowledgeGraphBookManager.book
    private val alef = KnowledgeGraphBookKey(KgKey.Entity("person:alef"))

    private fun showGraphPage(control: WindowControl) {
        control.activeWindow.pageManager.setCurrentDocumentAndKey(graphBook, KnowledgeGraphBookKey(KgKey.Start))
        routes.clear()
    }

    private suspend fun awaitRoutes(host: HostReadingHost) {
        awaitSheet(host)
        assertEquals(listOf(NavRoutes.KNOWLEDGE_GRAPH_CHOOSER), routes.toList())
        assertNull(host.hostState.quickSheet.value)
    }

    @Test fun aTitleTapOnAKnowledgeGraphPageNavigatesToItsChooser() = withHost { host, control ->
        showGraphPage(control)
        host.toolbarHost.startKeyChooser()
        awaitRoutes(host)
    }

    @Test fun keyChooserLauncherNavigatesToTheKnowledgeGraphChooser() = withHost { host, control ->
        HostRootLinks.attachReading(host.navigator, { _, _ -> false })
        showGraphPage(control)
        KoinPlatform.getKoin().get<KeyChooserLauncher>().startKeyChooser(control.activeWindow.pageManager.currentPage)
        awaitRoutes(host)
    }

    /** The module can be removed while its chooser is open: the answer then names a book that is not installed. */
    @Test fun aKnowledgeGraphAnswerOpensItsPageWithAndWithoutTheBook() = withHost { _, control ->
        val pageManager = control.activeWindow.pageManager
        val target = hostChooserTarget(KoinPlatform.getKoin(), HostStartup.stringTable, pageManager, HostReadingReady.scope)
        val bible = checkNotNull(pageManager.currentPage.currentDocument)
        fun answer() {
            pageManager.setCurrentDocument(bible)
            target.applyKey(KeyChooserResult(key = alef.getOsisRef(), book = KnowledgeGraphBookManager.INITIALS))
            assertEquals(KnowledgeGraphBookManager.INITIALS, pageManager.currentPage.currentDocument?.initials)
            assertEquals(true, pageManager.currentPage.currentDocument?.isKnowledgeGraph)
            assertEquals(alef, pageManager.currentPage.key)
        }
        Books.installed().addBook(graphBook)
        try {
            answer()
        } finally {
            Books.installed().removeBook(graphBook)
        }
        answer()
    }

    @Test fun aKnowledgeGraphAnswerNeverOpensAnotherModuleWithItsInitials() = withHost { _, control ->
        val pageManager = control.activeWindow.pageManager
        val target = hostChooserTarget(KoinPlatform.getKoin(), HostStartup.stringTable, pageManager, HostReadingReady.scope)
        val metadata = SwordBookMetaData(
            ("[${KnowledgeGraphBookManager.INITIALS}]\nDescription=Other\nCategory=Generic Books\nLang=en\nVersion=1.0\n" +
                "Encoding=UTF-8\nSourceType=OSIS\nModDrv=RawGenBook").encodeToByteArray(),
            KnowledgeGraphBookManager.INITIALS,
        ).also { it.setDriver(SwordBookDriver.instance()) }
        val other = SwordGenBook(metadata, KnowledgeGraphBackend(metadata))
        Books.installed().addBook(other)
        try {
            target.applyKey(KeyChooserResult(key = alef.getOsisRef(), book = KnowledgeGraphBookManager.INITIALS))
            assertSame<Any?>(graphBook, pageManager.currentPage.currentDocument)
            assertEquals(alef, pageManager.currentPage.key)
        } finally {
            Books.installed().removeBook(other)
        }
    }

    @Test fun dictionaryKeepsItsFullScreenChooser() = withHost { host, control ->
        host.navigator.startKeyChooser(control.activeWindow.pageManager.currentDictionary)
        withTimeout(10_000) { while (routes.isEmpty()) delay(10) }
        assertEquals(listOf(NavRoutes.CHOOSE_DICTIONARY_WORD), routes.toList())
        assertNull(host.hostState.quickSheet.value)
    }
}
