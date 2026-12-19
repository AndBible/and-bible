package net.bible.sharedcore.settings

import kotlinx.coroutines.flow.StateFlow

/** Portable mirror of `net.bible.service.cloudsync.documents.DocumentSyncSummary` (no Android types),
 *  so the document-enable pre-scan result can cross the seam into the controller. */
data class DocSyncSummaryData(
    val uploadInitials: List<String>,
    val downloadInitials: List<String>,
    val uploadBytes: Long,
    val downloadBytes: Long,
) {
    val uploadCount get() = uploadInitials.size
    val downloadCount get() = downloadInitials.size
    val isEmpty get() = uploadInitials.isEmpty() && downloadInitials.isEmpty()
}

/**
 * Immutable snapshot the sync-settings screen renders from. The impl gathers it from all FOUR
 * backing stores (realShared creds / DocumentSyncSettings / category.syncEnabled / PreferenceStore
 * adapter) plus derived flags. All visibility/enabled gates and pre-composed summaries live here;
 * the controller never computes them.
 */
data class SyncSettingsSnapshot(
    // -- general category --
    val adapter: String,                       // sync_adapter selected value (CloudAdapters name)
    val adapterChoices: List<Choice2>,         // allEnabled → (name, displayName)
    val adapterSummary: String,                // pre-composed intro + adapter summary
    val adapterEnabled: Boolean,               // !signedIn
    val cloudInfoSummary: String?,             // pre-composed bytes-used; null while loading
    val serverUrl: String,
    val username: String,
    val password: String,
    val folderPath: String,
    val credsVisible: Boolean,                 // !adapterIsGoogleDrive
    val credsEnabled: Boolean,                 // !signedIn
    val resetVisible: Boolean,                 // isCloudSyncEnabled && signedIn
    val cloudInfoVisible: Boolean,             // isCloudSyncEnabled && signedIn
    // -- synchronization categories (key = "sync_enable_<name>") --
    val categoryEnabled: Map<String, Boolean>, // the SyncCategoryKeys.DISPLAY categories
    val categorySummary: Map<String, String>,  // pre-composed contentDescription + last-synced
    val documentsEnabled: Boolean,             // sync_enable_documents state
    // -- document sync sub-category --
    val documentCategoryVisible: Boolean,      // signedIn
    val autoDownload: Boolean,
    val autoUpload: Boolean,
    val autoDelete: Boolean,
    val wifiOnly: Boolean,
    val autoTogglesVisible: Boolean,           // documentsEnabled
    val wifiOnlyVisible: Boolean,              // documentsEnabled
    // -- WebDAV extras (defaults keep other providers unchanged) --
    val serverUrlHint: String? = null,         // shown as the URL row summary while the URL is blank
    val httpsOnly: Boolean = false,            // true → a rejected URL gets the "HTTPS required" message
    val certificateVisible: Boolean = false,   // a TOFU certificate pin exists
    val certificateEnabled: Boolean = true,    // !signedIn
    val certificateSummary: String = "",       // shortened pinned fingerprint
    val documentTransferSummary: String? = null,
    /**
     * The enabled categories whose sync holds back a device with missing patches (#4294): `sync_enable_*` key to an
     * opaque token of the gaps shown, which a confirmed skip hands back so that only those numbers are skipped.
     */
    val patchGaps: Map<String, Any> = emptyMap(),
)

/** The 6 syncable-category keys shown, in classic `sync_settings.xml` order. Documents is a separate row
 *  handled apart. */
object SyncCategoryKeys {
    val DISPLAY = listOf(
        "sync_enable_bookmarks",
        "sync_enable_workspaces",
        "sync_enable_readingplans",
        "sync_enable_mydocuments",
        "sync_enable_ai_settings",
        "sync_enable_progress",
    )
}

/** Outcome of [SyncSettingsService.applyCategoryChanges]. */
enum class ApplyResult {
    /** Every change was made (the ons are enabled and their join is planned and arranged). */
    Applied,
    /** Sign-in failed or the backend is unavailable: nothing was persisted, the changes may be retried. */
    SignInFailed,
    /** The user cancelled the join plan, or planning failed (the user was told): offs are persisted, the ons were turned off again. Nothing is left to retry. */
    Cancelled,
}

/**
 * Seam over the four backing stores + the interactive cloud flows. Interactive methods are `suspend`
 * so the Android impl can run the activity-bound `CloudSync.signIn`; `:sharedCore` never sees an
 * `Activity`. `refresh()` re-reads all stores + derived flags and re-emits the snapshot; the async
 * cloud bytes-used (`CloudSync.bytesUsed()`) is fetched inside `refresh()` on the impl's own scope
 * and lands in `snapshot.cloudInfoSummary` on a follow-up emission.
 */
interface SyncSettingsService {
    val snapshot: StateFlow<SyncSettingsSnapshot>
    fun refresh()

    // Interactive (suspend) — Android impl captures the Activity for the OAuth flow.
    suspend fun signIn(): Boolean
    suspend fun scanDocuments(): DocSyncSummaryData

