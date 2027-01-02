/*
 * Copyright (c) 2023 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.service.sword.mybible

import okio.use
import net.bible.sharedcore.log.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.android.database.repoJson
import androidx.sqlite.SQLiteException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import net.bible.service.download.GenericFileDownloader
import org.crosswire.common.util.NetUtil
import org.crosswire.jsword.book.AbstractBookList
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.install.InstallException
import org.crosswire.jsword.book.install.Installer
import org.crosswire.jsword.book.sword.NullBackend
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.book.sword.SwordBookDriver
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.common.util.KFiles
import org.crosswire.common.util.KUri
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import okio.ByteString.Companion.encodeUtf8
import net.bible.service.download.parseKnownUrl
import net.bible.service.sword.epub.child
import net.bible.sharedlogic.util.currentTimeMillis
import net.bible.service.common.safeZipEntryPath
import org.crosswire.common.compress.ZipReader

@Serializable
class MyBibleModuleSpec (
    val file_name: String,
    val description: String,
    var download_url: String = "",
    val language_code: String = "en",
    val update_date: String = "",
    val update_info: String = "",
)

@Serializable
class MyBibleRepositorySpec (
    val url: String,
    val file_name: String,
    val description: String,
    val modules: List<MyBibleModuleSpec>
) {
    companion object {
        fun fromJson(jsonString: String): MyBibleRepositorySpec {
            return repoJson.decodeFromString(serializer(), jsonString)
        }
    }
}

/** Where all repositories saved their list before #4428; the `url` in it tells which one's it is. */
private const val SHARED_MANIFEST = "manifest.json"
private val OWN_MANIFEST = Regex("manifest-[0-9a-f]{64}\\.json")

/** One list per manifest address: a hash is a safe file name for any address. */
private fun ownManifestName(manifestUrl: String) = "manifest-${manifestUrl.encodeUtf8().sha256().hex()}.json"

class MyBibleInstaller(private val manifestUrl: String, private val downloader: GenericFileDownloader, private val environment: AppEnvironment): Installer, AbstractBookList() {
    override fun getType(): String  = "mybible-https"
    private val myBibleDir = myBibleModulesDir()
    private val localManifestFile = myBibleDir.child(ownManifestName(manifestUrl))
    private val sharedManifestFile = myBibleDir.child(SHARED_MANIFEST)
    private var spec: MyBibleRepositorySpec? = readSpec()
    private val moduleSpecs get() = spec?.modules?.filter { it.download_url.startsWith("https://") }?: emptyList()
    /** The list on the device: this repository's own, or else the one saved before #4428, if it is this repository's. */
    private fun readSpec(): MyBibleRepositorySpec? = readSpec(localManifestFile) ?: readSharedSpec()

    private fun readSharedSpec(): MyBibleRepositorySpec? = readSpec(sharedManifestFile)?.takeIf { it.url == manifestUrl }

    private fun readSpec(manifest: Path): MyBibleRepositorySpec? {
        if(KFiles.isFile(manifest)) {
            return try {
                parseSpec(manifest)
            } catch (e: SerializationException) {
                KFiles.delete(manifest)
                null
            }
        }
        return null
    }

    private fun parseSpec(manifest: Path): MyBibleRepositorySpec {
        val spec = MyBibleRepositorySpec.fromJson(KFiles.readBytes(manifest).decodeToString())
        for(modSpec in spec.modules) {
            modSpec.download_url = modSpec.download_url.replace("http://", "https://")
        }
        return spec
    }

    private val fakeDriver = SwordBookDriver.instance()
    private val nullBackend = NullBackend()

    /** `File(name).nameWithoutExtension` */
    private fun fileBaseName(fileName: String): String = fileName.substringAfterLast('/').substringBeforeLast('.')

    private fun categoryFromFilename(filename: String): String {
        val isCommentary = filename.contains(".commentaries")
        val isDictionary = filename.contains(".dictionaries")
        return when {
            isCommentary -> "Commentaries"
            isDictionary -> "Lexicons / Dictionaries"
            else -> "Biblical Texts"
        }
    }

