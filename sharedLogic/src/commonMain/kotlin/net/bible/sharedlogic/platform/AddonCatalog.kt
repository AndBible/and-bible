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

/**
 * An add-on that gives Strong's numbers to the Bible [target] (compared ignoring case). [path] is its database, which
 * may be missing or unusable. [method] says how the numbers were made (`ai`, `manual`), null when the add-on does not.
 */
data class StrongsAddonRef(val initials: String, val target: String, val version: String, val path: Path, val method: String? = null)

/** Add-on content (SWORD-module provided reading plans and Strong's numbers) as a platform port. */
interface AddonCatalog {
    /** Drops cached add-on lookups; called when installed books change. */
    fun clearCaches()

    /** Reading plans provided by installed add-on modules, keyed as the platform catalog keys them. */
    val readingPlans: Map<String, AddonReadingPlan>

    /** Every installed Strong's add-on, also of Bibles that are not installed; several can have the same target. */
    val strongsAddons: List<StrongsAddonRef>
}
