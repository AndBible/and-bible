package net.bible.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.window.WindowPosition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.log.configureDesktopLogFile
import net.bible.sharedcore.platform.desktop.AlreadyRunningException
import net.bible.sharedcore.platform.desktop.DesktopDeviceSettings
import net.bible.sharedcore.platform.desktop.DesktopPaths
import net.bible.sharedcore.platform.desktop.InstanceLock
import java.nio.file.Paths
import net.bible.sharedui.assembly.StartupPhase
import net.bible.sharedui.desktop.assembly.DESKTOP_DEVICE_SETTINGS_FILE
import net.bible.sharedui.desktop.assembly.DesktopAppHostPlatform
import net.bible.sharedui.desktop.assembly.DesktopAppStartup
import net.bible.sharedui.desktop.assembly.DesktopEditorsExitSave
import net.bible.sharedui.desktop.assembly.DesktopExitPersistence
import net.bible.sharedui.desktop.assembly.DesktopHostLifecycle
import net.bible.sharedui.desktop.assembly.DesktopStartupException
import net.bible.sharedui.desktop.assembly.DesktopUiLanguage
import net.bible.sharedui.desktop.assembly.DesktopWindowFullScreen
import net.bible.sharedui.desktop.assembly.WindowPlacementAccess
import net.bible.sharedui.desktop.assembly.desktopCrashGate
import net.bible.sharedui.desktop.files.DesktopEarlyIncomingFiles
import net.bible.sharedui.desktop.assembly.desktopRendererRecovery
import net.bible.sharedui.desktop.webengine.DesktopBibleWebViews
import net.bible.sharedui.desktop.webengine.DesktopWebPaneKeys
import net.bible.sharedui.desktop.webengine.kcef.KcefWebEngine
import net.bible.sharedui.desktop.webview.DesktopReadingInput
import net.bible.sharedui.desktop.webview.DesktopReadingPaneEngine
import net.bible.sharedui.host.reading.HostReadingWindows
import java.awt.Dimension
import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.nio.file.Files
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.system.exitProcess
import javax.swing.SwingUtilities

private const val TAG = "DesktopMain"
private const val STARTUP_SETTLE_TIMEOUT_MS = 10_000L
private const val EXIT_SETTLE_MS = 200L

/** Held for the whole process: the lock on `<data>/instance.lock` lasts as long as this reference (and the JVM). */
@Volatile private var instanceLock: AutoCloseable? = null

/** The cold start's own scope (Dispatchers.IO); an uncaught failure is logged, never fatal. */
private val startupScope = CoroutineScope(
    SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.e(TAG, "uncaught in startup scope", e) },
)

/** The `compose.layers.type` for the pane rendering mode: `WINDOW` when [windowed], else null (Compose's in-window default). */
internal fun composeLayersTypeFor(windowed: Boolean): String? = if (windowed) "WINDOW" else null

/**
 * Starts the desktop app: the real AndBible app by default, the D1 PoC when `andbible.poc.scenario` is set
 * ([PocLaunchOptions]). The CEF natives come from [CefNativesLocation]: `kcef.installDir` (set by
 * `./gradlew :desktopApp:run`, built by `:desktopApp:prepareKcefNatives`) or the packaged app's resources dir;
 * `kcef.args` optionally adds Chromium switches (space-separated). [args] (files to open, for example) reach the app
 * graph as `DesktopLaunchArgs` (read by D3b); the PoC ignores them.
 */
fun main(args: Array<String>) {
    // Developer self-test of the credential store (needs -Dandbible.selftest=true): before lock, windows, CEF.
    SecretsSelfTest.runFromMain(args)?.let { exitProcess(it) }
    // Windowed panes are heavyweight components, so Compose dialogs and popups need their own windows to show above them
    // (D1 verified it). Off-screen panes paint into a Compose canvas: popups stay in-window, correctly placed and without
    // black corners. The mode is the engine's own one-time resolution. Before any Compose window and before KCEF init.
    if (System.getProperty("andbible.poc.scenario") != null) {
        composeLayersTypeFor(KcefWebEngine.isWindowedRendering())?.let { System.setProperty("compose.layers.type", it) }
        runPoc()
    } else {
        val provider = defaultDesktopEngineProvider()
        if (provider is WindowsEngineProvider) System.setProperty("compose.interop.blending", "true")
        runDesktopApp(args, provider)
    }
}

