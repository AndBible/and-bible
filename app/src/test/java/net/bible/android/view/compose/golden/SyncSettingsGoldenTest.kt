package net.bible.android.view.compose.golden

import androidx.compose.runtime.Composable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import net.bible.android.TEST_SDK
import net.bible.sharedcore.settings.Choice2
import net.bible.sharedcore.settings.DocSyncSummaryData
import net.bible.sharedcore.settings.SyncCategoryKeys
import net.bible.sharedcore.settings.SyncDialog
import net.bible.sharedcore.settings.SyncSettingsController
import net.bible.sharedcore.settings.SyncSettingsLabels
import net.bible.sharedcore.settings.SyncSettingsService
import net.bible.sharedcore.settings.SyncSettingsSnapshot
import net.bible.sharedcore.settings.SyncSettingsUiState
import net.bible.sharedui.settings.SyncSettingsScreen
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Goldens for [SyncSettingsScreen]. The settings list is produced by the REAL [SyncSettingsController]
 * (fed a hand-built snapshot via a fake service) so the golden can't drift from `build()`; the
 * transient states (loading overlay, enable-documents dialog) are applied by copying the resulting
 * [SyncSettingsUiState].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [TEST_SDK], application = android.app.Application::class)
class SyncSettingsGoldenTest {

    private class FakeService(initial: SyncSettingsSnapshot) : SyncSettingsService {
        override val snapshot: StateFlow<SyncSettingsSnapshot> = MutableStateFlow(initial)
        override fun refresh() {}
        override suspend fun signIn() = true
        override suspend fun scanDocuments() = DocSyncSummaryData(emptyList(), emptyList(), 0, 0)
        override suspend fun applyCategoryChanges(changes: Map<String, Boolean>, onProbed: () -> Unit) = net.bible.sharedcore.settings.ApplyResult.Applied
        override fun setDocumentsEnabled(summary: DocSyncSummaryData) {}
        override fun disableDocuments() {}
        override fun setDocumentSyncToggle(key: String, value: Boolean) {}
        override fun setText(key: String, value: String) = true
        override fun forgetCertificate() {}
        override fun setAdapter(value: String) {}
        override suspend fun resetSync() {}
        override fun formatEnableDocumentsMessage(summary: DocSyncSummaryData) =
            "1 document to upload (2.3 MB)"
    }

    private fun snap(
        signedIn: Boolean = false,
        documentsEnabled: Boolean = false,
        serverUrl: String = "https://cloud.example.com",
        username: String = "alice",
        password: String = "secret",
        folderPath: String = "AndBible",
        adapter: String = "NEXT_CLOUD",
        serverUrlHint: String? = null,
        httpsOnly: Boolean = false,
        certificateVisible: Boolean = false,
        certificateSummary: String = "",
    ) = SyncSettingsSnapshot(
        adapter = adapter,
        adapterChoices = listOf(
            Choice2("GOOGLE_DRIVE", "Google Drive"), Choice2("NEXT_CLOUD", "Nextcloud"), Choice2("WEBDAV", "WebDAV"),
        ).filter { adapter == "WEBDAV" || it.value != "WEBDAV" },
        adapterSummary = "Sync keeps your data across devices. Provider: " +
            (if (adapter == "WEBDAV") "WebDAV" else "Nextcloud"),
        adapterEnabled = !signedIn,
        cloudInfoSummary = if (signedIn) "Using 12.34 MB in the cloud" else null,
        serverUrl = serverUrl, username = username, password = password, folderPath = folderPath,
        credsVisible = true, credsEnabled = !signedIn,
        resetVisible = signedIn, cloudInfoVisible = signedIn,
        categoryEnabled = SyncCategoryKeys.DISPLAY.associateWith { signedIn },
        categorySummary = SyncCategoryKeys.DISPLAY.associateWith { "Synced content" },
        documentsEnabled = documentsEnabled,
        documentCategoryVisible = signedIn,
        autoDownload = true, autoUpload = true, autoDelete = false, wifiOnly = true,
        autoTogglesVisible = documentsEnabled, wifiOnlyVisible = documentsEnabled,
        serverUrlHint = serverUrlHint, httpsOnly = httpsOnly,
        certificateVisible = certificateVisible, certificateSummary = certificateSummary,
    )

