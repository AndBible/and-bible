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
import androidx.sqlite.SQLiteStatement
import net.bible.sharedlogic.knowledgegraph.KgSql.CHUNK
import net.bible.sharedlogic.knowledgegraph.KgSql.MAX_ROWS

/** An entity of a known type. [id] is valid in one file only. */
internal data class KgEntityRow(val id: Long, val key: String, val type: String)

/** The certainty of a row as a number: the stronger, the smaller. */
internal object KgCertainty {
    const val STATED = 0
    const val INFERRED = 1
    const val UNCERTAIN = 2
    const val ALTERNATIVE = 3

    fun word(certainty: Int): String = when (certainty) {
        STATED -> "stated"
        INFERRED -> "inferred"
        else -> "uncertain"
    }
}

/**
 * Parts of the queries on a knowledge graph. The file is anyone's: a text can have any length, so every text that is read is
 * either compared with known words or bounded with `octet_length`.
 */
internal object KgSql {
    /** In bytes; the keys and words of the format are much shorter. */
    const val MAX_KEY = 200
    const val MAX_WORD = 50

    const val MAX_NAME = 1_000
    const val MAX_TEXT = 20_000

    /** No list of the format is nearly as long. */
    const val MAX_ROWS = 200_000

    /** How many ids one query names. */
    const val CHUNK = 500

    /** The entity in the table (or alias) [table] has a known type and a usable key. */
    fun knownEntity(table: String = "entity") = "$table.type IN (${words(KgVocabulary.TYPES)}) " +
        "AND typeof($table.key) = 'text' AND octet_length($table.key) <= $MAX_KEY"

    /** The three columns that [entity] reads. */
    fun entityColumns(table: String = "entity") = "$table.id, $table.key, $table.type"

    fun entity(row: SQLiteStatement, column: Int = 0) =
        KgEntityRow(row.getLong(column), row.getText(column + 1), row.getText(column + 2))

    /** A number of [KgCertainty]. */
    fun certainty(table: String) = "CASE $table.certainty WHEN 'stated' THEN ${KgCertainty.STATED} " +
        "WHEN 'inferred' THEN ${KgCertainty.INFERRED} WHEN 'alternative' THEN ${KgCertainty.ALTERNATIVE} " +
        "ELSE ${KgCertainty.UNCERTAIN} END"

    fun adopted(table: String) = "$table.certainty <> 'alternative'"

    /** The verse code in [column] is one of the format: see [KgVerseCodes.osisId]. */
    fun validVerse(column: String) =
        "$column BETWEEN 1000000 AND ${KgVerseCodes.BOOKS.size}999999 AND $column / 1000 % 1000 > 0 " +
            "AND $column % 1000 > 0"

    /** The row of `passage` is a range of verses inside one book. With a plus SQLite does not use this to choose an index. */
    val VALID_PASSAGE = "${validVerse("+passage.first")} AND ${validVerse("+passage.last")} " +
        "AND passage.first <= passage.last AND passage.first / 1000000 = passage.last / 1000000"

    /** The row of `mention` counts and is of a known kind. */
    val MENTION = "mention.kind IN (${words(KgVocabulary.NAMING_KINDS + KgVocabulary.REFERRING_KINDS)}) " +
        "AND ${adopted("mention")} AND ${validVerse("mention.verse")}"

    /** The row of `location` is a place on the Earth. */
    const val VALID_POSITION = "location.lat BETWEEN -90 AND 90 AND location.lon BETWEEN -180 AND 180"

    /** The most likely position first. */
    const val LOCATION_ORDER = "ORDER BY location.score DESC, location.label, location.lat, location.lon, location.source"

    /** [column], or NULL when it is longer than [maxBytes]. */
    fun bounded(column: String, maxBytes: Int) = "CASE WHEN octet_length($column) <= $maxBytes THEN $column END"

    /** The text in [column] is neither empty nor longer than [maxBytes]. */
    fun filled(column: String, maxBytes: Int) = "octet_length($column) BETWEEN 1 AND $maxBytes"

    /**
     * A query for [columns] of only the first row in the [order] of each group of rows with the same [of]. A group can have rows
     * without end: they are neither read into memory, nor do they take the place of other groups in [MAX_ROWS].
     */
    fun firstOfEach(columns: String, of: String, order: String, from: String) =
        "SELECT * FROM (SELECT $columns, row_number() OVER (PARTITION BY $of ORDER BY $order) AS place FROM $from) WHERE place = 1"

