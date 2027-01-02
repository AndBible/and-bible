package net.bible.android.control

import kotlinx.coroutines.flow.map
import net.bible.android.control.backup.BackupControl
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.bookmark.BookmarkJsActions
import net.bible.android.control.activity.ActivityCenter
import net.bible.android.control.activity.DownloadActivitySource
import net.bible.android.control.activity.JobActivitySource
import net.bible.android.control.activity.SyncActivitySource
import net.bible.android.control.download.DownloadControl
import org.crosswire.jsword.book.Books
import net.bible.android.control.link.LinkControl
import net.bible.android.control.navigation.DocumentBibleBooksFactory
import net.bible.android.control.navigation.NavigationControl
import net.bible.android.control.page.CurrentPageManager
import net.bible.android.control.page.PageControl
import net.bible.android.control.page.toolbar.ToolbarStateServiceImpl
import net.bible.android.control.page.window.WindowCommandsImpl
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.page.window.WindowStateServiceImpl
import net.bible.android.control.page.window.WorkspacePersistence
import net.bible.android.control.progress.ProgressJsActions
import net.bible.android.control.progress.ReadingProgressServiceImpl
import net.bible.android.control.readingplan.ReadingPlanControl
import net.bible.android.control.search.BibleSearchServiceImpl
import net.bible.android.control.search.SearchControl
import net.bible.android.control.search.SearchIndexServiceImpl
import net.bible.android.control.speak.AdvancedSpeakSettings
import net.bible.android.control.speak.SpeakControl
import net.bible.android.control.speak.SpeakSettingsServiceImpl
import net.bible.android.control.speak.SpeakTransportServiceImpl
import net.bible.android.control.versification.BibleTraverser
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.android.control.widget.ControlSpeakWidgetSource
import net.bible.android.control.widget.ControlVerseWidgetSources
import net.bible.android.control.widget.SpeakWidgetSource
import net.bible.android.control.widget.SpeakWidgetStateProducer
import net.bible.android.control.widget.VerseCandidates
import net.bible.android.control.widget.VerseWidgetSources
import net.bible.android.view.activity.ai.AgentSessionServiceImpl
import net.bible.android.view.activity.ai.AiSettingsServiceImpl
import net.bible.android.view.activity.ai.DocumentFilterServiceImpl
import net.bible.android.view.activity.ai.LlmModelServiceImpl
import net.bible.android.view.activity.ai.LlmProviderServiceImpl
import net.bible.android.view.activity.ai.PromptServiceImpl
import net.bible.android.view.activity.ai.RawLogServiceImpl
import net.bible.android.view.activity.ai.ReadingLlmServiceImpl
import net.bible.android.view.activity.ai.ToolPermissionServiceImpl
import net.bible.android.view.activity.bookmark.BookmarksServiceImpl
import net.bible.android.view.activity.bookmark.LabelEditServiceImpl
import net.bible.android.view.activity.bookmark.ManageLabelsServiceImpl
import net.bible.android.view.activity.settings.ReadingProgressSettingsServiceImpl
import net.bible.android.view.activity.settings.TextDisplaySettingsServiceImpl
import net.bible.sharedcore.settings.TextDisplaySettingsService
import net.bible.sharedcore.settings.strongsGreekNumbering
import net.bible.android.view.activity.settings.SyncSettingsServiceImpl
import net.bible.sharedcore.settings.ReadingProgressSettingsService
import net.bible.android.view.activity.workspaces.WorkspaceServiceImpl
import net.bible.service.cloudsync.CloudSync
import net.bible.service.cloudsync.CloudSyncProvider
import net.bible.service.cloudsync.DocumentSyncProvider
import net.bible.service.cloudsync.SyncSettingsCategories
import net.bible.service.cloudsync.documents.DocumentSync
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import net.bible.service.common.GlobalTextDisplaySettingsStore
import net.bible.service.common.ReadingProgressSettingsStore
import net.bible.service.common.RecentDocumentsStore
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.readingplan.ReadingPlanRepository
import net.bible.service.device.speak.TextToSpeechServiceManager
import net.bible.service.download.CustomRepositoryServiceImpl
import net.bible.service.download.FakeBookFactory
import net.bible.service.download.KtorManifestFetcher
import net.bible.service.download.ManifestFetcher
import net.bible.service.history.HistoryManager
import net.bible.service.history.HistoryTraversalFactory
import net.bible.service.llm.AiSettings
import net.bible.service.llm.AiSettingsStore
import net.bible.sharedcore.ai.AgentPermissionController
import net.bible.sharedcore.ai.AiSettingsService
import net.bible.sharedcore.ai.DocumentFilterService
import net.bible.sharedcore.ai.LlmModelService
import net.bible.sharedcore.ai.LlmProviderService
import net.bible.sharedcore.ai.PromptService
import net.bible.sharedcore.ai.RawLogService
import net.bible.sharedcore.ai.ToolPermissionService
import net.bible.sharedcore.ai.reading.AgentSessionService
import net.bible.sharedcore.ai.reading.ReadingLlmService
import net.bible.sharedcore.bookmark.BookmarksService
import net.bible.sharedcore.bookmark.LabelEditService
import net.bible.sharedcore.bookmark.ManageLabelsService
import net.bible.sharedcore.download.CustomRepositoryService
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedcore.progress.ReadingProgressService
import net.bible.sharedcore.reading.ToolbarStateService
import net.bible.sharedcore.search.BibleSearchService
import net.bible.sharedcore.search.EpubSearchService
import net.bible.sharedcore.search.SearchIndexService
import net.bible.sharedcore.search.SearchResultsCache
import net.bible.sharedcore.speak.SpeakSettingsService
import net.bible.sharedcore.speak.SpeakTransportService
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.window.WindowCommands
import net.bible.sharedcore.window.WindowStateService
import net.bible.sharedcore.workspaces.WorkspaceService
import net.bible.android.control.document.DocumentControl
import net.bible.android.control.document.DocumentFileDeleter
import net.bible.android.view.activity.search.AndroidEpubSearchService
import net.bible.service.format.SaxTextPolicy
import net.bible.service.readingplan.ReadingPlanTextFileDao
import net.bible.service.sword.SwordContentFacade
import net.bible.service.sword.SwordDocumentFacade
import net.bible.sharedcore.platform.AppDirectories
import net.bible.service.sword.knowledgegraph.KnowledgeGraphNames
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraphService
import net.bible.sharedlogic.platform.AddonCatalog
import net.bible.sharedlogic.platform.DistributedPlanCatalog
import net.bible.sharedlogic.platform.ManualInstallFolderEnabler
import org.koin.core.module.dsl.bind
import org.koin.core.module.dsl.factoryOf
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.bind
import org.koin.dsl.onClose
import org.koin.dsl.module

