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

/** A row of `relation` between two different entities of known types. */
internal class KgRelation(
    val id: Long,
    val subject: KgEntityRow,
    val predicate: String,
    val target: KgEntityRow,
    val role: String?,
    val seq: Long?,
    /** A number of [KgCertainty]. */
    val certainty: Int,
    val source: Long,
) {
    val isAdopted get() = certainty != KgCertainty.ALTERNATIVE

    fun other(entity: KgEntityRow) = if (subject == entity) target else subject
}

/** The sections of an entity's page that come from `relation`. */
internal class KgRelations(private val db: SQLiteConnection, private val texts: KgTexts, private val entity: KgEntityRow) {
    private val events = KgEvents(db)

    /** The order of a section's rows. Ties, and [NAME], are by display name, then by key. */
    private enum class Order { NAME, PREDICATE, SEQ, EVENT }

    /**
     * Which relations make a section. [subjectOf], [objectOf]: the predicates with this entity as that end. [either]: the
     * symmetric ones, whose two ends are stored in any order.
     */
    private class Definition(
        val subjectOf: List<String> = emptyList(),
        val objectOf: List<String> = emptyList(),
        val either: List<String> = emptyList(),
        val order: Order = Order.NAME,
        /** One row for each other entity, whatever relations it has. */
        val onePerEntity: Boolean = false,
        /** Equal relations are different rows: a journey can pass a place twice. */
        val keepsRepeated: Boolean = false,
        /** Symmetric predicates that make no row here, but whose alternatives are another reading of the rows. */
        val alsoReadings: List<String> = emptyList(),
        val role: (KgRelation) -> String? = { null },
    ) {
        fun predicateIndex(predicate: String) = (subjectOf + objectOf + either).indexOf(predicate)
    }

    /** A row in the making. Its [relations] are adopted, the strongest first; none when the row is derived from others. */
    private class Item(
        val entity: KgEntityRow,
        val relations: List<KgRelation>,
        val role: String?,
        val certainty: Int,
        val seq: Long?,
        val sources: List<Long> = relations.map { it.source },
        /** The other names by which a parent is known to be shared. Their sources count too. */
        val parentNames: List<KgIdentities.Name> = emptyList(),
    )

    private val definitions: Map<String, Definition> = linkedMapOf(
        "family.father" to Definition(subjectOf = listOf("father")) { it.role },
        "family.mother" to Definition(subjectOf = listOf("mother")) { it.role },
        "family.partners" to Definition(either = listOf("partner")) { it.role },
        "family.children" to Definition(objectOf = PARENT, order = Order.SEQ, onePerEntity = true) { it.role },
        SIBLINGS to Definition(
            either = listOf("sibling", HALF_SIBLING), order = Order.SEQ, onePerEntity = true, alsoReadings = listOf(RELATIVE),
        ) { HALF_SIBLING.takeIf { half -> it.predicate == half } },
        KIN to Definition(subjectOf = listOf("ancestor"), objectOf = listOf("ancestor"), either = listOf(RELATIVE)) {
            when {
                it.predicate == RELATIVE -> it.role
                it.subject == entity -> "ancestor"
                else -> "descendant"
            }
        },
        "sameAs" to Definition(either = listOf(SAME_AS, "possibly-same-as"), order = Order.PREDICATE) { it.predicate },
        "memberOf" to Definition(subjectOf = listOf("member-of")),
        "members" to Definition(objectOf = listOf("member-of")),
        "places" to Definition(subjectOf = LIFE, order = Order.PREDICATE) { it.predicate },
        "people" to Definition(objectOf = LIFE, order = Order.PREDICATE) { it.predicate },
        "partOf" to Definition(subjectOf = listOf("part-of")),
        "parts" to Definition(objectOf = listOf("part-of"), order = Order.SEQ),
        "events" to Definition(objectOf = listOf("participant", "location"), order = Order.EVENT, onePerEntity = true) {
            it.role
        },
        "participants" to Definition(subjectOf = listOf("participant"), order = Order.SEQ) { it.role },
        "location" to Definition(subjectOf = listOf("location"), order = Order.SEQ, keepsRepeated = true) { it.role },
        BEFORE to Definition(objectOf = listOf("precedes")),
        AFTER to Definition(subjectOf = listOf("precedes")),
        "themes" to Definition(subjectOf = listOf("theme")),
        "broader" to Definition(subjectOf = listOf("broader")),
        "narrower" to Definition(objectOf = listOf("broader")),
        "related" to Definition(either = listOf("related", "near")) { "near".takeIf { near -> it.predicate == near } },
        "contrast" to Definition(either = listOf("contrast")),
        "tagged" to Definition(objectOf = listOf("theme")),
    )

