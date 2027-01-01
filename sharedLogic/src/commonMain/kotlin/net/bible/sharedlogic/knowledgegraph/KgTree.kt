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
 * The family tree around [focus]. A family is no tree: partners can be relatives, and in a faulty file someone can be the
 * ancestor of himself. So everyone is in it once, and is followed once upwards and once downwards.
 */
internal class KgTree(private val db: SQLiteConnection, private val texts: KgTexts, private val focus: KgEntityRow) {
    private class Link(
        val from: KgEntityRow, val to: KgEntityRow, val kind: String, val role: String?, val seq: Long?, val certainty: Int,
    )

    private val people = linkedSetOf(focus)
    private val isFull get() = people.size >= MAX_PEOPLE

    /** With [up] generations of ancestors and [down] of descendants, and with the siblings when [withSiblings]. */
    fun page(up: Int, down: Int, withSiblings: Boolean, assembler: KgPageAssembler): KgPage {
        val upwards = up.coerceIn(0, MAX_GENERATIONS)
        val downwards = down.coerceIn(0, MAX_GENERATIONS)
        val family = KgRelations(db, texts, focus)
        val siblings = family.rows("family.siblings")
        val kin = family.rows("family.kin")

        val moreUp = climb(upwards)
        val withOlder = db.relationsOf(people.map { it.id }, "subject", "$ANCESTOR AND ${adopted("relation")}")
        withOlder.forEach { add(it.target) }
        family.rows("family.partners").entities.forEach { add(it) }
        val shownSiblings = if (withSiblings) siblings.slice(0, siblings.total).filter { row -> row.entity?.let { add(it) } == true } else emptyList()
        val moreDown = descend(downwards)

        val ids = people.joinToString { "${it.id}" }
        val between = db.relations(
            "relation.subject IN ($ids) AND relation.object IN ($ids) AND relation.predicate IN (${KgSql.words(PARENT + PARTNER)})"
        )
        val adopted = between.filter { it.isAdopted }
        val drawn = adopted + farAncestors(withOlder.filter { it.target in people }, adopted)
        val others = between.filter { !it.isAdopted } + otherReadings(drawn)
        val notes = texts.relationNotes(drawn + others)
        val noted = (drawn + others).distinctBy { it.id }.sortedBy { it.id }.filter { it.id in notes }

        val links = links(drawn) + shownSiblings.mapNotNull { row ->
            row.entity?.let { Link(focus, it, "sibling", row.role, null, row.certainty) }
        }
        // Ancestors without known generations between are drawn.
        val listed = kin.slice(0, kin.total).filter { it.role != "ancestor" && it.entity !in people }.take(MAX_PEOPLE)
        val allNotes = noted.map { notes.getValue(it.id).text } + siblings.notes + shownSiblings.flatMap { it.notes } + kin.notes
        val sources = HashSet<Long>()
        (drawn + noted).mapTo(sources) { it.source }
        noted.flatMapTo(sources) { notes.getValue(it.id).sources }
        sources += kin.sources
        if (withSiblings || siblings.notes.isNotEmpty()) sources += siblings.sources
        sources += texts.refSources(people + listed.mapNotNull { it.entity })

        val refs = texts.refs(people)
        val genders = genders()
        return KgPage.Tree(
            focus = refs.getValue(focus),
            people = people.map { KgTreePerson(refs.getValue(it), genders[it.id]) },
            links = links.map { KgTreeLink(it.from.key, it.to.key, it.kind, it.role, it.seq, KgCertainty.word(it.certainty)) },
            notes = allNotes.distinct().take(MAX_NOTES), kin = assembler.items(listed),
            up = upwards, down = downwards, moreUp = moreUp, moreDown = moreDown, hasSiblings = siblings.total > 0,
            sources = assembler.sources(sources),
        )
    }

    /** False when there is no room for [person]. */
    private fun add(person: KgEntityRow): Boolean = person in people || !isFull && people.add(person)

    /** Adds the parents, their parents and so on; true when there is a further generation. */
    private fun climb(generations: Int): Boolean {
        var level = listOf(focus)
        repeat(generations) {
            level = parentsOf(level).filter { it !in people && add(it) }
        }
        return !isFull && generations < MAX_GENERATIONS && parentsOf(level).any { it !in people }
    }

    /** As [climb] for the children, and adds their other parents. */
    private fun descend(generations: Int): Boolean {
        val seen = hashSetOf(focus)
        var level = listOf(focus)
        repeat(generations) {
            // Someone who is here already, for example as an ancestor in a faulty file, can have children who are not.
            level = childrenOf(level).filter { seen.add(it) && add(it) }
        }
        val hasMore = childrenOf(level).any { it !in people }
        parentsOf(seen.filter { it != focus && it in people }).forEach { add(it) }
        return !isFull && generations < MAX_GENERATIONS && hasMore
    }

