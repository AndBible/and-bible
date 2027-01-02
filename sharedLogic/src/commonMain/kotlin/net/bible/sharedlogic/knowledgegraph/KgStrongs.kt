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

/** Strong's numbers in the form of a knowledge graph module: `H` or `G` and the number. */
object KgStrongs {
    // As the dataset tool (kgtool/strongs.py), and also the forms of the app's lemmas and links.
    private val number = Regex("""(?:[Ss]trong:)?([HGhg])0*([1-9][0-9]*)(?:![A-Za-z]*|[A-Za-z])?""")

    /**
     * [raw] without leading zeros and suffix, with an upper-case letter; null when it is no Strong's number.
     *
     * Accepted: `H430`; padded, `H0430`; with a letter suffix, `H430b`; augmented as in OSIS lemmas, `H430!a` or `H430!`;
     * lower case, `h430`; with the lemma prefix, `strong:H430` or `Strong:H430`.
     */
    fun normalise(raw: String): String? =
        number.matchEntire(raw)?.let { it.groupValues[1].uppercase() + it.groupValues[2] }
}
