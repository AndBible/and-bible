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
    /** The normalised Strong's number that led to [page]. */
    val strong: String,
    /** Whether the word means what [page] shows is open to doubt. */
    val uncertain: Boolean,
    /** As [KgWordResult.isReferring]. */
    val referring: Boolean,
    /** The key of the page with all that the word can mean here, when [page] is only one of them. */
    val choiceKey: String?,
    /** As [referring], for the page of [choiceKey]. */
    val choiceReferring: Boolean,
)

/**
 * A Strong's number of a tapped word. [occurrence] is as in [KnowledgeGraph.lookupWord]; [isUnsure]: the Bible text marks the
 * number as uncertain.
 */
data class KgTappedNumber(val strong: String, val occurrence: Int? = null, val isUnsure: Boolean = false)

/** The [numbers] of a tapped word that the graph has something for, null when there are none. */
fun KnowledgeGraph.wordTap(verseCodes: List<Int>, numbers: List<KgTappedNumber>): KgWordTap? {
    val verse = verseCodes.singleOrNull() ?: return null
    val words = numbers.mapNotNull { (strong, occurrence, isUnsure) ->
        if (lookupWord(verseCodes, strong, occurrence).kind == KgWordResult.Kind.NONE) return@mapNotNull null
        KgStrongs.normalise(strong)?.let { KgWordTap.Word(verse, it, occurrence, isUnsure) }
    }
    return if (words.isEmpty()) null else KgWordTap(words)
}

/**
 * The tabs of [tap], one for each page: what the word names, then what it only refers to, then themes, and in each group
 * in the order of the words. The words are looked up again: the graph can have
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
        val uncertain = word.isUnsure || (isEntity && result.isUncertain)
        val choiceKey = choice.toString().takeIf { isEntity && result.hasOthers }
        val previous = tabs[key]
        val page = previous?.page ?: page(key, lang, names)
        if (page is KgPage.NotFound || page is KgPage.Unavailable) continue
        val tab = KgTab(key.toString(), page, word.strong, uncertain, referring = result.isReferring, choiceKey,
            choiceReferring = choiceKey != null && result.isReferring)
        tabs[key] = previous?.mergedWith(tab) ?: tab
    }
    return tabs.values.sortedBy { if (it.page is KgPage.Word) 2 else if (it.referring) 1 else 0 }
}

/** One tab for two numbers of a word that lead to the same page: the one that names it or is certain decides. */
private fun KgTab.mergedWith(other: KgTab): KgTab {
    val choice = listOf(this, other).filter { it.choiceKey != null }.minByOrNull { if (it.choiceReferring) 1 else 0 }
    return copy(
        strong = if (referring) other.strong else strong,
        uncertain = uncertain && other.uncertain, referring = referring && other.referring,
        choiceKey = choice?.choiceKey, choiceReferring = choice?.choiceReferring ?: false,
    )
}
