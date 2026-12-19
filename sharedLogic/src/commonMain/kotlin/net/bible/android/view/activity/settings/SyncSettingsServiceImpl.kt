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
package net.bible.android.view.activity.settings

import net.bible.sharedcore.settings.SkipGapResult
import kotlinx.coroutines.IO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.bible.android.control.activity.ActivityKind
import net.bible.android.control.event.UserMessages
import net.bible.service.cloudsync.CloudSync
import net.bible.service.cloudsync.CloudAdapterFactory
import net.bible.service.cloudsync.SyncableDatabaseDefinition
import net.bible.service.cloudsync.SyncSettingsCategories
import net.bible.service.cloudsync.SyncSettingsPlatform
import net.bible.service.cloudsync.DocumentSyncProvider
import net.bible.service.cloudsync.normalizeSyncServerUrl
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import net.bible.service.cloudsync.documents.computeDocumentSyncSummary
import net.bible.service.cloudsync.webdav.WebDavConfig
import net.bible.service.cloudsync.webdav.Propagation
import net.bible.service.cloudsync.webdav.formatFingerprint
import net.bible.sharedcore.cloud.DocumentSyncStarter
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.webdav.WebDavUrl
import net.bible.sharedcore.settings.ApplyResult
import net.bible.sharedcore.settings.Choice2
import net.bible.sharedcore.settings.DocSyncSummaryData
import net.bible.sharedcore.settings.SyncCategoryKeys
import net.bible.sharedcore.settings.SyncSettingsService
import net.bible.sharedcore.settings.SyncSettingsSnapshot

