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
package net.bible.service.cloudsync.desktop

import net.bible.android.control.backup.BackupHost
import net.bible.service.cloudsync.BackgroundSyncPolicy
import net.bible.service.cloudsync.CloudAdapterFactory
import net.bible.service.cloudsync.CloudSync
import net.bible.service.cloudsync.SyncableDatabaseDefinition
import net.bible.service.cloudsync.isAvailable
import net.bible.service.cloudsync.CloudSyncNamespace
import net.bible.service.cloudsync.CloudSyncProvider
import net.bible.service.cloudsync.SyncNamespace
import net.bible.service.cloudsync.DEFAULT_CLOUD_SYNC_INTERVAL_SECONDS
import net.bible.service.cloudsync.DocumentSyncProvider
import net.bible.service.cloudsync.SyncSettingsPlatform
import io.ktor.client.HttpClient
import net.bible.service.cloudsync.drive.GOOGLE_DRIVE_HTTP
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import net.bible.service.cloudsync.desktop.drive.LoopbackOAuthBrowser
import net.bible.service.cloudsync.desktop.drive.desktopClient
import net.bible.service.cloudsync.desktop.drive.googleDriveSignInDonePage
import net.bible.service.cloudsync.drive.GoogleDriveRestAdapter
import net.bible.service.cloudsync.drive.createGoogleDriveHttpClient
import net.bible.service.cloudsync.drive.oauth.GoogleOAuthClient
import net.bible.service.cloudsync.drive.oauth.GoogleOAuthClients
import net.bible.service.cloudsync.drive.oauth.PkceGoogleAuth
import net.bible.service.cloudsync.host.HostBackupHost
import net.bible.service.cloudsync.host.HostCloudAdapterFactory
import net.bible.service.cloudsync.host.HostDocumentSyncStarter
import net.bible.service.cloudsync.host.HostSyncStrings
import net.bible.service.cloudsync.host.HostWebDavCertificatePrompt
import net.bible.service.cloudsync.runDatabaseSyncJob
import net.bible.service.db.DatabaseContainer
import net.bible.sharedcore.cloud.DocumentSyncStarter
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.UserNotifier
import net.bible.sharedcore.platform.desktop.DesktopExitTasks
import net.bible.sharedcore.platform.desktop.DesktopLifecycleEvents
import net.bible.sharedcore.platform.desktop.secrets.DesktopSecretStore
import net.bible.sharedcore.platform.desktop.secrets.JavaKeyringBackend
import net.bible.sharedcore.platform.desktop.secrets.KeyringBackend
import net.bible.sharedcore.platform.desktop.sync.DesktopBackgroundRefresh
import net.bible.sharedcore.platform.desktop.sync.DesktopSyncScheduler
import net.bible.sharedcore.platform.files.FileDelivery
import net.bible.sharedcore.platform.files.FilePicker
import net.bible.sharedcore.platform.secrets.SecretStore
import net.bible.sharedcore.platform.sync.BackgroundRefresh
import net.bible.sharedcore.platform.sync.SyncScheduler
import net.bible.sharedcore.settings.DeviceLocalPrefs
import net.bible.sharedcore.ui.dialog.AppDialogController
import okio.Path.Companion.toPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.dsl.onClose
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private const val READY_POLL_MS = 500L

/**
 * The sync namespace (the folder name on the shared backend) of the desktop app. The desktop's own app id
 * (`net.bible.desktop`) would give it a folder of its own, so it would never meet the phone's data; the common namespace of
 * the Android and iOS release builds ([SyncNamespace.SHARED]) is what lets the desktop sync with them.
 *
 * - A packaged build ([versionName] set and not "dev") uses the shared namespace, like a release build.
 * - An unpackaged development run uses the shared namespace plus `.debug`, the folder of Android debug builds, so a developer's
 *   experiments never touch real user data.
 * - [suffixOverride] (system property `andbible.syncNamespaceSuffix`; may be empty) replaces the suffix: ".debug" on a packaged build
 *   for testing, "" to sync with release data from a development run.
 */
fun desktopSyncNamespace(versionName: String?, suffixOverride: String?): String {
    val version = versionName?.trim()
    val suffix = suffixOverride ?: if (!version.isNullOrEmpty() && version != "dev") "" else ".debug"
    return SyncNamespace.SHARED + suffix
}

/**
 * The on-close push: check enabled sync and local DAO changes before any network work or visible status. A quick restart
 * can still be unsigned when the last sync is within the interval; only changed data needs non-interactive sign-in.
 * Null means "nothing done".
 */