    /** Those of this entity. */
    private val relations: List<KgRelation> by lazy {
        val predicates = KgSql.words(definitions.values.flatMap { it.subjectOf + it.objectOf + it.either }.distinct())
        load("relation.subject = ${entity.id} AND relation.predicate IN ($predicates)") +
            load("relation.object = ${entity.id} AND relation.predicate IN ($predicates)")
    }

    /**
     * Other readings of the relations in which this entity is the object, such as another mother of this person's child:
     * they have the subject and the predicate of an adopted relation, but not this entity.
     */
    private val otherReadings: List<KgRelation> by lazy {
        load(
            // Not a join: that would pair every row with every other when the same relation is repeated.
            "relation.certainty = 'alternative' AND (relation.subject, relation.predicate) IN " +
                "(SELECT own.subject, own.predicate FROM relation own WHERE own.object = ${entity.id} " +
                "AND ${adopted("own")})"
        )
    }

    private val relationNotes: Map<Long, KgText> by lazy { texts.relationNotes(relations + otherReadings) }

    /** The rows of the section [id]. */
    fun rows(id: String): KgRows {
        val definition = definitions.getValue(id)
        val stored = stored(definition)
        return when (id) {
            SIBLINGS -> rows(definition, siblings)
            BEFORE -> rows(definition, stored.ifEmpty { neighbours(later = false) })
            AFTER -> rows(definition, stored.ifEmpty { neighbours(later = true) })
            else -> rows(definition, stored)
        }
    }

    /** There is something to draw in a family tree around this entity. Derived siblings have a parent in common with it. */
    val hasTree: Boolean get() = relations.any {
        it.isAdopted && (it.predicate in TREE || it.predicate == "ancestor" && it.subject == entity)
    }

    private val siblings: List<Item> by lazy {
        val same = sameEntities()
        withDerivedSiblings(stored(definitions.getValue(SIBLINGS))).filter { it.entity.id !in same }
    }

    /**
     * The other readings of the rows of [definition]. That a sibling is only a relative (some take the brothers of Jesus for his
     * cousins) is one of the sibling, and not of the other kin.
     */
    private fun alternatives(definition: Definition): List<KgRelation> {
        val ofSection = relations.filter { !it.isAdopted && definition.has(it) } +
            otherReadings.filter { it.predicate in definition.objectOf }
        val aboutRelatives = relations.filter { !it.isAdopted && it.predicate == RELATIVE }
        if (aboutRelatives.isEmpty() || RELATIVE !in definition.either + definition.alsoReadings) return ofSection
        val siblingEntities = siblings.mapTo(HashSet()) { it.entity }
        val aboutSiblings = aboutRelatives.filter { it.other(entity) in siblingEntities }
        return if (RELATIVE in definition.alsoReadings) ofSection + aboutSiblings else ofSection - aboutSiblings.toSet()
    }

    private fun Definition.has(relation: KgRelation) = relation.predicate in either ||
        relation.predicate in (if (relation.subject == entity) subjectOf else objectOf)

    private fun stored(definition: Definition): List<Item> = relations
        .filter { it.isAdopted && definition.has(it) }
        .groupBy {
            when {
                definition.onePerEntity -> it.other(entity)
                definition.keepsRepeated -> it.id
                else -> Triple(it.other(entity), it.predicate, definition.role(it))
            }
        }
        .values.map { group ->
            val strongestFirst = group.sortedWith(compareBy({ it.certainty }, { it.seq ?: Long.MAX_VALUE }, { it.id }))
            val best = strongestFirst.first()
            val seq = group.mapNotNull { it.seq }.minOrNull()
            Item(best.other(entity), strongestFirst, definition.role(best), best.certainty, seq)
        }

