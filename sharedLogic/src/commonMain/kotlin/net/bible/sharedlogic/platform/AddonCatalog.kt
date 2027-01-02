/*
 * Copyright (c) 2026 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.sharedlogic.platform

import okio.Path
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.BookMetaData
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBookMetaData

/** A reading plan provided by an installed add-on module; [path] is the plan file inside the module. */
class AddonReadingPlan(val book: Book, val fileName: String, val isDateBased: Boolean, val path: Path)

/** A font family supplied by a module; [relativePath] is relative to that module's location. */
data class AddonFont(
    val module: String,
    val name: String,
    val relativePath: String,
    /** Canonical local file for native previews, when supplied by the installed-module scanner. */
    val filePath: String? = null,
)

/** Background images keyed by installed module initials, never by a user-supplied filesystem path. */
data class AddonBackgroundImage(val name: String, val path: Path)

interface BackgroundImageCatalog {
    val backgroundImages: Map<String, AddonBackgroundImage>
}

/** The conf key by which a Strong's add-on names the initials of its Bible. */
const val STRONGS_TARGET_KEY = "AndBibleStrongsFor"

/** The initials of the Bible this Strong's add-on serves (compared ignoring case), or null when the book is not one. */
val Book.strongsTarget: String?
    get() = bookMetaData.getProperty(STRONGS_TARGET_KEY)?.trim()?.ifEmpty { null }

/** Whether a Bible with these [initials], from any repository, is installed. */
fun isBibleInstalled(initials: String): Boolean =
    Books.installed().getBooks().any { it.bookCategory == BookCategory.BIBLE && it.initials.equals(initials, ignoreCase = true) }

/** The installed Strong's add-ons made for the Bible [initials], also those that this app version does not support. */
fun installedStrongsAddonsOf(initials: String): List<Book> = Books.installed().getBooks()
    .filter { it.bookCategory == BookCategory.AND_BIBLE && it.strongsTarget.equals(initials, ignoreCase = true) }

/**
 * An add-on that gives Strong's numbers to the Bible [target] (compared ignoring case). [path] is its database, which
 * may be missing or unusable.
 */
data class StrongsAddonRef(val initials: String, val target: String, val version: String, val path: Path)

/**
 * An add-on with a Bible knowledge graph. [file] is the path of its database, which may be missing or unusable.
 * [baseMap] is the path of its base map file, which may be missing or unusable too; null when the module declares none
 * or the declared path is rejected.
 */
data class KnowledgeGraphAddon(val initials: String, val file: String, val baseMap: String? = null)

/**
 * An add-on with the texts of the language [lang] for the knowledge graph add-on [forInitials] (compared ignoring
 * case). [file] is the path of its database, which may be missing or unusable.
 */
data class KnowledgeGraphLanguageAddon(
    val initials: String, val file: String, val lang: String, val forInitials: String,
    /** What the conf says for the credits. */
    val credit: AddonCredit = AddonCredit(title = initials),
)

/** Who made an add-on, in the words of its conf: plain text of anyone, with a limited length. What the conf does not say is empty. */
data class AddonCredit(val title: String, val licence: String = "", val attribution: String = "")

/** The conf key by which a language add-on of a knowledge graph names the initials of that graph. */
const val KNOWLEDGE_GRAPH_TARGET_KEY = "AndBibleKnowledgeGraphFor"

/**
 * This book as a language add-on of a knowledge graph, or null when it is none: of several files the first. [file] gives the
 * path of a file by its name in the conf, null when the name is rejected.
 */
fun Book.knowledgeGraphLanguageAddon(file: (declared: String) -> String?): KnowledgeGraphLanguageAddon? {
    val declared = bookMetaData.getValues("AndBibleProvidesKnowledgeGraphLanguage")?.firstOrNull() ?: return null
    val target = bookMetaData.getProperty(KNOWLEDGE_GRAPH_TARGET_KEY)?.trim()?.ifEmpty { null } ?: return null
    val lang = bookMetaData.getProperty(BookMetaData.KEY_LANG)?.trim()?.ifEmpty { null } ?: return null
    return KnowledgeGraphLanguageAddon(initials, file(declared) ?: return null, lang, target, credit())
}

/** In characters. A conf can have lines of any length. */
private const val MAX_CREDIT = 2_000

private fun Book.credit(): AddonCredit {
    // Not getProperty: for a key that the conf does not have it gives SWORD's default, as the licence "Public Domain".
    fun text(vararg keys: String): String {
        val text = keys.firstNotNullOfOrNull { key -> bookMetaData.getValues(key)?.firstOrNull()?.trim()?.ifEmpty { null } }.orEmpty()
        // Not half of a character that takes two.
        return if (text.length <= MAX_CREDIT) text else text.take(MAX_CREDIT).let { if (it.last().isHighSurrogate()) it.dropLast(1) else it }
    }
    return AddonCredit(
        title = text(BookMetaData.KEY_NAME).ifEmpty { initials },
        licence = text(SwordBookMetaData.KEY_DISTRIBUTION_LICENSE),
        attribution = text(SwordBookMetaData.KEY_SHORT_COPYRIGHT, SwordBookMetaData.KEY_COPYRIGHT),
    )
}

/** Add-on content (SWORD-module provided reading plans and Strong's numbers) as a platform port. */
interface AddonCatalog {
    /** Drops cached add-on lookups; called when installed books change. */
    fun clearCaches()

    /** Reading plans provided by installed add-on modules, keyed as the platform catalog keys them. */
    val readingPlans: Map<String, AddonReadingPlan>

    /** Every installed Strong's add-on, also of Bibles that are not installed; several can have the same target. */
    val strongsAddons: List<StrongsAddonRef>

    /** Every installed knowledge graph, in the order of the installed books; the files have not been looked at. */
    val knowledgeGraphBases: List<KnowledgeGraphAddon> get() = emptyList()

    /** Every installed language add-on of a knowledge graph, also of graphs that are not installed. */
    val knowledgeGraphLanguages: List<KnowledgeGraphLanguageAddon>
}
