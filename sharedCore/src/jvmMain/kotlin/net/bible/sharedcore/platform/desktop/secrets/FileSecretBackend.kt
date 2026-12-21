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
package net.bible.sharedcore.platform.desktop.secrets

import net.bible.sharedcore.log.Log
import java.io.IOException
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/**
 * A [KeyringBackend] over one owner-only `java.util.Properties` file, normally `<config>/secrets.properties`
 * (`DesktopPaths.secretsFile`). It is the snap's secret store: a strictly confined snap gets no auto-connected
 * Secret Service, and sync credentials must still survive a restart, so they are kept the way Android keeps them, in
 * device-local storage private to the app. The file is outside the database and module folders, so an AndBible backup
 * or sync never carries it.
 *
 * - On POSIX file systems the file is 0600. Its folder (the whole device-local config folder, which also holds
 *   `device-settings.properties`) is created 0700, and a folder open to group or others is tightened to 0700.
 * - Every write goes to a temporary file in the same folder, is forced to disk, then atomically replaces the file.
 * - The file is read on every call, so a new instance (the next app start) sees what an earlier one wrote. Instances
 *   over one file in this process share a lock, so concurrent writers lose nothing.
 * - A malformed file (bad UTF-8, bad `\u` escape) is logged once and read as empty. It is never rewritten by a read;
 *   the first write that changes a value moves it aside to `<name>.corrupt-<epoch ms>` (0600) and writes a fresh file.
 * - Any other I/O failure (permission denied, a folder that cannot be searched) is thrown, never read as "empty":
 *   that would let the next write replace every stored credential.
 * - Temporary files left by a write that was killed are removed by the next write.
 */
class FileSecretBackend(file: Path) : KeyringBackend {
    private val file: Path = file.toAbsolutePath().normalize()
    private val lock: Any = LOCKS.computeIfAbsent(this.file) { Any() }
    private val posix: Boolean = "posix" in this.file.fileSystem.supportedFileAttributeViews()

    override fun get(service: String, account: String): String? = synchronized(lock) { read().values[key(service, account)] }

    override fun set(service: String, account: String, value: String) = update { it[key(service, account)] = value }

    override fun delete(service: String, account: String) = update { it.remove(key(service, account)) }

    private class Contents(val values: Map<String, String>, val corrupt: Boolean)

    /** The last modification time of a corrupt file already logged, so each corruption is logged once. */
    @Volatile private var loggedCorruption: Long? = null

    private fun read(): Contents {
        if (Files.notExists(file)) return Contents(emptyMap(), corrupt = false)
        // Neither "exists" nor "does not exist": the folder cannot be searched. Not the same as absent.
        if (!Files.exists(file)) throw IOException("Cannot tell whether the secrets file $file exists")
        val props = Properties()
        return try {
            // newBufferedReader reports malformed UTF-8 instead of replacing it.
            Files.newBufferedReader(file, StandardCharsets.UTF_8).use { props.load(it) }
            Contents(props.stringPropertyNames().associateWith { props.getProperty(it) }, corrupt = false)
        } catch (e: CharacterCodingException) {
            corruptContents(e)
        } catch (e: IllegalArgumentException) {
            corruptContents(e) // malformed \u escape
        }
    }

    private fun corruptContents(e: Exception): Contents {
        val modified = runCatching { Files.getLastModifiedTime(file).toMillis() }.getOrNull()
        if (modified == null || modified != loggedCorruption) {
            loggedCorruption = modified
            Log.w(TAG, "Malformed secrets file $file; treating it as empty until the next write keeps it aside", e) // never contents
        }
        return Contents(emptyMap(), corrupt = true)
    }

    private fun update(change: (MutableMap<String, String>) -> Unit) = synchronized(lock) {
        val current = read()
        val values = current.values.toMutableMap()
        change(values)
        if (values == current.values) return@synchronized
        val directory = file.parent
        Files.createDirectories(directory, *attributes(DIRECTORY_MODE))
        if (posix && Files.getPosixFilePermissions(directory).any { it !in OWNER_PERMISSIONS }) {
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString(DIRECTORY_MODE))
        }
        removeStaleTemporaryFiles(directory)
        if (current.corrupt) keepCorruptFileAside()
        write(directory, values)
    }

    private fun removeStaleTemporaryFiles(directory: Path) {
        val prefix = file.fileName.toString()
        Files.newDirectoryStream(directory) { it.fileName.toString().let { n -> n.startsWith(prefix) && n.endsWith(TEMP_SUFFIX) } }
            .use { stale -> stale.forEach { Files.deleteIfExists(it) } }
    }

    private fun keepCorruptFileAside() {
        val aside = file.resolveSibling(file.fileName.toString() + CORRUPT_SUFFIX + System.currentTimeMillis())
        Files.move(file, aside)
        if (posix) Files.setPosixFilePermissions(aside, PosixFilePermissions.fromString(FILE_MODE))
        Log.w(TAG, "Kept the unreadable secrets file as $aside")
    }

    private fun write(directory: Path, values: Map<String, String>) {
        val temp = Files.createTempFile(directory, file.fileName.toString(), TEMP_SUFFIX, *attributes(FILE_MODE))
        try {
            FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use { channel ->
                val writer = Channels.newWriter(channel, StandardCharsets.UTF_8)
                Properties().apply { values.forEach { (k, v) -> setProperty(k, v) } }.store(writer, null)
                writer.flush()
                channel.force(true)
            }
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
            }
            syncDirectory(directory)
        } catch (e: IOException) {
            throw IOException("Could not write the secrets file $file", e)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    /** Makes the rename durable by forcing the parent folder (POSIX only); a failure is ignored. */
    private fun syncDirectory(directory: Path) {
        if (!posix) return
        runCatching { FileChannel.open(directory, StandardOpenOption.READ).use { it.force(true) } }
    }

    private fun attributes(mode: String): Array<FileAttribute<*>> =
        if (posix) arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(mode))) else emptyArray()

    companion object {
        const val FILE_NAME = "secrets.properties"
        private const val CORRUPT_SUFFIX = ".corrupt-"
        private const val TEMP_SUFFIX = ".tmp"
        private val OWNER_PERMISSIONS =
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)
        private const val FILE_MODE = "rw-------"
        private const val DIRECTORY_MODE = "rwx------"
        private const val TAG = "FileSecretBackend"

        /** One lock per file across instances in this process. */
        private val LOCKS = ConcurrentHashMap<Path, Any>()

        private fun key(service: String, account: String) = "$service/$account"
    }
}
