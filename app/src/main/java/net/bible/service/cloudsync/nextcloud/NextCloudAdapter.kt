/*
 * Copyright (c) 2025-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.service.cloudsync.nextcloud

import android.net.Uri
import android.os.Handler
import android.os.Looper
import net.bible.sharedcore.log.Log
import com.owncloud.android.lib.common.OwnCloudClient
import com.owncloud.android.lib.common.OwnCloudClientFactory
import com.owncloud.android.lib.common.OwnCloudCredentialsFactory
import com.owncloud.android.lib.common.operations.OnRemoteOperationListener
import com.owncloud.android.lib.common.operations.RemoteOperation
import com.owncloud.android.lib.common.operations.RemoteOperationResult
import com.owncloud.android.lib.resources.files.*
import com.owncloud.android.lib.resources.files.model.RemoteFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.bible.android.database.SyncConfiguration
import net.bible.android.view.activity.base.ActivityBase
import net.bible.service.cloudsync.CloudAdapter
import net.bible.service.cloudsync.CloudSyncUserFacingException
import net.bible.sharedcore.platform.cloud.CloudFile
import net.bible.sharedcore.platform.cloud.DownloadProgressListener
import net.bible.service.cloudsync.GZIP_MIMETYPE
import net.bible.service.cloudsync.SyncableDatabaseAccessor
import net.bible.service.cloudsync.TAG
import net.bible.service.cloudsync.normalizeSyncServerUrl
import net.bible.service.cloudsync.CloudFileExistsException
import net.bible.service.cloudsync.MAX_PARALLEL_FOLDER_LISTINGS
import net.bible.service.cloudsync.PatchFolderListing
import net.bible.service.cloudsync.PatchFolderQuery
import net.bible.service.common.CommonUtils
import net.bible.service.common.asyncMap
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Sink
import okio.buffer
import java.util.UUID
import kotlin.collections.List
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

const val FOLDER_MIMETYPE = "DIR"
const val NEXTCLOUD_SECRET_FILE_NAME_KEY = "nextCloudSecretFile"

private const val HTTP_NOT_FOUND = 404
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_INSUFFICIENT_STORAGE = 507
private const val DOCUMENT_SEARCH_LIMIT = 512
/** The SEARCH limit of an incremental listing (d:nresults). */
private const val CHANGED_SEARCH_LIMIT = 512
/**
 * A SEARCH answer with this many results or more is not trusted (#4294 review): Nextcloud caps a SEARCH at 100 results by
 * default, oldest first, with no error element (seen on Nextcloud 35 without d:nresults), and a server that ignores or
 * clamps d:nresults would cut the newest files silently. Such a listing falls back to PROPFIND (for documents, one per
 * folder): a large first listing costs more, but is never cut. The explicit limits sent stay, for servers that honour them.
 */
private const val SEARCH_TRUSTED_BELOW = 100
private val DOCUMENT_SEARCH_REFUSALS = setOf(400, 403, 405, 413, 422, 501, 507)

