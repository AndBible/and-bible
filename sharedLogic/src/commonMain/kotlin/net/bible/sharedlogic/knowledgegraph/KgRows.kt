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

/** A row of a section, before its texts are read. */
internal class KgRow(
    val entity: KgEntityRow? = null,
    val verses: KgVerseRange? = null,
    val label: String? = null,
    val role: String? = null,
    /** A number of [KgCertainty]. */
    val certainty: Int = KgCertainty.STATED,
    val notes: List<String> = emptyList(),
    val extra: Map<String, String> = emptyMap(),
)

/** All rows of a section, in order. */
internal interface KgRows {
    val total: Int
    val notes: List<String>

    /** As [KgSection.otherYears]. */
    val otherYears: List<KgOtherYears> get() = emptyList()

    /** The ids of the sources of all rows and notes, without those of the entities' names and texts. */
    val sources: Set<Long>

    /** The entities of all rows. */
    val entities: Collection<KgEntityRow>

    /** [offset] is not negative and [limit] is positive. */
    fun slice(offset: Int, limit: Int): List<KgRow>
}

internal class KgRowList(
    private val rows: List<KgRow>,
    override val sources: Set<Long>,
    override val notes: List<String> = emptyList(),
    override val otherYears: List<KgOtherYears> = emptyList(),
) : KgRows {
    override val total get() = rows.size
    override val entities get() = rows.mapNotNull { it.entity }
    override fun slice(offset: Int, limit: Int) = rows.drop(offset).take(limit)

    companion object {
        val EMPTY = KgRowList(emptyList(), emptySet())
    }
}

/** The sections of a page by their ids, in the order of the page. Each is read only when it is asked for. */
internal typealias KgSections = Map<String, () -> KgRows>
