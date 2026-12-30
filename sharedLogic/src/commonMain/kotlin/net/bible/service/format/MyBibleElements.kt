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
package net.bible.service.format

/**
 * Whether [name] is one of MyBible's own elements whose text is not verse text: a footnote marker (`<f>`), a morphology
 * code (`<m>`), a note (`<n>`) or a Strong's number (`<S>`). MyBible verses reach the app with these elements in place
 * of OSIS ones. The page does not show their text, or shows it outside the text that selection offsets count
 * (`myBibleComponents` in OsisSegment.vue; case does not matter there either).
 */
internal fun isMyBibleNonTextElement(name: String): Boolean = name.lowercase() in nonTextElements

private val nonTextElements = setOf("f", "m", "n", "s")
