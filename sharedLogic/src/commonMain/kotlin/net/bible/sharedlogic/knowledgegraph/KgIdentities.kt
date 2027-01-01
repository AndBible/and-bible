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
import net.bible.sharedlogic.knowledgegraph.KgSql.adopted

/**
 * The adopted `same-as` relations: which entities are one and the same under different names. All are read at once, as
 * [KgLinks], but only when an entity that is asked about has any.
 */
internal class KgIdentities(private val db: SQLiteConnection) {
    private class Link(val other: Long, val certainty: Int, val source: Long)

    /**
     * An entity that is the same as [root], one of those asked about, which has no [previous]. [certainty] is that of the
     * whole way from there to here, and [source] that of its last step, the relation with [previous].
     */
    class Name(val id: Long, val root: Long, val previous: Name?, val certainty: Int, val source: Long?)

    private val links: Map<Long, List<Link>> by lazy {
        val links = HashMap<Long, MutableList<Link>>()
        db.query(
            "SELECT relation.subject, relation.object, ${KgSql.certainty("relation")}, relation.source FROM relation " +
                "WHERE relation.predicate = '$SAME_AS' AND ${adopted("relation")} ORDER BY relation.id"
        ) { row ->
            val subject = row.getLong(0)
            val target = row.getLong(1)
            val certainty = row.getLong(2).toInt()
            val source = row.getLong(3)
            links.getOrPut(subject) { ArrayList() } += Link(target, certainty, source)
            links.getOrPut(target) { ArrayList() } += Link(subject, certainty, source)
        }
        links
    }

    /** By the indexes of the two ends. */
    private fun hasLinks(ids: Collection<Long>) = listOf("subject", "object").any { end ->
        db.queryIds(ids, sql = {
            "SELECT 1 FROM relation WHERE relation.$end IN ($it) AND relation.predicate = '$SAME_AS' AND ${adopted("relation")} LIMIT 1"
        }) { true }.isNotEmpty()
    }

    /** [id] and all that are the same as it, also through others, by their ids: each by the most certain way there is. */
    fun namesOf(id: Long): Map<Long, Name> = namesOf(mapOf(id to KgCertainty.STATED))

    /** As above, for all [roots], of which each has a certainty of its own. */
    fun namesOf(roots: Map<Long, Int>): Map<Long, Name> {
        if (!hasLinks(roots.keys)) return roots.mapValues { (id, certainty) -> Name(id, id, null, certainty, null) }
        val found = LinkedHashMap<Long, Name>()
        // Whatever can be reached with stronger relations alone has been found before a weaker one is used.
        for (weakest in KgCertainty.STATED..KgCertainty.UNCERTAIN) {
            for ((id, certainty) in roots) if (certainty == weakest && id !in found) found[id] = Name(id, id, null, certainty, null)
            val open = ArrayDeque(found.values)
            while (open.isNotEmpty()) {
                val name = open.removeFirst()
                for (link in links[name.id].orEmpty()) {
                    if (link.certainty > weakest || link.other in found) continue
                    open += Name(link.other, name.root, name, weakest, link.source).also { found[link.other] = it }
                }
            }
        }
        return found
    }

    companion object {
        const val SAME_AS = "same-as"

        /** The ids of the sources of the ways to [names]. A step that many of them share is taken once. */
        fun sources(names: Collection<Name>): Set<Long> {
            val seen = HashSet<Name>()
            return buildSet {
                for (name in names) {
                    var at: Name? = name
                    while (at != null && seen.add(at)) {
                        at.source?.let(::add)
                        at = at.previous
                    }
                }
            }
        }
    }
}