    /** WebDAV provider, signed out: blank URL (so the hint shows) and a pinned certificate row. */
    private fun webDavSnap() = snap(
        signedIn = false, adapter = "WEBDAV", serverUrl = "", username = "", password = "", folderPath = "",
        serverUrlHint = "Address of the WebDAV folder, e.g. https://nas.local/dav/",
        httpsOnly = true, certificateVisible = true, certificateSummary = "AB:CD:EF:01:23:45:67:89…",
    )

    private fun uiStateFor(
        snapshot: SyncSettingsSnapshot,
        configure: (SyncSettingsController) -> Unit = {},
    ): SyncSettingsUiState {
        // Consume the initial snapshot before editing pending switches, all on the fixture's thread.
        // Default's collector raced onSwitch and could overwrite one pending row before the first capture.
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
        return try {
            SyncSettingsController(
                service = FakeService(snapshot),
                scope = scope,
                labels = SyncSettingsLabels.forTest(),
                onOpenCloudDocuments = {},
            ).also(configure).state.value
        } finally {
            // Captures only need the frozen value, not a live controller collecting forever.
            scope.cancel()
        }
    }

    /** Signed in, two category switches flipped and not applied yet: pending rows and the Apply bar. */
    private fun pendingState(includeDocuments: Boolean = false): SyncSettingsUiState =
        uiStateFor(snap(signedIn = true)) { controller ->
            controller.onSwitch("sync_enable_bookmarks", false)
            controller.onSwitch("sync_enable_workspaces", false)
            if (includeDocuments) controller.onSwitch("sync_enable_documents", true)
        }

    private fun screen(uiState: SyncSettingsUiState): @Composable () -> Unit = {
        SyncSettingsScreen(
            uiState = uiState,
            onUp = {},
            onSwitch = { _, _ -> },
            onListChoice = { _, _ -> },
            onTextInput = { _, _ -> },
            onNavigate = {},
            onConfirmReset = {},
            onConfirmEnableDocuments = {},
            onConfirmForgetCertificate = {},
            onDismissDialog = {},
        )
    }

    @Test fun pendingDocumentFixtureKeepsAllSwitchesPending() {
        repeat(500) {
            val state = pendingState(includeDocuments = true)
            val documents = state.screen.items.single { it.key == "sync_enable_documents" }
                as net.bible.sharedcore.settings.SettingsItem.SwitchRow
            org.junit.Assert.assertEquals("Will be turned on", documents.summary)
            org.junit.Assert.assertTrue(documents.checked)
            org.junit.Assert.assertEquals(3, state.pending.size)
        }
    }

    // heightDp=2400: the full sync list is longer than the default viewport.
    @Test fun documentTransferStates() {
        listOf(
            "2 / 5 operations: Download KJV, 45 / 100 bytes",
            "1 / 3 operations: Download ESV, 42 bytes",
            "Document sync queue finished: 3 / 3 operations",
            "Document sync interrupted: Open AndBible and run sync again",
        ).forEachIndexed { index, summary ->
            val content = screen(uiStateFor(snap(signedIn = true, documentsEnabled = true).copy(documentTransferSummary = summary)))
            captureMatrix("SyncSettings", "document_transfer_$index", heightDp = 2400, content = content)
            MONO_MODES.forEach { captureGolden("SyncSettings", "document_transfer_$index", it, heightDp = 2400, content = content) }
        }
    }

    @Test fun pendingChanges() =
        captureMatrix("SyncSettings", "pendingChanges", heightDp = 2400, content = screen(pendingState()))

    @Test fun pendingDocuments() {
        val content = screen(pendingState(includeDocuments = true))
        captureMatrix("SyncSettings", "pendingDocuments", heightDp = 2400, content = content)
        MONO_MODES.forEach { captureGolden("SyncSettings", "pendingDocuments", it, heightDp = 2400, content = content) }
    }

    @Test fun checkingCloud() =
        captureMatrix("SyncSettings", "checkingCloud", heightDp = 2400,
            content = screen(pendingState().copy(dialog = SyncDialog.CheckingCloud)))

    /** #4294 follow-up: a category held back by another device's missing patches, with its skip row. */
    private fun patchGapState(configure: (SyncSettingsController) -> Unit = {}) =
        uiStateFor(snap(signedIn = true).copy(patchGaps = mapOf("sync_enable_workspaces" to Unit)), configure)

    @Test fun patchGap() =
        captureMatrix("SyncSettings", "patchGap", heightDp = 2400, content = screen(patchGapState()))

