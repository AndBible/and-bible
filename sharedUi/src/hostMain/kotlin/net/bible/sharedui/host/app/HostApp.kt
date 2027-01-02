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
@file:OptIn(kotlin.experimental.ExperimentalObjCRefinement::class, kotlin.experimental.ExperimentalNativeApi::class)

package net.bible.sharedui.host.app

import net.bible.service.db.corruptDatabasesOrNull
import net.bible.sharedui.app.bookmark.LabelAssignSheetOpener
import net.bible.android.control.activity.ActivityCenter
import net.bible.android.control.activity.ActivityListRequests
import net.bible.android.control.activity.ActivityMenuPreference
import net.bible.android.control.activity.workspaceIdOfAgentItem
import net.bible.sharedui.reading.activity.ActivityHostWiring
import net.bible.sharedui.reading.activity.ActivityRootHost
import net.bible.sharedui.reading.activity.activityItemRoute
import net.bible.sharedui.components.fullScreenReadingTopInsets
import net.bible.sharedui.components.AbIndeterminateCircularProgress
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.unit.dp
import net.bible.sharedui.components.softwareKeyboardShown
import net.bible.sharedui.reading.host.LocalReadingTopSafeInset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.bible.android.control.page.CurrentPageManager
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.page.window.WindowLayout
import net.bible.android.control.page.window.WorkspaceChanges
import net.bible.android.control.backup.BackupControl
import net.bible.android.control.backup.BackupHost
import net.bible.android.control.backup.IncomingBackupDetector
import net.bible.android.control.backup.restorePickedBackup
import net.bible.sharedcore.platform.files.PickedSource
import net.bible.service.cloudsync.host.HostBackupHost
import net.bible.service.cloudsync.host.HostErrorReportHooks
import net.bible.service.startup.ReadingAppInit
import net.bible.service.sword.SwordDocumentFacade
import net.bible.service.sword.hasUsableBible
import net.bible.sharedcore.log.nsLog
import net.bible.sharedcore.nav.ManageLabelsResult
import net.bible.sharedcore.nav.NavRoutes
import net.bible.sharedui.app.ports.DocumentRef
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedlogic.platform.NightModeState
import net.bible.sharedui.app.AppHosts
import net.bible.sharedui.app.AppRoot
import net.bible.sharedui.app.gatedReadingRoute
import net.bible.sharedui.assembly.HostStringTableHolder
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.app.ports.ExternalLinks
import net.bible.sharedui.assembly.HostDebugArgs
import net.bible.sharedui.assembly.HostLifecycleEvent
import net.bible.sharedui.assembly.HostStartup
import net.bible.sharedui.components.AppToastHost
import net.bible.sharedui.components.FailClosedLinkRouting
import net.bible.sharedui.components.LocalSheetDragHandleDescription
import net.bible.sharedui.host.reading.ChooserKind
import net.bible.sharedui.host.reading.ChooserTarget
import net.bible.sharedui.host.reading.HostNightModeObserver
import net.bible.sharedui.host.reading.HostReadingHost
import net.bible.sharedui.host.reading.HostReadingResults
import net.bible.sharedui.host.reading.HostReadingWindows
import net.bible.sharedui.host.reading.applyHostWorkspacesSynced
import net.bible.sharedui.host.reading.askedByActiveWindow
import net.bible.sharedui.host.reading.hostChooserTarget
import net.bible.sharedui.host.reading.ReadingBackRoute
import net.bible.sharedui.host.reading.hostReadingNavDeps
import net.bible.sharedui.host.reading.rememberIosPaneIcons
import net.bible.sharedui.host.reading.rememberIosReadingIcons
import net.bible.sharedui.nav.NavResultChannel
import net.bible.sharedui.reading.LocalDrawerRowsGrowWithText
import net.bible.sharedui.settings.nav.LocalLiveSettingsLanguage
import net.bible.sharedui.reading.host.LocalReadingPane
import net.bible.sharedui.reading.host.ReadingHost
import net.bible.sharedui.reading.nav.readingNavGraph
import net.bible.sharedui.reading.session.ReadingKeepScreenOn
import net.bible.sharedui.reading.session.guardedChooserTarget
import net.bible.sharedui.reading.session.watchSettingKeys
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.ProvideLanguageLayoutDirection
import net.bible.sharedui.strings.Strings
import net.bible.sharedui.strings.keyed.StringTable
import net.bible.sharedui.theme.AbHostTheme
import net.bible.sharedui.theme.AbTheme
import org.crosswire.jsword.book.Book
import org.koin.core.Koin
import org.koin.mp.KoinPlatform
import net.bible.sharedui.host.ports.HostWelcomeHostPlatform

/**
 * The start route of a cold launch: READING when a usable (unlocked) Bible is installed, else WELCOME, decided by the
 * shared [gatedReadingRoute] gate. Runs off the main thread. It only asks whether a usable Bible exists; it never
 * resolves a default Bible, so a workspace whose Bible was deleted cannot fail here. Nothing is remembered between
 * launches: a process killed during the first download starts at WELCOME again.
 *
 * [bibles] is the seam for tests; the default reads the installed Bibles.
 */
internal suspend fun resolveIosStartRoute(bibles: () -> List<Book> = { SwordDocumentFacade.bibles }): String =
    withContext(Dispatchers.Default) {
        gatedReadingRoute(NavRoutes.READING, { hasUsableBible(bibles()) }) { nsLog("IosApp: $it") }
    }

