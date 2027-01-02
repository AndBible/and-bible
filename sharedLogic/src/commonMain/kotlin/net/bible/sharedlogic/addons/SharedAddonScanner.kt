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
package net.bible.sharedlogic.addons

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import net.bible.sharedcore.event.EventSource
import net.bible.sharedcore.event.Events
import net.bible.sharedcore.log.Log
import net.bible.sharedlogic.platform.AddonCatalog
import net.bible.sharedlogic.platform.AddonReadingPlan
import net.bible.sharedlogic.platform.CollectionPackRef
import net.bible.sharedlogic.platform.CollectionPackSource
import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import net.bible.sharedlogic.platform.KnowledgeGraphLanguageAddon
import net.bible.sharedlogic.platform.PromptPackRef
import net.bible.sharedlogic.platform.PromptPackSource
import net.bible.sharedlogic.platform.STRONGS_TARGET_KEY
import net.bible.sharedlogic.platform.StrongsAddonRef
import net.bible.sharedlogic.platform.knowledgeGraphLanguageAddon
import okio.FileSystem
import okio.Path
import org.crosswire.common.util.NetUtil
import org.crosswire.jsword.book.Book

private const val TAG = "SharedAddonScanner"

private fun safeFontPath(path: String): Boolean = path.isNotEmpty() && !path.startsWith('/') &&
    '\\' !in path && ':' !in path && '\u0000' !in path && path.split('/').none { it == "." || it == ".." }

/**
 * Platform-free reading of the add-on metadata that `AndBibleAddons` (`:app`, `java.io.File` API) reads on
 * Android: reading plans, prompts, background images and `AndBibleProvidesFont`. Plan keys are file names without
 * their last extension, later books win, and date-based flags compare to `True` ignoring case. Fonts are listed
 * only for regular files inside their module (including symlink resolution); malformed font markers are ignored.
 * `AndBibleAddons` retains Android's `File` API; iOS and desktop use this scanner.
 *
 * [books] returns the installed add-on books (the platform applies `AndBibleAddonFilter`); the result is cached
 * until [clearCaches], as `AndBibleAddons` caches it. Deviation: a book without a location is skipped (Android
 * would throw on `File(null)`).
 */
