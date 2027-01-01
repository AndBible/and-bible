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
package net.bible.sharedui.assembly

import net.bible.sharedui.app.settings.LegacyDataImport
import net.bible.sharedui.ios.startup.legacy.IosLegacyDataImport
import net.bible.sharedui.ios.startup.legacy.legacyMigrationControl
import net.bible.service.legacymigration.IosLegacyPlatform
import net.bible.sharedcore.platform.secrets.IosKeychainSecretStore
import kotlinx.cinterop.ExperimentalForeignApi
import net.bible.android.control.buildSharedBindings
import net.bible.android.control.link.LinkPlatform
import net.bible.android.control.page.GlobalTextDisplaySettingsSource
import net.bible.android.control.page.KeyChooserLauncher
import net.bible.android.control.page.window.SettingLabels
import net.bible.android.control.page.window.WindowSettingsPicker
import net.bible.android.control.search.SearchTextHighlighter
import net.bible.android.control.speak.SpeakPlatform
import net.bible.android.control.speak.SpeakSettingsStore
import net.bible.android.control.speak.SpeakSetupProblem
import net.bible.android.database.SettingsBundle
import net.bible.android.database.SettingsLevel
import net.bible.service.common.GlobalTextDisplaySettingsStore
import net.bible.service.db.DatabaseContainer
import net.bible.service.format.SaxTextPolicy
import net.bible.service.history.HistoryPlatform
import net.bible.service.llm.LlmStrings
import net.bible.service.llm.agent.AgentPlatform
import net.bible.service.sword.ContentSource
import net.bible.service.sword.HtmlToPlainText
import net.bible.sharedcore.ai.AgentPermissionController
import net.bible.sharedcore.http.DownloadHttp
import net.bible.sharedcore.http.IosHttpClients
import net.bible.sharedcore.http.KtorDownloadHttp
import net.bible.sharedcore.llm.http.KtorLlmHttpTransport
import net.bible.sharedcore.llm.http.LlmHttpTransport
import net.bible.sharedcore.log.nsLog
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.AppDirectories
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.DateTimeFormats
import net.bible.sharedcore.platform.IosAppEnvironment
import net.bible.sharedcore.platform.IosDateTimeFormats
import net.bible.sharedcore.platform.IosDeviceSettings
import net.bible.sharedcore.platform.IosReadingPlanSource
import net.bible.sharedcore.platform.MarkdownRenderer
import net.bible.sharedcore.platform.UserNotifier
import net.bible.sharedcore.platform.search.IosSearchIndexingRunner
import net.bible.sharedcore.platform.secrets.SecretStore
import net.bible.sharedcore.platform.speak.IosAudioFocus
import net.bible.sharedcore.readingplan.ReadingPlanSource
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedlogic.addons.SharedAddonCatalog
import net.bible.sharedlogic.addons.SharedAddonScanner
import net.bible.sharedlogic.addons.SharedCollectionPackSource
import net.bible.sharedlogic.addons.SharedPromptPackSource
import net.bible.sharedlogic.platform.AddonCatalog
import net.bible.sharedlogic.platform.DistributedPlanCatalog
import net.bible.sharedlogic.platform.EpubStoreEdge
import net.bible.sharedlogic.platform.FirstLoadEdge
import net.bible.sharedlogic.platform.LabelNameStrings
import net.bible.sharedlogic.platform.LocalCalendar
import net.bible.sharedlogic.platform.LocaleSupport
import net.bible.sharedlogic.platform.ManualInstallFolderEnabler
import net.bible.sharedlogic.platform.MyDocumentStoreEdge
import net.bible.sharedlogic.platform.NightModeState
import net.bible.sharedlogic.platform.PlatformLocales
import net.bible.sharedlogic.platform.CollectionPackSource
import net.bible.sharedlogic.platform.PromptPackSource
import net.bible.sharedlogic.platform.ReadOnlyModuleDbOpener
import net.bible.sharedlogic.platform.SearchIndexScheduler
import net.bible.sharedlogic.platform.SentenceBreaker
import net.bible.sharedlogic.platform.ios.IosAgentPlatform
import net.bible.sharedlogic.platform.ios.IosContentSource
import net.bible.sharedlogic.platform.host.HostEpubStoreEdge
import net.bible.sharedlogic.platform.host.HostFirstLoadEdge
import net.bible.sharedlogic.platform.host.HostHistoryPlatform
import net.bible.sharedlogic.platform.host.HostKeyChooserLauncher
import net.bible.sharedlogic.platform.host.HostLinkPlatform
import net.bible.sharedlogic.platform.ios.IosLocalCalendar
import net.bible.sharedlogic.platform.ios.IosLocaleSupport
import net.bible.sharedlogic.platform.host.HostMarkdownRenderer
import net.bible.sharedlogic.platform.host.HostMyDocumentStoreEdge
import net.bible.sharedlogic.platform.ios.IosNightModeState
import net.bible.sharedlogic.platform.ios.IosPlatformLocales
import net.bible.sharedlogic.platform.host.HostReadOnlyModuleDbOpener
import net.bible.sharedlogic.platform.host.HostSearchIndexScheduler
import net.bible.sharedlogic.platform.ios.IosSentenceBreaker
import net.bible.sharedlogic.platform.ios.IosSpeakPlatform
import net.bible.sharedlogic.platform.ios.IosSpeakSettingsStore
import net.bible.sharedlogic.platform.host.HostUserNotifier
import net.bible.sharedlogic.platform.host.HostWindowSettingsPicker
import net.bible.sharedlogic.search.CommonSearchHighlighter
import net.bible.sharedlogic.settings.DatabaseAppSettings
import net.bible.sharedlogic.settings.TextDisplayPrefItems
import net.bible.sharedlogic.text.CommonHtmlToPlainText
import net.bible.sharedui.components.AppToasts
import net.bible.sharedui.host.app.HostRootLinks
import net.bible.sharedui.host.reading.HostReadingExtras
import net.bible.sharedui.strings.keyed.KeyedCoreStrings
import net.bible.sharedui.strings.keyed.KeyedDistributedPlanCatalog
import net.bible.sharedui.strings.keyed.KeyedLabelNameStrings
import net.bible.sharedui.strings.keyed.KeyedLlmStrings
import net.bible.sharedui.strings.keyed.KeyedSettingLabels
import net.bible.sharedui.strings.keyed.SharedTextDisplayPrefItems
import net.bible.sharedui.strings.keyed.keyedSpeakPhrases
import okio.Path
import org.crosswire.common.util.WebResource
import org.crosswire.jsword.book.Books
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.dsl.onClose
import net.bible.sharedui.host.ports.HostHelpDialogs
import net.bible.sharedui.host.ports.HostReadingExtrasImpl