/** The start route, with reading made ready first when it is READING (the Welcome flow does it on entering reading). */
private suspend fun prepareIosStart(table: StringTable, debugArgs: HostDebugArgs): String {
    val route = when {
        debugArgs.hasLaunchFlag("-task5Settings") -> NavRoutes.SETTINGS
        // H2: the real sync settings route, entered directly as the reading drawer's cloud-sync row will.
        debugArgs.hasLaunchFlag("-h2SyncSettings") -> NavRoutes.SYNC_SETTINGS
        else -> resolveIosStartRoute()
    }
    if (route == NavRoutes.READING) HostReadingReady.ensure(table)
    return route
}

/**
 * Leaving Welcome for [route] (Android `WelcomeFlow.leaveFor`): initialise the app off the main thread, then navigate
 * in-graph. A second tap while it runs is ignored; a failure is logged and leaves Welcome usable.
 */
internal fun leaveWelcomeFor(scope: CoroutineScope, shell: HostNavShell, table: StringTable): (String) -> Unit {
    var leaving = false // main thread only
    return { route ->
        if (!leaving) {
            leaving = true
            scope.launch {
                try {
                    withContext(Dispatchers.Default) { ReadingAppInit.initialise(HostReadingAppInitPlatform(table)) }
                    shell.navigate(route)
                } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    nsLog("IosApp: leaving Welcome failed: ${e.stackTraceToString()}")
                } finally {
                    leaving = false
                }
            }
        }
    }
}

/** Optional host-owned capture of the resolved theme and language; never resolves settings itself. */
@kotlin.native.HiddenFromObjC
val LocalHostAppearanceCapture = androidx.compose.runtime.staticCompositionLocalOf<@Composable () -> Unit> { {} }

/**
 * The production iOS app root, shown once startup is Ready: resolves the start route behind a splash, then composes
 * the shared [AppRoot] with every feature graph and the reading destination (the iOS reading host). [platform] holds
 * the host's own calls and objects (iOS: `IosAppHostPlatform`).
 */
@Composable
@kotlin.native.HiddenFromObjC
fun HostApp(platform: AppHostPlatform, recoveryStartRoute: String? = null, recoveryDark: Boolean = false, onRecoveryBack: () -> Unit = {}) {
    val koin = remember { KoinPlatform.getKoin() }
    val holder = remember { koin.get<HostStringTableHolder>() }
    val language = holder.current.tag
    val strings = remember(language) { iosStrings(language) }
    val liveStrings = remember { iosStrings { holder.current.tag } }
    // Recovery deliberately stops after Koin-only startup. No night observer, usable-Bible query,
    // reading initialisation, workspace saver or return-to-reading listener is allowed on this path.
    if (recoveryStartRoute != null) {
        check(recoveryStartRoute == NavRoutes.BACKUP && net.bible.sharedui.app.routeStartsUninitialised(recoveryStartRoute))
        platform.TextScale {
          ProvideLanguageLayoutDirection(language) {
            CompositionLocalProvider(
                LocalStrings provides strings,
                net.bible.sharedui.strings.LocalAppLanguage provides language,
                LocalSheetDragHandleDescription provides strings.sheetDragHandle,
                LocalLiveSettingsLanguage provides true,
                net.bible.sharedui.readingplan.LocalExplicitReadingPlanTitle provides true,
                *hostIconLocals(),
            ) {
                AbTheme(darkTheme = recoveryDark) {
                    LocalHostAppearanceCapture.current()
                    check(!HostStartup.databasesOpen && !net.bible.service.db.DatabaseContainer.ready)
                    Box(Modifier.fillMaxSize().testTag("recovery-backup-uninitialised")) {
                        HostAppContent(platform, liveStrings, HostStartup.stringTable, recoveryStartRoute, null, holder, onRecoveryBack)
                        platform.DebugFontScaleProbe()
                    }
                }
            }
          }
        }
        return
    }
    val table = remember { HostStartup.stringTable }
    // Colour mode and the animation setting reach the Compose theme through [modesVersion] and every WebView through
    // set_config; a night switch does the same (no reload of the page). Colour mode and animations live in the
    // database-backed settings, whose SettingsStore.changes flow announces writes (no UserDefaults notification).
    val modesVersion = remember { mutableIntStateOf(0) }
    val settingsChanges = remember { hostSettingsChanges() }
    val nightObserver = remember {
        HostNightModeObserver(koin.get<NightModeState>(), platform.displayModeSignals, koin.get<AppSettings>(), settingsChanges) {
            modesVersion.intValue++
            HostReadingWindows.nightModeChanged()
        }
    }
    val appScope = rememberCoroutineScope()
    DisposableEffect(nightObserver) {
        nightObserver.start(appScope)
        nightObserver.refresh()
        onDispose { nightObserver.stop() }
    }
    ReportSystemAppearance(nightObserver)
    val dark by nightObserver.dark
    val startRoute by produceState<String?>(null) {
        value = try {
            prepareIosStart(table, platform.debugArgs)
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Throwable) {
            nsLog("IosApp: start failed, falling back to Welcome: ${e.stackTraceToString()}")
            NavRoutes.WELCOME
        }
    }
    platform.TextScale {
      ProvideLanguageLayoutDirection(language) {
        CompositionLocalProvider(
            LocalStrings provides strings,
                net.bible.sharedui.strings.LocalAppLanguage provides language,
            LocalSheetDragHandleDescription provides strings.sheetDragHandle,
            LocalDrawerRowsGrowWithText provides true,
            LocalLiveSettingsLanguage provides true,
            net.bible.sharedui.readingplan.LocalExplicitReadingPlanTitle provides true,
            *hostIconLocals(),
        ) {
            HostTheme(dark, koin, modesVersion) {
                LocalHostAppearanceCapture.current()
                val route = startRoute
                if (route == null) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
                        AbIndeterminateCircularProgress()
                        platform.DebugFontScaleProbe()
                    }
                } else {
                    Box(Modifier.fillMaxSize()) {
                        HostAppContent(platform, liveStrings, table, route, nightObserver, holder)
                        AppToastHost(Modifier.align(Alignment.BottomCenter))
                        platform.DebugFontScaleProbe()
                    }
                }
            }
        }
      }
    }
}

