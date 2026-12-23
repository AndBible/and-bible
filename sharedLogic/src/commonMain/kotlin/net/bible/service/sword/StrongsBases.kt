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
package net.bible.service.sword

import fi.sykero.kdom.Element
import net.bible.service.common.XmlQueries

private val baseDetails = setOf("strong.base", "strong.unsure", "strong.alt")

/** One `type:value` part of a lemma or morph attribute; [end] is the index after the value without trailing spaces. */
private class AttributePart(val type: String, val value: String, val end: Int)

/**
 * The parts in document order, split as BibleView splits them (`strongs-lemma.ts`): from the end, because a value may
 * contain spaces. What is left when no more parts can be split off is ignored.
 */
private fun attributeParts(attribute: String): List<AttributePart> {
    val parts = mutableListOf<AttributePart>()
    var end = attribute.length
    while (end > 0) {
        val colon = attribute.lastIndexOf(':', end - 1)
        if (colon <= 0 || colon == end - 1) break
        val start = attribute.lastIndexOfAny(charArrayOf(' ', ':'), colon - 1) + 1
        if (start == colon) break
        val value = attribute.substring(colon + 1, end)
        parts += AttributePart(attribute.substring(start, colon).lowercase(), value.trim(), colon + 1 + value.trimEnd().length)
        end = start
    }
    return parts.asReversed()
}

/**
 * [lemma] with `strong.base:` added to each Greek `strong:` number that has none and whose dictionary form is known,
 * after the number and its other details. The Robinson codes of [morph] belong to the numbers by position when there
 * are equally many; otherwise they are not used, and a number with several possible bases gets none.
 */
internal fun lemmaWithBases(lemma: String, morph: String?, forms: StrongsForms): String {
    val parts = attributeParts(lemma)
    val numbers = parts.indices.filter { parts[it].type == "strong" }
    val codes = attributeParts(morph.orEmpty()).filter { it.type == "robinson" }.map { it.value }
    val result = StringBuilder(lemma)
    for (n in numbers.indices.reversed()) { // from the end, so that the earlier indexes stay valid
        val number = parts[numbers[n]]
        val following = parts.subList(numbers[n] + 1, numbers.getOrElse(n + 1) { parts.size })
        if (following.any { it.type == "strong.base" }) continue
        val base = forms.base(number.value, if (codes.size == numbers.size) codes[n] else null) ?: continue
        val last = following.takeWhile { it.type in baseDetails }.lastOrNull() ?: number
        result.insert(last.end, " strong.base:$base")
    }
    return result.toString()
}

/** Adds the missing `strong.base:` to the lemma of every `<w>` of [fragment]; nothing else changes. */
internal fun addStrongsBases(fragment: Element, forms: StrongsForms) {
    for (word in XmlQueries.words(fragment)) {
        val lemma = word.getAttributeValue("lemma") ?: continue
        val withBases = lemmaWithBases(lemma, word.getAttributeValue("morph"), forms)
        if (withBases != lemma) word.setAttribute("lemma", withBases)
    }
}