/**
 * Where the app keeps its files and what it was told by its host.
 *
 * Production passes nothing: databases, Application Support and Documents are the real sandbox directories and the
 * UI language is `locale_pref`, else the first preferred iOS language the string tables have, else English (C4).
 *
 * Tests pass a temporary [root]; below it live `Documents/` (with `Documents/sword`, the module folder),
 * `AppSupport/` (the app's private files) and `databases/` ([DOCUMENTS_DIR], [SUPPORT_DIR], [DATABASES_DIR]).
 * [uiLanguage] pins the language of the string tables. [repositories] is the download-site map; null reads
 * `repositories.txt` from the app bundle (the same file as Android's `R.raw.repositories`), tests pass an empty
 * `PropertyMap`. [secretStore] is a test seam, null in the app.
 */
class IosAppConfig(
    val root: Path? = null,
    val uiLanguage: String? = null,
    val repositories: org.crosswire.common.util.PropertyMap? = null,
    /** TESTS ONLY: replaces the Keychain-backed store (an unsigned simulator test binary cannot reach the keychain). */
    internal val secretStore: net.bible.sharedcore.platform.secrets.SecretStore? = null,
) {
    companion object {
        const val DOCUMENTS_DIR = "Documents"
        const val SUPPORT_DIR = "AppSupport"
        const val DATABASES_DIR = "databases"
    }
}

/**
 * The iOS platform half of the Koin graph: one definition for each port the shared definitions need, except
 * Stream D's (`CloudAdapterFactory`, `SyncSettingsPlatform`, `DocumentSyncStarter`, `SyncScheduler`), which phase 1
 * leaves unbound. Builds a NEW `Module` on every call (a `Module` caches its singletons). The set of bound port types
 * is declared in [IOS_BOUND_PORT_TYPES]; `IosAssemblyTest.boundPortListMatchesTheModule` keeps both in step.
 */