    @Test fun skipPatchGap_dialog() {
        val content = screen(patchGapState { it.onNavigate(net.bible.sharedcore.settings.PATCH_GAP_ROW_PREFIX + "sync_enable_workspaces") })
        captureMatrix("SyncSettings", "skipPatchGap", heightDp = 2400, content = content)
        MONO_MODES.forEach { captureGolden("SyncSettings", "skipPatchGap", it, heightDp = 2400, content = content) }
    }

    @Test fun signedout_matrix() =
        captureMatrix("SyncSettings", "signedout", heightDp = 2400, content = screen(uiStateFor(snap(signedIn = false))))

    @Test fun webdav_signedout_matrix() =
        captureMatrix("SyncSettings", "webdav_signedout", heightDp = 2400, content = screen(uiStateFor(webDavSnap())))

    /** #4227: the long Nextcloud hint must wrap, not end in an ellipsis before the "https:// is added" note. */
    @Test fun nextcloud_longUrlHint_matrix() = captureMatrix("SyncSettings", "nextcloud_urlhint", heightDp = 2400,
        content = screen(uiStateFor(snap(
            serverUrl = "", username = "", password = "", folderPath = "", httpsOnly = true,
            serverUrlHint = "Address of your server, e.g. https://cloud.example.com (https:// is added if you leave it out)",
        ))))

    @Test fun webdav_forgetCertificate_dialog() =
        captureGolden("SyncSettings", "webdav_forgetCertificate", EDGE_MODE, heightDp = 2400,
            content = screen(uiStateFor(webDavSnap()).copy(dialog = SyncDialog.ForgetCertificate("Forget certificate?"))))

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "ar")
    fun signedout_rtl() =
        captureRtl("SyncSettings", "signedout", heightDp = 2400, content = screen(uiStateFor(snap(signedIn = false))))

    @Test fun signedin_mono_audit() = auditMono("SyncSettings", "signedin", 2400, emptyList(), screen(uiStateFor(snap(signedIn = true))))
    @Test fun loading_mono_audit() = auditMono("SyncSettings", "loading", 2400, emptyList(), screen(uiStateFor(snap()).copy(loading = true)))
    @Test fun signedin_mono_reference() = MONO_MODES.forEach { captureGolden("SyncSettings", "signedin", it, heightDp = 2400, content = screen(uiStateFor(snap(signedIn = true)))) }
    @Test fun loading_mono_reference() = MONO_MODES.forEach { captureGolden("SyncSettings", "loading", it, heightDp = 2400, content = screen(uiStateFor(snap()).copy(loading = true))) }

    @Test fun signedin_edge() =
        captureGolden("SyncSettings", "signedin", EDGE_MODE, heightDp = 2400, content = screen(uiStateFor(snap(signedIn = true))))

    @Test fun documentsenabled_edge() =
        captureGolden("SyncSettings", "documentsenabled", EDGE_MODE, heightDp = 2400,
            content = screen(uiStateFor(snap(signedIn = true, documentsEnabled = true))))

    @Test fun loading_edge() =
        captureGolden("SyncSettings", "loading", EDGE_MODE, heightDp = 2400,
            content = screen(uiStateFor(snap(signedIn = false)).copy(loading = true)))

    @Test fun enabledocsdialog_edge() =
        captureGolden("SyncSettings", "enabledocsdialog", EDGE_MODE, heightDp = 2400,
            content = screen(
                uiStateFor(snap(signedIn = true)).copy(
                    dialog = SyncDialog.EnableDocuments(
                        DocSyncSummaryData(listOf("KJV"), emptyList(), 2_400_000, 0),
                        "1 document to upload (2.3 MB)",
                        title = SyncSettingsLabels.forTest().documentsEnableDialogTitle,
                    ),
                ),
            ))

    /**
     * The credentials block with values filled in. Ask what this would look like if the code were
     * wrong: the password row would read "hunter2" instead of bullets. That is exactly the defect
     * this pins, so the fixture MUST carry a non-empty password.
     */
    @Test fun credentialsFilled() =
        captureGolden("SyncSettings", "credentialsFilled", EDGE_MODE, heightDp = 2400,
            content = screen(uiStateFor(snap(
                serverUrl = "https://cloud.example.org",
                username = "tuomas",
                password = "hunter2",
                folderPath = "/AndBible",
            ))))
}