    /** Those of the relations [older] with an ancestor to whom the parents in [adopted] do not lead. */
    private fun farAncestors(older: List<KgRelation>, adopted: List<KgRelation>): List<KgRelation> {
        val parents = adopted.filter { it.predicate in PARENT }.groupBy({ it.subject }, { it.target }).mapValues { it.value.distinct() }
        return older.groupBy { it.subject }.flatMap { (person, relations) ->
            val reached = hashSetOf(person)
            val open = ArrayDeque(reached)
            while (open.isNotEmpty()) parents[open.removeFirst()].orEmpty().forEach { if (reached.add(it)) open += it }
            relations.filter { it.target !in reached }
        }
    }

    /** In the order of [children], the father first. */
    private fun parentsOf(children: List<KgEntityRow>): List<KgEntityRow> {
        val position = children.withIndex().associate { (index, child) -> child to index }
        return ordered(parentRelations(children, "subject"), compareBy({ position[it.subject] }, { PARENT.indexOf(it.predicate) })) { it.target }
    }

    /** In the order of [parents], then in that of birth. */
    private fun childrenOf(parents: List<KgEntityRow>): List<KgEntityRow> {
        val position = parents.withIndex().associate { (index, parent) -> parent to index }
        return ordered(parentRelations(parents, "object"), compareBy({ position[it.target] }, { it.seq ?: Long.MAX_VALUE })) { it.subject }
    }

    private fun parentRelations(ends: List<KgEntityRow>, end: String) =
        db.relationsOf(ends.map { it.id }, end, "relation.predicate IN (${KgSql.words(PARENT)}) AND ${adopted("relation")}")

    private fun ordered(
        relations: List<KgRelation>, order: Comparator<KgRelation>, person: (KgRelation) -> KgEntityRow,
    ): List<KgEntityRow> {
        texts.loadNames(relations.map(person))
        return relations.sortedWith(order.then { a, b -> texts.byName.compare(person(a), person(b)) }).map(person).distinct()
    }

    /** One link for everything that says the same of the same two: what the most certain relation says. */
    private fun links(relations: List<KgRelation>): List<Link> {
        val position = people.withIndex().associate { (index, person) -> person to index }
        return relations.sortedWith(compareBy({ it.certainty }, { it.seq ?: Long.MAX_VALUE }, { it.id }))
            .groupBy {
                val kind = if (it.predicate in PARENT) "parent" else it.predicate
                // A partner relation is stored in any direction.
                kind to if (kind == PARTNER) setOf(it.subject, it.target) else listOf(it.subject, it.target)
            }
            .map { (key, same) ->
                val best = same.first()
                val turned = best.predicate == PARTNER && position.getValue(best.target) < position.getValue(best.subject)
                val (from, to) = if (turned) best.target to best.subject else best.subject to best.target
                Link(from, to, key.first, best.role, same.mapNotNull { it.seq }.minOrNull(), best.certainty)
            }
            .sortedWith(compareBy({ KINDS.indexOf(it.kind) }, { position[it.from] }, { position[it.to] }))
    }

    /**
     * Relations that are not adopted, with someone who is not in the tree: those of [focus], and other parents of those who
     * are drawn with a parent.
     */
    private fun otherReadings(drawn: List<KgRelation>): List<KgRelation> {
        val children = drawn.filter { it.predicate in PARENT }.map { it.subject.id }
        val ofFocus = "relation.predicate IN (${KgSql.words(PARENT + PARTNER + "ancestor")}) AND $ALTERNATIVE"
        return db.relationsOf(children, "subject", "relation.predicate IN (${KgSql.words(PARENT)}) AND $ALTERNATIVE") +
            db.relationsOf(listOf(focus.id), "subject", ofFocus) + db.relationsOf(listOf(focus.id), "object", ofFocus)
    }

    private fun genders(): Map<Long, String> = db.queryIds(people.map { it.id }, sql = {
        "SELECT entity.id, entity.gender FROM entity WHERE entity.id IN ($it) AND entity.gender IN ('m', 'f')"
    }) { it.getLong(0) to it.getText(1) }.toMap()

    private companion object {
        val PARENT = listOf("father", "mother")
        const val PARTNER = "partner"
        const val ANCESTOR = "relation.predicate = 'ancestor'"
        const val ALTERNATIVE = "relation.certainty = 'alternative'"
        val KINDS = listOf("parent", PARTNER, "ancestor")

        /** From Adam to Jesus there are 76. */
        const val MAX_GENERATIONS = 100

        /** More than a drawing of it can be read with. */
        const val MAX_PEOPLE = 500
        const val MAX_NOTES = 100
    }
}
