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
package net.bible.sharedcore.settings

import net.bible.sharedcore.platform.AppSettings

/** Setting key: the kind of tab last chosen in a Strong's document. The stored value is [StrongsTabKind.value]. */
const val STRONGS_LAST_TAB_KIND_KEY = "strongs_last_tab_kind"

enum class StrongsTabKind(val value: String) {
    /** A tab of the knowledge graph. */
    ENTITY("entity"),

    /** A tab of a dictionary. */
    DICTIONARY("dictionary");

    companion object {
        /** A missing or unknown value is [ENTITY]. */
        fun fromValue(value: String?): StrongsTabKind = entries.firstOrNull { it.value == value } ?: ENTITY
    }
}

/** The chosen [StrongsTabKind]. */
fun AppSettings.strongsLastTabKind(): StrongsTabKind = StrongsTabKind.fromValue(getString(STRONGS_LAST_TAB_KIND_KEY, null))
