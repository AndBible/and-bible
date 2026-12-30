package net.bible.sharedcore.platform.cloud

import okio.Path
import okio.Sink

data class CloudFile(
    val id: String,
    val name: String,
    val size: Long,
    val createdTime: Long,
    val parentId: String,
    /**
     * The provider's content version token for this file (a WebDAV `getetag`), or null when the provider does not
     * report one. It changes whenever the file's content changes, so an equal token means unchanged content.
     */
    val etag: String? = null,
    /**
     * The provider's own modification time exactly as it listed it (server clock, before any clock-offset
     * adjustment that [createdTime] may carry), or null when the provider does not report one. Unlike
     * [createdTime] it does not jitter between listings, so an equal value means the same server-side write
     * time (to the provider's resolution, often whole seconds).
     */
    val serverModifiedTime: Long? = null,
)

/**
 * Cumulative bytes written so far during [CloudFileStore.download], reported periodically as the
 * transfer progresses. The callback may throw to abort the download cooperatively.
 */
typealias DownloadProgressListener = (bytesDownloaded: Long) -> Unit

/**
 * File operations of a sync backend. A missing [CloudFile.id] throws `okio.FileNotFoundException`
 * (`java.io.FileNotFoundException` on the JVM), which the sync engine treats as "gone".
 */
interface CloudFileStore {
    val signedIn: Boolean
    suspend fun signIn(): Boolean
    suspend fun signOut()
    suspend fun get(id: String): CloudFile
    suspend fun listFiles(
        parentsIds: List<String>? = null,
        name: String? = null,
        mimeType: String? = null,
        createdTimeAtLeast: Long? = null
    ): List<CloudFile>
    suspend fun getFolders(parentId: String): List<CloudFile>
    /** Downloads to [sink], closing it on completion or failure. */
    suspend fun download(id: String, sink: Sink, onProgress: DownloadProgressListener? = null)
    suspend fun createNewFolder(name: String, parentId: String? = null): CloudFile
    suspend fun upload(name: String, file: Path, parentId: String): CloudFile
    /** Deletes the file [id]; a folder goes through [deleteFolder]. */
    suspend fun delete(id: String)
    /** Deletes the folder [id] with everything in it. The default is [delete], for a backend that addresses both alike. */
    suspend fun deleteFolder(id: String) = delete(id)
}
