package net.bible.android.control

import net.bible.android.common.resource.AndroidResourceProvider
import net.bible.android.common.resource.ResourceProvider
import net.bible.android.control.search.SearchHighlighter
import net.bible.android.control.search.SearchTextHighlighter
import net.bible.android.platform.AndroidDocumentSyncStarter
import net.bible.sharedcore.cloud.DocumentSyncStarter
import net.bible.android.view.activity.speak.actionbarbuttons.SpeakActionBarButton
import net.bible.android.view.activity.speak.actionbarbuttons.SpeakStopActionBarButton
import net.bible.android.platform.AndroidReadingPlanSource
import net.bible.android.platform.AndroidHistoryPlatform
import net.bible.android.platform.AndroidLinkPlatform
import net.bible.android.control.link.LinkPlatform
import net.bible.sharedcore.readingplan.ReadingPlanSource
import net.bible.service.common.CommonUtils
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.service.sword.mydocument.MarkdownToXhtml
import net.bible.sharedcore.platform.DateTimeFormats
import net.bible.sharedcore.platform.MarkdownRenderer
import net.bible.sharedcore.platform.UserNotifier
import net.bible.android.platform.AndroidCoreStrings
import net.bible.android.platform.AndroidDateTimeFormats
import net.bible.android.platform.AndroidUserNotifier
import org.koin.android.ext.koin.androidContext
import net.bible.service.history.HistoryPlatform
import org.koin.core.module.dsl.bind
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.bind
import org.koin.dsl.binds
import org.koin.dsl.module
import org.koin.dsl.onClose

/**
 * The bindings that stay in `:app`: everything that needs an Android context, an Android class or a non-domain view class.
 * Builds a NEW Koin `Module` on every call (see [buildCoreModule]).
 */
