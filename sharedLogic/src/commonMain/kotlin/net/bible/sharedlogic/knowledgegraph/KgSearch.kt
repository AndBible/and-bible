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

import androidx.sqlite.SQLiteConnection

/** Entities by the start of a word of their names. */
internal class KgSearch(private val db: SQLiteConnection, private val texts: KgTexts) {
    /**
     * Entities of [types] (empty: of all types) in which a name has a word that starts with [query]. Those with a name that
     * itself starts with it come first; then by display name. A blank [query] gives all.
     */
    fun search(query: String, types: Set<String>, limit: Int): List<KgEntitySummary> {
        if (limit <= 0) return emptyList()
        val wanted = foldForSearch(query).trim().replace(spaces, " ")
        val entities = db
            .query("SELECT ${KgSql.entityColumns()} FROM entity WHERE ${KgSql.knownEntity()}") { KgSql.entity(it) }
            .filter { types.isEmpty() || it.type in types }
        val found = if (wanted.isEmpty()) entities.associateWith { 0 } else {
            fun best(names: List<String>) = names.mapNotNull { rank(foldForSearch(it), wanted) }.minOrNull()
            val ranks = texts.allNames().mapValues { best(it.value) }
            // For each key once: keys that are not valid UTF-8 can be different in the file and the same when they are read.
            val translatedRanks = texts.allTranslatedNames().mapValues { best(it.value) }
            buildMap {
                for (entity in entities) {
                    listOfNotNull(ranks[entity.id], translatedRanks[entity.key]).minOrNull()?.let { put(entity, it) }
                }
            }
        }
        texts.loadNames(found.keys)
        val first = found.keys.sortedWith(compareBy<KgEntityRow> { found.getValue(it) }.then(texts.byName)).take(limit)
        val refs = texts.refs(first)
        return first.map { refs.getValue(it) }
    }

    /** 0 when [name] starts with [query], 1 when a later word does, else null. */
    private fun rank(name: String, query: String): Int? {
        var at = name.indexOf(query)
        while (at > 0) {
            if (startsWord(name, at)) return 1
            at = name.indexOf(query, at + 1)
        }
        return if (at == 0) 0 else null
    }

    private fun startsWord(name: String, at: Int) = name[at].isPartOfWord() && !name[at - 1].isPartOfWord()

    /** Vowel points and accents too, and halves of characters outside the basic plane. */
    private fun Char.isPartOfWord() = isLetterOrDigit() || isSurrogate() ||
        category == CharCategory.NON_SPACING_MARK || category == CharCategory.COMBINING_SPACING_MARK

    private companion object {
        val spaces = Regex("""\s+""")

        /** Whether a Greek capital sigma becomes a final one depends on what follows, which a part of a word lacks. */
        fun foldForSearch(text: String) = text.lowercase().replace('ς', 'σ')
    }
}