/** `SettingsStore.changes` of the open settings database (the key of every `AppSettings` write); empty before it exists. */
private fun hostSettingsChanges(): kotlinx.coroutines.flow.Flow<String> =
    try {
        net.bible.service.db.DatabaseContainer.instance.settingsStore.changes
    } catch (e: Exception) {
        kotlinx.coroutines.flow.emptyFlow()
    }

/**
 * Subscribes to [net.bible.service.db.DatabaseContainer.databaseRestored] and
 * [net.bible.service.cloudsync.CloudSync.workspaceRefreshRequired] (the "Copy from Cloud" join's database swap, #3919)
 * and, after either replaced the databases under the live window repository, runs [reloadAfterRestore] (iOS twin of Android's
 * `ReadingCommands.applyRestoredDatabase`): reloads the repository from the restored database (lifting the restore
 * save freeze), stores the loaded workspace id under `current_workspace_id`, releases the old window assemblies so
 * the panes re-assemble on the new Window objects, and forces a full reload.
 *
 * It also follows [net.bible.service.db.DatabaseContainer.workspacesSynced] ([applyHostWorkspacesSynced], #4285),
 * under the same lock.
 *
 * Skipped while reading is not ready (no repository yet, Android's `readingAppBootstrapped` gate) and while the databases
 * are closed on purpose (a restore on the recovery screen). It never creates
 * a host and never calls `switchToWorkspace`; a failure is logged and swallowed so it cannot break the restore.
 * After a restore that left databases that do not open, the recovery question takes over
 * ([net.bible.service.db.DamagedDataRecovery], #4476). When the user has answered it and the app is shown again, the
 * repository is still that of before, so the restore is announced once more.
 * Call once per app composition; cancel the returned subscription on dispose.
 */
internal fun installRestoreReload(koin: Koin, scope: CoroutineScope): net.bible.sharedcore.event.Subscription {
    // One lock for both: a sync reload must not interleave with a restore reload.
    val serial = kotlinx.coroutines.sync.Mutex()
    val restore = installRestoreReload(
        // Both replaces bump the restore epoch, which freezes `WindowRepository.saveIntoDb` until the repository reloads.
        events = listOf(
            net.bible.service.db.DatabaseContainer.databaseRestored,
            koin.get<net.bible.service.cloudsync.CloudSync>().workspaceRefreshRequired,
        ),
        scope = scope,
        serial = serial,
    ) {
        if (!HostReadingReady.isReady || !net.bible.service.db.DatabaseContainer.ready) return@installRestoreReload
        try {
            net.bible.service.db.DamagedDataRecovery.orFallback(Unit) {
                // First, as settings answer defaults instead of failing. A failed open also marks the databases closed,
                // which Backup & Restore on the recovery screen and the next start need.
                withContext(Dispatchers.Default) {
                    try { net.bible.service.db.DatabaseContainer.openForUse() } catch (e: Exception) {
                        // No question follows another failure (a full disk): the next use must try to open them again.
                        if (e.corruptDatabasesOrNull() == null) net.bible.service.db.DatabaseContainer.ready = true
                        throw e
                    }
                }
                val repository = koin.get<WindowControl>().windowRepository
                val settings = koin.get<AppSettings>()
                net.bible.android.control.backup.reloadAfterRestore(
                    target = net.bible.android.control.backup.restoreReloadTarget(repository),
                    releaseWindow = { HostReadingWindows.release(it) },
                    setCurrentWorkspaceId = { settings.setString("current_workspace_id", it) },
                )
            }
        } catch (e: Exception) {
            nsLog("IosApp: reload after restore failed: ${e.stackTraceToString()}")
        }
    }
    // #4285: a sync that wrote the current workspace's rows (StudyPad cursor, windows) reloads it, as Android does.
    val synced = net.bible.service.db.DatabaseContainer.workspacesSynced.subscribeOnMain { entries ->
        scope.launch(Dispatchers.Main) {
            serial.withLock {
                if (!HostReadingReady.isReady) return@withLock
                try {
                    applyHostWorkspacesSynced(koin.get<WindowControl>(), koin.get<AppSettings>(), entries) {
                        // The toolbar shows the workspace name and window state (Android's title/bottom-bar refresh).
                        koin.get<net.bible.sharedcore.reading.ToolbarStateService>().refresh()
                    }
                } catch (e: Exception) {
                    nsLog("IosApp: reload after workspace sync failed: ${e.stackTraceToString()}")
                }
            }
        }
    }
    if (HostReadingReady.isReady && net.bible.service.db.DatabaseContainer.ready && !net.bible.service.db.DatabaseContainer.replacing &&
        koin.get<WindowControl>().currentWindowRepositoryOrNull?.staleAfterRestore == true
    ) net.bible.service.db.DatabaseContainer.notifyDatabaseRestored()
    return net.bible.sharedcore.event.Subscription { restore.cancel(); synced.cancel() }
}

/**
 * Runs [reload] on Main for every event of [events], one run at a time. A swap of several categories posts one event
 * per category milliseconds apart, and the settings enable flow posts both streams: two overlapping
 * [reloadAfterRestore] runs would both capture the pre-reload window ids, and the second load would leave the panes
 * assembled on the first load's discarded Window objects.
 */
