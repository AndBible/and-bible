package net.bible.sharedcore.platform.cloud

import okio.Buffer
import okio.FileNotFoundException
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.use

/**
 * A [CloudFileStore] over a directory tree (iCloud Drive's ubiquity container on iOS). Ids are paths
 * relative to the root ("" is the root); folders are directories. [root] is null when signed out.
 * Symlinks are rejected, including inside recursively visited directories, to confine all access.
 */
class FileTreeCloudStore(
    private val fs: FileSystem,
    private val root: () -> Path?,
    private val coordination: FileCoordination = FileCoordination.PassThrough,
    private val downloadTimeoutMs: Long = 60_000,
    private val now: () -> Long,
) : CloudFileStore {
    override val signedIn: Boolean get() = root() != null
    override suspend fun signIn(): Boolean = signedIn
    override suspend fun signOut() = Unit

    private fun currentRoot(): Path {
        val path = root() ?: throw IOException("not signed in")
        if (!path.isAbsolute) throw IOException("cloud root must be absolute")
        // The provider root is trusted: Apple commonly aliases /var to /private/var.
        // Only ids and paths below this canonical boundary are untrusted.
        return fs.canonicalize(path)
    }

    private fun rejectSymlinks(path: Path) {
        var current = path.root ?: throw IOException("expected absolute path")
        for (segment in path.segments) {
            current /= segment
            if (fs.metadataOrNull(current)?.symlinkTarget != null) {
                throw IOException("symlinks are not supported: $current")
            }
        }
    }

    private fun resolve(base: Path, id: String): Path {
        if (id.isNotEmpty() && (id.toPath().isAbsolute || '\\' in id || ':' in id ||
                id.split('/').any { it == ".." || it == "." || it.isEmpty() })) {
            throw IOException("invalid cloud id: $id")
        }
        return (if (id.isEmpty()) base else base / id).also { rejectSymlinks(it) }
    }

    private fun childId(parent: String, name: String): String {
        if (name.isEmpty() || '/' in name || '\\' in name || ':' in name || name == "." || name == "..") {
            throw IOException("invalid cloud name: $name")
        }
        return if (parent.isEmpty()) name else "$parent/$name"
    }

    // Coordinators may supply a different URL; it must satisfy the same confinement rules.
    private fun coordinatedPath(base: Path, path: Path): Path = resolve(base, path.relativeTo(base).toString())

    private fun describe(base: Path, id: String): CloudFile {
        val path = resolve(base, id)
        val metadata = fs.metadataOrNull(path)
            ?: return describePlaceholder(base, id) ?: throw FileNotFoundException(id)
        return CloudFile(id, path.name, if (metadata.isDirectory) 0 else metadata.size ?: 0,
            metadata.createdAtMillis ?: metadata.lastModifiedAtMillis ?: 0, id.substringBeforeLast('/', ""))
    }

    /**
     * Before iOS 17 (the app supports iOS 16) an evicted, not yet downloaded iCloud file `X` exists in the container
     * only as a placeholder named `.X.icloud` in the same directory, so a raw listing would show the file as missing
     * and sync would send it again in a loop. This returns the file as [id] (the real id, name `X`) described from
     * its placeholder, or null when [id] has no placeholder. The size is 0 (unknown until downloaded);
     * `download` asks the coordinator to materialise the real path.
     */
    private fun describePlaceholder(base: Path, id: String): CloudFile? {
        val name = id.substringAfterLast('/')
        val parent = id.substringBeforeLast('/', "")
        val placeholderId = childId(parent, ".$name.icloud")
        if (!isPlaceholderName(".$name.icloud")) return null
        val metadata = fs.metadataOrNull(resolve(base, placeholderId))?.takeIf { !it.isDirectory } ?: return null
        return CloudFile(id, name, 0, metadata.createdAtMillis ?: metadata.lastModifiedAtMillis ?: 0, parent)
    }

    /** True for `.X.icloud` with a non-empty `X`; `.icloud` alone or `.foo` are ordinary names. */
    private fun isPlaceholderName(name: String): Boolean =
        name.length > PLACEHOLDER_PREFIX.length + PLACEHOLDER_SUFFIX.length &&
            name.startsWith(PLACEHOLDER_PREFIX) && name.endsWith(PLACEHOLDER_SUFFIX)

    override suspend fun get(id: String): CloudFile = describe(currentRoot(), id)

    private fun children(base: Path, id: String): List<Path> {
        val path = resolve(base, id)
        if (fs.metadataOrNull(path) == null) return emptyList()
        return fs.list(path).onEach { rejectSymlinks(it) }
    }

    override suspend fun listFiles(
        parentsIds: List<String>?, name: String?, mimeType: String?, createdTimeAtLeast: Long?
    ): List<CloudFile> {
        val base = currentRoot()
        val files = mutableListOf<CloudFile>()
        fun visit(parent: String, recursive: Boolean) {
            for (path in children(base, parent)) {
                val id = path.relativeTo(base).toString()
                if (fs.metadata(path).isDirectory) {
                    if (recursive) visit(id, true)
                } else if (isPlaceholderName(path.name)) {
                    val realName = path.name.removePrefix(PLACEHOLDER_PREFIX).removeSuffix(PLACEHOLDER_SUFFIX)
                    val realId = childId(parent, realName)
                    // When the real file is present it is listed by its own entry, so the placeholder adds nothing.
                    if (!fs.exists(resolve(base, realId))) describePlaceholder(base, realId)?.let { files += it }
                } else {
                    files += describe(base, id)
                }
            }
        }
        if (parentsIds == null) visit("", true) else parentsIds.distinct().forEach { visit(it, false) }
        return files.filter {
            (name == null || it.name == name) && matchesMime(it.name, mimeType) &&
                (createdTimeAtLeast == null || it.createdTime >= createdTimeAtLeast)
        }.sortedWith(compareBy<CloudFile> { it.createdTime }.thenBy { it.id })
    }

    private fun matchesMime(name: String, mimeType: String?): Boolean = when (mimeType) {
        null -> true
        "application/gzip", "application/x-gzip" -> name.endsWith(".gz")
        "application/zip" -> name.endsWith(".zip")
        "application/x-sqlite3" -> name.endsWith(".sqlite3")
        else -> false
    }

    override suspend fun getFolders(parentId: String): List<CloudFile> {
        val base = currentRoot()
        return children(base, parentId).filter { fs.metadata(it).isDirectory }
            .map { describe(base, it.relativeTo(base).toString()) }
    }

    override suspend fun download(id: String, sink: Sink, onProgress: DownloadProgressListener?) {
        sink.use { output ->
            val base = currentRoot()
            val path = resolve(base, id)
            coordination.ensureDownloaded(path, downloadTimeoutMs)
            coordination.read(path) { local ->
                val checked = coordinatedPath(base, local)
                if (!fs.exists(checked)) throw FileNotFoundException(id)
                fs.source(checked).use { input ->
                    val buffer = Buffer()
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer, 64L * 1024)
                        if (count == -1L) break
                        output.write(buffer, count)
                        total += count
                        onProgress?.invoke(total)
                    }
                }
            }
            // Keep the just-read current version; the platform only applies this decision.
            if (coordination.hasConflicts(path)) {
                coordination.write(path) { local ->
                    coordination.discardOtherVersions(coordinatedPath(base, local))
                }
            }
        }
    }

    override suspend fun createNewFolder(name: String, parentId: String?): CloudFile {
        val base = currentRoot()
        val id = childId(parentId ?: "", name)
        coordination.write(resolve(base, id), FileCoordination.Mutation.CREATE) { local ->
            fs.createDirectories(coordinatedPath(base, local))
        }
        return describe(base, id)
    }

    override suspend fun upload(name: String, file: Path, parentId: String): CloudFile {
        val base = currentRoot()
        val id = childId(parentId, name)
        val target = resolve(base, id)
        coordination.write(target, FileCoordination.Mutation.REPLACE) { local ->
            val checked = coordinatedPath(base, local)
            val temporary = resolve(base, checked.relativeTo(base).toString() + ".tmp-${now()}")
            if (fs.exists(temporary)) throw IOException("temporary file already exists: $temporary")
            var failure: Throwable? = null
            try {
                fs.sink(temporary, mustCreate = true).use { output ->
                    fs.source(file).use { input ->
                        val buffer = Buffer()
                        while (true) {
                            val count = input.read(buffer, 64L * 1024)
                            if (count == -1L) break
                            output.write(buffer, count)
                        }
                    }
                }
                fs.atomicMove(temporary, checked)
            } catch (error: Throwable) {
                failure = error
                throw error
            } finally {
                try {
                    fs.delete(temporary, mustExist = false)
                } catch (cleanup: Throwable) {
                    val primary = failure
                    if (primary == null) throw cleanup
                    primary.addSuppressed(cleanup)
                }
            }
        }
        return describe(base, id)
    }

    /**
     * Deletes [id] and everything under it. A file listed through its `.X.icloud` placeholder (see
     * [describePlaceholder]) is deleted by deleting the placeholder (#4300 review B-I-b): iCloud deletes the evicted
     * file with it. Without that, such a file could never be deleted ([FileNotFoundException], read by callers as
     * "already gone") and stayed listed.
     */
    override suspend fun delete(id: String) {
        val base = currentRoot()
        val path = resolve(base, id).let { real ->
            if (fs.exists(real)) return@let real
            val name = id.substringAfterLast('/')
            val placeholder = ".$name$PLACEHOLDER_SUFFIX"
            if (!isPlaceholderName(placeholder)) throw FileNotFoundException(id)
            resolve(base, childId(id.substringBeforeLast('/', ""), placeholder))
                .takeIf { fs.metadataOrNull(it)?.isDirectory == false } ?: throw FileNotFoundException(id)
        }
        // Preflight the whole subtree: recursive deletion must not escape through a link either.
        fun checkTree(path: Path) {
            rejectSymlinks(path)
            if (fs.metadata(path).isDirectory) fs.list(path).forEach { checkTree(it) }
        }
        coordination.write(path, FileCoordination.Mutation.DELETE) { local ->
            val checked = coordinatedPath(base, local)
            checkTree(checked)
            fs.deleteRecursively(checked, mustExist = true)
        }
    }
}

private const val PLACEHOLDER_PREFIX = "."
private const val PLACEHOLDER_SUFFIX = ".icloud"
