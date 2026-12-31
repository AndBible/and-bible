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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The expected lookups of the shared fixture, which the dataset tool's reference reader gives too. */
class KnowledgeGraphOracleTest {
    private val directory = File("src/commonTest/resources/knowledge-graph")
    private val expected = Json.parseToJsonElement(File(directory, "expected-lookups.json").readText()).jsonObject
    private val graph = KnowledgeGraphService {
        listOf(KnowledgeGraphAddon("BibleKnowledgeGraph", File(directory, "knowledge-graph.sqlite3").path))
    }.also { it.refresh() }

    private fun entries(section: String): List<JsonObject> = (expected.getValue(section) as JsonArray).map { it.jsonObject }

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.texts(name: String) = getValue(name).jsonArray.map { it.jsonPrimitive.content }

    /** The code of an OSIS id such as "Gen.1.4", by the arithmetic of the format. */
    private fun code(osisId: String): Int {
        val (book, chapter, verse) = osisId.split('.')
        return (KgVerseCodes.BOOKS.indexOf(book) + 1) * 1_000_000 + chapter.toInt() * 1_000 + verse.toInt()
    }

    @Test fun theFixtureIsAvailableWithoutWhatTheFormatDoesNotDefine() {
        assertEquals(
            KgAvailability.Available(
                setOf("being", "event", "group", "person", "place", "theme", "thing"),
                setOf("locations", "routes", "times", "references"), "1.0",
            ),
            graph.availability.value,
        )
    }

    @Test fun everyWord() {
        val entries = entries("word")
        assertTrue(entries.isNotEmpty())
        val failures = entries.mapNotNull { entry ->
            val wanted = KgWordResult(
                KgWordResult.Kind.valueOf(entry.text("kind").uppercase()), entry.texts("entities"), entry.texts("candidates"))
            val found = graph.lookupWord(listOf(code(entry.text("verse"))), entry.text("strong"),
                entry.getValue("occurrence").jsonPrimitive.intOrNull)
            if (found == wanted) null else "${entry.text("why")}\n  $entry\n  found $found"
        }
        assertTrue(failures.isEmpty(), "${failures.size} of ${entries.size}:\n" + failures.joinToString("\n"))
    }
}
