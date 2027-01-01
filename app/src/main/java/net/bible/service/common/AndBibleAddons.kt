/*
 * Copyright (c) 2021-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.service.common

import android.util.Log
import androidx.annotation.VisibleForTesting
import net.bible.service.sword.AndBibleAddonFilter
import net.bible.sharedcore.event.EventSource
import net.bible.sharedcore.event.Events
import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import net.bible.sharedlogic.platform.KnowledgeGraphLanguageAddon
import net.bible.sharedlogic.platform.knowledgeGraphLanguageAddon
import net.bible.sharedlogic.platform.STRONGS_TARGET_KEY
import net.bible.sharedlogic.platform.StrongsAddonRef
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books
import java.io.File
import okio.Path.Companion.toOkioPath

class ProvidedFont(val book: Book, val name: String, val path: String) {
    val file: File get() = File(File(book.bookMetaData.location), path)
}

class ProvidedBackgroundImage(val book: Book, val name: String, val path: String) {
    val file: File get() = File(File(book.bookMetaData.location), path)
}

class ProvidedReadingPlan(val book: Book, val fileName: String, val isDateBased: Boolean) {
    val file: File get() = File(File(book.bookMetaData.location), fileName)
}

/** An add-on prompt pack, either from a SWORD module or a standalone CSV file. */
class ProvidedPromptPack(val moduleName: String, val file: File)

object AndBibleAddons {
    private const val TAG = "AndBibleAddons"
    @Volatile private var _addons: List<Book>? = null
    private var clears = 0
    private val addons: List<Book> get() = _addons ?: run {
        val before = synchronized(this) { clears }
        val books = Books.installed().getBooks(AndBibleAddonFilter { net.bible.android.platform.AndroidAppEnvironment(net.bible.android.BibleApplication.application).versionNumber })
        // A list from before the caches were cleared is not kept: it can lack the book that was just installed.
        synchronized(this) { if (clears == before) _addons = books }
        books
    }

    val providedFonts: Map<String, ProvidedFont> get() {
        val fontsByName = mutableMapOf<String, ProvidedFont>()
        for (book in addons) {
            for (it in book.bookMetaData.getValues("AndBibleProvidesFont")?: emptyList()) {
                val values = it.split(";")
                val name = values[0]
                val filename = values[1]
                val provFont = ProvidedFont(book, name, filename)
                if(provFont.file.canRead()) {
                    fontsByName[name] = provFont
                } else {
                    Log.e("ProvidedFonts", "Could not read font file ${provFont.file}")
                }
            }
        }
        return fontsByName
    }

    val fontsByModule: Map<String, List<ProvidedFont>> get() {
        val fontsByModule = mutableMapOf<String, MutableList<ProvidedFont>>()
        for (it in providedFonts.values) {
            val fonts = fontsByModule[it.book.initials] ?: mutableListOf<ProvidedFont>()
                .apply {fontsByModule[it.book.initials] = this}
            fonts.add(it)
        }
        return fontsByModule
    }

    /** Background-image add-on modules, keyed by module initials (one image per module). */
    val providedBackgroundImages: Map<String, ProvidedBackgroundImage> get() {
        val byModule = mutableMapOf<String, ProvidedBackgroundImage>()
        for (book in addons) {
            val marker = book.bookMetaData.getValues("AndBibleProvidesBackgroundImage")?.firstOrNull() ?: continue
            val values = marker.split(";")
            val provided = ProvidedBackgroundImage(book, values[0], values.getOrElse(1) { "" })
            if (provided.file.canRead()) {
                byModule[book.initials] = provided
            } else {
                Log.e(TAG, "Could not read background image file ${provided.file}")
            }
        }
        return byModule
    }

    val providedReadingPlans: Map<String, ProvidedReadingPlan> get() {
        val readingPlansByFileName = mutableMapOf<String, ProvidedReadingPlan>()
        for (book in addons) {
            for (fileName in book.bookMetaData.getValues("AndBibleProvidesReadingPlan")?: emptyList()) {
                val isDateBased = book.bookMetaData.getProperty("AndBibleReadingPlanDateBased")?.equals("True", ignoreCase = true) == true
                val planCode = File(File(book.bookMetaData.location), fileName).nameWithoutExtension
                readingPlansByFileName[planCode] = ProvidedReadingPlan(book, fileName, isDateBased)
            }
        }
        return readingPlansByFileName
    }

    /** Prompt packs from SWORD add-on modules (AndBibleProvidesPrompts property). Standalone CSVs are registered as SWORD modules by CsvPromptBook. */
    val providedPromptPacks: List<ProvidedPromptPack> get() {
        val packs = mutableListOf<ProvidedPromptPack>()
        for (book in addons) {
            val csvPath = book.bookMetaData.getProperty("AndBibleProvidesPrompts")
            if (csvPath != null) {
                val file = File(File(book.bookMetaData.location), csvPath)
                if (file.canRead()) {
                    packs.add(ProvidedPromptPack(book.initials, file))
                } else {
                    Log.e(TAG, "Could not read prompt pack file $file for module ${book.initials}")
                }
            }
        }
        return packs
    }