internal fun installRestoreReload(
    events: List<net.bible.sharedcore.event.Events<Unit>>,
    scope: CoroutineScope,
    serial: kotlinx.coroutines.sync.Mutex = kotlinx.coroutines.sync.Mutex(),
    reload: suspend () -> Unit,
): net.bible.sharedcore.event.Subscription {
    val subscriptions = events.map { stream ->
        stream.subscribeOnMain { scope.launch(Dispatchers.Main) { serial.withLock { reload() } } }
    }
    return net.bible.sharedcore.event.Subscription { subscriptions.forEach { it.cancel() } }
}

/** The workspace colour that seeds the theme, or null before the window repository exists (Welcome) or on a read failure. */
private fun hostWorkspaceSeed(koin: Koin): Int? {
    if (!HostReadingReady.isReady) return null
    return try {
        koin.get<WindowControl>().windowRepository.workspaceSettings.workspaceColor
    } catch (e: Exception) {
        null
    }
}

/**
 * The common host theme ([AbHostTheme]: colour mode and animations from the app settings, the workspace
 * colour as seed) around the whole app, as Android's `AbAppTheme` does. The seed follows workspace switches and colour
 * edits ([WorkspaceChanges]) and is read once more when reading becomes ready (the first load emits no change that
 * this subscription could have seen).
 */
@Composable
private fun HostTheme(dark: Boolean, koin: Koin, modesVersion: androidx.compose.runtime.IntState, content: @Composable () -> Unit) {
    var seed by remember { mutableStateOf(hostWorkspaceSeed(koin)) }
    DisposableEffect(Unit) {
        val subscription = WorkspaceChanges.changes.subscribeOnMain { seed = hostWorkspaceSeed(koin) }
        onDispose { subscription.cancel() }
    }
    LaunchedEffect(Unit) {
        HostReadingReady.readyFlow.first { it }
        seed = hostWorkspaceSeed(koin)
    }
    val settings = remember { koin.get<AppSettings>() }
    AbHostTheme(darkTheme = dark, settings = settings, isOnyx = false, // workspaceSeed runs in composition: reading modesVersion there makes a mode change recompose the theme, which re-reads the settings.
    workspaceSeed = { modesVersion.intValue; seed }, content = content)
}

