package net.bible.service.cloudsync.webdav

import okio.use
import kotlinx.coroutines.IO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import net.bible.android.database.SyncConfiguration
import net.bible.service.cloudsync.CloudAdapter
import net.bible.service.cloudsync.CloudFileExistsException
import net.bible.service.cloudsync.MAX_PARALLEL_FOLDER_LISTINGS
import net.bible.service.cloudsync.PatchFolderListing
import net.bible.service.cloudsync.PatchFolderQuery
import net.bible.sharedcore.platform.cloud.CloudFile
import net.bible.sharedcore.platform.cloud.DownloadProgressListener
import net.bible.service.cloudsync.CloudSyncUserCancelledException
import net.bible.service.cloudsync.CloudSyncUserFacingException
import net.bible.service.cloudsync.GZIP_MIMETYPE
import net.bible.service.cloudsync.SyncableDatabaseAccessor
import net.bible.service.cloudsync.normalizeSyncServerUrl
import net.bible.service.common.asyncMap
import net.bible.service.common.createTempFile
import net.bible.sharedcore.webdav.*
import io.ktor.utils.io.writeFully
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import okio.FileNotFoundException
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Sink
import okio.buffer
import kotlin.time.Clock
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import net.bible.sharedcore.log.Log

const val WEBDAV_SECRET_FILE_NAME_KEY = "webDavSecretFile"

/** Same value as the Nextcloud adapter's folder mime type: the sync layer's generic "folder" marker. */
private const val WEBDAV_FOLDER_MIMETYPE = "DIR"

/**
 * [CloudAdapter] over a generic WebDAV server (spec 2026-10-09-webdav-sync-design).
 *
 * IDs are [DavPath] paths relative to the WebDAV root. Every time handed to the sync layer is in
 * the **device** clock (server time − [WebDavClient.serverClockOffsetMs]), so CloudSync's
 * device-clock `lastSynchronized` and DocumentSync's listing-derived watermark compare
 * consistently against what this adapter returns.
 */