    private fun rows(definition: Definition, items: List<Item>): KgRows {
        val itemNotes = items.map { item -> item.relations.mapNotNullTo(ArrayList()) { relationNotes[it.id] } }
        val sectionNotes = ArrayList<KgText>()
        val sources = items.flatMapTo(HashSet()) { it.sources }
        sources += KgIdentities.sources(items.flatMap { it.parentNames })
        val itemsByKey = itemsByReadingKey(definition, items)
        for (alternative in alternatives(definition).distinctBy { it.id }.sortedBy { it.id }) {
            val note = relationNotes[alternative.id] ?: continue
            val item = itemsByKey[readingKey(definition, alternative)]
            (item?.takeIf { it != SEVERAL }?.let { itemNotes[it] } ?: sectionNotes).add(note)
            sources += alternative.source
        }
        (itemNotes.flatten() + sectionNotes).flatMapTo(sources) { it.sources }
        val order = order(definition, items)
        val rows = items.indices.sortedWith { a, b -> order.compare(items[a], items[b]) }.map { index ->
            val item = items[index]
            KgRow(
                item.entity, role = item.role, certainty = item.certainty, notes = itemNotes[index].map { it.text }.distinct(),
                verses = if (definition.order == Order.EVENT) events.passages[item.entity.id]?.verses else null,
            )
        }
        if (definition.order == Order.EVENT) items.mapNotNullTo(sources) { events.passages[it.entity.id]?.source }
        return KgRowList(rows, sources, sectionNotes.map { it.text }.distinct())
    }

    /**
     * What an [alternative] relation has in common with those it is another reading of: the other entity when the predicate
     * is symmetric, else the subject and the predicate.
     */
    private fun readingKey(definition: Definition, alternative: KgRelation): Any =
        if (alternative.predicate in definition.either + definition.alsoReadings) alternative.other(entity)
        else alternative.predicate to alternative.subject

    /** The index of the item that alternatives with a [readingKey] belong to, or [SEVERAL]. */
    private fun itemsByReadingKey(definition: Definition, items: List<Item>): Map<Any, Int> {
        val found = HashMap<Any, Int>()
        items.forEachIndexed { index, item ->
            val keys = item.relations.mapTo(HashSet()) { readingKey(definition, it) }
            if (item.relations.isEmpty()) keys += item.entity // a derived sibling
            for (key in keys) found[key] = if (key in found) SEVERAL else index
        }
        return found
    }

    private fun order(definition: Definition, items: List<Item>): Comparator<Item> {
        texts.loadNames(items.map { it.entity })
        val byName = Comparator<Item> { a, b -> texts.byName.compare(a.entity, b.entity) }
            .thenBy { it.role.orEmpty() }.thenBy { item -> item.relations.minOfOrNull { it.id } }
        return when (definition.order) {
            Order.NAME -> byName
            Order.PREDICATE -> compareBy<Item> { definition.predicateIndex(it.relations.first().predicate) }.then(byName)
            Order.SEQ -> compareBy<Item> { it.seq ?: Long.MAX_VALUE }.then(byName)
            Order.EVENT -> {
                events.load(items.map { it.entity })
                Comparator { a, b -> events.byTime.compare(a.entity, b.entity) }
            }
        }
    }

    /**
     * [stored] siblings and those who share a parent by birth with this entity, also one who has another name there. An
     * adoptive, legal or step parent makes no siblings, and a parent or child of this entity is none, whatever parents they
     * share. A stored row wins over a derived
     * one, whose place in the order it takes when that has one.
     */
    private fun withDerivedSiblings(stored: List<Item>): List<Item> {
        val parentsAndChildren = relations.filter { it.isAdopted && it.predicate in PARENT }
        val ownParents = OwnParents(parentsAndChildren.filter { it.subject == entity && it.role == null })
        val noSiblings = parentsAndChildren.mapTo(HashSet()) { it.other(entity) }
        if (ownParents.isEmpty) return stored
        val parentRows = "relation.predicate IN (${KgSql.words(PARENT)}) AND ${adopted("relation")}"
        // In two steps, so that a child of many of the names is read once.
        val children = db.queryIds(ownParents.ids, sql = {
            "SELECT DISTINCT relation.subject FROM relation WHERE relation.object IN ($it) AND $parentRows"
        }) { it.getLong(0) }.toSet() - entity.id
        val derived = children.chunked(KgSql.CHUNK)
            .flatMap { load("relation.subject IN (${it.joinToString()}) AND $parentRows") }
            .filter { it.role == null && it.subject !in noSiblings }.groupBy { it.subject }
            .mapNotNull { (sibling, parents) -> derivedSibling(sibling, ownParents, parents) }
            .associateBy { it.entity }
        val storedEntities = stored.mapTo(HashSet()) { it.entity }
        return stored.map { Item(it.entity, it.relations, it.role, it.certainty, derived[it.entity]?.seq ?: it.seq) } +
            derived.values.filter { it.entity !in storedEntities }
    }

