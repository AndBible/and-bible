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
package net.bible.sharedlogic.knowledgegraph

/** The words of a tap that the knowledge graph has something for. */
data class KgWordTap(val words: List<Word>) {
    /**
     * [verse] is a [KgVerseCodes] number and [strong] is normalised. [isUnsure]: the Bible text itself marks the number as
     * uncertain.
     */
    data class Word(val verse: Int, val strong: String, val occurrence: Int?, val isUnsure: Boolean = false)

    /** As stored in a window's page: `verse,strong,occurrence;...`, or `verse,strong,occurrence,unsure`. Has neither `:` nor `||`. */
    internal val storedForm: String
        get() = words.joinToString(";") { "${it.verse},${it.strong},${it.occurrence ?: ""}" + if (it.isUnsure) ",$UNSURE" else "" }

    companion object {
        private const val UNSURE = "unsure"

        /** Reads [storedForm]; null when [stored] is malformed. */
        internal fun fromStoredForm(stored: String): KgWordTap? =
            KgWordTap(stored.split(';').map { parseWord(it) ?: return null })

        private fun parseWord(text: String): Word? {
            val parts = text.split(',')
            val isUnsure = parts.size == 4 && parts[3] == UNSURE
            if (parts.size != 3 && !isUnsure) return null
            val verse = parts[0].toIntOrNull()?.takeIf { KgVerseCodes.osisId(it) != null } ?: return null
            val strong = KgStrongs.normalise(parts[1]) ?: return null
            val occurrence = parts[2].toIntOrNull()?.takeIf { it > 0 }
            if (occurrence == null && parts[2].isNotEmpty()) return null
            return Word(verse, strong, occurrence, isUnsure)
        }
    }
}