internal suspend fun runClosePass(
    enabled: () -> Boolean,
    signedIn: () -> Boolean,
    signIn: suspend () -> Boolean?,
    hasChanges: suspend () -> Boolean,
    push: suspend () -> Boolean,
    onVisibleWork: () -> Unit = {},
): Boolean? {
    if (!enabled() || !hasChanges()) return null
    if (!signedIn()) {
        onVisibleWork()
        if (signIn() != true) return null
    }
    onVisibleWork()
    return push()
}

/**
 * Suspends until sync can really work. `DatabaseContainer.ready` is set BEFORE the container is built and migrated, so it is
 * not enough: [open] (reading `DatabaseContainer.instance`) must also succeed, and [isReady] must still hold after it. The
 * binding's [isReady] also requires the app to be initialised, because the desktop `AppSettings` booleans answer their
 * DEFAULT until then (`DatabaseAppSettings` guard), so a pass before that sees "sync is off" and does nothing until the next
 * interval. A failure is retried every [pollMs]; the caller's cancellation ends the wait.
 */
internal suspend fun awaitDatabasesOpen(isReady: () -> Boolean, open: () -> Unit, pollMs: Long = READY_POLL_MS) {
    while (true) {
        val opened = isReady() && try { open(); true } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
        if (opened && isReady()) return
        delay(pollMs)
    }
}

/** A medium date ("30 Oct 2026") in the default locale, for the certificate prompt (like iOS `certificateDate`). */
internal fun desktopCertificateDate(epochMs: Long): String =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(epochMs))

/**
 * The sync stack of the desktop graph (plan D3c): the OS secret store, the hoisted sync runner and adapter factory over the
 * WebDAV client with certificate pinning, the settings platform, and the [DesktopSyncDriver] that runs the periodic and the
 * on-close passes. `BackupHost` is the hoisted [HostBackupHost] over the `FilePicker` and `FileDelivery` ports that the
 * document stream (D3b) binds. A NEW module is built per call. Everything that needs the open databases is resolved lazily.
 */
