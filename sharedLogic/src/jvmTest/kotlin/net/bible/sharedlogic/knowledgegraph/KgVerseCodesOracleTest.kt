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

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The `codes` section of the shared fixture's expected lookups. */
class KgVerseCodesOracleTest {
    private val codes: List<Pair<String, Int>> = Json
        .parseToJsonElement(File("src/commonTest/resources/knowledge-graph/expected-lookups.json").readText())
        .jsonObject.getValue("codes").jsonArray
        .map { it.jsonObject }
        .map { it.getValue("verse").jsonPrimitive.content to it.getValue("code").jsonPrimitive.int }

    @Test
    fun booksAreThoseOfTheContract() {
        assertEquals(81, KgVerseCodes.BOOKS.size)
        val byNumber = codes.associate { (verse, code) -> code / 1_000_000 to verse.substringBefore('.') }
        assertEquals(byNumber.keys.sorted(), (1..81).toList())
        assertEquals((1..81).map { byNumber.getValue(it) }, KgVerseCodes.BOOKS)
    }

    @Test
    fun osisIdMatchesEveryCode() {
        for ((verse, code) in codes) assertEquals(verse, KgVerseCodes.osisId(code), verse)
    }

    @Test
    fun conversionMatchesEveryCodeOfKjva() {
        for ((osisId, code) in codes) {
            val verse = KgVerseCodes.decode(code)
            if (osisId.startsWith("EpJer.")) {
                assertNull(verse, osisId)
            } else {
                assertEquals(osisId, verse?.getOsisID(), osisId)
                assertEquals(listOf(code), KgVerseCodes.encode(verse!!), osisId)
            }
        }
    }
}
