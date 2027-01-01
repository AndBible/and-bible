/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
@file:OptIn(kotlin.experimental.ExperimentalObjCRefinement::class, kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package net.bible.sharedui.ios.ports

import kotlinx.cinterop.readBytes
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import net.bible.android.control.backup.BackupControl
import net.bible.android.control.backup.BackupHost
import net.bible.android.database.mydocument.MyDocumentContentType
import net.bible.android.database.mydocument.MyDocumentPageWithContent
import net.bible.sharedcore.platform.AppDirectories
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.files.SaveOrShare
import net.bible.sharedui.app.ports.DocumentFolderExport
import net.bible.sharedui.app.ports.DocumentRef
import net.bible.sharedui.app.ports.ImportedFile
import net.bible.sharedui.app.ports.ImportedPage
import net.bible.sharedui.app.ports.MyDocumentFiles
import net.bible.sharedui.app.ports.forEachThenThrow
import net.bible.sharedui.assembly.IosAppStartup
import net.bible.sharedui.strings.keyed.StringTable
import okio.FileSystem
import okio.IOException
import okio.Path
import org.koin.mp.KoinPlatform
import platform.Foundation.*
import net.bible.sharedui.host.ports.lastPathComponent

/** File URL I/O matching Android's My Documents naming and export rules. Dependencies resolve only when used. */
@kotlin.native.HiddenFromObjC
class IosMyDocumentFiles(
    private val backupControl: () -> BackupControl = { KoinPlatform.getKoin().get() },
    private val backupHost: () -> BackupHost = { KoinPlatform.getKoin().get() },
    private val askDestination: suspend () -> SaveOrShare? = {
        val koin = KoinPlatform.getKoin()
        val strings = koin.get<CoreStrings>()
        koin.get<BackupControl>().classicDestinationPrompt(strings.backupBackupTitle, strings.backupBackupMessage)
    },
    private val startAccess: (NSURL) -> Boolean = { it.startAccessingSecurityScopedResource() },
    private val stopAccess: (NSURL) -> Unit = { it.stopAccessingSecurityScopedResource() },
    private val strings: () -> StringTable = { IosAppStartup.stringTable },
    private val exportDirectory: () -> Path = { KoinPlatform.getKoin().get<AppDirectories>().internalFilesDir / "export" },
    /** Creates a page file that must not exist yet; the error when it was not created. A seam for write failures. */
    private val createFile: (NSData, NSURL) -> NSError? = ::createWithoutOverwriting,
) : MyDocumentFiles {
    override fun displayName(ref: DocumentRef): String? = fileUrl(ref)?.lastPathComponent?.takeIf { it.isNotEmpty() }

    override suspend fun importPageFile(ref: DocumentRef): ImportedPage? = withContext(Dispatchers.IO) {
        access(ref) { url ->
            val name = url.lastPathComponent?.takeIf { it.isNotEmpty() }
                ?: strings().text("my_document_imported_page_name")
            ImportedPage(name.substringBeforeLast("."), contentType(name), readText(url))
        }
    }

    override suspend fun readDocumentFiles(refs: List<DocumentRef>): List<ImportedFile> = withContext(Dispatchers.IO) {
        refs.mapNotNull { ref ->
            access(ref) { url ->
                val name = url.lastPathComponent?.takeIf { it.isNotEmpty() } ?: return@access null
                ImportedFile(name, readText(url))
            }
        }.sortedBy { it.fileName }
    }

    override suspend fun exportPage(page: MyDocumentPageWithContent) = withContext(Dispatchers.IO) {
        val name = "${exportTitle(page.title)}.${extension(page)}"
        val dir = exportDirectory()
        FileSystem.SYSTEM.createDirectories(dir)
        val file = dir / name
        FileSystem.SYSTEM.write(file) { writeUtf8(page.content ?: "") }
        val mime = if (page.contentType == MyDocumentContentType.HTML) "text/html" else "text/markdown"
        backupControl().saveOrShare(
            host = backupHost(), file = file, fileName = name,
            shareMimeType = mime, saveMimeType = mime,
            chooserTitle = strings().text("my_document_export_page"), chooseDestination = askDestination,
        )
        Unit
    }

    override suspend fun exportPagesToFolder(pages: List<MyDocumentPageWithContent>, tree: DocumentRef): Boolean =
        withContext(Dispatchers.IO) {
            scoped(tree) { url ->
                if (!isDirectory(url)) return@scoped false
                writePages(url, pages)
                true
            } ?: false
        }

    override suspend fun exportDocumentsToFolder(documents: List<DocumentFolderExport>, tree: DocumentRef): Boolean =
        withContext(Dispatchers.IO) {
            scoped(tree) { url ->
                if (!isDirectory(url)) return@scoped false
                forEachThenThrow(documents) { writePages(createDocumentDirectory(url, it.folderName), it.pages) }
                true
            } ?: false
        }

    /** Reserve a fresh subfolder atomically, never merge two documents or interpret names as paths. */
    private fun createDocumentDirectory(root: NSURL, name: String): NSURL {
        if (name.isEmpty() || name == "." || name == ".." || '/' in name || '\\' in name || '\u0000' in name) {
            throw IOException("Not a folder name: $name")
        }
        var suffix = 1
        while (true) {
            val candidate = root.URLByAppendingPathComponent(if (suffix == 1) name else "$name ($suffix)")
                ?: throw IOException("Not a folder name: $name")
            if (NSFileManager.defaultManager.createDirectoryAtURL(candidate, false, null, null)) return candidate
            // Only an existing directory is a naming collision; everything else fails this document.
            if (!isDirectory(candidate)) throw IOException("Could not create the folder $name")
            suffix++
        }
    }

    private suspend fun writePages(dir: NSURL, pages: List<MyDocumentPageWithContent>) {
        forEachThenThrow(pages.withIndex()) { (index, page) ->
            val prefix = (index + 1).toString().padStart(2, '0')
            val stem = "$prefix-${exportTitle(page.title)}"
            val data = NSString.create(string = page.content ?: "").dataUsingEncoding(NSUTF8StringEncoding)
                ?: throw IOException("Could not encode the page $stem")
            var suffix = 1
            while (true) {
                val name = if (suffix == 1) "$stem.${extension(page)}" else "$stem ($suffix).${extension(page)}"
                val target = dir.URLByAppendingPathComponent(name) ?: throw IOException("Not a file name: $name")
                // Exclusive creation is the collision arbiter; an existence preflight would race.
                val error = createFile(data, target) ?: break
                if (error.domain != NSCocoaErrorDomain || error.code != NSFileWriteFileExistsError) {
                    throw IOException("Could not write the file $name: ${error.localizedDescription}")
                }
                suffix++
            }
        }
    }

    private fun isDirectory(url: NSURL): Boolean = url.path?.let { path ->
        NSFileManager.defaultManager.attributesOfItemAtPath(path, null)?.get(NSFileType) == NSFileTypeDirectory
    } ?: false

    /** Keep external URL identity intact; Okio treats a valid POSIX backslash as a separator. */
    private fun readText(url: NSURL): String {
        val data = NSData.dataWithContentsOfURL(url) ?: throw IOException("Cannot read document")
        if (data.length > Int.MAX_VALUE.toULong()) throw IOException("Document is too large")
        if (data.length == 0uL) return ""
        return (data.bytes?.readBytes(data.length.toInt()) ?: throw IOException("Cannot read document")).decodeToString()
    }

    private fun exportTitle(title: String): String = title.replace(Regex("[^a-zA-Z0-9._\\- ]"), "").take(50)
        .ifEmpty { strings().text("my_document_export_fallback_name") }

    private fun extension(page: MyDocumentPageWithContent) = if (page.contentType == MyDocumentContentType.HTML) "html" else "md"

    private fun contentType(name: String) =
        if (name.endsWith(".html", ignoreCase = true) || name.endsWith(".htm", ignoreCase = true)) MyDocumentContentType.HTML
        else MyDocumentContentType.MARKDOWN

    private fun fileUrl(ref: DocumentRef): NSURL? = NSURL.URLWithString(ref.uri)
        ?.takeIf { it.isFileURL() && it.path?.startsWith("/") == true }

    /** [scoped] for reading: a file that cannot be read gives null. */
    private inline fun <T> access(ref: DocumentRef, block: (NSURL) -> T): T? = try {
        scoped(ref, block)
    } catch (_: IOException) {
        null
    }

    /** A denied scope is normal for sandbox-local URLs; release only scopes that were acquired. */
    private inline fun <T> scoped(ref: DocumentRef, block: (NSURL) -> T): T? {
        val url = fileUrl(ref) ?: return null
        val acquired = startAccess(url)
        return try {
            block(url)
        } finally {
            if (acquired) stopAccess(url)
        }
    }
}

internal fun createWithoutOverwriting(data: NSData, target: NSURL): NSError? = memScoped {
    val error = alloc<ObjCObjectVar<NSError?>>().apply { value = null }
    if (data.writeToURL(target, NSDataWritingWithoutOverwriting, error.ptr)) return@memScoped null
    error.value ?: NSError.errorWithDomain(NSCocoaErrorDomain, NSFileWriteUnknownError, null)
}