@Composable
private fun HostAppContent(
    platform: AppHostPlatform,
    strings: Strings,
    table: StringTable,
    route: String,
    nightObserver: HostNightModeObserver?,
    holder: HostStringTableHolder,
    onRecoveryBack: (() -> Unit)? = null,
) {
    val koin = remember { KoinPlatform.getKoin() }
    val navController = rememberNavController()
    val scope = rememberCoroutineScope()
    // App-wide, not per destination: Android saves on every destination (the repository belongs to the host).
    if (nightObserver != null) SaveWorkspaceOnBackground(koin, platform)
    val shell = remember {
        HostNavShell(scope, NavControllerNavigator { navController }, onRecoveryBack) {
            holder.switchTo(platform.deviceUiLanguage(koin))
        }.also { if (nightObserver != null) HostRootLinks.attachShell(it) }
    }
    DisposableEffect(shell) {
        HostErrorReportHooks.backup = { shell.navigate(NavRoutes.BACKUP) }
        HostErrorReportHooks.report = { cause -> platform.reportBug(table, cause) }
        onDispose {
            HostErrorReportHooks.backup = null
            HostErrorReportHooks.report = null
        }
    }
    val windowSize = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    val liveWindowSize = androidx.compose.runtime.rememberUpdatedState(windowSize)
    val ports = remember {
        platform.buildHostPorts(shell, koin, table,
            initialiseWelcome = {
                withContext(Dispatchers.Default) { ReadingAppInit.initialise(HostReadingAppInitPlatform(table)) }
            },
            isPortrait = { liveWindowSize.value.let { it.width <= it.height } },
        )
    }
    val appHosts = remember { AppHosts(koin, shell, ports, strings) }
    DisposableEffect(appHosts) {
        val backup = ports.backupHost as HostBackupHost
        val restore: () -> Unit = { appHosts.installZip.open() }
        backup.onRestoreModules = restore
        onDispose {
            if (backup.onRestoreModules === restore) backup.onRestoreModules = {}
        }
    }
    LaunchedEffect(shell) {
        if (platform.debugArgs.hasLaunchFlag("-task5Error")) {
            koin.get<net.bible.android.control.backup.BackupHost>().showErrorReport(strings.errorOccurred, IllegalStateException("Task 5 simulator error"))
        }
    }
    val welcome = remember { ports.welcomePlatform() as HostWelcomeHostPlatform }
    SideEffect {
        welcome.openImport = { appHosts.installZip.open() }
        welcome.refreshTextIfCreated()
    }
    val channels = remember { hostResultChannels({ navController }, shell::openReading) }
    val readingToken = remember { Any() }
    val readingResults = remember {
        HostReadingResults(
            keyChooser = channels.keyChooser,
            document = channels.document,
            myDocumentPages = channels.myDocumentPages,
            myDocuments = channels.myDocuments,
            bookmark = channels.bookmark,
            readingProgress = channels.readingProgress,
            workspace = channels.workspace,
            // A window closed while its chooser was open is gone: the answer is dropped, never applied to its page manager.
            targetFor = guardedChooserTarget(
                isOpen = { asker ->
                    koin.get<WindowControl>().windowRepository.sortedWindows
                        .any { it.pageManager === asker && it.windowState != WindowLayout.WindowState.CLOSED }
                },
            ) { asker -> (asker as? CurrentPageManager)?.let { hostChooserTarget(koin, table, it, scope) } },
            activeAskerProvider = { koin.get<WindowControl>().activeWindowPageManager },
        )
    }
    val readingHostHolder = remember {
        ReadingHostHolder(channels.manageLabels, readingResults) { appHosts.bookmark::requestLabelAssign }
    }
    DisposableEffect(Unit) { val restoreReload = installRestoreReload(koin, scope); onDispose { restoreReload.cancel() } }
    val debugReadingReady = remember { androidx.compose.runtime.mutableStateOf(false) }
    val language = holder.current.tag
    val graphs = remember(navController, language) { appHosts.graphs(navController, channels) }
    if (nightObserver != null) DisposableEffect(navController) {
        val gate = HostWelcomeReturnGate(
            scope = scope,
            usableBible = { withContext(Dispatchers.Default) { hasUsableBible(SwordDocumentFacade.bibles) } },
            unlockIfNeeded = {
                net.bible.service.sword.unlockLockedBiblesIfNoneUsable(
                    object : net.bible.service.sword.BookUnlocker {
                        override suspend fun unlock(book: Book): Boolean = ports.documentDialogs.awaitUnlock(book.initials)
                    },
                )
            },
            ensureReading = { HostReadingReady.ensure(table) },
            currentRoute = { navController.currentDestination?.route },
            openReading = {
                welcome.onCompleted()
                shell.openReading()
            },
            refreshWelcome = {
                nsLog("IosApp: no usable Bible after the flow, staying on Welcome")
                welcome.controller.setProgress(null)
                scope.launch { welcome.refreshInfo() }
            },
            log = { nsLog("IosApp: $it") },
        )
        welcome.afterRestore = gate::afterExternalFlow
        HostRootLinks.setReadingNavigator {
            val current = navController.currentDestination?.route?.substringBefore('?')
            val welcomeOnStack = navController.currentBackStack.value.any { it.destination.route?.substringBefore('?') == NavRoutes.WELCOME }
            if (welcomeOnStack || current == NavRoutes.WELCOME) false else {
                shell.openReading()
                true
            }
        }
        val stopLifecycle = platform.lifecycle.observe(
            listOf(HostLifecycleEvent.Active, HostLifecycleEvent.ResignActive, HostLifecycleEvent.Background),
        ) { HostRootLinks.setActive(it == HostLifecycleEvent.Active) }
        HostRootLinks.setActive(platform.lifecycle.isActive())
        val listener = NavController.OnDestinationChangedListener { controller, destination, _ ->
            shell.routeChanged(destination.route)
            HostRootLinks.onDestinationChanged()
            // A chooser left without an answer (Android's cancel arm); an answer published before the pop is still pending.
            if (destination.route?.substringBefore('?') == NavRoutes.READING) readingResults.readingReached()
            gate.onDestination(
                destination.route,
                controller.currentBackStack.value.any { it.destination.route?.substringBefore('?') == NavRoutes.WELCOME },
            )
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose {
            navController.removeOnDestinationChangedListener(listener)
            stopLifecycle()
            HostRootLinks.setActive(false)
            HostRootLinks.setReadingNavigator(null)
        }
    }
    val activityWiring = remember(shell, readingHostHolder, nightObserver) {
        // Recovery must remain databases-uninitialised; ordinary startup taps stay buffered until this root exists.
        if (nightObserver == null) null else {
            val center = koin.getOrNull<ActivityCenter>()
            val preference = koin.getOrNull<ActivityMenuPreference>()
            if (center == null || preference == null) null else ActivityHostWiring(
                center, preference,
                listRequests = koin.getOrNull<ActivityListRequests>()?.requests,
                syncNow = koin.getOrNull(),
                reporter = koin.getOrNull(),
                onOpenItem = { item ->
                    if (workspaceIdOfAgentItem(item) != null) scope.launch {
                        // Agent rows need the reading host; notification taps and ordinary rows do not.
                        HostReadingReady.ensure(table)
                        shell.openReading()
                        readingHostHolder.get(platform, shell, koin, nightObserver, strings).openActivityItem(item)
                    } else activityItemRoute(item)?.let(shell::navigate)
                },
            )
        }
    }
    ActivityRootHost(activityWiring) {
    // #4159: help items anywhere in the app open Help & tips at their topic.
    CompositionLocalProvider(net.bible.sharedui.components.LocalHelpOpener provides net.bible.sharedui.components.HelpOpener { navController.navigate(NavRoutes.help(it)) { launchSingleTop = true } }) {
    AppRoot(
        navController = navController,
        startRoute = route,
        graphs = graphs,
        readingGraph = {
            readingNavGraph(navController, hostReadingNavDeps(readingToken, shell, table, readingResults.collectors(), readingHostHolder.backRoute::onBack, { readingHostHolder.backRoute.hasOpenLayer() }) {
                if (nightObserver != null) HostReadingDestination(platform, shell, table, strings, koin, nightObserver, readingHostHolder) { debugReadingReady.value = true }
            })
        },
        overlays = {
            appHosts.Overlays()
            platform.DebugHarnessOverlays(strings, navController) { shell.navigate(it) }
            if (platform.debugArgs.task6Controls()) {
                val debug = remember { koin.get<net.bible.sharedui.app.ports.DebugActions>() }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    androidx.compose.material3.Surface {
                        androidx.compose.foundation.layout.Column {
                            androidx.compose.material3.TextButton(
                                onClick = { debug.crashAppDelayed() },
                                modifier = Modifier.testTag("task6-crash"),
                            ) { androidx.compose.material3.Text(strings.crashApp) }
                            androidx.compose.material3.TextButton(
                                onClick = { debug.showTestError("") },
                                modifier = Modifier.testTag("task6-error"),
                            ) { androidx.compose.material3.Text(strings.testErrorDialog) }
                        }
                    }
                }
            }
            platform.DebugFeatureRoutes(debugReadingReady.value, navController, channels, koin, appHosts) {
                readingResults.askedByActiveWindow(ChooserKind.Bookmarks)
            }
            HostAppDialogOverlay(
                platform.dialogHost,
                // Alert dialogs may cover sheets; sheet-shaped global requests must exclude reading sheets.
                onSheetOpening = { readingHostHolder.closeSheetsIfCreated() },
            )
        },
    )
    }
    }
    // Startup notices run once reading is shown. Only completed Welcome has silently dismissed the stable notice;
    // beta builds use their separate notice, and each host opts into its supported variants.
    val betaNoticePlatform = platform.betaNoticePlatform
    val releaseNoticePlatform = platform.releaseNoticePlatform
    if (nightObserver != null && (betaNoticePlatform != null || releaseNoticePlatform != null)) LaunchedEffect(navController) {
        navController.currentBackStackEntryFlow.first { it.destination.route?.substringBefore('?') == NavRoutes.READING }
        if (releaseNoticePlatform != null) try {
            val environment = koin.get<net.bible.sharedcore.platform.AppEnvironment>()
            val dialogs = koin.get<net.bible.sharedcore.ui.dialog.AppDialogController>()
            val links = koin.get<ExternalLinks>()
            val textShare = koin.get<net.bible.sharedui.app.ports.TextShare>()
            // The shared stable gate; a completed Welcome marks the version before navigating to reading.
            net.bible.sharedui.app.notice.ReleaseNotice.showIfNeeded(
                platform = releaseNoticePlatform,
                isBeta = environment.isBeta,
                discrete = environment.isDiscrete,
                mainVersion = platform.readingHost.versionName().split('.').take(2).joinToString("."),
                settings = koin.get<AppSettings>(),
                ask = dialogs::await,
                onAction = { action ->
                    when (action) {
                        net.bible.sharedcore.ui.dialog.ReleaseNoticeAction.SPONSOR -> links.open(net.bible.sharedcore.docs.SiteLinks.SHOP_URL)
                        net.bible.sharedcore.ui.dialog.ReleaseNoticeAction.SHARE ->
                            net.bible.sharedui.app.recommend.RecommendApp.run(strings, dialogs::await, textShare::shareText)
                        else -> net.bible.sharedui.app.notice.ReleaseNotice.linkFor(action, language)?.let { links.open(it) }
                    }
                },
            )
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Throwable) {
            nsLog("HostApp: release notice failed: ${e.stackTraceToString()}")
        }
        if (betaNoticePlatform != null) try {
            val environment = koin.get<net.bible.sharedcore.platform.AppEnvironment>()
            net.bible.sharedui.app.notice.BetaNotice.showIfNeeded(
                platform = betaNoticePlatform,
                isBeta = environment.isBeta,
                discrete = environment.isDiscrete,
                settings = koin.get<AppSettings>(),
                strings = strings,
                version = platform.readingHost.versionName(),
                ask = koin.get<net.bible.sharedcore.ui.dialog.AppDialogController>()::await,
            )
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Throwable) {
            nsLog("HostApp: beta notice failed: ${e.stackTraceToString()}")
        }
    }
    // #3973: a repository install an earlier run could not finish (suspended or terminated mid-transfer) is reported
    // with a retry instead of the module silently missing. Main app only, once per composition of the app root.
    if (nightObserver != null) LaunchedEffect(navController) {
        navController.currentBackStackEntryFlow.first()
        // Welcome (no usable Bible) offers the download itself and owns its initialisation: report from reading only.
        if (navController.currentDestination?.route?.substringBefore('?') == NavRoutes.WELCOME) return@LaunchedEffect
        try {
            val control = withContext(Dispatchers.Default) { koin.get<net.bible.android.control.download.DownloadControl>() }
            val dialogs = koin.get<net.bible.sharedcore.ui.dialog.AppDialogController>()
            net.bible.sharedui.app.download.InterruptedInstallsNotice.show(
                interrupted = { withContext(Dispatchers.Default) { control.interruptedInstalls() } },
                forget = { withContext(Dispatchers.Default) { control.forgetInterruptedInstalls(it) } },
                ask = dialogs::await,
                strings = strings,
                openDownload = { ids -> shell.navigate(NavRoutes.download(documentIds = ids)) },
            )
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Throwable) {
            nsLog("IosApp: interrupted install notice failed: ${e.stackTraceToString()}")
        }
    }
    LaunchedEffect(appHosts, navController) {
        // A real back-stack entry proves NavHost attached its graph, not merely that graphs() built deps.
        navController.currentBackStackEntryFlow.first()
        val io = net.bible.sharedui.host.ports.installPipelineIo()
        fun sourceOf(ref: DocumentRef): PickedSource {
            val path = io.filePath(ref.uri)
            return PickedSource(path, path.substringAfterLast('/'), null)
        }
        val router = IncomingFileRouter(
            scope = scope,
            isBackup = { ref ->
                val source = sourceOf(ref)
                val host = koin.get<BackupHost>()
                withContext(Dispatchers.Default) {
                    IncomingBackupDetector.isDatabaseBackup(source.displayName) { host.openInput(source) }
                }
            },
            restore = { ref ->
                val source = sourceOf(ref)
                val host = koin.get<BackupHost>()
                // The Welcome screen's restore, minus its picker: errors are reported and Welcome is released the same way.
                restorePickedBackup(
                    pick = { source },
                    restore = { koin.get<BackupControl>().restoreAppDatabaseFromSourceWithUI(host, it) },
                    reportError = { message, cause -> koin.get<BackupControl>().reportFailure(host, message, cause) },
                    fallbackError = { koin.get<net.bible.sharedcore.platform.CoreStrings>().errorOccurred },
                    afterRestore = { afterIncomingRestore(navController.currentDestination?.route, welcome.afterRestore) },
                )
            },
            install = { refs, complete ->
                appHosts.installZip.open(
                    action = net.bible.android.view.activity.installzip.INSTALL_ZIP_ACTION_VIEW,
                    uris = refs,
                    onResult = { complete() },
                )
            },
        )
        platform.receiveIncomingFiles(
            open = { refs, complete -> router.route(refs, complete) },
            onFailure = {
                koin.get<net.bible.sharedcore.platform.UserNotifier>()
                    .showError(koin.get<net.bible.sharedcore.platform.CoreStrings>().errorOccurred)
            },
        )
    }
}

