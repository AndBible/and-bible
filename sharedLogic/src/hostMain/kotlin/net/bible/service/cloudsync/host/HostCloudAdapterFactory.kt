package net.bible.service.cloudsync.host

import net.bible.service.cloudsync.CloudAdapter
import net.bible.service.cloudsync.CloudAdapterFactory
import net.bible.service.cloudsync.SyncSettingsPlatform
import net.bible.service.cloudsync.filetree.FileTreeCloudAdapter
import net.bible.service.cloudsync.webdav.WebDavCloudAdapter
import net.bible.service.cloudsync.webdav.WebDavConfig
import net.bible.service.cloudsync.webdav.WebDavPrefKeys
import net.bible.service.cloudsync.webdav.WebDavSignInUi
import net.bible.service.cloudsync.webdav.WebDavStateStore
import net.bible.service.cloudsync.webdav.nextcloudDavUrl
import net.bible.sharedcore.platform.cloud.CloudFileStore
import net.bible.sharedcore.webdav.WebDavClient
import okio.Path

/**
 * iOS and desktop cloud back ends (spec C9), in this order: Google Drive (only when [googleDrive] is
 * supplied), iCloud Drive, Nextcloud (a [WebDavCloudAdapter] preset), generic WebDAV.
 *
 * [awaitReady] is awaited by the iCloud adapter's `signIn()` (the ubiquity container resolves
 * asynchronously and reads as null until then). The host binds ONE container and passes its
 * `awaitReady`; `iCloudStore` must reuse that same container on every call.
 *
 * The first entry is the default for a fresh install ([net.bible.service.cloudsync.CloudSync.adapterId]), so Google
 * Drive leads wherever it is offered; a stored choice always wins.
 *
 * `NEXT_CLOUD` and `WEBDAV` share the one WebDAV state store ([SyncSettingsPlatform.webDavState]),
 * so switching between them recalibrates from `UNKNOWN` and one certificate pin serves both. Known
 * limitation.
 */
class HostCloudAdapterFactory(
    private val platform: SyncSettingsPlatform,
    private val deviceId: String,
    private val displayName: (String) -> String,
    private val iCloudStore: () -> CloudFileStore,
    private val signInUi: WebDavSignInUi,
    private val tempDir: Path,
    private val clientFactory: (WebDavConfig, WebDavStateStore) -> WebDavClient,
    private val awaitReady: suspend () -> Unit = {},
    private val googleDrive: ((background: Boolean) -> CloudAdapter)? = null,
) : CloudAdapterFactory {
    override val available: List<String> =
        listOfNotNull("GOOGLE_DRIVE".takeIf { googleDrive != null }) + listOf("ICLOUD_DRIVE", "NEXT_CLOUD", "WEBDAV")

    /** iCloud led the list before #4102, so it was the implicit choice of an install that never opened the picker. */
    override val legacyDefaultId: String = "ICLOUD_DRIVE"

    override fun displayName(id: String): String = displayName.invoke(id)

    override fun create(id: String): CloudAdapter = create(id, signInUi, false)

    override fun createForBackground(id: String): CloudAdapter = create(id, HostBackgroundSignInUi(signInUi), true)

    private fun create(id: String, ui: WebDavSignInUi, background: Boolean): CloudAdapter = when (id) {
        "GOOGLE_DRIVE" -> (googleDrive ?: throw IllegalStateException("Google Drive is not configured")).invoke(background)
        "ICLOUD_DRIVE" -> FileTreeCloudAdapter(iCloudStore(), deviceId, tempDir, awaitReady = awaitReady)
        "NEXT_CLOUD" -> {
            val user = platform.credential("cloud_sync_username")
            val serverUrl = platform.credential("cloud_sync_server_url").trim()
            webDav(
                WebDavConfig(
                    nextcloudDavUrl(serverUrl, user),
                    user,
                    platform.credential("cloud_sync_password"),
                    platform.credential("cloud_sync_folder_path"),
                ), ui,
                beforeClient = {
                    if (serverUrl.isBlank()) {
                        throw net.bible.service.cloudsync.CloudSyncUserFacingException(
                            ui.message(net.bible.service.cloudsync.webdav.WebDavMessage.URL_MISSING), true,
                        )
                    }
                    if (!serverUrl.startsWith("https://", ignoreCase = true)) {
                        val refusal = PlainHttpRefusedException(serverUrl)
                        throw net.bible.service.cloudsync.CloudSyncUserFacingException(
                            ui.message(net.bible.service.cloudsync.webdav.WebDavMessage.HTTPS_REQUIRED), true, refusal,
                        )
                    }
                },
            )
        }
        "WEBDAV" -> webDav(
            WebDavConfig(
                platform.credential(WebDavPrefKeys.SERVER_URL),
                platform.credential(WebDavPrefKeys.USERNAME),
                platform.credential(WebDavPrefKeys.PASSWORD),
                platform.credential(WebDavPrefKeys.FOLDER_PATH),
            ), ui,
        )
        else -> throw IllegalStateException("Unknown cloud adapter id: $id")
    }

    private fun webDav(config: WebDavConfig, ui: WebDavSignInUi, beforeClient: () -> Unit = {}) =
        WebDavCloudAdapter(config, platform.webDavState, ui, deviceId, { c, s ->
            beforeClient()
            clientFactory(c, s)
        })
}