fun buildIosPlatformBindings(config: IosAppConfig): Module = buildIosPlatformBindings(config, IosPlatformParts(config))

/** `IosPlatformBindings` + the shared bindings (+ [extra], e.g. test doubles): what `startKoin` loads on iOS. */
fun buildIosCoreModule(config: IosAppConfig, extra: List<Module> = emptyList()): Module =
    buildIosCoreModule(config, extra, IosPlatformParts(config))

internal fun buildIosCoreModule(config: IosAppConfig, extra: List<Module>, parts: IosPlatformParts): Module = module {
    includes(buildIosPlatformBindings(config, parts), buildSharedBindings(), *extra.toTypedArray())
}

@OptIn(ExperimentalForeignApi::class)
internal fun buildIosPlatformBindings(config: IosAppConfig, parts: IosPlatformParts): Module {
    // One scanner for both add-on ports, so a clearCaches() on the catalog also reloads the prompt packs.
    // It applies the same add-on filter as Android's AndBibleAddons, and is also the one catalog behind the font
    // chooser, fonts.css and the BibleView config (bound below), so they cannot disagree or rescan per request.
    val scanner = SharedAddonScanner(books = {
        Books.installed().getBooks(
            net.bible.service.sword.AndBibleAddonFilter { org.koin.mp.KoinPlatform.getKoin().get<AppEnvironment>().versionNumber },
        )
    })
    val promptPacks = SharedPromptPackSource(scanner)
    val collectionPacks = SharedCollectionPackSource(scanner)

    return module {
        // --- device, sandbox and settings
        single { parts.deviceSettings }
        single { scanner }
        single<SecretStore> { parts.secrets }
        single { parts.environment }
        single<AppEnvironment> { get<IosAppEnvironment>() }
        single<AppDirectories> { parts.directories }
        // #3973: a repository transfer runs inside a UIKit background task, so a short app switch does not stop it.
        single<net.bible.android.control.download.DownloadKeepAlive> { IosDownloadKeepAlive }
        single<AppSettings> { DatabaseAppSettings({ DatabaseContainer.instance.settingsStore }, { IosAppStartup.databasesOpen }) }
        single<net.bible.sharedcore.platform.ActivityMenuDefault> { net.bible.sharedcore.platform.ActivityMenuDefault { true } }
        single { net.bible.android.control.activity.SystemNotificationsPreference(get(), defaultEnabled = true) }
        single<net.bible.sharedcore.platform.NotificationPermission> { iosNotificationPermission(get(), get()) }
        single<net.bible.sharedcore.settings.NotificationsDenied> { net.bible.sharedcore.settings.NotificationsDenied { iosNotificationsDenied() } }
        single<net.bible.sharedcore.settings.NotificationSettingsLink> { net.bible.sharedcore.settings.NotificationSettingsLink { net.bible.sharedui.ios.ports.IosSystemScreens().openNotificationSettings() } }
        single<net.bible.sharedcore.platform.NativeNotifier> { IosNativeNotifier() }
        single<IosForegroundObserverFactory> { IosForegroundObserverFactory { IosNotificationForegroundObserver(onChanged = it) } }
        single {
            val koin = getKoin()
            IosNotificationRuntime(
                center = get(), notifier = get(), requests = get(), preference = get(), observerFactory = get(),
                attentionText = { koin.get<LlmStrings>().agentActivityAttentionNeeded },
                tracker = get(),
                documentSyncNoticeText = { koin.get<CoreStrings>().documentSyncNotificationStatus(it) },
                documentSyncNoticeTitle = { koin.get<CoreStrings>().documentSyncActivityTitle },
                finishedText = { koin.get<CoreStrings>().notificationFinished },
            )
        } onClose { it?.close() }
        single { get<IosNotificationRuntime>().policy }
        single {
            val preference = get<net.bible.android.control.activity.ActivityMenuPreference>()
            net.bible.android.control.activity.BackgroundErrorRouter(
                // `-activityMenuOff` (debug builds): UI tests that prove the dialog path.
                enabled = { !IosDebugLaunchArgs.hasLaunchFlag("-activityMenuOff") && preference.enabled.value },
                sync = get(),
                toastText = { get<HostStringTableHolder>().current.fmt("activity_failed_toast", it) },
            )
        }

        // --- strings (retained wrappers read the current language per access)
        single { parts.stringTableHolder }
        single<CoreStrings> { KeyedCoreStrings { get<HostStringTableHolder>().current } }
        single<LlmStrings> { KeyedLlmStrings { get<HostStringTableHolder>().current } }
        single<LabelNameStrings> { KeyedLabelNameStrings { get<HostStringTableHolder>().current } }
        single<net.bible.android.control.widget.WidgetStrings> { net.bible.sharedui.strings.keyed.KeyedWidgetStrings { get<HostStringTableHolder>().current } }
        single { net.bible.sharedui.platform.widget.IosWidgetSnapshotWriter(get(), get(), get(), get()) } onClose { it?.close() }
        single<SettingLabels> { KeyedSettingLabels { get<HostStringTableHolder>().current } }
        single<DistributedPlanCatalog> { KeyedDistributedPlanCatalog { get<HostStringTableHolder>().current } }
        single<TextDisplayPrefItems> {
            SharedTextDisplayPrefItems(
                strings = { parts.strings },
                contentSource = { get() },
                windowControl = { get() },
                documentControl = { get() },
                settings = { get() },
                backgroundImages = { scanner.backgroundImages().mapValues { it.value.name } },
                installedFonts = { scanner.fonts() },
            )
        }
        single<net.bible.sharedlogic.platform.BackgroundImageCatalog> { get<AddonCatalog>() as SharedAddonCatalog }

        // --- locale, calendar, text
        single<DateTimeFormats> { IosDateTimeFormats() }
        single<LocalCalendar> { IosLocalCalendar() }
        single<PlatformLocales> { IosPlatformLocales(languageTagProvider = { resolveDeviceLanguageTag(parts.deviceSettings, ::iosPreferredLanguages) }) }
        single<LocaleSupport> { IosLocaleSupport }
        single<SentenceBreaker> { IosSentenceBreaker }
        single<HtmlToPlainText> { CommonHtmlToPlainText }
        single<SearchTextHighlighter> { CommonSearchHighlighter }
        single<SaxTextPolicy> { SaxTextPolicy.MODERN }
        single<MarkdownRenderer> { HostMarkdownRenderer() }

        // --- content and storage
        single<ReadingPlanSource> { IosReadingPlanSource() }
        single<ContentSource> { IosContentSource() }
        single<ReadOnlyModuleDbOpener> { HostReadOnlyModuleDbOpener() }
        single<FirstLoadEdge> { HostFirstLoadEdge }
        single<EpubStoreEdge> { HostEpubStoreEdge }
        single<MyDocumentStoreEdge> { HostMyDocumentStoreEdge }
        single<PromptPackSource> { promptPacks }
        single<CollectionPackSource> { collectionPacks }
        single<AddonCatalog> { SharedAddonCatalog(scanner, promptPacks, collectionPacks) }
        single<SearchIndexScheduler> {
            val runner = IosSearchIndexingRunner()
            HostSearchIndexScheduler({ cancelBuild, build -> runner.run(cancelBuild, build) }, get<AppCoroutineScope>())
        }
        single<ManualInstallFolderEnabler> { ManualInstallFolderEnabler { } } // no manual install folders on iOS

        // --- network
        single { IosHttpClients() }
        single<DownloadHttp> { KtorDownloadHttp(get<IosHttpClients>().downloadClient) { WebResource.getTimeout() } }
        single<LlmHttpTransport> { KtorLlmHttpTransport(get<IosHttpClients>()::clientFor) }

        // --- speak, agent, notifications
        single<SpeakSettingsStore> { IosSpeakSettingsStore(parts.deviceSettings) }
        single<SpeakPlatform> {
            IosSpeakPlatform(
                audioFocus = IosAudioFocus(),
                phrases = { tag -> keyedSpeakPhrases(hostStringTable(tag.replace('_', '-'))) },
                problemText = { problem ->
                    parts.strings.text(
                        when (problem) {
                            SpeakSetupProblem.ENGINE_NOT_AVAILABLE -> "tts_engine_not_available"
                            SpeakSetupProblem.LANGUAGE_NOT_AVAILABLE -> "tts_lang_not_available"
                            SpeakSetupProblem.AUDIO_FOCUS_DENIED -> "tts_audio_focus_denied"
                        },
                    )
                },
                notifier = get(),
                settings = get(),
                earconFiles = IosSpeakPlatform.earconFiles(parts.bundleResourcePath),
                isDiscrete = { parts.deviceSettings.getBoolean("discrete_mode", false) },
                neutralTitle = { parts.strings.text("app_name_calculator") },
                bringToFront = HostRootLinks::bringReadingToFront,
            )
        }
        single<UserNotifier> { HostUserNotifier(get<AppDialogController>(), okText = { parts.strings.text("okay") }, onInfo = { message, long -> AppToasts.show(message, long) }) }
        single<AgentPlatform> {
            IosAgentPlatform(get(), get<AppDialogController>(), get<AgentPermissionController>(), { parts.strings.text(it) })
        }
        single<NightModeState> { IosNightModeState(parts.deviceSettings) }
        single<LegacyDataImport> {
            IosLegacyDataImport(
                control = legacyMigrationControl(IosLegacyPlatform(IosKeychainSecretStore())),
                dialogs = get<AppDialogController>(),
                table = { get<HostStringTableHolder>().current },
                settings = parts.deviceSettings,
            )
        }

        // --- reading UI ports: routed through the shared root ([HostRootLinks] once the app root and reading host exist)
        single<GlobalTextDisplaySettingsSource> {
            val scope = this
            object : GlobalTextDisplaySettingsSource {
                override val current get() = scope.get<GlobalTextDisplaySettingsStore>().current
            }
        }
        single<WindowSettingsPicker> {
            val scope = this
            HostWindowSettingsPicker(
                dialogs = get<AppDialogController>(),
                title = { window, type ->
                    val repository = window.windowRepository
                    // Android's bundle for the picker rows: workspace level, the window's own settings in the workspace slot.
                    val bundle = SettingsBundle(
                        level = SettingsLevel.WORKSPACE,
                        workspaceId = repository.id,
                        workspaceName = repository.name,
                        workspaceSettings = window.pageManager.textDisplaySettings,
                        globalSettings = scope.get<GlobalTextDisplaySettingsStore>().current,
                    )
                    scope.get<TextDisplayPrefItems>().item(bundle, type).title ?: type.name
                },
                text = { parts.strings.text(it) },
            )
        }
        single<net.bible.sharedui.app.ports.TextShare> { net.bible.sharedui.ios.ports.IosTextShare() }
        single<HostReadingExtras> {
            val holder = get<HostStringTableHolder>()
            val currentTable = { holder.current }
            HostReadingExtrasImpl(
                helpDialogs = HostHelpDialogs(
                    get<AppDialogController>(), currentTable,
                    { net.bible.sharedui.ios.ports.iosBundledHtml(it) }, { net.bible.sharedui.ios.ports.iosBundleVersionName() },
                ),
                strings = { net.bible.sharedui.strings.iosStrings { holder.current.tag } },
                ask = get<AppDialogController>()::await,
                scope = get<AppCoroutineScope>(),
                textShare = get<net.bible.sharedui.app.ports.TextShare>(),
                report = { cause -> net.bible.sharedui.ios.report.IosBugReport(currentTable()).report(cause) },
            )
        }
        single<KeyChooserLauncher> { HostKeyChooserLauncher(HostRootLinks::startKeyChooser) }
        single<LinkPlatform> {
            val koinScope = this
            HostLinkPlatform(
                openRoute = HostRootLinks::openRoute,
                searchStrongs = HostRootLinks::searchStrongsInReadingView,
                // Android mails an error report; without a bound HostReadingExtras (H2) the error is logged only.
                reportError = {
                    koinScope.getOrNull<HostReadingExtras>()?.reportJsError()
                        ?: nsLog("LinkPlatform.reportJsError: no iOS error report flow yet")
                },
            )
        }
        single<HistoryPlatform> { HostHistoryPlatform(isOnReading = HostRootLinks::isOnReadingScreen, leave = HostRootLinks::leaveCurrentScreen) }
    }
}
