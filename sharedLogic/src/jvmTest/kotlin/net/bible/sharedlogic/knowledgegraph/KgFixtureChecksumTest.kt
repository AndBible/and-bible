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

import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The fixture is a copy of the one the dataset tool is tested with; it must not drift from its own checksums. */
class KgFixtureChecksumTest {
    private val directory = File("src/commonTest/resources/knowledge-graph")

    private fun sha256(file: File) =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    @Test
    fun copiesMatchTheChecksumList() {
        val listed = File(directory, "SHA256SUMS").readLines().filter { it.isNotBlank() }
            .associate { it.substringAfter("  ") to it.substringBefore("  ") }
        val notCopied = setOf("README.md", "SHA256SUMS", ".gitattributes")
        val actual = directory.listFiles()!!.filter { it.name !in notCopied }
            .associate { it.name to sha256(it) }
        assertEquals(listed, actual)
    }
}