    /** None of [columns] is NULL or very long. */
    fun bounds(vararg columns: String) = columns.joinToString(" AND ") { "octet_length($it) <= $MAX_TEXT" }

    /** A list for `IN` of words that are written in this app. */
    fun words(words: Collection<String>) = words.joinToString { "'$it'" }
}

/** All rows of a query, each as [row] reads it. [arguments] are texts, and numbers of the type `Int` or `Long`. */
internal fun <T> SQLiteConnection.query(sql: String, vararg arguments: Any, row: (SQLiteStatement) -> T): List<T> =
    prepare(sql).use { statement ->
        arguments.forEachIndexed { index, argument ->
            when (argument) {
                is String -> statement.bindText(index + 1, argument)
                is Number -> statement.bindLong(index + 1, argument.toLong())
                else -> throw IllegalArgumentException("$argument")
            }
        }
        buildList { while (size < MAX_ROWS && statement.step()) add(row(statement)) }
    }

/** The rows of the queries that [sql] makes of a list of the ids for `IN`: one query for every few hundred ids. */
internal fun <T> SQLiteConnection.queryIds(
    ids: Collection<Long>, vararg arguments: Any, sql: (ids: String) -> String, row: (SQLiteStatement) -> T,
): List<T> = ids.distinct().chunked(CHUNK).flatMap { query(sql(it.joinToString()), *arguments, row = row) }

/**
 * Those of [ids] that are entities of known types, by id. Read one at a time and neither joined to other tables nor with a
 * list for `IN`: whatever SQLite takes for the size of `entity`, it does not read all of it for a single id.
 */
internal fun SQLiteConnection.entities(ids: Collection<Long>): Map<Long, KgEntityRow> {
    val found = HashMap<Long, KgEntityRow>()
    prepare("SELECT ${KgSql.entityColumns()} FROM entity WHERE entity.id = ? AND ${KgSql.knownEntity()}").use { statement ->
        for (id in ids.toSet()) {
            statement.bindLong(1, id)
            if (statement.step()) found[id] = KgSql.entity(statement)
            statement.reset()
        }
    }
    return found
}

/**
 * The adopted relations of one [predicate], as ids. All are read at once to be followed in memory, and not with a recursive
 * query: that compares every step with every other one when it is used in a condition.
 */
internal class KgLinks(db: SQLiteConnection, predicate: String) {
    private val objects = HashMap<Long, MutableList<Long>>()
    private val subjects = HashMap<Long, MutableList<Long>>()

    init {
        db.query(
            "SELECT relation.subject, relation.object FROM relation WHERE relation.predicate = ? " +
                "AND ${KgSql.adopted("relation")}", predicate,
        ) { it.getLong(0) to it.getLong(1) }.forEach { (subject, target) ->
            objects.getOrPut(subject) { ArrayList() } += target
            subjects.getOrPut(target) { ArrayList() } += subject
        }
    }

    /** [id] and all that it leads to from subject to object, also through others. */
    fun upFrom(id: Long): Set<Long> = reached(id) { objects[it].orEmpty() }

    /** [id] and all that lead to it. */
    fun downFrom(id: Long): Set<Long> = reached(id) { subjects[it].orEmpty() }

    private fun reached(id: Long, next: (Long) -> List<Long>): Set<Long> {
        val found = hashSetOf(id)
        val open = ArrayDeque(found)
        while (open.isNotEmpty()) next(open.removeFirst()).forEach { if (found.add(it)) open += it }
        return found
    }
}

internal fun SQLiteStatement.textOrNull(column: Int): String? = if (isNull(column)) null else getText(column)
internal fun SQLiteStatement.longOrNull(column: Int): Long? = if (isNull(column)) null else getLong(column)

/** The range of two valid verse codes. */
internal fun kgVerseRange(first: Int, last: Int): KgVerseRange {
    val from = checkNotNull(KgVerseCodes.osisId(first))
    return KgVerseRange(first, last, if (first == last) from else "$from-${checkNotNull(KgVerseCodes.osisId(last))}")
}