class NextCloudAdapter(
    private val serverUrl: String?,
    private val username: String?,
    private val password: String?,
    folderPath: String? = null,
    /** Shown to the user when the saved address is not https (the factory passes the localized text). */
    private val httpsRequiredMessage: String = "Sync requires a secure https:// address.",
    /** Shown to the user when the server refuses the saved user name or password (the factory passes the localized text). */
    private val wrongCredentialsMessage: String = "Wrong username or password.",
    /** Shown to the user when the server is full (HTTP 507; the factory passes the localized text, as WebDAV's). */
    private val storageFullMessage: String = "The sync server is out of storage space.",
    /** Shown to the user when no server address is saved (#4228; the factory passes the localized text). */
    private val urlMissingMessage: String = "The server address is missing.",
    /** Test seam only: lets a plain-http mock server be reached. Production always leaves it true. */
    private val httpsOnly: Boolean = true,
) : CloudAdapter {
    private var _client: OwnCloudClient? = null
    private val client get() = _client!!

    /** Normalized base folder path (e.g., "/AndBible"), or null if using root */
    private val baseFolderPath: String? = folderPath?.trim()
        ?.removePrefix("/")
        ?.removeSuffix("/")
        ?.replace(Regex("/+"), "/")
        ?.takeIf { it.isNotBlank() }
        ?.let { "/$it" }

    /** Cached base folder ID, initialized lazily */
    private var _baseFolderId: String? = null
    private suspend fun getBaseFolderId(): String? {
        if (baseFolderPath == null) return null
        if (_baseFolderId == null) {
            CreateFolderRemoteOperation(baseFolderPath, true).execute()
            _baseFolderId = baseFolderPath
            Log.i(TAG, "Initialized base folder: $baseFolderPath")
        }
        return _baseFolderId
    }

    override val signedIn: Boolean get() = _client != null

    override suspend fun signIn(): Boolean {
        // Plain http is refused everywhere, also for a saved address and on the local network. The saved address is
        // kept so the user can correct it; nothing is sent before this check.
        if (serverUrl.isNullOrBlank()) throw CloudSyncUserFacingException(urlMissingMessage, true)
        if (httpsOnly && serverUrl.trim().startsWith("https://", ignoreCase = true) != true) {
            throw CloudSyncUserFacingException(httpsRequiredMessage, true)
        }
        return signInOverHttps()
    }

    private suspend fun signInOverHttps(): Boolean = withContext(Dispatchers.IO) {
        val activity = net.bible.android.view.activity.base.CurrentActivityHolder.currentActivity ?: return@withContext false
        try {
            // Normalize here too: existing credentials may predate settings normalization.
            val serverUri = Uri.parse(serverUrl?.let(::normalizeSyncServerUrl))
            _client = OwnCloudClientFactory.createOwnCloudClient(serverUri, activity, true).apply {
                credentials = OwnCloudCredentialsFactory.newBasicCredentials(username, password)
                userId = username
            }
            if (!verifyConnection()) {
                _client = null
                return@withContext false
            }
            return@withContext true
        } catch (e: NextCloudUnauthorizedException) {
            // Only the user can fix it: CloudSync reports it once per failure streak, also from an automatic pass (#4266).
            Log.e(TAG, "Login to NextCloud refused: wrong credentials", e)
            _client = null
            throw CloudSyncUserFacingException(wrongCredentialsMessage, requiresReconnect = true, cause = e)
        } catch (e: Exception) {
            Log.e(TAG, "Login to NextCloud failed", e)
            _client = null
            return@withContext false
        }
    }

    /**
     * Lists the root folder. False for a failure that may pass by itself (network, server error); a refused login
     * throws [NextCloudUnauthorizedException] instead, so the user hears about it.
     */
    suspend fun verifyConnection(): Boolean {
        try {
            getFolders("/")
            return true
        } catch (e: NextCloudUnauthorizedException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Server connectivity test failed", e)
            return false
        }
    }

    override suspend fun signOut() {
        documentSearchRefused = false
        _client = null
    }

    /**
     * Runs the operation, throwing only on a transport-level failure (the library populated
     * `result.exception`). A result that merely carries an unsuccessful *status* is returned as-is.
     *
     * Several callers rely on that leniency: [getBaseFolderId] issues a `CreateFolderRemoteOperation`
     * for a folder that usually already exists, and [delete] may target something already gone. Those
     * "failures" are the normal steady state and are ignored here. [createNewFolder] checks the result
     * itself: only "already exists" passes.
     *
     * Callers that go on to read `result.data` must use [executeForData] instead.
     */
    suspend fun <T >RemoteOperation<T>.execute(): RemoteOperationResult<T> = suspendCoroutine {
        execute(this@NextCloudAdapter.client, OnRemoteOperationListener { operation, result ->
            if (!result.isSuccess && result.exception != null) {
                it.resumeWithException(result.exception)
                return@OnRemoteOperationListener
            }
            it.resume(result as RemoteOperationResult<T>)
        }, Handler(Looper.getMainLooper()))
    }

    /**
     * Runs the operation and guarantees the returned result is safe to read data from.
     *
     * Reading `result.data` on an unsuccessful result throws
     * `RuntimeException("Accessing result data after operation failed!")`, which the sync layer
     * cannot recognise as a network problem and therefore surfaces to the user as "An error has
     * occurred" (OSTicket 3376 — repeated NextCloud HTTP 503). Failing with a well-typed
     * [IOException] instead lets the op be retried quietly on the next sync.
     */
    private suspend fun <T> RemoteOperation<T>.executeForData(): RemoteOperationResult<T> {
        val result = execute()
        if (!result.isSuccess) throw result.asIOException()
        return result
    }

    /**
     * Like [executeForData] for a write: a full server (HTTP 507) is the storage-full error the user must see, as
     * WebDAV's, not a plain IOException retried silently on every background pass (#4294).
     */
    private suspend fun <T> RemoteOperation<T>.executeWrite(): RemoteOperationResult<T> {
        val result = execute()
        if (result.isSuccess) return result
        if (result.httpCode == HTTP_INSUFFICIENT_STORAGE) throw CloudSyncUserFacingException(storageFullMessage, requiresReconnect = false)
        throw result.asIOException()
    }

    override suspend fun get(id: String): CloudFile {
        // FileNotFoundException when the resource is genuinely absent (isSyncFolderKnown acts on
        // that), IOException when the server answered with an error — previously *every* failure
        // became FileNotFoundException, so a 503 silently looked like deleted data.
        val result = ReadFileRemoteOperation(id).executeForData()
        val remoteFile = result.singleData as RemoteFile
        return remoteFile.toSyncFile()
    }

    override suspend fun listFiles(
        parentsIds: List<String>?,
        name: String?,
        mimeType: String?,
        createdTimeAtLeast: Long?
    ): List<CloudFile> {
        // Use base folder as default search location if none specified
        val defaultParent = getBaseFolderId() ?: "/"
        // Bounded like listChangedFilesInFolders: one request per device folder, and every join adds a folder.
        val results = (parentsIds ?: listOf(defaultParent)).asyncMap(MAX_PARALLEL_FOLDER_LISTINGS) { parentFolder ->
            // NextCloudSearchMethod method is used for searching recently modified
            // patch files (more efficient than listing them all).
            // Method search scope, however, is infinitely deep (NextCloud server, as
            // of writing this, does not seem to care about d:depth definition at all,
            // so for listing folders (when createdTimeAtLeast is null) we use
            // ReadFolderRemoteOperation instead.
            val listed = if (createdTimeAtLeast != null) {
                listChangedIn(parentFolder, createdTimeAtLeast)
            } else {
                ReadFolderRemoteOperation(parentFolder).executeForData().data as List<RemoteFile>
            }
            val filtered = listed
                .filterNot { it.remotePath?.trimEnd('/') == parentFolder }
            return@asyncMap filtered
        }.flatten()

        var filtered: List<RemoteFile> = results
        if (name != null) {
            filtered = filtered.filter { it.name == name }
        }
        if (mimeType != null) {
            filtered = filtered.filter { it.mimeType == mimeType }
        }
        // The legacy createdTime is a change watermark; creation time cannot safely replace an unknown modification time.
        if (createdTimeAtLeast != null && filtered.any { it.modifiedTimestamp <= 0 }) {
            throw IOException("Nextcloud incremental listing contains an invalid modification time")
        }
        return filtered.map { it.toSyncFile() }
    }

    /**
     * One request per device folder (SEARCH from its own bound, or PROPFIND in full), each holding one of [slots] (so
     * at most [MAX_PARALLEL_FOLDER_LISTINGS] in flight over all folders, and over all categories of a pass): a quiet
     * folder's bound is its newest file time less the overlap, so its SEARCH answers only the files of its last 15
     * minutes of activity (often one).
     *
     * No tokens ([PatchFolderListing.tokens]), by choice: the sync folder's Depth-1 PROPFIND at the start of the pass
     * already carries each device folder's etag, so a token would cost no request, but Nextcloud propagates an etag
     * change up the tree only on its own storage. A folder on external storage (SMB, S3, a local mount changed outside
     * Nextcloud) may keep its etag while files arrive, and unlike the WebDAV adapter (which calibrates mtime propagation
     * on its own uploads) nothing here would see that. A wrong token hides a patch until the folder's daily full
     * listing; a quiet folder's SEARCH answers about one file, so the saving is not worth that risk.
     */
    override suspend fun listPatchFolders(folders: List<PatchFolderQuery>, slots: Semaphore): PatchFolderListing = PatchFolderListing(
        folders.asyncMap { q -> slots.withPermit { listFiles(listOf(q.folderId), null, null, q.createdTimeAtLeast) } }.flatten()
    )

    private var changedSearchRefused = false

    /**
     * The files in [folder] modified after [since] (whole seconds, as SEARCH compares them). SEARCH sends an explicit
     * limit: without one Nextcloud returns at most 100 results, oldest first, and the rest would be lost silently
     * (#4294). A response of [SEARCH_TRUSTED_BELOW] results or more (a server may ignore or clamp the limit), or one that
     * is otherwise incomplete, and a server that refuses SEARCH fall back to
     * listing the folder (PROPFIND, complete) and filtering it here. A file with an unknown modification time is kept,
     * so that the caller's check refuses it.
     */
    private suspend fun listChangedIn(folder: String, since: Long): List<RemoteFile> {
        if (!changedSearchRefused) {
            try {
                val result = GenericRemoteOperation(
                    NextCloudSearchMethod(client, folder, since, resultLimit = CHANGED_SEARCH_LIMIT),
                    requireCompleteResponse = true,
                    resultLimit = SEARCH_TRUSTED_BELOW,
                ).execute()
                if (result.isSuccess) return result.data as List<RemoteFile>
                if (result.httpCode !in DOCUMENT_SEARCH_REFUSALS) throw result.asIOException()
                changedSearchRefused = true
            } catch (_: IncompleteNextCloudListingException) {
                Log.i(TAG, "Nextcloud SEARCH of $folder reached its limit: listing the folder instead")
            }
        }
        val bound = since / 1_000 * 1_000
        return (ReadFolderRemoteOperation(folder).executeForData().data as List<RemoteFile>)
            .filter { it.modifiedTimestamp <= 0 || it.modifiedTimestamp > bound }
    }

    private var documentSearchRefused = false

    override suspend fun listChangedFilesInFolders(
        rootFolderId: String,
        folderIds: List<String>,
        name: String,
        createdTimeAtLeast: Long,
    ): List<CloudFile> {
        if (folderIds.isEmpty()) return emptyList()
        val root = rootFolderId.trimEnd('/')
        val parents = folderIds.map { it.trimEnd('/') }.toSet()
        if (parents.any { it.substringBeforeLast('/') != root }) {
            throw IOException("Nextcloud document folders must be immediate children of their root")
        }
        if (!documentSearchRefused) {
            try {
                val result = GenericRemoteOperation(
                    NextCloudSearchMethod(client, rootFolderId, createdTimeAtLeast, name, DOCUMENT_SEARCH_LIMIT),
                    requireCompleteResponse = true,
                    resultLimit = SEARCH_TRUSTED_BELOW,
                ).execute()
                if (result.isSuccess) {
                    return filterChangedDocumentFiles(result.data as List<RemoteFile>, parents, name, createdTimeAtLeast)
                }
                if (result.httpCode !in DOCUMENT_SEARCH_REFUSALS) throw result.asIOException()
                documentSearchRefused = true
            } catch (_: IncompleteNextCloudListingException) {
                // A full/partial page is never safe input for a saved change watermark.
            }
        }
        val results = parents.toList().asyncMap(MAX_PARALLEL_FOLDER_LISTINGS) { parent ->
            val operation = GenericRemoteOperation(
                object : org.apache.jackrabbit.webdav.client.methods.PropFindMethod(
                    client.getFilesDavUri(parent),
                    com.owncloud.android.lib.common.network.WebdavUtils.getAllPropSet(),
                    1,
                ) {
                    private var listingDocument: org.w3c.dom.Document? = null
                    override fun getResponseBodyAsDocument(): org.w3c.dom.Document? = listingDocument
                        ?: super.getResponseBodyAsDocument()?.also { listingDocument = it }
                },
                requireCompleteResponse = true,
            )
            operation.executeForData().data as List<RemoteFile>
        }.flatten()
        return filterChangedDocumentFiles(results, parents, name, createdTimeAtLeast)
    }

    private fun filterChangedDocumentFiles(
        files: List<RemoteFile>,
        parents: Set<String>,
        name: String,
        since: Long,
    ): List<CloudFile> {
        val matching = files.filter { it.remotePath != null && it.parent in parents && it.name == name && it.mimeType != FOLDER_MIMETYPE }
        if (matching.any { it.modifiedTimestamp <= 0 }) {
            throw IOException("Nextcloud incremental listing contains an invalid modification time")
        }
        // Match the SEARCH query's one-second date resolution on the PROPFIND fallback too.
        val bound = since / 1_000 * 1_000
        return matching.filter { it.modifiedTimestamp > bound }.distinctBy { it.remotePath }.map { it.toSyncFile() }
    }

    override suspend fun getFolders(parentId: String): List<CloudFile> =
        listFiles(parentsIds = listOf(parentId), mimeType = FOLDER_MIMETYPE)

    override suspend fun download(id: String, sink: Sink, onProgress: DownloadProgressListener?) {
        sink.buffer().outputStream().use { outputStream ->
            val tmpFile = File(CommonUtils.tmpDir, id)
            val operation = DownloadFileRemoteOperation(id, CommonUtils.tmpDir.absolutePath)
            // A failed download previously fell through to readBytes() below, surfacing as a bare
            // FileNotFoundException on the temp file rather than the actual server error.
            operation.executeForData()
            val bytes = tmpFile.readBytes()
            outputStream.write(bytes)
            // This adapter downloads in one shot (no chunked progress), so just report the final size.
            onProgress?.invoke(bytes.size.toLong())
            tmpFile.delete()
        }
    }

    override suspend fun createNewFolder(name: String, parentId: String?): CloudFile {
        // Use base folder as default parent if none specified
        val parentPath = parentId ?: getBaseFolderId() ?: ""
        val folderPath = "$parentPath/$name"
        // A folder already there (405) is made; any other failure throws (#4294): a device folder made again used to
        // store the id of a folder the server had refused, and every pass made another under a new name.
        val result = CreateFolderRemoteOperation(folderPath, true).execute()
        if (!result.isSuccess && result.code != RemoteOperationResult.ResultCode.FOLDER_ALREADY_EXISTS) {
            if (result.httpCode == HTTP_INSUFFICIENT_STORAGE) throw CloudSyncUserFacingException(storageFullMessage, requiresReconnect = false)
            throw result.asIOException()
        }
        return CloudFile(
            id = folderPath,
            name = name,
            size = 0,
            createdTime = System.currentTimeMillis(),
            parentId = parentPath
        )
    }

    /**
     * A refused PUT throws (#4298): a 409 into a deleted folder, or a 507, used to pass as an upload, so the sync
     * recorded a patch that was never stored and moved its watermark past the entries it carried.
     */
    override suspend fun upload(name: String, file: Path, parentId: String): CloudFile {
        val f = file.toFile()
        val remotePath = "$parentId/$name"
        val createdTimeSeconds = System.currentTimeMillis() / 1000
        UploadFileRemoteOperation(
            f.absolutePath,
            remotePath,
            GZIP_MIMETYPE,
            createdTimeSeconds,
        ).executeWrite()
        return CloudFile(
            id = remotePath,
            name = name,
            size = f.length(),
            createdTime = createdTimeSeconds*1000,
            parentId = parentId
        )
    }

    /**
     * The owncloud library's upload cannot send `If-None-Match`, so the name is looked up first: an existing file is
     * [CloudFileExistsException] and is not replaced. Not atomic like [net.bible.service.cloudsync.webdav.WebDavCloudAdapter]'s
     * conditional PUT, but a patch number is taken only by its own folder's writer, so the window is that of two
     * installs writing one folder at the same moment.
     */
    override suspend fun uploadNew(name: String, file: Path, parentId: String): CloudFile {
        val remotePath = "$parentId/$name"
        val exists = try { get(remotePath); true } catch (e: FileNotFoundException) { false }
        if (exists) throw CloudFileExistsException("NextCloud: $remotePath exists")
        return upload(name, file, parentId)
    }

    /**
     * A refused DELETE throws (#4300): the caller forgets a deleted device folder, so a 503 or a 423 passing as a
     * success would leave other devices held for good. A missing target is already deleted and is fine.
     */
    override suspend fun delete(id: String) {
        val result = RemoveFileRemoteOperation(id).execute()
        if (result.isSuccess) return
        if (result.httpCode == HTTP_NOT_FOUND || result.code == RemoteOperationResult.ResultCode.FILE_NOT_FOUND) return
        throw result.asIOException()
    }

    override suspend fun isSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String): Boolean {
        var secretFileName = dbDef.dao.getString(NEXTCLOUD_SECRET_FILE_NAME_KEY)?: return false
        try {
            get("$id/$secretFileName")
        } catch (e: FileNotFoundException) {
            dbDef.dao.removeConfig(NEXTCLOUD_SECRET_FILE_NAME_KEY)
            return false
        }
        return true
    }

    override suspend fun makeSyncFolderKnown(
        dbDef: SyncableDatabaseAccessor<*>,
        name: String,
        id: String
    ) {
        Log.i(TAG, "Making NextCloud sync folder known")
        val secretFileName = "device-known-${CommonUtils.deviceIdentifier}-${UUID.randomUUID()}"
        val tmpFile = File.createTempFile("ng-secret", null)
        try {
            val result = upload(secretFileName, tmpFile.toOkioPath(), id)
            Log.i(TAG, "Result: $result")
        } finally {
            tmpFile.delete()
        }
        dbDef.dao.setConfig(NEXTCLOUD_SECRET_FILE_NAME_KEY, secretFileName)
    }

    override suspend fun getConfigs(dbDef: SyncableDatabaseAccessor<*>): List<SyncConfiguration> {
        return listOf(
           dbDef.dao.getConfig(NEXTCLOUD_SECRET_FILE_NAME_KEY)
        ).filterNotNull()
    }
}