fun runDesktopApp(args: Array<String>, provider: DesktopEngineProvider) {
    // init starts AWT on Windows; set all AWT/Java2D properties before this call (Linux sets its scale here).
    DesktopDisplayScale.init(integerOnly = provider.windowedRendering)
    desktopLayersType(provider)?.let { System.setProperty("compose.layers.type", it) }
    runApp(args.toList(), provider)
}

@Composable
internal fun DesktopEngineReadyGate(
    awaitReady: suspend () -> Unit,
    onFailure: (Throwable) -> Unit = { throw it },
    onCancelled: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            withFrameNanos { }
            awaitReady()
            ready = true
        } catch (e: CancellationException) {
            onCancelled()
            throw e
        } catch (e: Throwable) {
            onFailure(e)
        }
    }
    if (ready) content()
}

internal class DesktopEngineCloseCoordinator(private val shutdown: () -> Unit) {
    private var finished = false

    fun readinessCancelled() = Unit

    suspend fun finish(persist: suspend () -> Unit, onShutdownFailure: (Throwable) -> Unit) {
        if (finished) return
        finished = true
        persist()
        try {
            shutdown()
        } catch (e: Throwable) {
            onShutdownFailure(e)
        }
    }
}

/**
 * The engine and pane log sink: each line goes to stdout (the smoke checks wait for `[desktop] reading ready` there) and
 * through the shared logger, so it also reaches `andbible.log` and the bug report's recent-log snapshot. The log file is
 * configured in [runApp] before any engine line can be written.
 */
internal fun desktopEngineLog(line: String) {
    println(line)
    Log.i("DesktopEngine", line)
    if (line.startsWith("desktop renderer:")) net.bible.sharedcore.log.ReportFacts.global.set("Web engine", line.removePrefix("desktop renderer:").trim())
}

internal fun createDesktopEngine(
    provider: DesktopEngineProvider,
    bundleDir: java.nio.file.Path,
    paths: DesktopPaths,
    log: (String) -> Unit,
) = provider.create(bundleDir, paths, log)

/**
 * The real app, in this order: instance lock (a second instance requests activation and exits, reporting any failure);
 * the log file in `<data>/logs` (when the data directory is usable); display check; the crash gate
 * (`desktopCrashGate`, D3d); the CEF cache directory check; CEF natives and `KcefWebEngine.init` (CEF cache in `<cache>/cef`); `DesktopAppStartup.ensureStarted`
 * off the UI thread; the window ([DesktopAppRoot]); window activation, deactivation and close wired to
 * [DesktopHostLifecycle]. A data directory that cannot be written skips CEF and the startup and shows the
 * startup-failed screen naming the directory.
 */