    /**
     * The ids of this entity and of all that are `same-as` it, also through others. They have the same parents, but are not
     * its siblings.
     */
    private fun sameEntities(): Set<Long> {
        if (relations.none { it.isAdopted && it.predicate == SAME_AS }) return setOf(entity.id)
        return identities.namesOf(entity.id).keys
    }

    private val identities by lazy { KgIdentities(db) }

    /** This entity's parent of the row [relation], under the name [name], whose certainty is that of the row too. */
    private class OwnParent(val relation: KgRelation, val name: KgIdentities.Name) {
        val certainty get() = name.certainty
        val hasOtherName get() = name.previous != null
    }

    /** This entity's parents by the [rows] about them, each under all its names. */
    private inner class OwnParents(rows: List<KgRelation>) {
        private val strongestLast = rows.sortedWith(compareBy({ it.certainty }, { it.id })).asReversed()

        /** The most certain father and mother. */
        private val byPredicate = strongestLast.associateBy { it.predicate }

        /** The most certain row about each parent, by predicate, then by the id of the parent. */
        private val byParent = strongestLast.groupBy { it.predicate }.mapValues { (_, ofKind) -> ofKind.associateBy { it.target.id } }

        /** By predicate, then by the id of the name. */
        private val byName = byParent.mapValues { (_, ofKind) -> identities.namesOf(ofKind.mapValues { it.value.certainty }) }

        val isEmpty get() = byName.isEmpty()

        /** Of all names. */
        val ids: Set<Long> get() = byName.values.flatMapTo(HashSet()) { it.keys }

        /** The parent of this entity that the [parent] of someone else is, if any. */
        fun sharedWith(parent: KgRelation): OwnParent? =
            byName[parent.predicate]?.get(parent.target.id)?.let { OwnParent(byParent.getValue(parent.predicate).getValue(it.root), it) }

        fun strongest(predicate: String): KgRelation? = byPredicate[predicate]
    }

    /** Null when the two have no parent in common. */
    private fun derivedSibling(sibling: KgEntityRow, own: OwnParents, others: List<KgRelation>): Item? {
        // The pairs of rows that give a shared parent, the most certain first.
        val shared = others.mapNotNull { theirs -> own.sharedWith(theirs)?.let { it to theirs } }.sortedWith(compareBy(
            { (mine, theirs) -> maxOf(mine.certainty, theirs.certainty) }, { (mine, _) -> mine.hasOtherName },
            { (_, theirs) -> PARENT.indexOf(theirs.predicate) }, { (mine, _) -> mine.relation.id }, { (_, theirs) -> theirs.id },
        ))
        val (mine, theirs) = shared.firstOrNull() ?: return null
        val used = arrayListOf(mine.relation, theirs)
        var certainty = maxOf(mine.certainty, theirs.certainty)
        val otherKind = PARENT.single { it != theirs.predicate }
        val otherShared = shared.firstOrNull { it.second.predicate == otherKind }
        val myOther = own.strongest(otherKind)
        val siblingsOther = others.filter { it.predicate == otherKind }.minByOrNull { it.certainty }
        val isHalf = otherShared == null && myOther != null && siblingsOther != null
        if (isHalf) {
            used += listOf(myOther, siblingsOther)
            certainty = maxOf(certainty, myOther.certainty, siblingsOther.certainty)
        }
        // Without its other name the other parent would make them half-siblings.
        val needsOtherName = otherShared?.takeIf { it.first.hasOtherName }
        if (needsOtherName != null) used += listOf(needsOtherName.first.relation, needsOtherName.second)
        val seq = PARENT.firstNotNullOfOrNull { kind ->
            shared.filter { it.second.predicate == kind }.mapNotNull { it.second.seq }.minOrNull()
        }
        val role = HALF_SIBLING.takeIf { isHalf }
        return Item(sibling, emptyList(), role, certainty, seq, used.map { it.source },
            parentNames = listOfNotNull(mine.name, needsOtherName?.first?.name))
    }

    /** The events next to this one by time, for a direction in which the graph names none. */
    private fun neighbours(later: Boolean): List<Item> =
        if (entity.type != "event") emptyList()
        else events.neighbours(entity, later).map { Item(it.entity, emptyList(), null, it.certainty, null, it.sources) }