class WebDavCloudAdapter(
    config: WebDavConfig,
    private val state: WebDavStateStore,
    private val ui: WebDavSignInUi,
    private val deviceId: String,
    private val clientFactory: (WebDavConfig, WebDavStateStore) -> WebDavClient,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : CloudAdapter {
    private val config = config.copy(serverUrl = normalizeSyncServerUrl(config.serverUrl))
    private var _client: WebDavClient? = null
    private val client get() = _client ?: throw IllegalStateException("WebDAV adapter not signed in")
    private val base get() = config.baseFolder

    override val signedIn: Boolean get() = _client != null

    /** Every time this adapter hands out is converted from the server's clock with this offset. */
    override val listingClockOffsetMs: Long get() = _client?.serverClockOffsetMs ?: 0L

    /**
     * The server's own `getlastmodified`, as listed. A file without one (a server that reports only a creation date)
     * falls back to [CloudFile.createdTime] converted back with the current offset: the bound never leaves such a file
     * out (see [listPatchFolders]), and a server without modification times gives no folder mtime to skip by either.
     * A file with neither date is listed at 0 (`createdTime` is 0 minus the offset): its folder's watermark is 0, which
     * CloudSync stores as no bound, so such a folder is listed in full on every pass.
     */
    override fun listingClockTime(file: CloudFile): Long = file.serverModifiedTime ?: (file.createdTime + listingClockOffsetMs)

    override suspend fun signIn(): Boolean = withContext(Dispatchers.IO) { signInLoop() }

    private suspend fun signInLoop(): Boolean {
        // A blank URL would make ktor resolve requests against http://localhost/ (port 80).
        if (config.serverUrl.isBlank()) throw Exception(ui.message(WebDavMessage.URL_MISSING))
        var trustedNow = false
        while (true) {
            val c = clientFactory(config, state)
            try {
                val root = c.propfind("", 0, collection = true).firstOrNull { it.path == "" }
                if (root == null || !root.isCollection) throw Exception(ui.message(WebDavMessage.NOT_A_FOLDER))
                if (base.isNotEmpty()) c.mkcols(base)
                _client = c
                return true
            } catch (e: DavUntrustedCertificateException) {
                if (trustedNow) return false
                // Declining the trust prompt is the user's choice, not a failure to report.
                if (!ui.confirmCertificate(e.certificate)) throw CloudSyncUserCancelledException()
                state.certPin = CertPin(e.certificate.host, e.certificate.sha256)
                trustedNow = true
            } catch (e: DavAuthException) {
                // Only the user can fix it: an automatic pass reports it quietly, once (CloudSync.signIn, #4266).
                throw CloudSyncUserFacingException(ui.message(WebDavMessage.WRONG_CREDENTIALS), requiresReconnect = true, cause = e)
            } catch (e: DavNotFoundException) {
                throw Exception(ui.message(WebDavMessage.NOT_A_FOLDER), e)
            } catch (e: DavProtocolException) {
                // 405, or a 200 that is not a multistatus (an HTML page): not a WebDAV folder.
                throw Exception(ui.message(WebDavMessage.NOT_A_FOLDER), e)
            }
        }
    }

    override suspend fun signOut() {
        _client = null
        state.propagation = Propagation.UNKNOWN
    }

    /** [id] is a folder: the sync layer only asks for device folders. A file goes through [getFile] (#4420). */
    override suspend fun get(id: String): CloudFile = getResource(id, collection = true)

    private suspend fun getFile(id: String): CloudFile = getResource(id, collection = false)

    private suspend fun getResource(id: String, collection: Boolean): CloudFile = dav {
        client.propfind(id, 0, collection).firstOrNull { it.path == id }?.toCloudFile() ?: throw DavNotFoundException(id)
    }

    override suspend fun listFiles(parentsIds: List<String>?, name: String?, mimeType: String?, createdTimeAtLeast: Long?): List<CloudFile> = dav {
        val parents = parentsIds ?: listOf(base)
        val sinceServer = createdTimeAtLeast?.let { it + client.serverClockOffsetMs - CLOCK_MARGIN_MS }
        // Bounded: one PROPFIND per device folder, and every join adds a folder.
        parents.asyncMap(MAX_PARALLEL_LISTINGS) { p -> listChildren(p, sinceServer) }.flatten()
            .asSequence()
            .filter { name == null || it.name == name }
            .filter { mimeType == null || (mimeType == WEBDAV_FOLDER_MIMETYPE) == it.isCollection }
            .filter { sinceServer == null || (it.lastModified ?: Long.MAX_VALUE) >= sinceServer }
            .map { it.toCloudFile() }
            .toList()
    }

    /**
     * Lists each device folder from its own bound, each folder's requests holding one of [slots]. A folder whose
     * mtime and etag (server clock; from the sync folder's listing at the start of the pass, or a Depth-0 PROPFIND
     * when that is older than [CACHE_TTL_MS]) still equal its [PatchFolderQuery.unchangedToken] is left out: no
     * request. So is a folder whose mtime lies below its bound (nothing newer can be inside). A folder returns a token
     * (from its listing, or from the mtime that left it out) only when the server propagates child changes into the
     * folder mtime and that mtime lies more than [CLOCK_MARGIN_MS] before the server's now: a file written later moves the mtime to
     * its own time or later, so past the token's, whole seconds and the estimated server clock included. The etag
     * (Nextcloud changes a folder's etag on every change below it) also catches a change the mtime does not show: a
     * server clock stepped back, or a storage clock behind the `Date` clock by more than the margin. #4299: the bound
     * alone (the folder's newest file time less 17 minutes) lies below a quiet folder's mtime, which cost every quiet
     * folder a PROPFIND on every pass.
     */
    override suspend fun listPatchFolders(folders: List<PatchFolderQuery>, slots: Semaphore): PatchFolderListing = dav {
        // Every bound is converted back with the offset CloudSync converted it with ([PatchFolderQuery.listingClockOffsetMs];
        // else the one this call starts with): each response's `Date` moves the client's, and one from a node whose clock
        // differs would shift the folders listed after it (#4299 follow-up review).
        val offset = client.serverClockOffsetMs
        val listed = folders.asyncMap { slots.withPermit { listPatchFolder(it, it.listingClockOffsetMs ?: offset) } }
        PatchFolderListing(listed.flatMap { it.first }, listed.mapNotNull { it.second }.toMap())
    }

    private suspend fun listPatchFolder(q: PatchFolderQuery, offset: Long): Pair<List<CloudFile>, Pair<String, String>?> {
        val sinceServer = q.createdTimeAtLeast?.let { it + offset - CLOCK_MARGIN_MS }
        if (state.propagation == Propagation.YES && (q.unchangedToken != null || sinceServer != null)) {
            val folder = freshFolder(q.folderId)
            val m = folder?.serverMtime
            if (m != null && q.unchangedToken == folderToken(m, folder.etag)) {
                return emptyList<CloudFile>() to (q.folderId to q.unchangedToken)
            }
            // Unchanged as surely as by a matching token: it returns one by the same rules as a listing's. That only
            // keeps the folder's token: CloudSync replaces a listed folder's stored token with what this pass returns,
            // so without one it would drop it. The next pass's bound leaves the folder out the same way either way.
            if (m != null && sinceServer != null && m < sinceServer) {
                return emptyList<CloudFile>() to m.takeIf(::tokenSafe)?.let { q.folderId to folderToken(it, folder.etag) }
            }
        }
        val listed = client.propfind(q.folderId, 1, collection = true).also(::remember)
        val self = listed.firstOrNull { it.path == q.folderId }
        val token = self?.lastModified
            ?.takeIf { state.propagation == Propagation.YES && tokenSafe(it) }
            ?.let { q.folderId to folderToken(it, self.etag) }
        val files = listed
            .filter { it.path != q.folderId && (sinceServer == null || (it.lastModified ?: Long.MAX_VALUE) >= sinceServer) }
            .map { it.toCloudFile() }
        return files to token
    }

    /** A folder mtime (server clock) safe for a token: more than [CLOCK_MARGIN_MS] before the server's now. */
    private fun tokenSafe(serverMtime: Long) = serverMtime < nowMs() + client.serverClockOffsetMs - CLOCK_MARGIN_MS

    private fun folderToken(serverMtime: Long, etag: String?) = "mtime:$serverMtime" + (etag?.let { " etag:$it" } ?: "")

    private class CachedMtime(val serverMtime: Long?, val fetchedAt: Long, val etag: String? = null)

    /** Collection mtimes (server clock) seen in recent PROPFINDs; trusted for [CACHE_TTL_MS] only. */
    private val folderMtimes = HashMap<String, CachedMtime>()
    private val folderMtimesLock = SynchronizedObject()

    private fun remember(resources: List<DavResource>) {
        val at = nowMs()
        synchronized(folderMtimesLock) { // L1-common-ok: atomicfu lock
            resources.filter { it.isCollection }.forEach { folderMtimes[it.path] = CachedMtime(it.lastModified, at, it.etag) }
        }
    }

    private suspend fun freshFolderMtime(path: String): Long? = freshFolder(path)?.serverMtime

    private suspend fun freshFolder(path: String): CachedMtime? {
        val cached = synchronized(folderMtimesLock) { folderMtimes[path] } // L1-common-ok: atomicfu lock
        cached?.takeIf { nowMs() - it.fetchedAt <= CACHE_TTL_MS }?.let { return it }
        return client.propfind(path, 0, collection = true).also(::remember).firstOrNull { it.path == path }
            ?.let { CachedMtime(it.lastModified, nowMs(), it.etag) }
    }

    /**
     * Lists [parent]'s children. When the server is known to propagate child changes into the
     * collection mtime and that mtime is older than [sinceServer], nothing below can be newer, so the
     * Depth:1 listing is skipped.
     */
    private suspend fun listChildren(parent: String, sinceServer: Long?): List<DavResource> {
        if (sinceServer != null && state.propagation == Propagation.YES) {
            val m = freshFolderMtime(parent)
            if (m != null && m < sinceServer) return emptyList()
        }
        return client.propfind(parent, 1, collection = true).also(::remember).filter { it.path != parent }
    }

    override suspend fun getFolders(parentId: String): List<CloudFile> =
        listFiles(parentsIds = listOf(parentId), mimeType = WEBDAV_FOLDER_MIMETYPE)

    override suspend fun download(id: String, sink: Sink, onProgress: DownloadProgressListener?) = sink.buffer().use { out ->
        dav {
            var total = 0L
            client.get(id) { buf, n -> out.write(buf, 0, n); total += n; onProgress?.invoke(total) }
        }
    }

    override suspend fun createNewFolder(name: String, parentId: String?): CloudFile = dav {
        val parent = parentId ?: base
        val path = joinDavPath(parent, name)
        try { client.mkcol(path) } catch (e: DavProtocolException) { if (e.status == 409) client.mkcols(path) else throw e }
        CloudFile(id = path, name = name, size = 0, createdTime = nowMs(), parentId = parent)
    }

    /** Uploads, and calibrates from this write whether the server propagates child changes to the folder mtime. */
    override suspend fun upload(name: String, file: Path, parentId: String): CloudFile = upload(name, file, parentId, FileSystem.SYSTEM)

    /**
     * Whether this server failed to honour `If-None-Match: *` on a PUT, once in this adapter's life: it refused the
     * conditional PUT as unsupported (400, 405, 417, 501), or answered 412 for a name that is not there. [uploadNew] then
     * checks the name itself before a plain PUT (not atomic, but never replacing a file it sees).
     */
    @kotlin.concurrent.Volatile private var conditionalPutUnsupported = false

    /**
     * Never replaces an existing file of that name: [CloudFileExistsException] only when one is really there. With
     * `If-None-Match: *`; a server that refuses the header (#4298 review: 400/405/417/501, or 412 for a name it does not
     * have) gets a plain PUT after a look at the exact path, and so does every later upload of this adapter.
     */
    override suspend fun uploadNew(name: String, file: Path, parentId: String): CloudFile =
        upload(name, file, parentId, FileSystem.SYSTEM, onlyIfAbsent = true)

    /**
     * Throws [CloudFileExistsException] unless [path] is free: only a not-found answer means free. Any other successful
     * answer counts as there, even one whose href this client cannot map back to [path] (a proxy rewriting paths).
     */
    private suspend fun requireAbsent(path: String, cause: Throwable? = null) {
        try { client.propfind(path, 0, collection = false) } catch (_: DavNotFoundException) { return }
        throw CloudFileExistsException("WebDAV: $path exists", cause)
    }

    private suspend fun upload(name: String, file: Path, parentId: String, fs: FileSystem, onlyIfAbsent: Boolean = false): CloudFile = dav {
        val path = joinDavPath(parentId, name)
        // Always a fresh baseline: a cached value from before an earlier delete would let that delete's
        // mtime bump be credited to this PUT.
        val m0 = client.propfind(parentId, 0, collection = true).also(::remember).firstOrNull { it.path == parentId }?.lastModified
        if (onlyIfAbsent && conditionalPutUnsupported) {
            requireAbsent(path)
            putFile(path, file, fs, onlyIfAbsent = false)
        } else try {
            putFile(path, file, fs, onlyIfAbsent)
        } catch (e: Exception) {
            val status = (e as? DavProtocolException)?.status ?: (e as? DavTransientException)?.status
            if (!onlyIfAbsent || status !in CONDITIONAL_PUT_REFUSALS) throw e
            // 412 normally means the name is taken. Only a file really there is refused: a server that answers 412
            // whatever is there (or rejects the header) must not stall the uploads, nor overwrite a patch that a
            // lagging listing does not show.
            requireAbsent(path, e)
            Log.w(TAG, "WebDAV server refused If-None-Match: * (HTTP $status) for a free name: uploading without it", e)
            putFile(path, file, fs, onlyIfAbsent = false)
            // Only once the plain PUT worked: the refusal was the header's, not a passing failure of the server.
            conditionalPutUnsupported = true
        }
        // The PUT succeeded; calibration is best effort and must never fail the upload.
        var uploaded: DavResource? = null
        try {
            val m1 = client.propfind(parentId, 0, collection = true).also(::remember).firstOrNull { it.path == parentId }?.lastModified
            uploaded = client.propfind(path, 0, collection = false).firstOrNull { it.path == path }
            decidePropagation(m0, m1, uploaded?.lastModified)?.let {
                if (it != state.propagation) Log.i(TAG, "WebDAV folder-mtime propagation: $it")
                state.propagation = it
            }
        } catch (e: DavException) {
            Log.w(TAG, "WebDAV calibration after upload failed; upload kept", e)
        } catch (e: IOException) {
            Log.w(TAG, "WebDAV calibration after upload failed; upload kept", e)
        }
        uploaded?.toCloudFile() ?: CloudFile(path, name, fs.metadata(file).size ?: 0L, nowMs(), parentId)
    }

    private suspend fun putFile(path: String, file: Path, fs: FileSystem, onlyIfAbsent: Boolean) =
        client.put(path, fs.metadata(file).size ?: 0L, GZIP_MIMETYPE, onlyIfAbsent) { ch ->
            fs.source(file).buffer().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = input.read(buf); if (n < 0) break; ch.writeFully(buf, 0, n) }
            }
        }

    override suspend fun delete(id: String) = deleteResource(id, collection = false)

    override suspend fun deleteFolder(id: String) = deleteResource(id, collection = true)

    private suspend fun deleteResource(id: String, collection: Boolean) = dav {
        client.delete(id, collection)
        // The parent's mtime may have just changed; a cached value would be stale.
        synchronized(folderMtimesLock) { folderMtimes.remove(id.substringBeforeLast('/', "")) } // L1-common-ok: atomicfu lock
        Unit
    }

    override suspend fun isSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String): Boolean {
        val secret = dbDef.dao.getString(WEBDAV_SECRET_FILE_NAME_KEY) ?: return false
        return try { getFile(joinDavPath(id, secret)); true } catch (e: FileNotFoundException) {
            dbDef.dao.removeConfig(WEBDAV_SECRET_FILE_NAME_KEY); false
        }
    }

    @OptIn(ExperimentalUuidApi::class)
    override suspend fun makeSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String) {
        val secret = "device-known-$deviceId-${Uuid.random()}"
        // Same location as the old File.createTempFile default: the JVM temp directory.
        val tmp = createTempFile(FileSystem.SYSTEM_TEMPORARY_DIRECTORY, "webdav-secret")
        try { upload(secret, tmp, id, FileSystem.SYSTEM) } finally { FileSystem.SYSTEM.delete(tmp) }
        dbDef.dao.setConfig(WEBDAV_SECRET_FILE_NAME_KEY, secret)
    }

    override suspend fun getConfigs(dbDef: SyncableDatabaseAccessor<*>): List<SyncConfiguration> =
        listOfNotNull(dbDef.dao.getConfig(WEBDAV_SECRET_FILE_NAME_KEY))

    private fun DavResource.toCloudFile() = CloudFile(
        id = path, name = name, size = contentLength,
        createdTime = ((lastModified ?: creationDate) ?: 0L) - client.serverClockOffsetMs,
        parentId = parent,
        etag = etag,
        serverModifiedTime = lastModified,
    )

    /** Maps a missing resource to FileNotFoundException (the sync layer's "not there" signal) and user-actionable failures to [CloudSyncUserFacingException]. */
    private suspend fun <T> dav(block: suspend () -> T): T = try { block() }
    catch (e: DavNotFoundException) { throw FileNotFoundException("WebDAV: not found ${e.path}") }
    catch (e: DavUntrustedCertificateException) { throw CloudSyncUserFacingException(ui.message(WebDavMessage.CERTIFICATE_CHANGED), true, e) }
    catch (e: DavAuthException) { throw CloudSyncUserFacingException(ui.message(WebDavMessage.WRONG_CREDENTIALS), true, e) }
    catch (e: DavQuotaException) { throw CloudSyncUserFacingException(ui.message(WebDavMessage.STORAGE_FULL), false, e) }

    companion object {
        const val CLOCK_MARGIN_MS = 120_000L
        const val CACHE_TTL_MS = 60_000L
        /**
         * Concurrent folder PROPFINDs of one [listFiles] (the sync folder list, documents). [listPatchFolders] is bounded
         * by the caller's slots instead, which CloudSync shares over every category of a pass.
         */
        const val MAX_PARALLEL_LISTINGS = MAX_PARALLEL_FOLDER_LISTINGS
        /** Answers to a conditional PUT that may mean the server does not support `If-None-Match: *` (or 412: taken). */
        private val CONDITIONAL_PUT_REFUSALS = setOf(400, 405, 412, 417, 501)
        private const val TAG = "WebDavCloudAdapter"
    }
}
