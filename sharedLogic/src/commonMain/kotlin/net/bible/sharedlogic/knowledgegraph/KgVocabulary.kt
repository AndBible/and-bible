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

/** The words of a module's format that this app knows. Rows with others are skipped. */
internal object KgVocabulary {
    val TYPES = setOf("person", "group", "place", "being", "event", "theme", "thing")
    val FEATURES = setOf("locations", "routes", "times", "references")

    /** Kinds of a mention whose word names the entity. */
    val NAMING_KINDS = setOf("name", "alias", "title")

    /** Kinds of a mention whose word refers to the entity without naming it. */
    val REFERRING_KINDS = setOf("pronoun", "subject")

    /** Kinds of a passage, the strongest first. */
    val PASSAGE_KINDS = listOf("primary", "secondary", "reference")
}
