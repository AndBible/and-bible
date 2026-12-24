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

/** Setting key: how Greek Strong's numbers are shown and searched. The stored value is the [StrongsNumbering] name. */
const val STRONGS_GREEK_NUMBERING_KEY = "strongs_greek_numbering"

/**
 * Bibles number some common Greek words differently: some by inflected form ("was" G2258), others by dictionary form
 * (G1510). The shown number follows the choice only in texts with OSIS `<w lemma>`; MyBible modules (`<S>`,
 * `MyBible/S.vue`) always show the numbers as in the Bible.
 */
enum class StrongsNumbering {
    /** The number the Bible has, and an exact search for it. */
    AS_IN_BIBLE,

    /** The number of the dictionary form; a search finds every number of the word's family. */
    DICTIONARY_FORM,

    /** Both numbers; a search finds every number of the word's family. */
    BOTH,
}

/** The chosen [StrongsNumbering]; a missing or unknown value is [StrongsNumbering.AS_IN_BIBLE]. */
fun AppSettings.strongsGreekNumbering(): StrongsNumbering {
    val value = getString(STRONGS_GREEK_NUMBERING_KEY, null)
    return StrongsNumbering.entries.firstOrNull { it.name == value } ?: StrongsNumbering.AS_IN_BIBLE
}