class SharedAddonScanner(
    private val books: () -> List<Book>,
    private val files: FileSystem = FileSystem.SYSTEM,
) {
    @kotlin.concurrent.Volatile private var cached: List<Book>? = null

    private val lock = SynchronizedObject()
    private var clears = 0

    private val addons: List<Book> get() = cached ?: run {
        val before = synchronized(lock) { clears }
        // A list from before the caches were cleared is not kept: it can lack the book that was just installed.
        books().also { synchronized(lock) { if (clears == before) cached = it } }
    }

    /** Drops the cached book list. */
    fun clearCaches() = synchronized(lock) {
        clears++
        cached = null
    }

    // A URI path is not a filesystem path on Windows: /C:/... must become C:/... .
    private fun Book.base(): Path? = bookMetaData.location?.let { location ->
        try { NetUtil.toPath(location) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            Log.e(TAG, "Ignoring invalid add-on location for $initials", e)
            null
        }
    }

    /** `File(parent, child)` on Android drops leading separators of a relative-looking child; do the same. */
    private fun Path.child(name: String): Path = this / name.trimStart('/')

    /** Live font metadata, shared by the chooser and BibleView's generated stylesheet. Later families win. */
    fun fonts(): List<net.bible.sharedlogic.platform.AddonFont> {
        val byName = linkedMapOf<String, net.bible.sharedlogic.platform.AddonFont>()
        for (book in addons) {
            val base = book.base() ?: continue
            for (marker in book.bookMetaData.getValues("AndBibleProvidesFont").orEmpty()) {
                val parts = marker.split(';', limit = 2)
                if (parts.size != 2 || parts[0].isBlank() || !safeFontPath(parts[1])) continue
                val file = base / parts[1]
                val realBase = try { files.canonicalize(base) } catch (_: Exception) { continue }
                val real = try { files.canonicalize(file) } catch (_: Exception) { continue }
                if (real.root != realBase.root || real.segments.size <= realBase.segments.size ||
                    real.segments.take(realBase.segments.size) != realBase.segments ||
                    files.metadataOrNull(real)?.isRegularFile != true) continue
                byName[parts[0]] = net.bible.sharedlogic.platform.AddonFont(book.initials, parts[0], parts[1], real.toString())
            }
        }
        return byName.values.toList()
    }

    fun readingPlans(): Map<String, AddonReadingPlan> {
        val byCode = LinkedHashMap<String, AddonReadingPlan>()
        for (book in addons) {
            val values = book.bookMetaData.getValues("AndBibleProvidesReadingPlan") ?: continue
            val base = book.base() ?: continue
            val dateBased = book.bookMetaData.getProperty("AndBibleReadingPlanDateBased")?.equals("True", ignoreCase = true) == true
            for (fileName in values) {
                val path = base.child(fileName)
                byCode[path.name.substringBeforeLast('.', path.name)] = AddonReadingPlan(book, fileName, dateBased, path)
            }
        }
        return byCode
    }

    /** Same first-marker, module-initials lookup as Android's providedBackgroundImages. */
    fun backgroundImages(): Map<String, net.bible.sharedlogic.platform.AddonBackgroundImage> = buildMap {
        for (book in addons) {
            val marker = book.bookMetaData.getValues("AndBibleProvidesBackgroundImage")?.firstOrNull() ?: continue
            try {
                val parts = marker.split(';')
                val path = (book.base() ?: continue).child(parts.getOrElse(1) { "" })
                if (files.metadataOrNull(path)?.isRegularFile == true) {
                    put(book.initials, net.bible.sharedlogic.platform.AddonBackgroundImage(parts[0], path))
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                // One damaged/missing background must not strand the colours editor or the reading view.
                Log.e(TAG, "Ignoring unreadable background image for ${book.initials}", e)
            }
        }
    }

    fun promptPacks(): List<PromptPackRef> {
        val packs = mutableListOf<PromptPackRef>()
        for (book in addons) {
            val csvPath = book.bookMetaData.getProperty("AndBibleProvidesPrompts") ?: continue
            val file = (book.base() ?: continue).child(csvPath)
            if (files.metadataOrNull(file)?.isRegularFile == true) {
                packs.add(PromptPackRef(book.initials, file.toString()))
            } else {
                Log.e(TAG, "Could not read prompt pack file $file for module ${book.initials}")
            }
        }
        return packs
    }

    /** One collection database per module (first `AndBibleProvidesLabels` value), see [declaredFile]. */
    fun collections(): List<CollectionPackRef> {
        val refs = mutableListOf<CollectionPackRef>()
        for (book in addons) {
            val declared = book.bookMetaData.getValues("AndBibleProvidesLabels")?.firstOrNull() ?: continue
            // A missing file is still listed, so the reconciler keeps what it imported before (it cannot hash the file
            // and skips the module) instead of removing it as if uninstalled.
            val file = book.declaredFile(declared, "collection") ?: continue
            refs.add(CollectionPackRef(book.initials, book.name, book.version, file))
        }
        return refs
    }

    /** One Strong's database per module (first `AndBibleProvidesStrongs` value) for one Bible, see [declaredFile]. */
    fun strongsAddons(): List<StrongsAddonRef> = addons.mapNotNull { book ->
        val declared = book.bookMetaData.getValues("AndBibleProvidesStrongs")?.firstOrNull() ?: return@mapNotNull null
        val target = book.bookMetaData.getProperty(STRONGS_TARGET_KEY) ?: return@mapNotNull null
        val file = book.declaredFile(declared, "Strong's") ?: return@mapNotNull null
        StrongsAddonRef(book.initials, target, book.version, file)
    }

    /**
     * One database per module (first `AndBibleProvidesKnowledgeGraph` value), with the module's base map (first
     * `AndBibleProvidesKnowledgeGraphMap` value) if it declares one, see [declaredFile].
     */
    fun knowledgeGraphBases(): List<KnowledgeGraphAddon> = addons.mapNotNull { book ->
        val declared = book.bookMetaData.getValues("AndBibleProvidesKnowledgeGraph")?.firstOrNull() ?: return@mapNotNull null
        val file = book.declaredFile(declared, "knowledge graph") ?: return@mapNotNull null
        val baseMap = book.bookMetaData.getValues("AndBibleProvidesKnowledgeGraphMap")?.firstOrNull()
            ?.let { book.declaredFile(it, "knowledge graph map") }
        KnowledgeGraphAddon(book.initials, file.toString(), baseMap?.toString())
    }

    /** One database per module (first `AndBibleProvidesKnowledgeGraphLanguage` value) for one graph, see [declaredFile]. */
    fun knowledgeGraphLanguages(): List<KnowledgeGraphLanguageAddon> = addons.mapNotNull { book ->
        book.knowledgeGraphLanguageAddon { book.declaredFile(it, "knowledge graph language")?.toString() }
    }

    private val Book.version: String get() = bookMetaData.getProperty("Version") ?: "0"

    /**
     * The file that a module declares by a relative path, under the font rule: safe path, canonical file a regular file
     * strictly inside the module directory. A missing file is returned too; null when the path is rejected.
     */
    private fun Book.declaredFile(declared: String, kind: String): Path? {
        val base = base() ?: return null
        if (!safeFontPath(declared)) {
            Log.e(TAG, "Rejected $kind file path '$declared' for module $initials")
            return null
        }
        val realBase = try { files.canonicalize(base) } catch (_: Exception) { base }
        val candidate = realBase / declared
        if (files.metadataOrNull(candidate) == null) {
            Log.e(TAG, "Unreadable $kind file '$declared' for module $initials")
            return candidate
        }
        val real = try {
            files.canonicalize(candidate).takeIf {
                it.root == realBase.root && it.segments.size > realBase.segments.size &&
                    it.segments.take(realBase.segments.size) == realBase.segments &&
                    files.metadataOrNull(it)?.isRegularFile == true
            }
        } catch (_: Exception) { null }
        if (real == null) Log.e(TAG, "Rejected $kind file '$declared' for module $initials")
        return real
    }
}

/**
 * [AddonCatalog] over a [SharedAddonScanner]. [clearCaches] drops the scanner cache and then fires
 * [promptPacks]`.reloaded`, as `AndBibleAddons.clearCaches` always does (hence not optional).
 */
class SharedAddonCatalog(
    private val scanner: SharedAddonScanner,
    private val promptPacks: SharedPromptPackSource,
    private val collectionPacks: SharedCollectionPackSource,
) : AddonCatalog, net.bible.sharedlogic.platform.BackgroundImageCatalog {
    override val backgroundImages get() = scanner.backgroundImages()

    private val clearListeners = mutableListOf<() -> Unit>()

    /** Runs [listener] after every [clearCaches] (an installed module changed or was deleted): holders of derived data drop it. */
    fun addClearListener(listener: () -> Unit) { clearListeners.add(listener) }

    override fun clearCaches() {
        scanner.clearCaches()
        promptPacks.notifyReloaded()
        collectionPacks.notifyReloaded()
        clearListeners.toList().forEach { it() }
    }

    override val readingPlans: Map<String, AddonReadingPlan> get() = scanner.readingPlans()

    override val strongsAddons: List<StrongsAddonRef> get() = scanner.strongsAddons()

    override val knowledgeGraphBases: List<KnowledgeGraphAddon> get() = scanner.knowledgeGraphBases()

    override val knowledgeGraphLanguages: List<KnowledgeGraphLanguageAddon> get() = scanner.knowledgeGraphLanguages()
}

/** [PromptPackSource] over a [SharedAddonScanner]; [reloaded] is its own event, fired by [SharedAddonCatalog.clearCaches]. */
class SharedPromptPackSource(private val scanner: SharedAddonScanner) : PromptPackSource {
    private val reloadedSource = EventSource<Unit>()

    override val packs: List<PromptPackRef> get() = scanner.promptPacks()
    override val reloaded: Events<Unit> get() = reloadedSource

    internal fun notifyReloaded() = reloadedSource.emit(Unit)
}

/** [CollectionPackSource] over a [SharedAddonScanner]; [reloaded] is fired by [SharedAddonCatalog.clearCaches]. */
class SharedCollectionPackSource(private val scanner: SharedAddonScanner) : CollectionPackSource {
    private val reloadedSource = EventSource<Unit>()

    override fun collections(): List<CollectionPackRef> = scanner.collections()
    override val reloaded: Events<Unit> get() = reloadedSource

    internal fun notifyReloaded() = reloadedSource.emit(Unit)
}