fun desktopSyncModule(
    secretBackend: () -> KeyringBackend = { JavaKeyringBackend() },
    openBrowser: suspend (String) -> Boolean = { false },
    googleClient: () -> GoogleOAuthClient? = { GoogleOAuthClients.desktopClient() },
    googleEngine: () -> HttpClientEngine = { OkHttp.create() },
): Module = module {
    single {
        CloudSyncNamespace(desktopSyncNamespace(System.getProperty("andbible.version"), System.getProperty("andbible.syncNamespaceSuffix")))
    }
    single<SecretStore> { DesktopSecretStore.create(get<DeviceLocalPrefs>(), secretBackend) }
    single<SyncSettingsPlatform> {
        DesktopSyncSettingsPlatform(get<DeviceLocalPrefs>(), get<SecretStore>(), nextcloudUrlHint = get<HostSyncStrings>().nextcloudServerUrlHint,
            serverUrlHint = get<HostSyncStrings>().webDavServerUrlHint)
    }
    // ONE loopback browser per module: a second sign-in supersedes a pending one (supersede is JVM-wide anyway).
    single {
        val strings = get<HostSyncStrings>()
        LoopbackOAuthBrowser(
            openBrowser,
            successPage = googleDriveSignInDonePage(strings.googleDriveSignInDone()),
            errorPage = googleDriveSignInDonePage(strings.googleDriveSignInIncomplete()),
        )
    }
    // Ktor does not own an injected engine, so keep it and close it together with the client.
    var driveEngine: HttpClientEngine? = null
    single(GOOGLE_DRIVE_HTTP) { createGoogleDriveHttpClient(googleEngine().also { driveEngine = it }) } onClose {
        it?.close()
        driveEngine?.close()
    }
    single<CloudAdapterFactory> {
        val clientFactory = DesktopWebDavClientFactory()
        val client = googleClient()
        val googleDrive = client?.let { c ->
            { background: Boolean ->
                val http = get<HttpClient>(GOOGLE_DRIVE_HTTP)
                GoogleDriveRestAdapter(
                    PkceGoogleAuth(c, get<LoopbackOAuthBrowser>(), get<SecretStore>(), http, System::currentTimeMillis, interactive = !background),
                    http,
                    signInRequiredMessage = get<HostSyncStrings>().googleDriveSignInRequired,
                )
            }
        }
        DesktopCloudAdapterFactory(
            HostCloudAdapterFactory(
                platform = get<SyncSettingsPlatform>(),
                deviceId = get<AppEnvironment>().deviceIdentifier,
                displayName = get<HostSyncStrings>().adapterDisplayName,
                iCloudStore = { error("iCloud Drive is not available on desktop") },
                signInUi = HostWebDavCertificatePrompt({ get<AppDialogController>() }, get<CoreStrings>(), ::desktopCertificateDate),
                tempDir = get<AppEnvironment>().tmpDir.toPath(),
                clientFactory = clientFactory::create,
                googleDrive = googleDrive,
            ),
        )
    }
    single<DocumentSyncStarter> {
        HostDocumentSyncStarter(
            scope = get<AppCoroutineScope>(),
            documents = DocumentSyncProvider { get() },
            cloudSync = CloudSyncProvider { get() },
            syncErrorMessage = get<HostSyncStrings>().syncError,
            begin = { 0uL },
            end = {},
            invalidTask = ULong.MAX_VALUE,
            tracker = get(),
        )
    }
    single<SyncScheduler> {
        DesktopSyncScheduler(get<AppCoroutineScope>()) { runDatabaseSyncJob(get<CloudSync>(), get<AppSettings>()) }
    }
    single {
        val saver = get<net.bible.service.cloudsync.SyncNowWorkspaceSaver>()
        net.bible.service.cloudsync.SyncNowPorts({ saver.save() }, { true }, {})
    }
    single<BackgroundRefresh> { DesktopBackgroundRefresh() }
    single(createdAtStart = true) {
        val scheduler = get<SyncScheduler>() as DesktopSyncScheduler
        // Databases open AND the app initialised: before that the settings booleans answer their defaults (sync looks off).
        fun appReady() = DatabaseContainer.ready && get<AppEnvironment>().isInitialized
        // The close path also stays away while a backup restore swaps the databases.
        fun closeReady() = appReady() && !DatabaseContainer.replacing
        fun syncEnabled() = get<CloudAdapterFactory>().isAvailable(get<AppSettings>()) &&
            SyncableDatabaseDefinition.ALL.any { it.isSyncEnabled(get<AppSettings>()) }
        DesktopSyncDriver(
            policy = BackgroundSyncPolicy(
                syncEnabled = ::syncEnabled,
                replacing = { DatabaseContainer.replacing },
                intervalSeconds = { get<AppSettings>().getLong("cloud_sync_interval", DEFAULT_CLOUD_SYNC_INTERVAL_SECONDS) },
                lastSynchronizedMs = { get<AppSettings>().getLong("globalLastSynchronized", 0L) },
                nowMs = System::currentTimeMillis,
                signedIn = { get<CloudSync>().signedIn },
                signIn = { get<CloudSync>().signIn(background = true) },
                startSync = {
                    scheduler.startBackgroundDatabaseSync { runDatabaseSyncJob(get<CloudSync>(), get<AppSettings>(), allowInteraction = false) }
                },
                // A pass while the window is open asks the join plan, e.g. for a cloud another device replaced (#4075).
                startForegroundSync = {
                    scheduler.startBackgroundDatabaseSync {
                        runDatabaseSyncJob(get<CloudSync>(), get<AppSettings>(), allowInteraction = false, askJoins = true)
                    }
                },
                stopSync = { result -> scheduler.stop(result) },
            ),
            closePass = { onVisibleWork ->
                runClosePass(
                    onVisibleWork = onVisibleWork,
                    enabled = { closeReady() && syncEnabled() },
                    signedIn = { get<CloudSync>().signedIn },
                    signIn = { get<CloudSync>().signIn(background = true) },
                    hasChanges = { get<CloudSync>().hasChanges() },
                    push = {
                        scheduler.startBackgroundDatabaseSync {
                            runDatabaseSyncJob(get<CloudSync>(), get<AppSettings>(), allowInteraction = false, includeDocuments = false)
                        }.await()
                    },
                )
            },
            exitTasks = get<DesktopExitTasks>(),
            events = get<DesktopLifecycleEvents>(),
            scope = get<AppCoroutineScope>(),
            awaitReady = { awaitDatabasesOpen(::appReady, { DatabaseContainer.instance }) },
            databasesReady = ::closeReady,
            externalPass = { scheduler.runningPass },
        )
    }
    single(createdAtStart = true) {
        // Background errors go to the activity list when the preference is on (#4007); resolved lazily per error.
        DesktopUserMessagesPresenter({ get<UserNotifier>() }, reroute = { message ->
            getOrNull<net.bible.android.control.activity.BackgroundErrorRouter>()?.route(
                message.text.orEmpty(), message.background, message.kind, message.showReportButton, message.cause, message.repeated)
        })
    } onClose { it?.close() }
    single<BackupHost> {
        HostBackupHost(
            get<FilePicker>(), get<FileDelivery>(), { get<AppDialogController>() },
            get<HostSyncStrings>().ok,
            { get<CoreStrings>().errorReport }, { get<CoreStrings>().errorBackup }, { get<CoreStrings>().errorSkip },
        )
    }
}
