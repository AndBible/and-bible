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

import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.settings.StrongsNumbering
import net.bible.sharedcore.settings.strongsGreekNumbering
import org.crosswire.jsword.book.study.StrongsGreekForms

/**
 * The Greek form table: which Strong's numbers of inflected forms (G2258 "was") belong to which dictionary form
 * (G1510 "be"). [tsv] has one row per form and base, without a header: form number, base number, and the Robinson
 * codes for which that base holds, separated by spaces. A row whose base is the form itself says that the number is
 * a dictionary form of its own, too (G1492 is both "know" and "saw", the latter a form of G3708).
 *
 * Several forms can share a base and a code (the short and the long pronoun forms), so a base and a code do not
 * identify a form.
 *
 * Numbers are accepted in any case and with leading zeros (`g02258`) and returned as `G2258`.
 */
class StrongsForms(tsv: String) {
    private class Row(val form: String, val base: String, val codes: Set<String>)

    private val rows: List<Row> = tsv.lines().filter { it.isNotBlank() }.map { line ->
        val columns = line.split('\t')
        require(columns.size == 3 && columns.take(2).all { greekNumber.matches(it) }) { "Bad line in the Greek form table: '$line'" }
        Row(columns[0], columns[1], columns[2].split(' ').filterTo(LinkedHashSet()) { it.isNotEmpty() })
    }
    private val byForm = rows.groupBy { it.form }
    private val byBase = rows.groupBy { it.base }

    /**
     * The dictionary form of [number], or null when there is no other number to show: the number is a dictionary form
     * itself, or it has several and [robinson] (the word's Robinson code, compared exactly) does not decide.
     */
    fun base(number: String, robinson: String?): String? {
        val form = normalize(number)
        val candidates = byForm[form] ?: return null
        val row = candidates.singleOrNull() ?: candidates.firstOrNull { robinson != null && robinson in it.codes }
        return row?.base?.takeIf { it != form }
    }

    /**
     * Every number that can stand for the same word as [number]: itself (always first), its dictionary forms, and the
     * other forms of those. For a number that is a dictionary form of its own (G1492) the forms of its other
     * dictionary form are left out: they belong to that other word only.
     */
    fun family(number: String): Set<String> {
        val start = normalize(number)
        val bases = byForm[start]?.map { it.base } ?: listOf(start)
        val family = linkedSetOf(start)
        family += bases
        for (base in bases) {
            if (base == start || start !in bases) byBase[base]?.mapTo(family) { it.form }
        }
        return family
    }

    companion object {
        private val greekNumber = Regex("G[1-9][0-9]*")
        private val anyNumber = Regex("([GHgh])0*([1-9][0-9]*)")

        /** The table embedded in the app, parsed on first use. */
        val shared: StrongsForms by lazy { StrongsForms(StrongsGreekForms.tsv()) }

        /** `g02258` as `G2258`; anything that is not a plain Strong's number unchanged. */
        private fun normalize(number: String): String =
            anyNumber.matchEntire(number)?.let { it.groupValues[1].uppercase() + it.groupValues[2] } ?: number
    }
}

private val plainTerm = Regex("""([+\-!]*)strong:([gG][0-9]+)""")
private val quotedTerm = Regex("""([+\-!]*)(?:strong:"\s*([gG][0-9]+)\s*"|"\s*strong:([gG][0-9]+)\s*")""")
private val strongsGroup = Regex("""\(strong:(g[0-9]+)(?: strong:g[0-9]+)+\)""")

/**
 * [query] (Lucene syntax, already decorated for its search type) with every single Greek Strong's term replaced by the
 * group of its [StrongsForms.family]: `+strong:g2258` becomes `+(strong:g2258 strong:g1510)`, so `+` requires any
 * number of the family and `-` excludes all of them. Terms side by side in a group mean OR.
 *
 * A quoted single term ("exact phrase" of one number) becomes the group as well. Everything else is copied as it is:
 * phrases of several words, wildcard, fuzzy and boosted terms, Hebrew numbers, numbers without a family, and `[...]`
 * and `{...}` groups. A group made here is recognized, so expanding twice changes nothing.
 */
fun expandStrongs(query: String, forms: StrongsForms): String {
    val out = StringBuilder()
    var i = 0
    while (i < query.length) {
        val end = tokenEnd(query, i, forms)
        val token = query.substring(i, end)
        val complete = end == query.length || query[end].isWhitespace() || query[end] == ')'
        out.append(if (complete) expandToken(token, forms) else token)
        i = end
    }
    return out.toString()
}

/** [query] as the Greek numbering setting asks it to be searched: unchanged, or with whole families ([expandStrongs]). */
internal fun AppSettings.withStrongsFamilies(query: String): String =
    if (strongsGreekNumbering() == StrongsNumbering.AS_IN_BIBLE) query else expandStrongs(query, StrongsForms.shared)

private fun expandToken(token: String, forms: StrongsForms): String {
    val match = plainTerm.matchEntire(token) ?: quotedTerm.matchEntire(token) ?: return token
    val number = match.groupValues.drop(2).first { it.isNotEmpty() }
    val group = familyGroup(number, forms) ?: return token
    return match.groupValues[1] + group
}

/** The OR group of the family of [number], or null when the number has no other numbers. */
private fun familyGroup(number: String, forms: StrongsForms): String? =
    forms.family(number).takeIf { it.size > 1 }?.joinToString(" ", "(", ")") { "strong:" + it.lowercase() }

/** Where the token that starts at [start] ends: a separator, a bracket group, a quoted text, or a term with its modifiers. */
private fun tokenEnd(query: String, start: Int, forms: StrongsForms): Int {
    fun closing(from: Int, close: Char): Int {
        var i = from
        while (i < query.length && query[i] != close) i += if (close == '"' && query[i] == '\\') 2 else 1
        return minOf(i + 1, query.length)
    }
    when (query[start]) {
        '"' -> return closing(start + 1, '"')
        '[' -> return closing(start + 1, ']')
        '{' -> return closing(start + 1, '}')
        '(' -> {
            val group = strongsGroup.matchAt(query, start)
            val isExpansion = group != null && familyGroup(group.groupValues[1], forms) == group.value
            return if (isExpansion) start + group.value.length else start + 1
        }
        ')' -> return start + 1
    }
    if (query[start].isWhitespace()) return start + 1
    var i = start
    while (i < query.length && !query[i].isWhitespace() && query[i] !in "()[]{}\"") i += if (query[i] == '\\') 2 else 1
    i = i.coerceIn(start + 1, query.length) // at least one character: a stray `]` or `}` is a token of its own
    // `strong:"g2258"`: the quoted text belongs to the field before it.
    return if (i < query.length && query[i] == '"' && query[i - 1] == ':') closing(i + 1, '"') else i
}