/** Holds the one [HostReadingHost] for the app's lifetime so leaving and re-entering reading keeps the sessions. */
private class ReadingHostHolder(
    private val labelResults: NavResultChannel<ManageLabelsResult>,
    private val readingResults: HostReadingResults,
    /** The app's label-assign sheet (issue #4201), for the reading navigator's label chooser. */
    private val labelAssignSheet: () -> LabelAssignSheetOpener?,
) {
    private var host: HostReadingHost? = null

    /** The destination's back press, routed to the host's back chain once the host exists. */
    val backRoute = ReadingBackRoute()

    /** The app's current strings: the host reads them per use, so a language change shows without rebuilding the host. */
    private var currentStrings: Strings? = null

    fun updateStrings(strings: Strings) {
        currentStrings = strings
    }

    fun closeSheetsIfCreated() { host?.hostState?.closeModalOverlays() }

    fun get(platform: AppHostPlatform, shell: HostNavShell, koin: Koin, nightObserver: HostNightModeObserver, strings: Strings): HostReadingHost =
        host ?: HostReadingHost(
            HostReadingReady.scope, shell, koin, platform.readingHost, koin.get<NightModeState>(), nightObserver.dark, nightObserver.monochrome,
            { currentStrings ?: strings },
            labelResults = labelResults,
            readingResults = readingResults,
            labelAssignSheet = labelAssignSheet,
        ).also {
            host = it
            backRoute.chain = it.backChain
            HostRootLinks.attachReading(it.navigator, it::openSearchStrongs, it::openSearchRequest)
            HostReadingWindows.bind(it, HostReadingReady.scope, koin, koin.get<NightModeState>(), platform.paneEngine)
        }
}