private fun runApp(args: List<String>, provider: DesktopEngineProvider) {
    // A cold toast click starts the same lock-protected app and COM server as an ordinary launch.
    val launchArgs = net.bible.desktop.wintoast.toastLaunchFiles(args)
    val paths = DesktopPaths.system()
    val lockFailure = InstanceLock.acquire(paths.data).fold(onSuccess = { instanceLock = it; null }, onFailure = { it })
    if (lockFailure is AlreadyRunningException) {
        val files = try { launchArgs.map { Paths.get(it).toAbsolutePath().normalize() } } catch (e: Exception) {
            System.err.println("AndBible could not resolve incoming files: ${e.message}")
            exitProcess(1)
        }
        exitProcess(handOffSecondLaunch(paths.data, files) {
            val language = DesktopUiLanguage.resolve(DesktopDeviceSettings(paths.config.resolve(DESKTOP_DEVICE_SETTINGS_FILE)))
            reportSecondLaunchFailure(net.bible.sharedui.assembly.hostStringTable(language))
        })
    }
    val notifierSource = if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
        val identity = if (lockFailure == null) {
            val launcher = System.getProperty("jpackage.app-path")
            val installDir = launcher?.let { Paths.get(it).toAbsolutePath().parent }
            net.bible.desktop.wintoast.WindowsAppIdentity.resolve(installDir)
        } else net.bible.desktop.wintoast.WindowsIdentityResult(false, null)
        net.bible.desktop.wintoast.windowsToastNotifierSource(identity)
    } else net.bible.sharedui.desktop.assembly.linuxNotifierSource()
    // The lock proved the data directory writable: from here on every failure (CEF, natives) reaches the log file too.
    if (lockFailure == null) {
        configureDesktopLogFile(paths.data.resolve("logs"))
        logDesktopStartupFacts()
        DesktopDisplayScale.description?.let { line ->
            println("[desktop] $line")
            Log.i(TAG, line)
            net.bible.sharedcore.log.ReportFacts.global.set("Display scale", line.removePrefix("display scale "))
        }
    }
    val scaleFactor = DesktopDisplayScale.composeFactor
    val windowHandle = AwtWindowHandle(factor = scaleFactor)
    // Activation is available at the crash gate too, independently of the app graph's incoming-file facade.
    if (lockFailure == null) DesktopEarlyIncomingFiles.install(paths.data, activate = windowHandle::activate)
    requireDisplay()
    val lifecycle = DesktopHostLifecycle()
    val windowFullScreen = DesktopWindowFullScreen(onLeftByOs = { HostReadingWindows.leaveFullScreen() }, later = DesktopWindowFullScreen.swingLater())
    val exitRequested = mutableStateOf(false)
    var shutdownEngine: () -> Unit = {}
    var saveOpenEditors: (onDone: () -> Unit) -> Unit = { it() }
    val editorsSave = DesktopEditorsExitSave { saveOpenEditors(it) }
    val closeCoordinator = DesktopEngineCloseCoordinator { shutdownEngine() }
    var exitStatus = 0
    val state: DesktopStartupState
    if (lockFailure != null) {
        val failure = DesktopStartupException(paths.data, lockFailure)
        System.err.println("AndBible desktop: ${failure.message}")
        state = DesktopStartupState(
            language = DesktopUiLanguage.resolve(DesktopDeviceSettings(paths.config.resolve(DESKTOP_DEVICE_SETTINGS_FILE))),
            start = { StartupPhase.Failed(failure) },
            platform = { error("no app root without a startup") },
            onExit = { exitRequested.value = true },
            reportBug = { net.bible.sharedui.desktop.assembly.desktopRecoveryBugReport(paths) },
            logDirectory = paths.data.resolve("logs"),
        )
    } else {
        val language = DesktopUiLanguage.resolve(DesktopDeviceSettings(paths.config.resolve(DESKTOP_DEVICE_SETTINGS_FILE)))
        val crashGate = desktopCrashGate(paths)
        val bundleRoot = Files.createTempDirectory("andbible-bibleview")
        val index = BibleViewBundle.extractTo(bundleRoot)
        // stdout: the readiness line `[desktop] reading ready <windowId>` is what the smoke checks wait for.
        val log: (String) -> Unit = ::desktopEngineLog
        val engine = createDesktopEngine(provider, index.parent, paths, log)
        val panes = DesktopReadingPaneEngine(engine, log, onRendererGone = desktopRendererRecovery())
        saveOpenEditors = panes::saveOpenEditors
        val platform by lazy { DesktopAppHostPlatform(lifecycle, panes, windowHandle, windowFullScreen = windowFullScreen) }
        val webViews = DesktopBibleWebViews(engine, log)
        state = DesktopStartupState(
            language = language,
            start = { openDatabases ->
                DesktopAppStartup.ensureStarted(
                    paths, windowHandle, language, openDatabases, launchArgs = launchArgs, lifecycleEvents = lifecycle.events,
                    notifierSource = notifierSource, uiScaleOverridden = DesktopDisplayScale.preferenceOverridden,
                )
            },
            platform = { platform },
            bibleWebView = webViews.factory,
            crashRecoveryRequired = crashGate.recoveryRequired,
            reportBug = crashGate.reportBug,
            onExit = { exitRequested.value = true },
            onStartupReady = crashGate.onStartupReady,
            onCleanExit = crashGate.onCleanExit,
            logDirectory = paths.data.resolve("logs"),
        )
        state.registerDamagedDataRoute()
        shutdownEngine = {
            try {
                webViews.disposeAll()
                provider.shutdown()
            } finally {
                DesktopEarlyIncomingFiles.closeInstalled()
                bundleRoot.toFile().deleteRecursively()
            }
        }
        // No gate is up: start now, while the window is being created. With a gate, the root starts after it resolves.
        if (!state.crashRecoveryRequired()) state.launch(startupScope)
    }

    val persistence = DesktopExitPersistence(
        persist = {
            // Done already after a window close; a JVM hook without one (SIGTERM, end of the session) does it here.
            editorsSave.await()
            // No lifecycle/UI callbacks here: JVM hooks run off AWT. The saver joins any background save itself.
            val settled = runBlocking { state.awaitStartupSettled(STARTUP_SETTLE_TIMEOUT_MS) }
            if (settled) persistAndMarkClean({ DesktopAppStartup.persistBeforeExit() }, state::markCleanExit)
            else Log.w(TAG, "Skipping exit persistence while startup still runs")
        },
        afterShutdown = provider::afterJvmShutdown,
    )
    val watchdog = ExitWatchdog()
    // exitProcessOnExit = false: the exit below runs only after the windows are gone and the AWT thread is idle.
    application(exitProcessOnExit = false) {
        val tasks = exitTasksAfterStartup(state)
        val liveTasks by androidx.compose.runtime.rememberUpdatedState(tasks)
        val closeRequests = remember {
            DesktopCloseRequests(tasks = { liveTasks }, saveEditors = { onDone ->
                // Stop acknowledging hand-offs before the exit begins; lifecycle saves precede pane removal.
                DesktopEarlyIncomingFiles.closeInstalled()
                editorsSave.start(onDone)
            }, beforeClose = lifecycle::onExit)
        }
        val closing = closeRequests.closing
        val skipRequested = closeRequests.skipRequested
        val requestClose = closeRequests::requestClose
        if (exitRequested.value) LaunchedEffect(Unit) { requestClose() }
        if (closing) LaunchedEffect(Unit) { shutDown(persistence, closeCoordinator, watchdog) }
        val defaultSize = AwtWindowHandle.initialSizeDp(null, scaleFactor)
        val workArea = remember { AwtWindowHandle.screenWorkArea() }
        val initialSize = remember { AwtWindowHandle.initialSizeDp(workArea, scaleFactor) }
        // Shrunk to the work area when the default does not fit, keeping the title bar on screen.
        val mainWindowState = rememberWindowState(
            size = initialSize.let { DpSize(it.width.dp, it.height.dp) },
            position = AwtWindowHandle.initialPositionDp(workArea, initialSize)
                ?.takeIf { initialSize != defaultSize }
                ?.let { WindowPosition(it.x.dp, it.y.dp) } ?: WindowPosition.PlatformDefault,
        )
        DisposableEffect(mainWindowState) {
            windowFullScreen.attach(object : WindowPlacementAccess {
                override var placement by mainWindowState::placement
                override var position by mainWindowState::position
                override var size by mainWindowState::size
            })
            onDispose { windowFullScreen.detach() }
        }
        LaunchedEffect(mainWindowState) {
            snapshotFlow { mainWindowState.placement }.collect(windowFullScreen::onPlacementChanged)
        }
        Window(
            title = "AndBible",
            icon = painterResource("andbible.png"),
            state = mainWindowState,
            onCloseRequest = requestClose,
            // Keys and back (D3a): the bound reading input, the no-op until the graph exists.
            // An off-screen web pane that has focus takes every key itself (the page's script owns the shortcuts).
            onPreviewKeyEvent = { DesktopWebPaneKeys.windowKey { DesktopReadingInput.current().onPreviewKeyEvent(it) } },
            onKeyEvent = { DesktopWebPaneKeys.windowKey { DesktopReadingInput.current().onKeyEvent(it) } },
        ) {
            val awtWindow = window
            DisposableEffect(awtWindow) {
                awtWindow.minimumSize = Dimension(
                    AwtWindowHandle.minSize(AwtWindowHandle.MIN_WIDTH_DP, scaleFactor),
                    AwtWindowHandle.minSize(AwtWindowHandle.MIN_HEIGHT_DP, scaleFactor),
                )
                windowHandle.attach(awtWindow) { mainWindowState.isMinimized = false }
                // Active / ResignActive for the app as a whole: a Compose dialog or popup is a window of its own
                // owned by this one in windowed mode (layers=WINDOW; in-window and no window at all in off-screen mode), so moving the focus into it is not leaving the app.
                val tracker = DesktopAppFocusTracker(
                    isAppWindow = DesktopAppFocusTracker.ownedBy(awtWindow),
                    onActive = lifecycle::onWindowActivated,
                    onInactive = lifecycle::onWindowDeactivated,
                )
                val uninstall = DesktopAppFocusTracker.install(tracker)
                if (awtWindow.isActive) tracker.activated(awtWindow)
                onDispose { uninstall() }
            }
            // Closing is two-phase: the content (and with it the CEF panes' SwingPanels) leaves the composition first;
            // disposing the window while they are still in it removes the CEF canvases from an already-disposed
            // SkiaLayer ("SkiaLayer is disposed" crash, process left hanging).
            ScaledDensity(scaleFactor) {
                val density = androidx.compose.ui.platform.LocalDensity.current.density
                LaunchedEffect(density) {
                    val awtDensity = awtWindow.graphicsConfiguration?.defaultTransform?.scaleX
                    desktopEngineLog("[desktop] window density: AWT $awtDensity, Compose $density, content factor $scaleFactor")
                }
                ExitSyncWindow(closing, state.language, skipRequested, requestClose, tasks = tasks) {
                    DesktopEngineReadyGate(
                        awaitReady = { if (lockFailure == null) provider.awaitWindowReady(awtWindow) },
                        onFailure = { e ->
                            Log.e(TAG, "desktop engine window readiness failed", e)
                            exitStatus = 1
                            requestClose()
                        },
                        onCancelled = closeCoordinator::readinessCancelled,
                    ) { DesktopAppRoot(state) }
                }
            }
        }
    }
    exitAfterWindows(watchdog, provider, exitStatus)
}