    // Per-key writers routed to the correct backing store (impl encapsulates routing).
    /**
     * Applies the pending category switches ([changes]: `sync_enable_*` key to the wanted value) as one batch.
     * Signs in first when any value is true ([ApplyResult.SignInFailed], nothing persisted, when that fails). Offs are persisted at once;
     * the ons are enabled and their join planned together (one cloud probe, one decision dialog) via the cloud-sync
     * layer, then a synchronization pass is arranged to execute the stored decisions. [onProbed] is called once the
     * cloud has been probed (the point from which the interactive dialog is the cloud layer's). Returns [ApplyResult.Applied], [ApplyResult.SignInFailed]
     * or [ApplyResult.Cancelled] (the plan was cancelled; the ons are turned off again); a cancellation of the
     * caller also turns the ons off and is rethrown.
     */
    suspend fun applyCategoryChanges(changes: Map<String, Boolean>, onProbed: () -> Unit = {}): ApplyResult
    fun setDocumentsEnabled(summary: DocSyncSummaryData)     // sync_enable_documents ON
    fun disableDocuments()                                   // sync_enable_documents OFF
    fun setDocumentSyncToggle(key: String, value: Boolean)  // sync_documents_auto_* / wifi_only
    fun setText(key: String, value: String): Boolean        // cloud_sync_* (false = URL invalid, not persisted)
    /** True only for a syntactically valid URL rejected by the platform HTTP policy. */
    fun plainHttpRefused(url: String): Boolean = false
    fun setAdapter(value: String)                           // sync_adapter
    fun forgetCertificate()                                  // webdav_sync_cert → clear the TOFU pin
    suspend fun resetSync()                                 // cloud_sync_reset → CloudSync.signOut()
    /**
     * Skips the missing patches of the category [categoryKey] (`sync_enable_*`) after the user confirmed it: the held-back
     * changes of that device are applied and the missing ones never will be on this device (#4294). [shown] is the
     * token from [SyncSettingsSnapshot.patchGaps] the confirmation was shown for.
     */
    suspend fun skipPatchGap(categoryKey: String, shown: Any): SkipGapResult = SkipGapResult.SKIPPED

    /** Localized message for the document-sync enable confirmation dialog (needs Android file-size /
     *  plural formatting), built host-side from [summary]. */
    fun formatEnableDocumentsMessage(summary: DocSyncSummaryData): String
}

/** Host-resolved strings (screen title, category titles, row titles/summaries, dialog messages),
 *  kept out of the controller so translated strings stay in `strings.xml`. Mirrors
 *  [ReadingProgressSettingsLabels]. */