/**
 * The bindings whose every class lives in a move-readiness domain or a shared module; phase 2 moves this file to
 * `:sharedLogic`. Builds a NEW Koin `Module` on every call (see [buildCoreModule]).
 */
fun buildSharedBindings() = module {
    // DownloadControl (was ApplicationModule.provideDownloadControl)
    single { FakeBookFactory(get()) }
    single {
        DownloadControl(
            get(), get(), get(),
            pendingInstalls = getOrNull<net.bible.sharedcore.settings.DeviceLocalPrefs>()?.let { net.bible.android.control.download.PendingRepoInstalls(it) },
            keepAlive = getOrNull<net.bible.android.control.download.DownloadKeepAlive>() ?: net.bible.android.control.download.DownloadKeepAlive.None,
        )
    }
    single { SwordContentFacade(get(), get(), get(), get(), get(), get<SaxTextPolicy>()) }
    single {
        ReadingPlanTextFileDao(
            source = get(), repository = get(), coreStrings = get(), calendar = get(),
            userPlanFolder = { get<AppDirectories>().manualReadingPlanDir },
            providedPlans = { get<AddonCatalog>().readingPlans },
            // evaluated per lookup: the platform catalog resolves its localized strings when first touched
            distributedPlans = { get<DistributedPlanCatalog>().plans() },
        )
    }
    single {
        DocumentControl(get(), get(), get(), get(), get(), get<AppCoroutineScope>(),
            deleteFiles = DocumentFileDeleter { SwordDocumentFacade.deleteDocument(it) },
            backupDaoProvider = { DatabaseContainer.instance.repoDb.swordDocumentInfoDao() },
            enableManualInstallFolder = { get<ManualInstallFolderEnabler>().enable() })
    }
    single { AndroidEpubSearchService() } bind EpubSearchService::class
    single<ManifestFetcher> { KtorManifestFetcher(get()) }
    singleOf(::CustomRepositoryServiceImpl) { bind<CustomRepositoryService>() }

    single { AdvancedSpeakSettings(get()) }
    single { RecentDocumentsStore(get()) }
    single { AppCoroutineScope() }
    single { OrderedLauncher(get<AppCoroutineScope>()) }
    single {
        GlobalTextDisplaySettingsStore(
            get(),
            { DatabaseContainer.instance.workspaceDb.globalTextDisplaySettingsDao() },
            DatabaseContainer.databaseRestored,
            get<CloudSync>().workspaceRefreshRequired,
            get<AppCoroutineScope>(),
            { DatabaseContainer.instance.workspaceDb.invalidationTracker.createFlow("GlobalTextDisplaySettings").map { Unit } },
        )
    }
    single {
        ReadingProgressSettingsStore(
            get(),
            { DatabaseContainer.instance.progressDb.globalReadingProgressSettingsDao() },
            DatabaseContainer.databaseRestored,
            get<CloudSync>().workspaceRefreshRequired,
            get<AppCoroutineScope>(),
            { DatabaseContainer.instance.progressDb.invalidationTracker.createFlow("GlobalReadingProgressSettings").map { Unit } },
        )
    }
    single {
        WorkspacePersistence(get()) {
            // The DAO is resolved per write: DatabaseContainer.reset()/restore replaces workspaceDb.
            DatabaseContainer.instance.workspaceDb.workspaceDao()
        }
    }
    single<AiSettings> {
        AiSettingsStore(
            { DatabaseContainer.instance.aiSettingsDb.globalAiSettingsDao() }, get(), get(), get(),
            DatabaseContainer.databaseRestored, get<CloudSync>().workspaceRefreshRequired,
            DatabaseContainer.aiLifetime,
            { DatabaseContainer.instance.aiSettingsDb.invalidationTracker.createFlow("GlobalAiSettings").map { Unit } },
        )
    }
    single { ProgressJsActions(get()) }
    single { BookmarkJsActions(get(), get()) }
    single { SyncSettingsCategories(get()) }
    singleOf(::ReadingProgressSettingsServiceImpl) { bind<ReadingProgressSettingsService>() }
    // Explicit (not singleOf): TextDisplaySettingsServiceImpl now takes an optional
    // DetachedWorkspaceEdit? constructor param, which singleOf would try (and fail) to resolve as
    // a Koin dependency. The shared singleton always gets the plain, non-detached instance; a
    // detached instance (workspace-selector settings edit) is constructed separately, never via Koin.
    // `single { ... } bind ...::class` (not `single<TextDisplaySettingsService> { ... }`) keeps the
    // CONCRETE class as the definition's primary type, with the interface as a secondary one --
    // TextDisplaySettingsComposeActivity injects the concrete TextDisplaySettingsServiceImpl (for
    // the HIDELABELS bridge helper, outside the portable interface), same reason as the
    // singleOf(::BookmarksServiceImpl) { bind<BookmarksService>() } pattern (that binding lives in SharedBindings.kt).
    single { TextDisplaySettingsServiceImpl() } bind TextDisplaySettingsService::class
    factory { (scope: kotlinx.coroutines.CoroutineScope) ->
        SyncSettingsServiceImpl(
            scope, get<AppCoroutineScope>(), get(), get(), get(), get(), get(), get(), get(), get(), get(),
            { DatabaseContainer.notifyDatabaseRestored() },
            progressTracker = get(),
            runningState = { get<DocumentSync>().runningState },
            notificationPermission = getOrNull<net.bible.sharedcore.platform.NotificationPermission>(),
        )
    }
    single<CloudSyncProvider> { CloudSyncProvider { get() } }
    single<DocumentSyncProvider> { DocumentSyncProvider { get() } }
    single { net.bible.service.cloudsync.documents.DocumentSyncProgressTracker() }
    single {
        DocumentSyncSettings(
            { DatabaseContainer.instance.documentSyncDb.documentSyncPreferencesDao() },
            { DatabaseContainer.instance.documentSyncDb.cloudListingStateDao() },
            { DatabaseContainer.instance.documentSyncDb.cloudDocumentSyncTimestampDao() },
            get(), get(),
        )
    }
    single { CloudSync(get(), get(), get(), get(), get(), get(), get(), get(), get(),
        getOrNull<net.bible.service.cloudsync.CloudSyncNamespace>()?.value) }
    single { DocumentSync(get(), get(), get(), get(), get(), { get() }) }
    // One definition for both types, not an alias: R8 merges an interface with its only implementer (see
    // AndroidAddonCatalog's binding). The add-ons are listed, and files read, only at refresh().
    single {
        val koin = getKoin()
        KnowledgeGraphService(languages = { koin.get<AddonCatalog>().knowledgeGraphLanguages }) {
            koin.get<AddonCatalog>().knowledgeGraphBases
        }
    } bind KnowledgeGraph::class
    single { val koin = getKoin(); KnowledgeGraphNames { koin.get<KnowledgeGraph>() } }
    single { BookInstallWatcher(get(), get(), get(), get(), get(), get<KnowledgeGraphService>(), get()) }

    // @ApplicationScope singletons
    singleOf(::BibleTraverser)
    singleOf(::NavigationControl)
    single { BackupControl(get(), get(), get(), get(), get(), get(), get()) }
    singleOf(::WindowControl)
    singleOf(::WindowCommandsImpl) { bind<WindowCommands>() }
    singleOf(::WindowStateServiceImpl) { bind<WindowStateService>() }
    // Activity center (#4007): the registry and source adapters. They are plain singles (the module must
    // stay resolvable from just its ports); SharedAppStartup.startActivityCenter() resolves them at startup so work
    // that begins before any UI exists is still recorded. Adapter callbacks may arrive on any thread; ActivityCenter is thread-safe.
    single { ActivityCenter(get<AppCoroutineScope>(), net.bible.android.control.activity.monotonicActivityClock()) }
    // "Open the activity list" requests (#4012): a native notification click on desktop; harmless where nothing emits.
    single { net.bible.android.control.activity.ActivityListRequests() }
    // Platform default (true on every platform since #4157) comes from each platform's bindings as ActivityMenuDefault.
    single { net.bible.android.control.activity.ActivityMenuPreference(get(), get()) }
    single {
        val strings = get<net.bible.sharedcore.platform.CoreStrings>()
        val downloads = get<DownloadControl>()
        DownloadActivitySource(
            get(), downloads.progress,
            // repoIdentity is "<repo>--<initials>": the name captured when the download was requested (first-time
            // downloads are not installed yet), else the installed book's name, else the initials.
            titleOf = { id ->
                downloads.documentName(id) ?: id.substringAfter("--").let { initials -> Books.installed().getBook(initials)?.name ?: initials }
            },
            failedText = { title -> "$title: ${strings.errorDownloading}" },
            // The activity center needs progress without the download screen; DownloadActivitySource.close() releases it.
            startMonitoring = downloads::startMonitoringDownloads,
            stopMonitoring = downloads::stopMonitoringDownloads,
            cancelFor = downloads::cancelActionFor,
        )
    }.onClose { it?.close() }
    single { net.bible.android.control.activity.DocumentSyncActivitySource(get(), get()) { get() } }.onClose { it?.close() }
    single { JobActivitySource(get()).also { it.attach() } }.onClose { it?.detach() }
    single {
        SyncActivitySource(get(), get<CloudSync>().runningChanged) { get<net.bible.sharedcore.platform.CoreStrings>().synchronizing }
    }.onClose { it?.close() }
    single {
        val center = get<ActivityCenter>()
        net.bible.android.control.activity.AgentActivitySource(
            center, net.bible.service.llm.agent.AgentSessionManager.changes,
            net.bible.service.llm.agent.AgentSessionManager::stopAgent,
            { null }, // DAO lookup below runs off the event emitter thread.
            {
                val s = get<net.bible.service.llm.LlmStrings>()
                net.bible.android.control.activity.AgentActivityStrings(
                    s.agentActivityTitle, s::agentActivityTitleIn,
                    { tool -> if (tool.isNullOrBlank()) s.agentActivityWaiting else s.agentActivityWaitingFor(tool) },
                    s.agentActivityFailed,
                )
            },
        ).also { source ->
            source.resolveWorkspaceNames { id ->
                if (DatabaseContainer.ready) DatabaseContainer.instance.workspaceDb.workspaceDao().workspace(id)?.name else null
            }
        }
    }.onClose { it?.close() }
    single {
        val ports = get<net.bible.service.cloudsync.SyncNowPorts>()
        val failures = get<SyncActivitySource>()
        net.bible.service.cloudsync.SyncNow(
            net.bible.service.cloudsync.CloudSyncPort.of(get()) { message ->
                failures.reportFailure(net.bible.android.control.activity.ActivityKind.SYNC, message)
            }, get<DocumentSync>().runningChanged,
            syncSetUp = {
                get<CloudSync>().adapterAvailable && (
                    get<CloudSync>().syncEnabled || get<DocumentSyncSettings>().enabled
                )
            },
            saveWorkspace = ports.saveWorkspace, networkAvailable = ports.networkAvailable,
            replacing = { DatabaseContainer.replacing }, noNetwork = ports.noNetwork, scope = get<AppCoroutineScope>(),
            cloudRunningState = get<CloudSync>().runningState, documentRunningState = get<DocumentSync>().runningState,
            notificationPermission = getOrNull<net.bible.sharedcore.platform.NotificationPermission>(),
        )
    }.onClose { it?.close() }
    single { ToolbarStateServiceImpl(get(), get(), get(), get(), get(), get<CloudSync>().runningChanged) }
        .onClose { it?.close() } bind ToolbarStateService::class
    singleOf(::LinkControl)
    singleOf(::HistoryManager)
    singleOf(::HistoryTraversalFactory)
    singleOf(::BookmarkControl)
    // Add-on bookmark collections (#4162): read-only labels provided by AND_BIBLE add-on modules.
    single {
        val koin = getKoin()
        net.bible.service.addons.collections.AddonCollectionImporter(
            { DatabaseContainer.instance.bookmarkDb }, get(),
            ensureSpecialLabels = { ids -> koin.get<BookmarkControl>().ensureSpecialLabels(ids) },
        )
    }
    single {
        net.bible.service.addons.collections.AddonCollectionReconciler(
            source = get(),
            importer = get(),
            dao = { DatabaseContainer.instance.bookmarkDb.addonCollectionDao() },
            onChanged = { changes -> get<BookmarkControl>().notifyAddonRowsChanged(changes) },
        )
    }
    single {
        net.bible.service.addons.collections.AddonCollectionReconcileDriver(
            get(), get(), get<AppCoroutineScope>(), databaseReplaced = listOf(get<CloudSync>().workspaceRefreshRequired),
        )
    }
    singleOf(::LabelEditServiceImpl) { bind<LabelEditService>() }
    singleOf(::ManageLabelsServiceImpl) { bind<ManageLabelsService>() }
    singleOf(::BookmarksServiceImpl) { bind<BookmarksService>() }
    singleOf(::PageControl)
    single { ReadingPlanControl(inject<SpeakControl>(), get(), get(), get(), get(), get()) }
    single { ReadingPlanRepository(daoProvider = { DatabaseContainer.instance.readingPlanDb.readingPlanDao() }, appScope = get(), calendar = get()) }
    singleOf(::SearchControl)
    singleOf(::BibleSearchServiceImpl) { bind<BibleSearchService>() }
    // F26: shared across SearchResultsComposeActivity recreations (history-revert Back) so returning
    // to results doesn't re-run the Lucene search.
    single { SearchResultsCache(get<AppSettings>()::strongsGreekNumbering) { SwordDocumentFacade.searchIndexesOf(it.translationIds) } }
    singleOf(::SearchIndexServiceImpl) { bind<SearchIndexService>() }
    singleOf(::SpeakSettingsServiceImpl) { bind<SpeakSettingsService>() } onClose { it?.close() }
    singleOf(::SpeakTransportServiceImpl) { bind<SpeakTransportService>() } onClose { it?.close() }
    // Home-screen widgets (#184): WidgetStrings is bound per platform (Android: R.string, iOS: keyed strings).
    single { ControlVerseWidgetSources(get(), get(), get(), get(), get<SaxTextPolicy>(), get(), get()) } bind VerseWidgetSources::class
    single { VerseCandidates(get()) }
    single { ControlSpeakWidgetSource(get(), get(), get(), get(), get(), get(), get<SaxTextPolicy>()) }
        .onClose { it?.close() } bind SpeakWidgetSource::class
    single { SpeakWidgetStateProducer(get<AppCoroutineScope>(), get(), get()) }
        .onClose { it?.close() }
    singleOf(::WorkspaceServiceImpl) { bind<WorkspaceService>() }
    singleOf(::AiSettingsServiceImpl) { bind<AiSettingsService>() }
    singleOf(::LlmProviderServiceImpl) { bind<LlmProviderService>() }
    singleOf(::LlmModelServiceImpl) { bind<LlmModelService>() }
    singleOf(::PromptServiceImpl) { bind<PromptService>() }
    singleOf(::ToolPermissionServiceImpl) { bind<ToolPermissionService>() }
    // Z-early B4: the runtime agent tool-permission prompt bridge. App-wide single (NOT
    // activity-scoped): AgentExecutor asks for permission from a foreground service's coroutine, so
    // the controller must outlive any single Activity — the awaiting request survives an activity
    // recreation, and whichever ComposeReadingViewHost is currently installed renders it.
    single { AgentPermissionController() }
    // Platform-dialog removal (spec D6): the app-wide queue of owner-less dialogs. App-scoped for the
    // same reason as AgentPermissionController above: a request must survive a host swap
    // (StartupActivity -> NavHostComposeActivity) and a service must be able to raise one.
    single { AppDialogController() }
    singleOf(::RawLogServiceImpl) { bind<RawLogService>() }
    singleOf(::ReadingLlmServiceImpl) { bind<ReadingLlmService>() }
    single { AgentSessionServiceImpl() } bind AgentSessionService::class
    singleOf(::DocumentFilterServiceImpl) { bind<DocumentFilterService>() }
    singleOf(::ReadingProgressServiceImpl) { bind<ReadingProgressService>() }
    // SpeakControl's constructor takes a kotlin.Lazy<TextToSpeechServiceManager>, which Koin
    // cannot resolve on its own (singleOf/verify special-case Lazy, but a real get() throws
    // NoDefinitionFoundException). Supply the Lazy wrapper explicitly. It resolves on every access rather
    // than memoizing: TextToSpeechServiceManager is a single, so production sees the same instance either
    // way, but a test that rebinds the manager (SpeakIntegrationTestBase) must reach the SpeakControl an
    // earlier test already created -- a memoized Lazy kept the old manager and hung those tests.
    single {
        val koin = getKoin()
        SpeakControl(object : Lazy<TextToSpeechServiceManager> {
            override val value: TextToSpeechServiceManager get() = koin.get()
            override fun isInitialized() = true
        }, get(), get(), get(), get(), get(), get(), get(), get(), get())
    } onClose { it?.release() }
    singleOf(::DocumentBibleBooksFactory)
    single { TextToSpeechServiceManager(get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), { DatabaseContainer.instance.myDocumentDb.myDocumentDao() }, get()) }

    // Unscoped @Inject-constructor classes
    factoryOf(::CurrentPageManager)
}
