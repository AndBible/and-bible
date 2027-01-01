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

import kotlinx.serialization.Serializable

/** A tab of a Strong's document: what the graph has for a tapped word. The same as `KgTab` of bibleview-js. */
@Serializable
data class KgTab(
    /** The key of [page]. */
    val key: String,
    val page: KgPage,
    /** Whether the word means the entity of [page] is open to doubt. */
    val uncertain: Boolean,
    /** The key of the page with all that the word can mean here, when [page] is only one of them. */
    val choiceKey: String?,
)

/**
 * The words of a tap that the graph has something for, null when there are none. [occurrences] are the positions of the
 * words of [strongs], in the same order; one that is missing is not known.
 */
fun KnowledgeGraph.wordTap(verseCodes: List<Int>, strongs: List<String>, occurrences: List<Int?>): KgWordTap? {
    val verse = verseCodes.singleOrNull() ?: return null
    val words = strongs.mapIndexedNotNull { index, strong ->
        val occurrence = occurrences.getOrNull(index)
        if (lookupWord(verseCodes, strong, occurrence).kind == KgWordResult.Kind.NONE) return@mapIndexedNotNull null
        KgStrongs.normalise(strong)?.let { KgWordTap.Word(verse, it, occurrence) }
    }
    return if (words.isEmpty()) null else KgWordTap(words)
}

/**
 * The tabs of [tap], in the order of its words and one for each page. The words are looked up again: the graph can have
 * changed since the tap. [lang] and [names] are as in [KnowledgeGraph.page]. Reads files.
 */
fun KnowledgeGraph.wordTabs(tap: KgWordTap, lang: String, names: KgVerseNames?): List<KgTab> {
    val tabs = LinkedHashMap<KgKey, KgTab>()
    for (word in tap.words) {
        val result = lookupWord(listOf(word.verse), word.strong, word.occurrence)
        val choice = KgKey.Choice(word.verse, word.strong)
        val key = when (result.kind) {
            KgWordResult.Kind.ENTITY -> KgKey.Entity(result.entities.first())
            KgWordResult.Kind.CHOICE -> choice
            KgWordResult.Kind.THEMES -> KgKey.Word(word.strong)
            KgWordResult.Kind.NONE -> continue
        }
        val isEntity = result.kind == KgWordResult.Kind.ENTITY
        val uncertain = isEntity && result.isUncertain
        val choiceKey = choice.toString().takeIf { isEntity && result.hasOthers }
        val previous = tabs[key]
        if (previous != null) {
            tabs[key] = previous.copy(
                uncertain = previous.uncertain && uncertain, choiceKey = previous.choiceKey ?: choiceKey)
            continue
        }
        val page = page(key, lang, names)
        if (page is KgPage.NotFound || page is KgPage.Unavailable) continue
        tabs[key] = KgTab(key.toString(), page, uncertain, choiceKey)
    }
    return tabs.values.toList()
}