/**
 * The second phase of closing, after the content has left the composition: let the frames and AWT's own queued
 * removals run, write the workspace and settings (bounded), shut CEF down, then exit.
 */
internal fun persistAndMarkClean(persist: () -> Unit, clean: () -> Unit) {
    persist()
    clean()
}

private suspend fun ApplicationScope.shutDown(persistence: DesktopExitPersistence, close: DesktopEngineCloseCoordinator, watchdog: ExitWatchdog) {
    withFrameNanos { } // the frame that applies the removal of the panes
    withFrameNanos { }
    repeat(2) { suspendCoroutine<Unit> { c -> SwingUtilities.invokeLater { c.resume(Unit) } } }
    close.finish(
        persist = { withContext(Dispatchers.IO) { persistence.persistOnce() } },
        onShutdownFailure = { Log.e(TAG, "engine shutdown failed", it) },
    )
    watchdog.markPersisted()
    exitApplication()
}

/**
 * The process exit after `application` returned (windows disposed). The AWT event queue is drained and the toolkit given
 * [EXIT_SETTLE_MS] so AWT-XAWT is back in its native poll and not holding the Xlib display lock when the exit safepoint
 * freezes it (libGLX's exit handler waits for that lock). The [ExitWatchdog] backs that up on Linux.
 */