    override fun getBooks(): MutableList<Book> = moduleSpecs.map {
        val initials = "MyBible-" + sanitizeModuleName(fileBaseName(it.file_name))
        val abbreviation = fileBaseName(it.file_name).split(".", limit = 2)[0]
        val config = getConfig(
            initials = initials,
            description = it.description,
            abbreviation = abbreviation,
            language = it.language_code,
            category = categoryFromFilename(it.file_name),
            moduleFileName = "",
            downloadUrl = it.download_url
        )
        val metadata = SwordBookMetaData(config.encodeToByteArray(), initials)
        metadata.setDriver(fakeDriver)
        SwordBook(metadata, nullBackend)
    }.toMutableList()

    override fun getInstallerDefinition(): String {
        return "mybible-manifest:$manifestUrl"
    }

    override fun toRemoteURI(book: Book): KUri = KUri(book.myBibleDownloadUrl)

    override fun getBook(name: String): Book? = getBooks().find { it.name == name }

    override suspend fun getSize(book: Book): Int {
        // Note: This is completely unused in JSword API currently
        return NetUtil.getSize(KUri(book.myBibleDownloadUrl))
    }

    // Note: This is completely unused in JSword API currently
    override suspend fun isNewer(book: Book): Boolean = false

    /** The manifest on the device is replaced only by a readable one, not by the block page of a network filter. */
    override suspend fun reloadBookList() {
        val url = parseKnownUrl(manifestUrl)
        // Beside the manifest, so that it can take its place in one step: a half-written one would lose the list.
        val newManifest = myBibleDir.child("manifest-${kotlin.random.Random.nextLong().toULong()}.tmp")
        try {
            KFiles.createDirectories(myBibleDir)
            // Not reported as a failed file: the exception makes the repository a failed one, which is named instead.
            if (!downloader.downloadFileWithProgress(url, newManifest, "MyBible manifest", reportError = false))
                throw InstallException("Could not download $manifestUrl")
            val newSpec = parseSpec(newManifest)
            FileSystem.SYSTEM.atomicMove(newManifest, localManifestFile)
            spec = newSpec
            if (readSharedSpec() != null) KFiles.delete(sharedManifestFile)
        } catch (e: SerializationException) {
            throw InstallException("Unreadable MyBible manifest $manifestUrl", e)
        } finally {
            KFiles.delete(newManifest)
        }
    }

    private fun createTmpDir(): Path {
        val tmpDir = environment.cacheDir.toPath().child("mybible")
        // was File.mkdirs(), which only returned false; a failure still surfaces when the download writes there
        try { KFiles.createDirectories(tmpDir) } catch (e: IOException) { Log.w(TAG, "Could not create $tmpDir", e) }
        return tmpDir
    }

    override suspend fun indexLastUpdated(): Long = downloader.lastModified(parseKnownUrl(manifestUrl)) ?: 0L

    override suspend fun install(book: Book) = install(book, null)