/**
 * Builds the exception a failed NextCloud operation should throw when the library reported no
 * underlying exception of its own — i.e. the server answered, but with an error status.
 *
 * The distinction matters to the sync layer: [FileNotFoundException] means "this resource is not
 * there" and callers act on it (e.g. `isSyncFolderKnown` forgetting a stale sync-folder marker),
 * whereas a plain [IOException] is recognised as a transient network failure by
 * [net.bible.service.cloudsync.documents.isTransientNetworkError] and retried on the next sync
 * instead of being reported to the user. Collapsing a server error such as 503 into
 * FileNotFoundException would make a temporarily unavailable server look like deleted data.
 */
internal fun nextCloudFailureException(
    isNotFound: Boolean,
    httpCode: Int,
    description: String,
    isUnauthorized: Boolean = false,
): IOException = when {
    isNotFound -> FileNotFoundException("NextCloud: not found ($description, HTTP $httpCode)")
    isUnauthorized -> NextCloudUnauthorizedException("NextCloud: login refused ($description, HTTP $httpCode)")
    else -> IOException("NextCloud operation failed: $description (HTTP $httpCode)")
}

/**
 * The server refused the saved user name or password (HTTP 401). Still an [IOException], so a refusal in the middle
 * of a sync keeps the old quiet retry; the sign-in turns it into a [CloudSyncUserFacingException] (#4266).
 */