/**
 * The reading destination's content: a spinner until [HostReadingReady] has run (the Welcome path gets here before
 * it), then the shared [ReadingHost] with the iOS pane factory. A failure is logged and leaves the spinner (nothing
 * to retry from here).
 */
@Composable
private fun HostReadingDestination(
    platform: AppHostPlatform,
    shell: HostNavShell,
    table: StringTable,
    strings: Strings,
    koin: Koin,
    nightObserver: HostNightModeObserver,
    holder: ReadingHostHolder,
    onDebugReady: () -> Unit,
) {
    val ready by produceState<Boolean?>(null) {
        value = try {
            HostReadingReady.ensure(table)
            true
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Throwable) {
            nsLog("IosApp: reading not ready: ${e.stackTraceToString()}")
            false
        }
    }
    if (ready == false) {
        // Reading cannot start: leave to Welcome (honest and recoverable) instead of an endless spinner.
        LaunchedEffect(Unit) { shell.showWelcome() }
    }
    if (ready != true) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
            AbIndeterminateCircularProgress()
        }
        return
    }
    // Debug-only `-openRef <osisRef>` (no-op in release / without the argument). Do not remove: AppUITests'
    // lifecycle tests launch with it and assert John 3 before saving and relaunching their own workspace.
    LaunchedEffect(Unit) {
        platform.debugArgs.openRefOnce()
        onDebugReady()
    }
    holder.updateStrings(strings)
    val host = remember { holder.get(platform, shell, koin, nightObserver, strings) }
    val icons = rememberIosReadingIcons()
    val paneIcons = rememberIosPaneIcons()
    val deps = remember(host) { host.deps(icons, paneIcons) }
    val paneFactory = remember { platform.readingPaneFactory() }
    val switchGeneration = HostReadingWindows.switchGeneration
    LaunchedEffect(switchGeneration) {
        androidx.compose.runtime.withFrameNanos { }
        androidx.compose.runtime.withFrameNanos { }
        HostReadingWindows.releaseSpares(switchGeneration)
    }
    // The host theme wraps the whole app; the reading view adds the fail-closed link routing around its HTML text.
    MeasureReadingOffsets(host)
    HideStatusBarInFullScreen(host)
    KeepScreenOnWhileReading(koin, remember { hostSettingsChanges() }, platform)
    TiltScrollWhileReading(koin, platform)
    FailClosedLinkRouting(koin.get<ExternalLinks>()) {
        val density = LocalDensity.current
        val topInset = if (host.fullScreen.state.value) with(density) { fullScreenReadingTopInsets().getTop(density).toDp() } else 0.dp
        CompositionLocalProvider(LocalReadingPane provides paneFactory, LocalReadingTopSafeInset provides topInset) {
            net.bible.sharedui.reading.ReadingShortcutInput(platform::onReadingKeyEvent) { shortcutModifier ->
                ReadingHost(deps, Modifier.testTag("reading-host").then(shortcutModifier))
            }
        }
    }
}

/**
 * Feeds the real layout into the document offsets: the bottom safe-area inset (home indicator) in dp = CSS px, read from
 * the same `WindowInsets.navigationBars` the reading rail pads itself with, and the on-screen keyboard, which shrinks the
 * reading column (#4436). The other terms (agent log,
 * speak bar) are reported by the host's own slots; the host pushes `set_offsets` to every window when the sum changes,
 * and when the container size changes (rotation: the bottom window can change while the inset stays the same).
 */