    /** Collection databases from add-on modules (AndBibleProvidesLabels): one per module, see [declaredFile]. */
    val providedCollections: List<net.bible.sharedlogic.platform.CollectionPackRef> get() {
        val refs = mutableListOf<net.bible.sharedlogic.platform.CollectionPackRef>()
        for (book in addons) {
            val declared = book.bookMetaData.getValues("AndBibleProvidesLabels")?.firstOrNull() ?: continue
            // A missing file is still listed, so the reconciler keeps the earlier import (see SharedAddonScanner).
            val file = declaredFile(book, declared, "collection") ?: continue
            refs.add(net.bible.sharedlogic.platform.CollectionPackRef(book.initials, book.name, version(book), file.toOkioPath()))
        }
        return refs
    }

    /** Strong's databases from add-on modules (AndBibleProvidesStrongs): one per module, see [declaredFile]. */
    val providedStrongs: List<StrongsAddonRef> get() = addons.mapNotNull { book ->
        val declared = book.bookMetaData.getValues("AndBibleProvidesStrongs")?.firstOrNull() ?: return@mapNotNull null
        val target = book.bookMetaData.getProperty(STRONGS_TARGET_KEY) ?: return@mapNotNull null
        val file = declaredFile(book, declared, "Strong's") ?: return@mapNotNull null
        StrongsAddonRef(book.initials, target, version(book), file.toOkioPath())
    }

    /**
     * Knowledge graphs from add-on modules (AndBibleProvidesKnowledgeGraph): one per module, with its base map
     * (AndBibleProvidesKnowledgeGraphMap) if it declares one, see [declaredFile].
     */
    val providedKnowledgeGraphs: List<KnowledgeGraphAddon> get() = addons.mapNotNull { book ->
        val declared = book.bookMetaData.getValues("AndBibleProvidesKnowledgeGraph")?.firstOrNull() ?: return@mapNotNull null
        val file = declaredFile(book, declared, "knowledge graph") ?: return@mapNotNull null
        val baseMap = book.bookMetaData.getValues("AndBibleProvidesKnowledgeGraphMap")?.firstOrNull()
            ?.let { declaredFile(book, it, "knowledge graph map") }
        KnowledgeGraphAddon(book.initials, file.toOkioPath().toString(), baseMap?.toOkioPath()?.toString())
    }

    /** Language add-ons of knowledge graphs (AndBibleProvidesKnowledgeGraphLanguage): one per module, see [declaredFile]. */
    val providedKnowledgeGraphLanguages: List<KnowledgeGraphLanguageAddon> get() = addons.mapNotNull { book ->
        book.knowledgeGraphLanguageAddon { declaredFile(book, it, "knowledge graph language")?.toOkioPath()?.toString() }
    }

    private fun version(book: Book): String = book.bookMetaData.getProperty("Version") ?: "0"

    /**
     * The file that [book] declares by a relative path: the path must pass the font path rule and resolve (canonically)
     * to a regular file inside the module directory. A missing file is returned too; null when the path is rejected.
     */
    private fun declaredFile(book: Book, declared: String, kind: String): File? {
        if (!isSafeRelativePath(declared)) {
            Log.e(TAG, "Rejected $kind file path '$declared' for module ${book.initials}")
            return null
        }
        val real = try {
            val base = File(book.bookMetaData.location).canonicalFile
            val candidate = File(base, declared)
            if (!candidate.exists()) {
                Log.e(TAG, "Unreadable $kind file '$declared' for module ${book.initials}")
                candidate
            } else {
                candidate.canonicalFile.takeIf { it.path.startsWith(base.path + File.separator) && it.isFile }
            }
        } catch (e: java.io.IOException) { null }
        if (real == null) Log.e(TAG, "Rejected $kind file '$declared' for module ${book.initials}")
        return real
    }

    private fun isSafeRelativePath(path: String): Boolean = path.isNotEmpty() && !path.startsWith('/') &&
        '\\' !in path && ':' !in path && '\u0000' !in path && path.split('/').none { it == "." || it == ".." }

    private var reloadedSource = EventSource<Unit>()

    /** The add-on caches were cleared; views reload fonts/features/styles. */
    val reloaded: Events<Unit> get() = reloadedSource

    fun clearCaches() {
        synchronized(this) {
            clears++
            _addons = null
        }
        reloadedSource.emit(Unit)
    }

    @VisibleForTesting
    fun resetSubscribersForTest() { reloadedSource = EventSource() }

    val fontModuleNames: List<String> get() =
        addons.filter { it.bookMetaData.getValues("AndBibleProvidesFont") != null }.map { it.initials }

    val backgroundImageModuleNames: List<String> get() =
        addons.filter { it.bookMetaData.getValues("AndBibleProvidesBackgroundImage") != null }.map { it.initials }

    val featureModuleNames: List<String> get() =
        addons.filter { it.bookMetaData.getValues("AndBibleProvidesFeature") != null }.map { it.initials }

    val styleModuleNames: List<String> get() =
        addons.filter { it.bookMetaData.getValues("AndBibleProvidesStyle") != null }.map { it.initials }
}