    override suspend fun install(book: Book, jobId: String?) {
        Log.i(TAG, "Installing MyBible book ${book.initials}, $jobId")
        val tmpDir = createTmpDir()
        val url = book.myBibleDownloadUrl
        val moduleSpec = moduleSpecs.find { it.download_url == url } ?: throw InstallException("Spec error")
        val tmpFile = tmpDir.child(moduleSpec.file_name)
        downloader.downloadDocumentFile(KUri(url), tmpFile, jobId)
        val staging = tmpDir.child("install-${currentTimeMillis()}-${kotlin.random.Random.nextLong().toULong()}")
        try { KFiles.createDirectories(staging) } catch (e: IOException) { throw InstallException("Unable to stage MyBible module", e) }
        try {
            prepareModuleFiles(tmpFile, staging, moduleSpec.file_name)
            val modules = FileSystem.SYSTEM.listRecursively(staging)
                .filter { KFiles.isFile(it) && it.name.substringAfterLast('.', "").equals("SQLite3", true) }.toList()
            if (modules.isEmpty()) throw InstallException("No supported MyBible module in download")
            modules.forEach { file ->
                val state = SqliteVerseBackendState(file)
                try {
                    val tables = state.rows("select name from sqlite_master where type = 'table'") { it.getText(0) }
                    // Match the reader's category precedence and validate columns even for empty tables.
                    val contentQuery = when {
                        "verses" in tables -> "select _rowid_, book_number, chapter, verse, text from verses limit 0"
                        "commentaries" in tables -> "select _rowid_, book_number, chapter_number_from, verse_number_from, chapter_number_to, verse_number_to, text from commentaries limit 0"
                        "dictionary" in tables -> "select _rowid_, topic, definition from dictionary limit 0"
                        else -> throw InstallException("Unsupported MyBible module")
                    }
                    state.rows(contentQuery) { Unit }
                    state.getBookMetaData()
                } catch (e: SQLiteException) {
                    throw InstallException("Invalid MyBible module", e)
                } finally {
                    state.close()
                    // Validation uses a temporary path, not the installed module's identity.
                    try {
                        MyBibleVersificationStore.remove(file)
                    } catch (e: IOException) {
                        Log.w(TAG, "Could not remove temporary MyBible versification state for $file", e)
                    }
                }
            }
            // Validate the complete payload before exposing any files to the installed-book scan.
            currentCoroutineContext().ensureActive()
            // Migrate the old tree before exposing this genuinely new download to discovery.
            val migrated = migrateLegacyMyBibleModules()
            val dir = myBibleDir.child(book.initials)
            KFiles.createDirectories(dir)
            modules.forEach { file ->
                val target = dir.child(file.relativeTo(staging).toString())
                KFiles.createDirectories(target.parent!!)
                // Copied under a name no scan matches, then swapped in: a module file it replaces comes back if
                // the new one cannot be opened where it is installed (#4293).
                val newFile = net.bible.service.sword.installingPath(target)
                try {
                    FileSystem.SYSTEM.copy(file, newFile)
                } catch (e: IOException) {
                    net.bible.service.sword.discardInstallingPath(newFile)
                    throw e
                }
                val loaded = net.bible.service.sword.publishModuleFile(
                    newFile, target, release = { net.bible.service.sword.releaseInstalledModuleFile(it) },
                ) {
                    // Registered one by one first, so a failure is reported as this download's.
                    addMyBibleBook(it, allowVersificationDetection = migrated, reportFailure = false, replaceRegistered = true)
                }
                // Files of this download published before a failing one stay installed and usable; the error names
                // the file that could not be opened.
                if (!loaded) throw net.bible.service.sword.ModuleOpenFailedException(target.name)
            }
            // Modules already in the folder but not yet registered (e.g. before the first startup scan); failures
            // there are summarised once, they are not this download's (#4293).
            addManuallyInstalledMyBibleBooks()
            net.bible.service.sword.flushModuleLoadFailures()
        } catch (e: IOException) {
            throw InstallException("Unable to install MyBible module", e)
        } finally {
            KFiles.deleteRecursively(staging)
            KFiles.delete(tmpFile)
        }
    }

    private suspend fun prepareModuleFiles(download: Path, staging: Path, filename: String) {
        val sqliteHeader = "SQLite format 3\u0000".encodeToByteArray()
        val header = ByteArray(sqliteHeader.size)
        FileSystem.SYSTEM.source(download).buffer().use { it.readByteArray(header.size.toLong()) }.copyInto(header)
        if (header.contentEquals(sqliteHeader)) {
            FileSystem.SYSTEM.copy(download, staging.child(filename.substringAfterLast('/')))
        } else {
            ZipReader(FileSystem.SYSTEM.source(download)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry() ?: break
                    currentCoroutineContext().ensureActive()
                    if (entry.isDirectory) continue
                    // Preserve the legacy filename prefix while rejecting archive traversal.
                    val safe = safeZipEntryPath(filename.replace(".zip", "") + entry.name)
                        ?: throw InstallException("Invalid MyBible archive path")
                    val target = staging / safe
                    target.parent?.let { FileSystem.SYSTEM.createDirectories(it) }
                    FileSystem.SYSTEM.sink(target).buffer().use { it.writeAll(zip.entry) }
                }
            }
        }
    }

    override suspend fun downloadSearchIndex(book: Book, tempDest: KUri) {}

    override fun close() {}

    companion object {
        /**
         * Removes the lists of addresses that no repository has any more (removed or edited). Only files named by
         * [ownManifestName]: the folder holds the modules.
         */
        fun deleteListsExcept(manifestUrls: Collection<String>) {
            val dir = myBibleModulesDir()
            val kept = manifestUrls.mapTo(HashSet()) { ownManifestName(it) }
            KFiles.listOrNull(dir)
                ?.filter { OWN_MANIFEST.matches(it) && it !in kept && KFiles.isFile(dir.child(it)) }
                ?.forEach { KFiles.delete(dir.child(it)) }
        }
    }
}