@Composable
private fun MeasureReadingOffsets(host: HostReadingHost) {
    val density = LocalDensity.current
    val bottomPx = WindowInsets.navigationBars.getBottom(density)
    // Only through `WindowInsets.ime`: on a Mac it is corrected to 0 (`MacWindowInsets`); a desktop host has none.
    // On iOS it can also outlive the keyboard, so it only counts while the system shows one.
    val keyboardShown by softwareKeyboardShown()
    val imePx = if (keyboardShown) WindowInsets.ime.getBottom(density) else 0
    val searchFieldFocused by host.searchFieldFocused.collectAsState()
    val containerSize = LocalWindowInfo.current.containerSize
    // Full screen removes the toolbar that pads the top; the notch / island safe area stays (see ReadingOffsets.top),
    // and so does the Mac's window-controls band, which the iOS host moves out of the safe area for the toolbar.
    val topPx = if (host.fullScreen.state.value) fullScreenReadingTopInsets().getTop(density) else 0
    SideEffect {
        host.offsets.setSystemTopInset(topPx / density.density)
        host.offsets.setSystemBottomInset(bottomPx / density.density)
        host.offsets.setKeyboard(imePx, bottomPx, searchFieldFocused)
        host.offsets.setContainerSize(containerSize.width, containerSize.height)
    }
    // The offsets outlive this route: a keyboard that was up when the user left must not shorten the next first layout.
    DisposableEffect(host) { onDispose { host.offsets.setKeyboard(0, 0, searchFieldFocused = false) } }
}

/**
 * The status bar follows full screen only while the reading route is composed: other screens reached from full screen
 * (settings, search results) get it back, and returning to reading hides it again if full screen is still on.
 */
@Composable
private fun HideStatusBarInFullScreen(host: HostReadingHost) {
    val fullScreen = host.fullScreen.state.value
    DisposableEffect(fullScreen) {
        host.platform.setStatusBarHidden(fullScreen)
        onDispose { host.platform.setStatusBarHidden(false) }
    }
}

/**
 * Keep-screen-on (`screen_keep_on_pref`) only while the reading route is composed and the app is active:
 * `idleTimerDisabled` is set from [ReadingKeepScreenOn] and reset on leaving reading and when backgrounding.
 */
@Composable
private fun KeepScreenOnWhileReading(koin: Koin, settingsChanges: kotlinx.coroutines.flow.Flow<String>, platform: AppHostPlatform) {
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        val settings = koin.get<AppSettings>()
        val keepOn = ReadingKeepScreenOn(
            read = { settings.getBoolean("screen_keep_on_pref", false) },
            apply = { platform.setIdleTimerDisabled(it) },
        )
        val stopLifecycle = platform.lifecycle.observe(listOf(HostLifecycleEvent.Active, HostLifecycleEvent.ResignActive)) {
            keepOn.setActive(it == HostLifecycleEvent.Active)
        }
        // screen_keep_on_pref lives in the database-backed settings: its writes arrive through SettingsStore.changes.
        val watch = watchSettingKeys(settingsChanges, setOf("screen_keep_on_pref"), scope) { keepOn.refresh() }
        keepOn.setReading(true)
        onDispose {
            stopLifecycle()
            watch.cancel()
            keepOn.setReading(false)
        }
    }
}

/**
 * Tilt scroll (`enableTiltToScroll`) only while the reading route is composed and the app is active: the motion
 * updates stop when the app resigns active / backgrounds and restart (with a fresh neutral pose) on becoming active.
 */
@Composable
private fun TiltScrollWhileReading(koin: Koin, platform: AppHostPlatform) {
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        val tilt = platform.newTiltScroll(koin)
        val stopLifecycle = platform.lifecycle.observe(
            listOf(HostLifecycleEvent.Active, HostLifecycleEvent.ResignActive, HostLifecycleEvent.Background),
        ) { tilt.setAppActive(it == HostLifecycleEvent.Active) }
        tilt.start(scope)
        onDispose {
            stopLifecycle()
            tilt.stop()
        }
    }
}

/**
 * Android saves the workspace in `onPause`; iOS may kill a backgrounded app, so the same save runs when the app
 * resigns active / enters the background, inside a background task so the writes finish before suspension.
 */
@Composable
private fun SaveWorkspaceOnBackground(koin: Koin, platform: AppHostPlatform) {
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        val save: () -> Unit = {
            var task = platform.invalidBackgroundTaskId
            fun endTask() {
                if (task != platform.invalidBackgroundTaskId) {
                    val id = task
                    task = platform.invalidBackgroundTaskId
                    platform.endBackgroundTask(id)
                }
            }
            task = platform.beginBackgroundTask { endTask() }
            scope.launch {
                try {
                    HostWorkspaceSaver.saveNow(koin)
                } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    nsLog("IosApp: saving the workspace failed: ${e.stackTraceToString()}")
                } finally {
                    endTask()
                }
            }
        }
        val stopLifecycle = platform.lifecycle.observe(listOf(HostLifecycleEvent.ResignActive, HostLifecycleEvent.Background)) { save() }
        onDispose { stopLifecycle() }
    }
}

/**
 * Reports a system appearance change to [observer] while the app is in the foreground (a change while backgrounded is
 * picked up by the observer's own become-active refresh). The observer decides whether anything changed and, if so,
 * re-sends the page config without a reload.
 */
@Composable
private fun ReportSystemAppearance(observer: HostNightModeObserver) {
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    LaunchedEffect(systemDark) { observer.refresh() }
}
