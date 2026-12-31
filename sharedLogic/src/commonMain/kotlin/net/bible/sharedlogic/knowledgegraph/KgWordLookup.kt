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
import net.bible.sharedlogic.knowledgegraph.KgWordResult.Kind

/** What a tapped word leads to: the function `word` of the dataset tool's reference reader (`kgtool/lookup.py`). */
internal class KgWordLookup(private val db: SQLiteConnection) {
    private class Mention(val key: String, val kind: String, val occurrence: Long?)

    /** [strong] is normalised. */
    fun lookup(verse: Int, strong: String, occurrence: Int?): KgWordResult {
        val mentions = mentions(verse, strong)
        val naming = mentions.filter { it.kind in KgVocabulary.NAMING_KINDS }
        if (naming.isNotEmpty()) return pick(naming, occurrence, candidates = naming.keys())
        val referring = mentions.filter { it.kind in KgVocabulary.REFERRING_KINDS }
        if (referring.isNotEmpty()) return pick(referring, occurrence, candidates = emptyList())
        val linked = linkedTo(strong)
        return if (linked.isEmpty()) KgWordResult.NONE else KgWordResult(Kind.THEMES, linked, emptyList())
    }

    /** Of several entities the one with the given [occurrence], when that is exactly one; else all. */
    private fun pick(mentions: List<Mention>, occurrence: Int?, candidates: List<String>): KgWordResult {
        val all = mentions.keys()
        val offered = when {
            all.size == 1 || occurrence == null -> all
            else -> mentions.filter { it.occurrence == occurrence.toLong() }.keys().takeIf { it.size == 1 } ?: all
        }
        return KgWordResult(if (offered.size == 1) Kind.ENTITY else Kind.CHOICE, offered, candidates)
    }

    /** In key order, without repetition. The keys are ASCII, so the order of Kotlin strings is that of the code points. */
    private fun List<Mention>.keys(): List<String> = map { it.key }.distinct().sorted()

    private fun mentions(verse: Int, strong: String): List<Mention> = db.query(
        "SELECT entity.key, mention.kind, mention.occurrence FROM mention JOIN entity ON entity.id = mention.entity " +
            "WHERE mention.verse = ? AND mention.strong = ? AND mention.certainty <> 'alternative' " +
            "AND octet_length(mention.kind) <= ${KgSql.MAX_WORD} AND ${KgSql.knownEntity()}",
        verse, strong,
    ) { Mention(it.getText(0), it.getText(1), it.longOrNull(2)) }

    private fun linkedTo(strong: String): List<String> = db.query(
        "SELECT entity.key FROM lexeme JOIN entity ON entity.id = lexeme.entity WHERE lexeme.strong = ? AND ${KgSql.knownEntity()}",
        strong,
    ) { it.getText(0) }.distinct().sorted()
}
