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

private const val ENTITY = "entity"
private const val VERSE = "verse"
private const val NO_VERSES = "no-verses"
private const val CHOICE = "choice"
private const val WORD = "word"
private const val START = "start"
private const val TREE = "tree"
private const val MAP = "map"
private const val TIMELINE = "timeline"
private const val ALL = "all"

/** What a map or a timeline is about. [toString] gives its part of the string of a [KgKey]. */
sealed interface KgScope {
    /** The whole graph. */
    data object All : KgScope {
        override fun toString() = ALL
    }

    /** As [KgKey.Entity]. */
    data class Entity(val key: String) : KgScope {
        override fun toString() = "$ENTITY/$key"
    }

    /** As [KgKey.Verses]. */
    data class Verses(val first: Int, val last: Int) : KgScope {
        override fun toString() = "$VERSE/$first-$last"
    }
}

/**
 * What a knowledge graph page shows. [toString] gives the string that is stored in windows and history, [parse] reads it
 * back.
 */
sealed interface KgKey {
    /** The key of the entity that the page is about; null when it is about something else. */
    val entityKey: String?
        get() = when (this) {
            is Entity -> key
            is Tree -> entity
            is Map -> (scope as? KgScope.Entity)?.key
            is Timeline -> (scope as? KgScope.Entity)?.key
            else -> null
        }

    /** One entity, by its stable key, such as "person:abraham". */
    data class Entity(val key: String) : KgKey {
        override fun toString() = "$ENTITY/$key"
    }

    /** A verse or a range of verses, as [KgVerseCodes] numbers. */
    data class Verses(val first: Int, val last: Int) : KgKey {
        override fun toString() = "$VERSE/$first-$last"
    }

    /** A selection in a Bible of which no verse has a counterpart in KJVA, such as a psalm title. Its page says so. */
    data object NoVerses : KgKey {
        override fun toString() = NO_VERSES
    }

    /** The entities to choose from for a word with a Strong's number in a verse. */
    data class Choice(val verse: Int, val strong: String) : KgKey {
        override fun toString() = "$CHOICE/$verse/$strong"
    }

    /** What is linked to a Strong's number itself. */
    data class Word(val strong: String) : KgKey {
        override fun toString() = "$WORD/$strong"
    }

    data object Start : KgKey {
        override fun toString() = START
    }

    /** The family tree around an entity, by its stable key. */
    data class Tree(val entity: String) : KgKey {
        override fun toString() = "$TREE/$entity"
    }

    /** The places of [scope]. There is no map of [KgScope.All]. */
    data class Map(val scope: KgScope) : KgKey {
        override fun toString() = "$MAP/$scope"
    }

    /**
     * The events of [scope] in the order of time, opened at the entity with the key [at]. There is no timeline of
     * [KgScope.Verses].
     *
     * In the string [at] comes after the first `@`, so an `@` in the key of the scope's entity is written `%40` there, and
     * a `%` is written `%25`.
     */
    data class Timeline(val scope: KgScope, val at: String? = null) : KgKey {
        override fun toString() = "$TIMELINE/" + scope.toString().replace("%", "%25").replace("@", "%40") + at?.let { "@$it" }.orEmpty()
    }

    companion object {
        /** The key that [text] stands for; null when it is malformed. Strong's numbers come out normalised. */
        fun parse(text: String): KgKey? {
            val parts = text.split('/')
            val arguments = parts.drop(1)
            return when (parts.first()) {
                // The file is anyone's, and its keys can have a slash.
                ENTITY -> rest(text)?.let { Entity(it) }
                VERSE -> arguments.singleOrNull()?.let { parseVerses(it) }
                NO_VERSES -> NoVerses.takeIf { arguments.isEmpty() }
                CHOICE -> if (arguments.size == 2) parseChoice(arguments[0], arguments[1]) else null
                WORD -> arguments.singleOrNull()?.let { KgStrongs.normalise(it) }?.let { Word(it) }
                START -> Start.takeIf { arguments.isEmpty() }
                TREE -> rest(text)?.let { Tree(it) }
                MAP -> rest(text)?.let { parseScope(it) }?.takeIf { it != KgScope.All }?.let { Map(it) }
                TIMELINE -> rest(text)?.let { parseTimeline(it) }
                else -> null
            }
        }

        /** What follows the first slash, when there is anything. */
        private fun rest(text: String): String? = text.substringAfter('/', "").takeIf { it.isNotBlank() }

        private fun parseScope(text: String): KgScope? = when (text.substringBefore('/')) {
            ALL -> KgScope.All.takeIf { text == ALL }
            ENTITY -> rest(text)?.let { KgScope.Entity(it) }
            VERSE -> rest(text)?.let { parseVerses(it) }?.let { KgScope.Verses(it.first, it.last) }
            else -> null
        }

        private fun parseTimeline(text: String): Timeline? {
            val scope = parseScope(text.substringBefore('@').replace("%40", "@").replace("%25", "%")) ?: return null
            if (scope is KgScope.Verses) return null
            val at = if ('@' in text) text.substringAfter('@').ifBlank { return null } else null
            return Timeline(scope, at)
        }

        private fun parseVerses(range: String): Verses? {
            val codes = range.split('-')
            if (codes.size != 2) return null
            val first = parseCode(codes[0]) ?: return null
            val last = parseCode(codes[1]) ?: return null
            return if (first <= last) Verses(first, last) else null
        }

        private fun parseChoice(verse: String, strong: String): Choice? {
            val code = parseCode(verse) ?: return null
            return Choice(code, KgStrongs.normalise(strong) ?: return null)
        }

        private fun parseCode(text: String): Int? =
            text.takeIf { digits -> digits.all { it in '0'..'9' } }
                ?.toIntOrNull()
                ?.takeIf { KgVerseCodes.osisId(it) != null }
    }
}