private fun exitAfterWindows(watchdog: ExitWatchdog, provider: DesktopEngineProvider, status: Int): Nothing {
    runCatching { EventQueue.invokeAndWait { } }
    runCatching { Thread.sleep(EXIT_SETTLE_MS) }
    runCatching { EventQueue.invokeAndWait { } }
    watchdog.arm()
    provider.exitProcess(status)
}

/** CEF cannot start without a display and then takes the JVM down silently (D1 defect 4): fail clearly instead. */
private fun requireDisplay() {
    val linux = System.getProperty("os.name").orEmpty().lowercase().contains("linux")
    val noDisplay = linux && System.getenv("DISPLAY").isNullOrBlank() && System.getenv("WAYLAND_DISPLAY").isNullOrBlank()
    if (GraphicsEnvironment.isHeadless() || noDisplay) {
        fail("no graphical display (DISPLAY and WAYLAND_DISPLAY are not set, or the JVM is headless); AndBible needs a desktop session")
    }
}

/**
 * The D1 PoC on the KCEF engine. The scenario, theme and spike diagnostics come from the `andbible.poc.*` properties
 * ([PocLaunchOptions]).
 */
private fun runPoc() {
    val options = runCatching { PocLaunchOptions.from(System::getProperty) }.getOrElse { fail(it.message ?: it.toString()) }
    val installDir = CefNativesLocation.resolve(System::getProperty).getOrElse { fail(it.message ?: it.toString()) }
    val args = System.getProperty("kcef.args").orEmpty().split(' ').filter { it.isNotBlank() }
    KcefWebEngine.init(installDir, args).onFailure { fail(it.message ?: it.toString()) }

    val bundleRoot = Files.createTempDirectory("andbible-bibleview")
    val index = BibleViewBundle.extractTo(bundleRoot)
    val session = DesktopWebSession(
        // Spike-only (D1 measurements), remove in D2: the SpikeTimingEngine wrapper.
        engine = KcefWebEngine(installDir, index.parent).let { if (options.spikeLog) SpikeTimingEngine(it) else it },
        shutdownEngine = KcefWebEngine::shutdown,
        cleanUp = { bundleRoot.toFile().deleteRecursively() },
    )
    val documentJson = BibleViewBundle.pocDocumentJson()

    application {
        // Closing is two-phase (see runApp): onCloseRequest only flips [closing], which takes the panes out of the
        // composition; the engine is then shut down and the application exits.
        var closing by remember { mutableStateOf(false) }
        if (closing) {
            LaunchedEffect(Unit) {
                withFrameNanos { } // the frame that applies the removal of the panes
                withFrameNanos { }
                repeat(2) { suspendCoroutine<Unit> { c -> SwingUtilities.invokeLater { c.resume(Unit) } } } // AWT's own queued removals
                session.close()
                exitApplication()
            }
        }
        Window(
            title = "AndBible",
            icon = painterResource("andbible.png"),
            onCloseRequest = { closing = true },
        ) {
            // Spike-only (D1 measurements): the theme-flip timer and SpikeOverlay. With only andbible.poc.scenario set
            // this is the plain PoC: light theme, no overlay.
            var dark by remember { mutableStateOf(options.dark) }
            options.themeFlipMs?.let { period ->
                LaunchedEffect(Unit) {
                    while (true) {
                        delay(period)
                        dark = !dark
                        if (options.spikeLog) spikeLog("theme flip -> dark=$dark")
                    }
                }
            }
            Box {
                if (!closing) {
                    DesktopPocRoot(documentJson, session.webViews.factory, options.scenario, dark)
                    options.overlay?.let { SpikeOverlay(it) }
                }
            }
        }
    }
}