fun buildPlatformBindings() = module {
    single<net.bible.android.control.activity.ActivityReporter> {
        val koin = getKoin()
        net.bible.android.control.report.AndroidActivityReporter({ koin.get<net.bible.sharedcore.platform.AppCoroutineScope>() })
    }
    // ResourceProvider interface binding (was ApplicationModule.provideResourceProvider)
    singleOf(::AndroidResourceProvider) { bind<ResourceProvider>() }
    single<net.bible.sharedcore.http.DownloadHttp> {
        net.bible.sharedcore.http.KtorDownloadHttp(get<net.bible.android.platform.AndroidHttpClients>().downloadClient) {
            org.crosswire.common.util.WebResource.getTimeout()
        }
    }
    single<net.bible.android.control.speak.SpeakSettingsStore> { net.bible.android.platform.AndroidSpeakSettingsStore() }

    single<net.bible.sharedcore.platform.NotificationPermission> { net.bible.sharedcore.platform.NoNotificationPermission }
    single<AppSettings> { CommonUtils.settings }
    // In-app activity status is on by default on every flavor (#4157); explicit choices still win.
    single<net.bible.sharedcore.platform.ActivityMenuDefault> { net.bible.sharedcore.platform.ActivityMenuDefault { true } }
    single<MarkdownRenderer> { MarkdownToXhtml }
    single<net.bible.sharedcore.platform.secrets.SecretStore> { net.bible.android.platform.AndroidSecretStore(CommonUtils.realSharedPreferences) }
    single<net.bible.service.llm.agent.AgentPlatform> { net.bible.android.platform.AndroidAgentPlatform() }
    single<net.bible.service.cloudsync.SyncSettingsPlatform> { net.bible.android.platform.AndroidSyncSettingsPlatform(androidContext()) }
    single<net.bible.service.cloudsync.CloudAdapterFactory> { net.bible.android.platform.AndroidCloudAdapterFactory(androidContext()) }
    single { net.bible.android.platform.AndroidSyncScheduler(androidContext()) }
    single { net.bible.android.view.activity.page.SyncNetworkState() }
    single {
        val koin = getKoin()
        val network = get<net.bible.android.view.activity.page.SyncNetworkState>()
        val context = androidContext()
        val notifier = get<UserNotifier>()
        net.bible.service.cloudsync.SyncNowPorts(
            saveWorkspace = {
                val repository = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                    koin.get<net.bible.android.control.page.window.WindowControl>().windowRepository.also {
                        it.saveIntoDb(false)
                    }
                }
                repository.persistence.awaitPersisted()
            },
            // #4272: the device's current connectivity, not the reading host's callback flag, which is only as fresh as
            // the last callback a live host received.
            // Below N no callback ever sets the flag: let the sync's own transport errors decide there.
            networkAvailable = {
                net.bible.android.platform.currentNetworkAvailable(context) {
                    android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.N || network.available
                }
            },
            noNetwork = { notifier.showInfo(context.getString(net.bible.android.activity.R.string.sync_now_no_network)) },
            awaitWorkspacePersisted = {
                val repository = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                    koin.get<net.bible.android.control.page.window.WindowControl>()
                        .currentWindowRepositoryOrNull?.takeIf { it.initialized }
                }
                repository?.persistence?.awaitPersisted()
            },
        )
    }
    single<net.bible.sharedcore.platform.sync.SyncScheduler> { get<net.bible.android.platform.AndroidSyncScheduler>() }
    // #4025: the shared cloud-sync triggers, one per process so two reading hosts never run two passes. A pass starts the
    // SyncService through CloudSync.start, so the sync notification is unchanged. The scope is the driver's own: closing
    // Koin (tests) cancels its timer and passes.
    single {
        val ports = get<net.bible.service.cloudsync.SyncNowPorts>()
        val koin = getKoin()
        fun cloudSync() = koin.get<net.bible.service.cloudsync.CloudSync>()
        val policy = androidAutomaticSyncPolicy(::cloudSync)
        net.bible.service.cloudsync.SyncTriggerDriver(
            policy = policy,
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO),
            // The workspace save is queued; cloud sync must not apply remote rows before it has landed.
            prepare = ports.saveWorkspace,
            networkAvailable = ports.networkAvailable,
            leaveHandOff = { koin.get<net.bible.android.platform.AndroidSyncScheduler>().startLeave() },
            leaveFallback = {
                koin.get<net.bible.android.platform.AndroidSyncScheduler>().runFallback { userInitiated ->
                    // Signed in is checked after the workspace save: a leave was handed off only when signed in, and an
                    // interactive request may still sign in there.
                    if (!net.bible.service.cloudsync.leaveReadyAfterNetworkWait(ports) { true }) return@runFallback false
                    if (!net.bible.service.cloudsync.awaitLeaveWorkspacePersisted(ports)) return@runFallback false
                    val cloud = cloudSync()
                    val signedIn = cloud.signedIn || (userInitiated && cloud.signIn(waitForExisting = true) == true)
                    if (net.bible.service.cloudsync.leaveEligible(ports, signedIn, "after workspace save")) {
                        net.bible.service.cloudsync.runDatabaseSyncJob(
                            cloud, koin.get(), allowInteraction = userInitiated,
                            backgroundErrors = !userInitiated, reportTransportErrors = userInitiated,
                        )
                    } else false
                }
            },
        )
    } onClose { it?.close() }
    single<DocumentSyncStarter> { AndroidDocumentSyncStarter(androidContext()) }
    single<UserNotifier> { AndroidUserNotifier() }
    single<net.bible.sharedcore.platform.AppDirectories> { net.bible.android.AndroidAppDirectories() }
    // One definition for both ports, not an alias `single<BackgroundImageCatalog> { get<AddonCatalog>() }`: R8 merges
    // both single-implementer interfaces into AndroidAddonCatalog in release builds, so the alias resolved itself
    // (StackOverflowError in BibleApplication.onCreate).
    single { net.bible.android.platform.AndroidAddonCatalog() } binds arrayOf(
        net.bible.sharedlogic.platform.AddonCatalog::class,
        net.bible.sharedlogic.platform.BackgroundImageCatalog::class,
    )
    single<net.bible.sharedlogic.platform.PlatformLocales> { net.bible.android.platform.AndroidPlatformLocales() }
    single<net.bible.sharedlogic.platform.ReadOnlyModuleDbOpener> { net.bible.android.platform.AndroidReadOnlyModuleDbOpener() }
    single<net.bible.sharedlogic.platform.SearchIndexScheduler> { net.bible.android.platform.AndroidSearchIndexScheduler(androidContext()) }
    single<net.bible.sharedlogic.platform.LocalCalendar> { net.bible.android.platform.AndroidLocalCalendar() }
    // G3 ports (LocalCalendar is bound above, G1 + G3 in one class)
    single<net.bible.sharedlogic.platform.FirstLoadEdge> { net.bible.android.platform.AndroidFirstLoadEdge }
    single<net.bible.sharedlogic.platform.EpubStoreEdge> { net.bible.android.platform.AndroidEpubStoreEdge }
    single<net.bible.sharedlogic.platform.MyDocumentStoreEdge> { net.bible.android.platform.AndroidMyDocumentStoreEdge }
    single<net.bible.sharedlogic.platform.PromptPackSource> { net.bible.android.platform.AndroidPromptPackSource }
    single<net.bible.sharedlogic.platform.CollectionPackSource> { net.bible.android.platform.AndroidCollectionPackSource }
    single<net.bible.sharedlogic.platform.LocaleSupport> { net.bible.android.platform.AndroidLocaleSupport }
    single<net.bible.sharedlogic.platform.SentenceBreaker> { net.bible.android.platform.AndroidSentenceBreaker }
    single<net.bible.sharedlogic.platform.NightModeState> { net.bible.android.platform.AndroidNightModeState }
    single<net.bible.sharedlogic.platform.LabelNameStrings> { net.bible.android.platform.AndroidLabelNameStrings(androidContext()) }
    single<net.bible.sharedcore.platform.AppEnvironment> { net.bible.android.platform.AndroidAppEnvironment(androidContext()) }
    single<CoreStrings> { AndroidCoreStrings(androidContext()) }
    single<net.bible.android.control.widget.WidgetStrings> { net.bible.android.platform.AndroidWidgetStrings(androidContext()) }
    single<net.bible.android.control.widget.LocalZone> { net.bible.android.platform.AndroidLocalZone }
    single<net.bible.android.control.page.GlobalTextDisplaySettingsSource> {
        net.bible.android.platform.AndroidGlobalTextDisplaySettingsSource { get() }
    }
    single<net.bible.android.control.page.window.WindowSettingsPicker> {
        net.bible.android.platform.AndroidWindowSettingsPicker(get())
    }
    single<net.bible.android.control.page.window.SettingLabels> { net.bible.android.platform.AndroidSettingLabels() }
    single<net.bible.service.llm.LlmStrings> { net.bible.android.platform.AndroidLlmStrings(androidContext()) }
    single<net.bible.service.sword.HtmlToPlainText> {
        net.bible.service.sword.HtmlToPlainText { net.bible.service.common.htmlToSpan(it).toString() }
    }
    single<net.bible.service.sword.ContentSource> { net.bible.android.platform.AndroidContentSource(androidContext().contentResolver) }
    single<DateTimeFormats> { AndroidDateTimeFormats(androidContext()) }
    single<net.bible.android.control.page.KeyChooserLauncher> {
        net.bible.android.platform.AndroidKeyChooserLauncher { net.bible.android.view.activity.base.CurrentActivityHolder.currentActivity }
    }
    single<HistoryPlatform> { AndroidHistoryPlatform() }
    single<LinkPlatform> { AndroidLinkPlatform() }
    single { net.bible.android.platform.androidSaxTextPolicy() }
    single<ReadingPlanSource> { AndroidReadingPlanSource() }
    single<SearchTextHighlighter> { SearchHighlighter }
    single { net.bible.android.platform.AndroidHttpClients() }
    single<net.bible.sharedcore.llm.http.LlmHttpTransport> {
        net.bible.sharedcore.llm.http.KtorLlmHttpTransport(get<net.bible.android.platform.AndroidHttpClients>()::clientFor)
    }
    single<net.bible.sharedlogic.settings.TextDisplayPrefItems> { net.bible.android.platform.AndroidTextDisplayPrefItems() }
    singleOf(::SpeakActionBarButton)
    singleOf(::SpeakStopActionBarButton)
    single<net.bible.android.control.speak.SpeakPlatform> { net.bible.android.platform.AndroidSpeakPlatform(androidContext()) }
    single<net.bible.sharedlogic.platform.ManualInstallFolderEnabler> {
        net.bible.sharedlogic.platform.ManualInstallFolderEnabler(net.bible.service.sword.SwordEnvironmentInitialisation::enableDefaultAndManualInstallFolder)
    }
    single<net.bible.sharedlogic.platform.DistributedPlanCatalog> { net.bible.android.platform.AndroidDistributedPlanCatalog() }
}

/**
 * The policy of Android's automatic sync passes (open, interval, network restore; [net.bible.service.cloudsync.SyncTriggerDriver]).
 * Nobody asked for these passes, so they sign in like iOS and desktop do: in the background, silently, with no
 * sign-in-failed dialog. Only a user action (Sync now, the sync settings) may prompt or report a failed sign-in (#4266).
 */
internal fun androidAutomaticSyncPolicy(
    cloudSync: () -> net.bible.service.cloudsync.CloudSync,
    syncEnabled: () -> Boolean = { CommonUtils.isCloudSyncEnabled },
) = net.bible.service.cloudsync.BackgroundSyncPolicy(
    syncEnabled = syncEnabled,
    replacing = { net.bible.service.db.DatabaseContainer.replacing },
    intervalSeconds = {
        CommonUtils.settings.getLong("cloud_sync_interval", net.bible.service.cloudsync.DEFAULT_CLOUD_SYNC_INTERVAL_SECONDS)
    },
    lastSynchronizedMs = { CommonUtils.settings.getLong("globalLastSynchronized", 0L) },
    nowMs = System::currentTimeMillis,
    signedIn = { cloudSync().signedIn },
    signIn = { cloudSync().signIn(background = true) },
    startSync = { cloudSync().start() },
)