    /**
     * The ways from the top of the theme tree to a theme directly above this one, at most [MAX_PATHS], and the ids of the
     * sources of their relations. Where the wider themes go in a circle, a way starts at the last theme that is not on it yet.
     */
    fun themePaths(): Pair<List<List<KgEntityRow>>, Set<Long>> {
        if (entity.type != "theme") return emptyList<List<KgEntityRow>>() to emptySet()
        // Not a recursive query, for the reason given at KgLinks.
        val wider = load("relation.predicate = 'broader' AND ${adopted("relation")}").groupBy { it.subject }
        texts.loadNames(withinReach(wider))
        val paths = ArrayList<List<KgEntityRow>>()
        val sources = HashSet<Long>()

        // Every call adds a path, so the limit on the paths limits the calls too.
        fun climb(path: List<KgRelation>) {
            val top = path.lastOrNull()?.target ?: entity
            val onPath = path.mapTo(HashSet()) { it.target } + entity
            val next = if (path.size >= MAX_PATH_LENGTH) emptyList() else
                wider[top].orEmpty().filter { it.target !in onPath }.distinctBy { it.target }
                    .sortedWith { a, b -> texts.byName.compare(a.target, b.target) }
            if (next.isEmpty() && path.isNotEmpty()) {
                paths += path.asReversed().map { it.target }
                path.mapTo(sources) { it.source }
            }
            for (step in next) if (paths.size < MAX_PATHS) climb(path + step)
        }
        climb(emptyList())
        return paths to sources
    }

    /** The themes above this one that [themePaths] can come to. */
    private fun withinReach(wider: Map<KgEntityRow, List<KgRelation>>): Set<KgEntityRow> {
        val found = HashSet<KgEntityRow>()
        var level = listOf(entity)
        repeat(MAX_PATH_LENGTH) {
            level = level.flatMap { theme -> wider[theme].orEmpty().map { it.target }.filter { found.add(it) } }
        }
        return found
    }

    private fun load(where: String) = db.relations(where)

    companion object {
        /** In place of the index of an item. */
        private const val SEVERAL = -1

        private const val SIBLINGS = "family.siblings"
        private const val HALF_SIBLING = "half-sibling"
        private const val SAME_AS = KgIdentities.SAME_AS
        private const val KIN = "family.kin"
        private const val RELATIVE = "relative"
        private const val BEFORE = "before"
        private const val AFTER = "after"
        private val PARENT = listOf("father", "mother")
        private val TREE = PARENT + listOf("partner", "sibling", HALF_SIBLING)
        private val LIFE = listOf("born-in", "lived-in", "died-in")

        const val MAX_PATHS = 10
        private const val MAX_PATH_LENGTH = 50
    }
}

/** The relations for which [where] holds, whose two ends are different and of known types. */
internal fun SQLiteConnection.relations(where: String): List<KgRelation> {
    val rows = query(
        "SELECT relation.id, relation.predicate, ${KgSql.bounded("relation.role", KgSql.MAX_KEY)}, relation.seq, " +
            "${KgSql.certainty("relation")}, relation.source, relation.subject, relation.object " +
            "FROM relation WHERE $where AND relation.subject <> relation.object " +
            "AND ${KgSql.filled("relation.predicate", KgSql.MAX_WORD)}"
    ) {
        RelationRow(
            id = it.getLong(0), predicate = it.getText(1), role = it.textOrNull(2)?.ifBlank { null },
            seq = it.longOrNull(3), certainty = it.getLong(4).toInt(), source = it.getLong(5), subject = it.getLong(6),
            target = it.getLong(7),
        )
    }
    val entities = entities(rows.flatMapTo(HashSet()) { listOf(it.subject, it.target) })
    return rows.mapNotNull {
        KgRelation(
            it.id, entities[it.subject] ?: return@mapNotNull null, it.predicate,
            entities[it.target] ?: return@mapNotNull null, it.role, it.seq, it.certainty, it.source,
        )
    }
}

/** A row of `relation`, whose [subject] and [target] are ids. */
private class RelationRow(
    val id: Long, val predicate: String, val role: String?, val seq: Long?, val certainty: Int, val source: Long,
    val subject: Long, val target: Long,
)

/** As [relations], for those with one of [ids] as their [end], `subject` or `object`. */
internal fun SQLiteConnection.relationsOf(ids: Collection<Long>, end: String, where: String): List<KgRelation> =
    ids.distinct().chunked(KgSql.CHUNK).flatMap { relations("relation.$end IN (${it.joinToString()}) AND $where") }
