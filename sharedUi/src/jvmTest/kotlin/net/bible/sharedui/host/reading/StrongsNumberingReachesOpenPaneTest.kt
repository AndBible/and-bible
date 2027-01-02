package net.bible.sharedui.host.reading

import androidx.compose.ui.unit.IntSize
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import net.bible.android.control.page.window.Window
import net.bible.android.control.page.window.WindowControl
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.DatabaseHost
import net.bible.service.startup.ReadingAppInit
import net.bible.sharedcore.platform.desktop.DesktopPaths
import net.bible.sharedcore.platform.desktop.dbus.DesktopDbus
import net.bible.sharedcore.platform.desktop.dbus.NoOpNativeNotifier
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.search.MultiSearchResults
import net.bible.sharedcore.search.SearchBibleSection
import net.bible.sharedcore.search.SearchRequest
import net.bible.sharedcore.search.SearchResultsCache
import net.bible.sharedcore.search.SearchType
import net.bible.sharedcore.settings.AppSettingsService
import net.bible.sharedlogic.fixtures.StartupFixture
import net.bible.sharedlogic.platform.NightModeState
import net.bible.sharedui.app.ports.SettingsPlatform
import net.bible.sharedui.assembly.HostStartup
import net.bible.sharedui.assembly.StartupPhase
import net.bible.sharedui.desktop.assembly.DesktopAppStartup
import net.bible.sharedui.desktop.assembly.DesktopNotifierSource
import net.bible.sharedui.desktop.assembly.DesktopReadingHostPlatform
import net.bible.sharedui.desktop.assembly.DesktopWindowHandle
import net.bible.sharedui.desktop.webengine.FakeWebEngine
import net.bible.sharedui.desktop.webengine.kcef.SwingMainDispatcher
import net.bible.sharedui.desktop.webview.DesktopReadingPaneEngine
import net.bible.sharedui.host.app.HostNavShell
import net.bible.sharedui.host.app.HostNavigator
import net.bible.sharedui.host.app.HostReadingReady
import org.crosswire.common.util.PropertyMap
import org.koin.mp.KoinPlatform
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A change of the Greek Strong's numbering changes the text itself, so on iOS/desktop it must reload every open window,
 * unlike the other settings, which only re-send the config. Real desktop startup, two open panes, fake web engine.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class StrongsNumberingReachesOpenPaneTest {
    private object WindowHandle : DesktopWindowHandle {
        override val sizeDp = IntSize(1200, 800)
        override val density = 1f
        override fun toFront() = Unit
    }

    private object Navigator : HostNavigator {
        override fun navigate(route: String) = Unit
        override fun popBackStack() = false
        override fun popBackStackTo(route: String, inclusive: Boolean) = false
    }

    private object Day : NightModeState {
        override val nightMode = false
    }

    private lateinit var root: Path
    private var previousHost: DatabaseHost? = null

    @BeforeTest fun setUp() {
        assertNull(KoinPlatform.getKoinOrNull(), "a Koin context leaked into this test")
        Dispatchers.setMain(SwingMainDispatcher)
        previousHost = runCatching { DatabaseContainer.host }.getOrNull()
        root = net.bible.sharedui.guardedTestRoot("strongs-numbering-pane")
    }

    @AfterTest fun tearDown() {
        try {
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

    @Test fun onlyARealChangeReloadsTheWindowsAndItDoesSoOnce() = runBlocking {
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
        val notifier = DesktopNotifierSource(DesktopDbus().supportedOs) { NoOpNativeNotifier }
        assertEquals(StartupPhase.Ready, DesktopAppStartup.ensureStarted(paths, WindowHandle, "en", repositories = { PropertyMap() }, notifierSource = notifier))
        HostReadingReady.ensure(HostStartup.stringTable)
        val koin = KoinPlatform.getKoin()
        val scope = HostReadingReady.scope
        val control = koin.get<WindowControl>()
        val searchResults = koin.get<SearchResultsCache>()
        val request = SearchRequest("strong:g2258", SearchType.ANY_WORDS, SearchBibleSection.ALL, listOf("K4RawText"), "Genesis")
        val fake = FakeWebEngine()
        val engine = DesktopReadingPaneEngine(fake, {}, koin = { koin })

        withContext(SwingMainDispatcher) {
            val host = HostReadingHost(scope, HostNavShell(scope, Navigator), koin, DesktopReadingHostPlatform(WindowHandle), Day)
            try {
                HostReadingWindows.bind(host, scope, koin, Day, engine)
                val windows: List<Window> = control.activeWindow.let { listOf(it, control.addNewWindow(it)) }
                for (window in windows) {
                    val id = window.id.toString()
                    val session = HostReadingWindows.sessionFor(id)
                    engine.attach(id, false, HostReadingWindows.bridgeFor(id), {}, { session.jsChannel.flush() })
                    session.jsChannel.markClientReady()
                }

                /** Runs [write] and checks the number of [loads] of each window, the config sent, and the search results kept. */
                fun check(what: String, loads: Int, value: String?, write: () -> Unit) {
                    fake.panes.forEach { it.evaluated.clear() }
                    searchResults.put(request, MultiSearchResults(emptyList(), emptyList(), 0))
                    val before = windows.map { it.contentLoadGeneration }
                    write()
                    assertEquals(windows.map { loads.toLong() }, windows.mapIndexed { i, w -> w.contentLoadGeneration - before[i] }, "$what: loads")
                    assertEquals(loads == 0, searchResults.get(request) != null, "$what: search results kept")
                    if (value != null) for (pane in fake.panes) {
                        assertTrue(pane.evaluated.any { "set_config" in it && "strongsNumbering: \"$value\"" in it }, "$what: config of ${pane.id}: ${pane.evaluated}")
                    }
                }

                val settings = koin.get<AppSettingsService>()
                val platform = koin.get<SettingsPlatform>()
                check("default chosen again", 0, null) { settings.setString("strongs_greek_numbering", "AS_IN_BIBLE") }
                check("changed", 1, "BOTH") { settings.setString("strongs_greek_numbering", "BOTH") }
                check("same value", 0, null) { settings.setString("strongs_greek_numbering", "BOTH") }
                check("another setting", 0, "BOTH") { settings.setBool("eink_mode", true) }
                check("reset", 1, "AS_IN_BIBLE") { platform.resetAllSettings() }
                check("reset of the default", 0, null) { platform.resetAllSettings() }

                // Restoring a backup changes the stored value without the service, so nothing clears the search results.
                searchResults.put(request, MultiSearchResults(emptyList(), emptyList(), 0))
                koin.get<AppSettings>().setString("strongs_greek_numbering", "BOTH")
                assertNull(searchResults.get(request), "stored value changed: search results")
            } finally { host.dispose() }
        }
    }
}