/**
 * Fails clearly (stderr, the log file once configured) when [dir] cannot be created or written; CEF would otherwise fail
 * with an unclear message, or not at all until later.
 */
private fun requireWritableDirectory(dir: java.nio.file.Path, what: String) {
    val problem = try {
        Files.createDirectories(dir)
        if (Files.isDirectory(dir) && Files.isWritable(dir)) null else "not writable"
    } catch (e: Exception) {
        e.toString()
    }
    if (problem != null) fail("$what $dir cannot be used ($problem); check the cache location (XDG_CACHE_HOME on Linux) and its permissions")
}

internal fun fail(message: String): Nothing {
    // Log.e writes stderr and, once main() configured it, the log file.
    Log.e(TAG, "AndBible desktop: $message")
    exitProcess(1)
}

/** The first lines of every desktop log: version, build, OS, Java and locale (the report header repeats them). */
internal fun logDesktopStartupFacts() {
    val facts = net.bible.sharedcore.log.ReportFacts.global
    System.getProperty("andbible.version")?.takeIf { it.isNotBlank() }?.let { facts.set("Version", it) }
    System.getProperty("andbible.versionCode")?.takeIf { it.isNotBlank() }?.let { facts.set("Build", it) }
    facts.set("OS", "${System.getProperty("os.name")} ${System.getProperty("os.version")} ${System.getProperty("os.arch")}")
    facts.set("Java", "${System.getProperty("java.vendor")} ${System.getProperty("java.version")}")
    facts.set("Locale", java.util.Locale.getDefault().toLanguageTag())
    facts.logAll("Startup")
}
