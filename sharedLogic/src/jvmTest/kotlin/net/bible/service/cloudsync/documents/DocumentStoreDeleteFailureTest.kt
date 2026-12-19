package net.bible.service.cloudsync.documents

import kotlinx.coroutines.runBlocking
import net.bible.android.database.SyncConfiguration
import net.bible.service.cloudsync.CloudAdapter
import net.bible.service.cloudsync.SyncableDatabaseAccessor
import net.bible.service.db.newTestDir
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.cloud.CloudFile
import net.bible.sharedcore.platform.cloud.DownloadProgressListener
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * #4300 review B-I-a: Nextcloud and WebDAV deletes throw on a refusal (403, 423, a 207 partial failure). The document
 * store's clean-up deletes (an older archive, the previous meta.json, archives under a tombstone) lose nothing when
 * they fail, so they no longer fail the upload: before, the archive was sent, the clean-up threw, meta.json was never
 * written, and every later pass sent the archive again.
 */
class DocumentStoreDeleteFailureTest {
    private val dir = newTestDir()

    @AfterTest fun cleanUp() { FileSystem.SYSTEM.deleteRecursively(dir.toPath()) }

    private class Env(private val dir: String) : AppEnvironment {
        override val isInitialized = true
        override val deviceIdentifier = "test-device"
        override val isDiscrete = false
        override val isBeta = false
        override val isDebugMode = true
        override val applicationNameMedium = "Test"
        override val packageName = "net.bible.android.activity"
        override val versionNumber = 1L
        override val isMeteredNetwork = false
        override val megabytesFree = 1000L
        override val tmpDir = dir
        override val cacheDir = dir
        override val dbBackupPath = dir
        override val lastCrashTime = 0L
        override val apkPath: String? = null
        override fun databasePath(name: String) = "$dir/$name"
        override fun deleteDatabase(name: String) = false
    }

    /** A WebDAV-like tree: an upload replaces a file of the same name; every delete is refused (a locked file, 423). */
    private class Adapter : CloudAdapter {
        val files = mutableListOf<CloudFile>()
        val folders = mutableListOf<CloudFile>()
        val uploads = mutableListOf<String>()
        val deleteAttempts = mutableListOf<String>()
        var refuseMetaDeletes = true
        private var next = 0
        override val signedIn = true
        override suspend fun signIn() = true
        override suspend fun signOut() {}
        override suspend fun getFolders(parentId: String) = folders.filter { it.parentId == parentId }
        override suspend fun listFiles(parentsIds: List<String>?, name: String?, mimeType: String?, createdTimeAtLeast: Long?) =
            files.filter { (parentsIds == null || it.parentId in parentsIds) && (name == null || it.name == name) }
        override suspend fun download(id: String, sink: Sink, onProgress: DownloadProgressListener?) = error("unused")
        override suspend fun createNewFolder(name: String, parentId: String?) =
            CloudFile("folder-${next++}", name, 0L, 1L, parentId ?: "").also { folders += it }
        override suspend fun upload(name: String, file: Path, parentId: String): CloudFile {
            uploads += name
            files.removeAll { it.parentId == parentId && it.name == name }
            return CloudFile("file-${next++}", name, 1L, next.toLong(), parentId).also { files += it }
        }
        override suspend fun delete(id: String) {
            deleteAttempts += id
            if (!refuseMetaDeletes && files.any { it.id == id && it.name == DOCUMENT_META_FILENAME }) {
                files.removeAll { it.id == id }
                return
            }
            throw okio.IOException("423 Locked")
        }
        override suspend fun get(id: String): CloudFile = (files + folders).first { it.id == id }
        override suspend fun isSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String) = true
        override suspend fun makeSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String) {}
        override suspend fun getConfigs(dbDef: SyncableDatabaseAccessor<*>) = emptyList<SyncConfiguration>()
    }

    private fun meta(version: String, deleted: Boolean = false) = DocumentSyncMeta(initials = "KJV", name = "KJV",
        documentType = DocumentType.SWORD, version = version, size = 10L, language = "en", sourceDevice = "me", timestamp = 2_000L,
        deleted = deleted)

    private fun archive(): Path = "$dir/archive.zip".toPath().also { FileSystem.SYSTEM.write(it) { writeUtf8("zip") } }

    @Test fun refusedCleanUpDeletesDoNotFailTheUpload() = runBlocking {
        val adapter = Adapter()
        val store = DocumentStore(adapter, "root", Env(dir))
        store.uploadDocument(meta("1.0"), archive())
        adapter.refuseMetaDeletes = false
        adapter.uploads.clear()

        store.uploadDocument(meta("2.0"), archive()) // the 1.0 archive's delete is refused

        assertEquals(listOf("2.0.abmd.zip", DOCUMENT_META_FILENAME), adapter.uploads, "meta.json is written after the refused delete")
        assertTrue(adapter.deleteAttempts.isNotEmpty(), "sanity: a delete was tried")
        assertEquals(setOf("1.0.abmd.zip", "2.0.abmd.zip", DOCUMENT_META_FILENAME), adapter.files.map { it.name }.toSet(),
            "the old archive is left in place")
    }

    @Test fun refusedArchiveDeleteDoesNotFailTheTombstone() = runBlocking {
        val adapter = Adapter()
        val store = DocumentStore(adapter, "root", Env(dir))
        store.uploadDocument(meta("1.0"), archive())
        adapter.refuseMetaDeletes = false
        adapter.uploads.clear()

        store.writeTombstone(meta("1.0"))

        assertEquals(listOf(DOCUMENT_META_FILENAME), adapter.uploads)
        assertTrue(adapter.deleteAttempts.size >= 2, "the meta's and the archive's deletes were both tried: ${adapter.deleteAttempts}")
    }

    @Test fun refusedMetaDeleteFailsTheTombstoneAndKeepsTheArchive() = runBlocking {
        val adapter = Adapter()
        val store = DocumentStore(adapter, "root", Env(dir))
        store.uploadDocument(meta("1.0"), archive())
        adapter.uploads.clear()

        assertFailsWith<okio.IOException> { store.writeTombstone(meta("1.0")) }

        assertTrue(adapter.uploads.isEmpty(), "no tombstone is written beside the live meta: ${adapter.uploads}")
        assertTrue(adapter.files.any { it.name == "1.0.abmd.zip" }, "the archive stays under the live meta")
    }

    @Test fun purgeStillReportsARefusedDelete() = runBlocking {
        val adapter = Adapter()
        val store = DocumentStore(adapter, "root", Env(dir))
        store.uploadDocument(meta("1.0"), archive())
        assertFailsWith<okio.IOException> { store.deleteDocument("KJV") }
        Unit
    }
}