internal class NextCloudUnauthorizedException(message: String) : IOException(message)

/**
 * Either signal is enough to call it "not found": the raw HTTP status is the more dependable of
 * the two (a plain int straight off the response), while [RemoteOperationResult.ResultCode] depends
 * on how the library chose to classify the operation. Requiring only ResultCode risked reporting a
 * genuine 404 as a generic failure, which would break `isSyncFolderKnown`'s "forget the stale
 * marker" path.
 */
private fun RemoteOperationResult<*>.asIOException(): IOException = nextCloudFailureException(
    isNotFound = httpCode == HTTP_NOT_FOUND || code == RemoteOperationResult.ResultCode.FILE_NOT_FOUND,
    httpCode = httpCode,
    description = code?.name ?: "UNKNOWN",
    isUnauthorized = httpCode == HTTP_UNAUTHORIZED || code == RemoteOperationResult.ResultCode.UNAUTHORIZED,
)

private fun RemoteFile.toSyncFile(): CloudFile {
    return CloudFile(
        id = "$parent/$name",
        name = name,
        size = length,
        createdTime = modifiedTimestamp,
        parentId = parent,
        // The version token and raw server time let document sync reuse an unchanged meta.json read (#4132).
        etag = etag?.takeIf { it.isNotBlank() },
        serverModifiedTime = modifiedTimestamp.takeIf { it > 0 },
    )
}

private val RemoteFile.name get() = remotePath!!.trimEnd('/').substringAfterLast('/')
private val RemoteFile.parent get() = remotePath!!.trimEnd('/').substringBeforeLast('/')