/** Snapshot and settings routing; the host supplies its observation and durable-write scopes. */
class SyncSettingsServiceImpl(
    private val scope: CoroutineScope,
    private val writeScope: CoroutineScope,
    private val documentSettings: DocumentSyncSettings,
    private val cloudSync: CloudSync,
    private val adapters: CloudAdapterFactory,
    private val categories: SyncSettingsCategories,
    private val documents: DocumentSyncProvider,
    private val starter: DocumentSyncStarter,
    private val platform: SyncSettingsPlatform,
    private val strings: CoreStrings,
    private val environment: AppEnvironment,
    private val notifyDatabaseRestored: () -> Unit,
    private val notificationPermission: net.bible.sharedcore.platform.NotificationPermission? = null,
    private val progressTracker: net.bible.service.cloudsync.documents.DocumentSyncProgressTracker? = null,
    private val runningState: (() -> StateFlow<Boolean>)? = null,
    /** The categories with a stored, not yet executed join decision; defaults to [CloudSync.queuedJoins]. */
    private val queuedJoinsState: (() -> StateFlow<Set<SyncableDatabaseDefinition>>)? = null,
) : SyncSettingsService {
    private val queuedJoins: StateFlow<Set<SyncableDatabaseDefinition>> get() = queuedJoinsState?.invoke() ?: cloudSync.queuedJoins

    /** Handle failures inside each child so neither UI nor durable-write scopes are cancelled. */
    private fun CoroutineScope.launchSettings(
        start: CoroutineStart = CoroutineStart.DEFAULT,
        action: suspend () -> Unit,
    ) = launch(start = start) {
        try {
            action()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            net.bible.sharedcore.log.Log.e("SyncSettingsService", "Unable to update sync settings", e)
        }
    }

    private val documentMutationMutex = Mutex()
    private val _snapshot = MutableStateFlow(SyncSettingsSnapshot(
        adapter = "", adapterChoices = emptyList(), adapterSummary = "", adapterEnabled = false,
        cloudInfoSummary = null, serverUrl = "", username = "", password = "", folderPath = "",
        credsVisible = false, credsEnabled = false, resetVisible = false, cloudInfoVisible = false,
        categoryEnabled = emptyMap(), categorySummary = emptyMap(), documentsEnabled = false,
        documentCategoryVisible = false, autoDownload = true, autoUpload = true, autoDelete = true,
        wifiOnly = true, autoTogglesVisible = false, wifiOnlyVisible = false,
    ))
    override val snapshot: StateFlow<SyncSettingsSnapshot> = _snapshot.asStateFlow()

    private fun transferSummary(): String? {
        val progress = progressTracker?.state?.value
        return when {
            progress != null && progress.status != net.bible.sharedcore.cloud.DocumentSyncProgressStatus.IDLE ->
                strings.documentSyncStatus(progress, progress.initials)
            runningState?.invoke()?.value == true -> strings.documentSyncTransferRunning
            else -> null
        }
    }

    private val watcher = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Stops the join-state watcher; for a host whose scopes have no [Job] to end it with (tests). */
    fun close() = watcher.cancel()

    init {
        refresh()
        // The "waiting for the current synchronization" summary follows the stored join decisions.
        // Not a child of [scope]: a never-ending child would make "join all children" waits (and a host that counts
        // children) hang; it is cancelled with [scope] instead (a host scope without a Job lives as long as the
        // process, like the service itself). On Default, never Unconfined: CloudSync updates the flow while holding
        // its join-state lock, and an unconfined collector would run build() inside that lock.
        // The handlers sit on app-lifetime jobs: dispose them when the watcher ends, or every service instance leaks one.
        val handles = listOfNotNull(
            scope.coroutineContext[Job]?.invokeOnCompletion { watcher.cancel() },
            writeScope.coroutineContext[Job]?.invokeOnCompletion { watcher.cancel() },
        )
        watcher.coroutineContext[Job]?.invokeOnCompletion { handles.forEach { it.dispose() } }
        watcher.launch { queuedJoins.drop(1).collect { refresh() } }
        // A patch gap found or closed by a pass (also a background one) shows or hides its skip row.
        watcher.launch { cloudSync.patchGaps.drop(1).collect { refresh() } }
        progressTracker?.let { tracker ->
            scope.launchSettings { tracker.state.collect { _snapshot.update { it.copy(documentTransferSummary = transferSummary()) } } }
        }
        runningState?.let { state ->
            scope.launchSettings { state().collect { _snapshot.update { it.copy(documentTransferSummary = transferSummary()) } } }
        }
    }

    private val isWebDav get() = cloudSync.adapterId == "WEBDAV"
    private val webDavState get() = platform.webDavState

    /** Row keys stay `cloud_sync_*`; WebDAV stores its own copy under `webdav_sync_*`. */
    private fun storageKey(rowKey: String) =
        if (isWebDav && rowKey.startsWith("cloud_sync_")) rowKey.replaceFirst("cloud_sync_", "webdav_sync_") else rowKey

    private fun adapterSummary(): String {
        val current = cloudSync.adapterId
        if (!cloudSync.adapterAvailable) return strings.syncAdapterUnavailable
        var result = strings.syncIntroduction
        if (current == "GOOGLE_DRIVE") result += " " + strings.syncDriveIntroduction(environment.isDiscrete)
        val chosen = strings.syncAdapterSummary(adapters.displayName(current))
        // Signed in: the active backend leads, so a small screen's clipped summary still names it.
        return if (cloudSync.signedIn) "$chosen\n\n$result" else "$result $chosen"
    }

    private fun categorySummary(cat: SyncableDatabaseDefinition, enabled: Boolean, lastSynchronized: Long?): String {
        // A stored join decision waits for the next pass (and its mutex): say so instead of the content text.
        if (enabled && cat in queuedJoins.value) return strings.syncWaitingForPass
        val lastSyncStr = lastSynchronized?.let {
            ".\n\n" + strings.syncLastUpdated(platform.formatSyncTime(it))
        } ?: ""
        return "${strings.syncCategoryContents(cat.name)}$lastSyncStr"
    }

    private suspend fun build(cloudInfoSummary: String? = null): SyncSettingsSnapshot {
        val signedIn = cloudSync.signedIn
        val available = cloudSync.adapterAvailable
        val isCloudSyncEnabled = available && categories.syncEnabled
        val isGoogleDrive = cloudSync.adapterId == "GOOGLE_DRIVE"
        val documentsEnabled = available && documentSettings.enabled
        val displayed = SyncCategoryKeys.DISPLAY.map { SyncableDatabaseDefinition.nameToCategory[it.removePrefix("sync_enable_").uppercase()]!! }
        val lastSynchronized = displayed.associateWith { if (available) categories.lastSynchronized(it) else null }
        val certPin = if (isWebDav) webDavState.certPin else null
        return SyncSettingsSnapshot(
            adapter = cloudSync.adapterId,
            adapterChoices = cloudSync.adapterChoices.map { Choice2(it.value, it.label) },
            adapterSummary = adapterSummary(),
            adapterEnabled = !signedIn,
            cloudInfoSummary = cloudInfoSummary,
            serverUrl = platform.credential(storageKey("cloud_sync_server_url")),
            username = platform.credential(storageKey("cloud_sync_username")),
            password = platform.credential(storageKey("cloud_sync_password")),
            folderPath = platform.credential(storageKey("cloud_sync_folder_path")),
            credsVisible = available && !isGoogleDrive,
            credsEnabled = !signedIn,
            resetVisible = isCloudSyncEnabled && signedIn,
            cloudInfoVisible = isCloudSyncEnabled && signedIn,
            categoryEnabled = SyncCategoryKeys.DISPLAY.associateWith { key ->
                available && categories.enabled(SyncableDatabaseDefinition.nameToCategory[key.removePrefix("sync_enable_").uppercase()]!!)
            },
            categorySummary = SyncCategoryKeys.DISPLAY.associateWith { key ->
                val cat = SyncableDatabaseDefinition.nameToCategory[key.removePrefix("sync_enable_").uppercase()]!!
                categorySummary(cat, available && categories.enabled(cat), lastSynchronized[cat])
            },
            documentsEnabled = documentsEnabled,
            documentTransferSummary = transferSummary(),
            documentCategoryVisible = signedIn,
            autoDownload = documentSettings.autoDownload,
            autoUpload = documentSettings.autoUpload,
            autoDelete = documentSettings.autoDelete,
            wifiOnly = documentSettings.wifiOnly,
            autoTogglesVisible = documentsEnabled,
            wifiOnlyVisible = documentsEnabled,
            serverUrlHint = (if (isWebDav) platform.webDavServerUrlHint else platform.nextcloudServerUrlHint).ifBlank { null },
            httpsOnly = isWebDav,
            certificateVisible = certPin != null,
            certificateEnabled = !signedIn,
            certificateSummary = certPin?.let { formatFingerprint(it.sha256).take(23) + "…" } ?: "",
            patchGaps = if (!available) emptyMap() else {
                val held = cloudSync.patchGaps.value
                SyncCategoryKeys.DISPLAY.mapNotNull { key ->
                    val cat = SyncableDatabaseDefinition.nameToCategory[key.removePrefix("sync_enable_").uppercase()]!!
                    held[cat]?.takeIf { categories.enabled(cat) }?.let { key to it }
                }.toMap()
            },
        )
    }

    private fun SyncSettingsSnapshot.withCurrentDocumentSettings(): SyncSettingsSnapshot {
        val enabled = cloudSync.adapterAvailable && documentSettings.enabled
        return copy(
            documentsEnabled = enabled,
            autoDownload = documentSettings.autoDownload,
            autoUpload = documentSettings.autoUpload,
            autoDelete = documentSettings.autoDelete,
            wifiOnly = documentSettings.wifiOnly,
            autoTogglesVisible = enabled,
            wifiOnlyVisible = enabled,
            documentTransferSummary = transferSummary(),
        )
    }

    private suspend fun publishRefresh(refreshed: SyncSettingsSnapshot) {
        // Category reads may have suspended before a document mutation. Project at publication,
        // under the mutation lock, rather than restoring the document fields captured by build().
        documentMutationMutex.withLock {
            _snapshot.update { refreshed.withCurrentDocumentSettings() }
        }
    }

    override fun refresh() {
        scope.launchSettings {
            documentSettings.ensureLoaded()
            publishRefresh(build())
            if (categories.syncEnabled && cloudSync.signedIn) {
                val mb = cloudSync.bytesUsed() / (1024.0 * 1024)
                publishRefresh(build(
                    cloudInfoSummary = strings.syncCloudInfo(platform.formatDecimal2(mb)),
                ))
            }
        }
    }

    override suspend fun signIn(): Boolean {
        if (cloudSync.signedIn) return true
        // Another sign-in may hold the mutex: wait for it instead of reporting a silent failure. A genuine failure is
        // reported to the user by CloudSync.signIn itself (a dialog; a user cancel is deliberately quiet).
        return cloudSync.signIn(waitForExisting = true) == true
    }

    override suspend fun scanDocuments(): DocSyncSummaryData {
        documentSettings.ensureLoaded()
        val items = withContext(Dispatchers.IO) { documents.get().scan() }
        val summary = computeDocumentSyncSummary(items, documentSettings.blockList.all())
        return DocSyncSummaryData(
            uploadInitials = summary.uploadInitials,
            downloadInitials = summary.downloadInitials,
            uploadBytes = summary.uploadBytes,
            downloadBytes = summary.downloadBytes,
        )
    }

    override suspend fun applyCategoryChanges(changes: Map<String, Boolean>, onProbed: () -> Unit): ApplyResult {
        fun category(key: String) = requireNotNull(SyncableDatabaseDefinition.nameToCategory[key.removePrefix("sync_enable_").uppercase()]) { "Unknown sync category $key" }
        val ons = changes.filterValues { it }.keys.map(::category).toSet()
        val offs = changes.filterValues { !it }.keys.map(::category)
        if (ons.isNotEmpty()) {
            if (!cloudSync.adapterAvailable) {
                UserMessages.errorNotification(strings.syncAdapterUnavailable, showReportButton = false, kind = ActivityKind.SYNC)
                return ApplyResult.SignInFailed
            }
            if (!signIn()) return ApplyResult.SignInFailed
        }
        offs.forEach {
            categories.setEnabled(it, false)
            cloudSync.dropStoredJoin(it)
        }
        if (ons.isEmpty()) {
            refresh()
            return ApplyResult.Applied
        }
        cloudSync.pinAdapterOnEnable()
        notificationPermission?.let { permission -> writeScope.launchSettings { permission.ensureAsked() } }
        var later = false
        val planned = try {
            // Enables the categories itself (after marking them awaiting), and turns them off again on cancel.
            cloudSync.planJoins(ons, onProbed, enable = true, onLater = { later = true })
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // planJoins already turned the ons off again; tell the user instead of failing silently.
            net.bible.sharedcore.log.Log.e("SyncSettingsService", "Planning the cloud join failed", e)
            UserMessages.errorNotification(strings.syncError, showReportButton = true, kind = ActivityKind.SYNC, cause = e)
            return ApplyResult.Cancelled
        } finally {
            refresh()
        }
        // A tap outside the plan decided nothing: the categories stay on, and a pass started now would only ask again.
        if (planned && !later) {
            // Only the decisions this Apply stored are ours to drop afterwards (a racing second Apply may replace them).
            val tokens = ons.associateWith { cloudSync.storedJoinToken(it) }
            // A stored decision does not run by itself: wait for any running pass, then start a fresh one that takes
            // the decisions (it also syncs the categories that needed no decision). Detached: it outlives the screen.
            writeScope.launchSettings {
                cloudSync.waitUntilFinished()
                cloudSync.start()
                cloudSync.waitUntilFinished()
                // A decision the pass did not execute (probe failed, pass could not run) must not wait for a later
                // background pass to act on it unasked.
                tokens.forEach { (category, token) -> cloudSync.dropStoredJoinIfSame(category, token) }
                notifyDatabaseRestored()
                refresh()
            }
        }
        return if (planned) ApplyResult.Applied else ApplyResult.Cancelled
    }

    /** Loaded snapshots mutate before the caller refreshes; cold mutations queue across the load. */
    private fun mutateDocuments(mutation: () -> Unit) {
        writeScope.launchSettings(start = CoroutineStart.UNDISPATCHED) {
            documentMutationMutex.withLock {
                documentSettings.ensureLoaded()
                mutation()
                // Loaded mutations are visible even while unrelated category metadata is pending.
                _snapshot.update { it.withCurrentDocumentSettings() }
                refresh()
            }
        }
    }

    override fun setDocumentsEnabled(summary: DocSyncSummaryData) {
        if (!cloudSync.adapterAvailable) return
        notificationPermission?.let { permission ->
            writeScope.launchSettings {
                try {
                    permission.ensureAsked()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    net.bible.sharedcore.log.Log.e("SyncSettingsService", "Unable to request notification permission", e)
                }
            }
        }
        mutateDocuments {
            documentSettings.enabled = true
            starter.start(summary.uploadInitials, summary.downloadInitials)
        }
    }

    override fun disableDocuments() = mutateDocuments {
        documentSettings.enabled = false
    }

    override fun setDocumentSyncToggle(key: String, value: Boolean) = mutateDocuments {
        when (key) {
            "sync_documents_auto_download" -> documentSettings.autoDownload = value
            "sync_documents_auto_upload" -> documentSettings.autoUpload = value
            "sync_documents_auto_delete" -> documentSettings.autoDelete = value
            "sync_documents_wifi_only" -> documentSettings.wifiOnly = value
        }
    }

    override fun setText(key: String, rawValue: String): Boolean {
        val value = if (key == "cloud_sync_server_url") normalizeSyncServerUrl(rawValue) else rawValue
        if (key == "cloud_sync_server_url") {
            val valid = if (isWebDav) WebDavUrl.validate(value) else {
                validNextcloudUrl(value)
            }
            if (!valid) return false
        }
        val changed = platform.credential(storageKey(key)) != value
        platform.setCredential(storageKey(key), value)
        // A new value may still be wrong: the next automatic sign-in that fails must say so again (#4266).
        if (changed) cloudSync.endSignInFailureStreak()
        // A different server/folder invalidates the collection-mtime calibration.
        if (isWebDav && (key == "cloud_sync_server_url" || key == "cloud_sync_folder_path")) {
            webDavState.propagation = Propagation.UNKNOWN
        }
        // A pin is bound to its host: after a host change it can never match, so drop it.
        if (isWebDav && key == "cloud_sync_server_url") {
            val pin = webDavState.certPin
            if (pin != null && WebDavConfig(value, "", "", "").host != pin.host) webDavState.certPin = null
        }
        return true
    }

    private fun validNextcloudUrl(value: String): Boolean =
        value.startsWith("https://", ignoreCase = true) &&
            platform.isValidUrl(value) && !value.endsWith("/login") && value.none { it.isWhitespace() }

    /** Nextcloud accepts https only, on every platform and also on the local network; true for an otherwise well-formed http address. */
    override fun plainHttpRefused(url: String): Boolean {
        val value = normalizeSyncServerUrl(url)
        return !isWebDav && value.startsWith("http://", ignoreCase = true) &&
            platform.isValidUrl(value) && !value.endsWith("/login") && value.none { it.isWhitespace() }
    }

    override fun forgetCertificate() {
        webDavState.certPin = null
    }

    override fun setAdapter(value: String) {
        if (value !in adapters.available) return
        cloudSync.adapterId = value
    }

    override suspend fun resetSync() {
        cloudSync.signOut()
    }

    override suspend fun skipPatchGap(categoryKey: String, shown: Any): SkipGapResult {
        val category = SyncableDatabaseDefinition.nameToCategory[categoryKey.removePrefix("sync_enable_").uppercase()] ?: return SkipGapResult.FAILED
        val gaps = (shown as? List<*>)?.filterIsInstance<net.bible.service.cloudsync.PatchGap>() ?: return SkipGapResult.FAILED
        // The applied patches reach the open views through the same listeners as in any pass.
        return cloudSync.skipPatchGaps(category, gaps)
    }

    override fun formatEnableDocumentsMessage(summary: DocSyncSummaryData): String {
        if (summary.isEmpty) return strings.documentSyncNothing
        val parts = buildList {
            if (summary.uploadCount > 0) add(
                if (summary.uploadBytes > 0)
                    strings.documentSyncUploadSize(summary.uploadCount, platform.formatFileSize(summary.uploadBytes))
                else strings.documentSyncUpload(summary.uploadCount)
            )
            if (summary.downloadCount > 0) add(
                if (summary.downloadBytes > 0)
                    strings.documentSyncDownloadSize(summary.downloadCount, platform.formatFileSize(summary.downloadBytes))
                else strings.documentSyncDownload(summary.downloadCount)
            )
        }
        var m = parts.joinToString("\n")
        if (documentSettings.wifiOnly && environment.isMeteredNetwork) {
            m += "\n" + strings.documentSyncWifiWaiting
        }
        return m
    }
}