data class SyncSettingsLabels(
    val screenTitle: String,
    // categories
    val generalCat: String,
    val syncCat: String,
    val documentSyncCat: String,
    // general rows
    val adapterTitle: String,
    val resetTitle: String,
    val resetSummary: String,
    val cloudInfoTitle: String,
    val serverUrlTitle: String,
    val usernameTitle: String,
    val passwordTitle: String,
    val folderPathTitle: String,
    val folderPathSummary: String,
    // category rows (titles only; summaries come from the snapshot)
    val bookmarksTitle: String,
    val workspacesTitle: String,
    val readingPlansTitle: String,
    val myDocumentsTitle: String,
    val aiSettingsTitle: String,
    val progressTitle: String,
    val documentsTitle: String,
    val documentsSummary: String,
    val documentsEnabled: String,
    val documentsDisabled: String,
    val documentsIdle: String,
    val formatDocumentsSummary: (String, String) -> String,
    // document-sync sub-rows
    val autoDownloadTitle: String,
    val autoDownloadSummary: String,
    val autoUploadTitle: String,
    val autoUploadSummary: String,
    val autoDeleteTitle: String,
    val autoDeleteSummary: String,
    val wifiOnlyTitle: String,
    val wifiOnlySummary: String,
    val manageTitle: String,
    val manageSummary: String,
    // dialog messages
    val resetConfirmMessage: String,
    val invalidUrlMessage: String,
    val documentsEnableDialogTitle: String,
    // WebDAV certificate row / URL validation
    val certificateTitle: String,
    val forgetCertificateMessage: String,
    val httpsRequiredMessage: String,
    /** Shown when the Server URL field is saved empty (#4228); distinct from [httpsRequiredMessage]. */
    val urlMissingMessage: String,
    // pending category switches (Apply bar, leave and checking dialogs)
    val pendingOn: String,
    val pendingOff: String,
    val pendingChanges: (Int) -> String,
    val applyLabel: String,
    val discardLabel: String,
    val cancelLabel: String,
    val leavePendingTitle: String,
    val checkingCloudTitle: String,
    val checkingCloudText: String,
    // a category held back by missing patches (#4294): its row and the skip confirmation's lead line
    val patchGapTitle: (String) -> String,
    val patchGapSummary: String,
    val skipGapLead: (String) -> String,
    /** A confirmed skip that skipped nothing because the missing changes are not the ones the user confirmed. */
    val skipGapChanged: (String) -> String,
) {
    companion object {
        fun forTest() = SyncSettingsLabels(
            screenTitle = "Device synchronization",
            generalCat = "General settings", syncCat = "Synchronize", documentSyncCat = "Document sync",
            adapterTitle = "Sync provider", resetTitle = "Reset sync", resetSummary = "Sign out and reset",
            cloudInfoTitle = "Cloud info", serverUrlTitle = "Server URL", usernameTitle = "Username",
            passwordTitle = "Password", folderPathTitle = "Folder path", folderPathSummary = "Remote folder",
            bookmarksTitle = "Bookmarks", workspacesTitle = "Workspaces", readingPlansTitle = "Reading plans", myDocumentsTitle = "My documents",
            aiSettingsTitle = "AI settings", progressTitle = "Progress", documentsTitle = "Documents",
            documentsSummary = "Sync installed documents", documentsEnabled = "Enabled", documentsDisabled = "Disabled",
            documentsIdle = "no document transfer running", formatDocumentsSummary = { enabled, status -> "$enabled; $status" },
            autoDownloadTitle = "Auto download", autoDownloadSummary = "Download automatically",
            autoUploadTitle = "Auto upload", autoUploadSummary = "Upload automatically",
            autoDeleteTitle = "Auto delete", autoDeleteSummary = "Delete automatically",
            wifiOnlyTitle = "Wi-Fi only", wifiOnlySummary = "Only over Wi-Fi",
            manageTitle = "Synced documents", manageSummary = "Manage synced documents",
            resetConfirmMessage = "Are you sure you want to reset synchronization?",
            invalidUrlMessage = "Invalid URL",
            documentsEnableDialogTitle = "Enable document sync",
            certificateTitle = "Server certificate", forgetCertificateMessage = "Forget certificate?",
            httpsRequiredMessage = "HTTPS required",
            urlMissingMessage = "URL missing",
            pendingOn = "Will be turned on", pendingOff = "Will be turned off",
            pendingChanges = { n -> if (n == 1) "1 change" else "$n changes" },
            applyLabel = "Apply", discardLabel = "Discard", cancelLabel = "Cancel",
            leavePendingTitle = "Apply your sync changes?",
            checkingCloudTitle = "Checking the cloud…",
            checkingCloudText = "Looking for data that other devices have already synchronized.",
            patchGapTitle = { "Missing changes: $it" },
            patchGapSummary = "Changes from another device are missing on the server. Tap to skip them on this device.",
            skipGapLead = { "Skip the missing changes in “$it”?" },
            skipGapChanged = { "Nothing was skipped in “$it”: the missing changes changed." },
        )
    }
}

/** Which modal the sync screen is currently showing (screen-local, driven by the controller). */
sealed interface SyncDialog {
    data object None : SyncDialog
    data class EnableDocuments(val summary: DocSyncSummaryData, val message: String, val title: String) : SyncDialog
    data class ResetConfirm(val message: String) : SyncDialog
    data class UrlError(val message: String, val httpsRequired: Boolean = false, val urlMissing: Boolean = false) : SyncDialog
    data class ForgetCertificate(val message: String) : SyncDialog
    /**
     * Confirms skipping the missing patches of [categoryKey] (`sync_enable_*`); [message] is the lead line and [shown]
     * the gaps' token when the dialog opened (a pass meanwhile may find more, which this confirmation does not cover).
     */
    data class SkipPatchGap(val categoryKey: String, val message: String, val shown: Any) : SyncDialog
    /** A confirmed skip of [categoryKey] skipped nothing because the gap changed meanwhile: says so ([SkipGapResult.GAP_CHANGED]). */
    data class SkipPatchGapChanged(val categoryKey: String, val message: String) : SyncDialog
    /** Blocking progress while Apply probes the cloud; Cancel reverts the just-enabled categories. */
    data object CheckingCloud : SyncDialog
    /** Back was pressed with pending category switches: Apply / Discard / Cancel (stay). */
    data object LeaveWithPending : SyncDialog
}

/** Full UI state: the declarative settings list plus transient blocking/dialog state. */
data class SyncSettingsUiState(
    val screen: SettingsScreenState,
    val loading: Boolean = false,
    val dialog: SyncDialog = SyncDialog.None,
    /** Category switches not applied yet: `sync_enable_*` key to the wanted value. */
    val pending: Map<String, Boolean> = emptyMap(),
    /** An Apply is running (checking dialog, blocking overlay or the host's plan dialog): the Apply bar stays hidden. */
    val applying: Boolean = false,
)

/** What a confirmed skip of a category's missing changes did (#4294). */
enum class SkipGapResult {
    /** The missing changes were skipped and the held-back changes applied. */
    SKIPPED,
    /**
     * Nothing was skipped: the gap is no longer the one the user confirmed (another patch went missing, the gap closed, or
     * the held device's folder could not be listed). The user should look at it again.
     */
    GAP_CHANGED,
    /**
     * Nothing was skipped, and there is nothing more to tell: the failure was already reported (a network error, a patch
     * from a newer app version), or the category cannot be skipped now (not signed in, sync off, a join pending, a rejoin due).
     */
    FAILED,
}
