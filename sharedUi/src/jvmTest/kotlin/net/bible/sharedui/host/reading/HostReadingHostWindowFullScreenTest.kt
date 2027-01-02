/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 * AndBible is free software under the GNU General Public License, version 3 or later.
 */
package net.bible.sharedui.host.reading

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import net.bible.android.control.page.window.WindowControl
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.DatabaseHost
import net.bible.service.startup.ReadingAppInit
import net.bible.sharedcore.platform.desktop.DesktopPaths
import net.bible.sharedlogic.fixtures.StartupFixture
import net.bible.sharedlogic.platform.NightModeState
import net.bible.sharedui.assembly.HostStartup
import net.bible.sharedui.assembly.StartupPhase
import net.bible.sharedui.desktop.assembly.DesktopAppStartup
import net.bible.sharedui.desktop.assembly.DesktopReadingHostPlatform
import net.bible.sharedui.desktop.assembly.DesktopWindowHandle
import net.bible.sharedui.desktop.webengine.kcef.SwingMainDispatcher
import net.bible.sharedui.host.app.HostNavShell
import net.bible.sharedui.host.app.HostNavigator
import net.bible.sharedui.host.app.HostReadingReady
import net.bible.sharedui.host.app.HostRootLinks
import org.crosswire.common.util.PropertyMap
import org.koin.mp.KoinPlatform
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

import net.bible.sharedcore.platform.AppSettings
import kotlin.test.assertTrue
/**
 * #4287: the host puts the OS window into full screen through [ReadingHostPlatform.setWindowFullScreen] whenever the
 * reading full screen changes (also when the host is disposed in full screen), except for the "Auto fullscreen" entry made
 * by scrolling, which must not resize the window under the cursor.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HostReadingHostWindowFullScreenTest {
    private object WindowHandle : DesktopWindowHandle {
        override val sizeDp = androidx.compose.ui.unit.IntSize(1200, 800)
        override val density = 1f
        override fun toFront() = Unit
    }

    private object Day : NightModeState {
        override val nightMode = false
    }

    private val navigator = object : HostNavigator {
        override fun navigate(route: String) = Unit
        override fun popBackStack() = false
        override fun popBackStackTo(route: String, inclusive: Boolean) = false
    }

    private val windowCalls = java.util.Collections.synchronizedList(mutableListOf<Boolean>())

    private inner class RecordingPlatform(delegate: ReadingHostPlatform) : ReadingHostPlatform by delegate {
        override fun setWindowFullScreen(on: Boolean) { windowCalls += on }
    }

    private lateinit var root: Path
    private var previousHost: DatabaseHost? = null

    @BeforeTest fun setUp() {
        assertNull(KoinPlatform.getKoinOrNull(), "a Koin context leaked into this test")
        Dispatchers.setMain(SwingMainDispatcher)
        previousHost = runCatching { DatabaseContainer.host }.getOrNull()
        root = net.bible.sharedui.guardedTestRoot("host-window-fullscreen")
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

    private fun withHost(body: (host: HostReadingHost) -> Unit) = runBlocking {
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
        withContext(Dispatchers.Main) {
            val platform = RecordingPlatform(DesktopReadingHostPlatform(WindowHandle))
            val host = HostReadingHost(scope, HostNavShell(scope, navigator), koin, platform, Day)
            try {
                body(host)
            } finally {
                host.dispose()
            }
        }
    }

    @Test fun enteringAndLeavingFullScreenAsksThePlatformForTheWindowState() = withHost { host ->
        host.setFullScreen(true)
        host.setFullScreen(false)
        assertEquals(listOf(true, false), windowCalls.toList())
    }

    @Test fun disposingInFullScreenTakesTheWindowOutOfFullScreen() {
        withHost { host ->
            host.setFullScreen(true)
            windowCalls.clear()
            host.dispose()
        }
        assertEquals(false, windowCalls.first(), "dispose leaves the OS window's full screen: $windowCalls")
    }

    @Test fun autoFullScreenEnteredByScrollingDoesNotTouchTheWindowButAnExplicitRequestDoes() = withHost { host ->
        val settings = KoinPlatform.getKoin().get<AppSettings>()
        settings.setBoolean(HostReadingGestures.AUTO_FULLSCREEN_KEY, true)
        try {
            val gestures = host.gestures
            gestures.onScrollGestureBegan(0)
            var t = 0L
            while (!host.fullScreen.state.value && t < 2_000) { t += 20; gestures.onScroll(-30f, t) }
            assertTrue(host.fullScreen.state.value, "scrolling entered the reading full screen")
            assertEquals(listOf(false), windowCalls.toList(), "the scroll entry never asks for OS full screen")

            host.setFullScreen(true)
            assertEquals(listOf(false, true), windowCalls.toList(), "an explicit request applies the OS state")
        } finally {
            settings.setBoolean(HostReadingGestures.AUTO_FULLSCREEN_KEY, null)
        }
    }
}
