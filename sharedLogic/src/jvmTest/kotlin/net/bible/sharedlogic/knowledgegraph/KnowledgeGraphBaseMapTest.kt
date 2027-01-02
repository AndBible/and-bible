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

import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import okio.FileMetadata
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Source
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [KnowledgeGraph.baseMap] with files that are there, missing or unusable; the graph itself works in every case. */
class KnowledgeGraphBaseMapTest {
    private val fixtures = File("src/commonTest/resources/knowledge-graph")
    private val directory = Files.createTempDirectory("kg-basemap").toFile()

    @AfterTest
    fun tearDown() {
        directory.deleteRecursively()
    }

    private fun graph(baseMap: File?): KnowledgeGraphService {
        val database = File(fixtures, "knowledge-graph.sqlite3").path
        return KnowledgeGraphService { listOf(KnowledgeGraphAddon("Graph", database, baseMap?.path)) }.apply { refresh() }
    }

    private fun file(name: String, bytes: ByteArray) = File(directory, name).apply { writeBytes(bytes) }

    private fun assertNoMapButAGraph(baseMap: File?) {
        val service = graph(baseMap)
        assertNull(service.baseMap())
        assertTrue(service.availability.value is KgAvailability.Available)
        assertTrue(service.search("", emptySet(), "en", 1).isNotEmpty())
    }

    @Test fun theTextOfTheFileIsReturned() {
        val map = File(fixtures, "basemap.geojson")
        assertEquals(map.readText(), graph(map).baseMap())
    }

    @Test fun theFileIsReadAtEveryCall() {
        val map = file("map.geojson", "one".encodeToByteArray())
        val service = graph(map)
        assertEquals("one", service.baseMap())
        map.writeText("two")
        assertEquals("two", service.baseMap())
        map.delete()
        assertNull(service.baseMap())
    }

    @Test fun thereIsNoMapWithoutAGraph() {
        assertNull(KnowledgeGraphService { emptyList() }.apply { refresh() }.baseMap())
    }

    @Test fun anAddonWithoutAMapHasNone() = assertNoMapButAGraph(null)

    @Test fun aMissingFileGivesNothing() = assertNoMapButAGraph(File(directory, "gone.geojson"))

    @Test fun aDirectoryGivesNothing() = assertNoMapButAGraph(directory)

    @Test fun aSymbolicLinkGivesNothing() {
        val link = File(directory, "link.geojson")
        Files.createSymbolicLink(link.toPath(), file("target.geojson", "{}".encodeToByteArray()).absoluteFile.toPath())
        assertNoMapButAGraph(link)
    }

    @Test fun aFileThatCannotBeReadGivesNothing() {
        val map = file("locked.geojson", "{}".encodeToByteArray())
        val unreadable = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun source(file: Path): Source = throw IOException("no permission")
        }
        assertEquals("{}", readKgBaseMap(map.path))
        assertNull(readKgBaseMap(map.path, unreadable))
    }

    /** Only what refresh reports leads to an event. */
    @Test fun anotherMapForTheSameDatabaseIsAChange() {
        val database = File(fixtures, "knowledge-graph.sqlite3").path
        var map = file("one.geojson", "one".encodeToByteArray())
        val service = KnowledgeGraphService { listOf(KnowledgeGraphAddon("Graph", database, map.path)) }
        assertTrue(service.refresh())
        assertFalse(service.refresh())
        map = file("two.geojson", "two".encodeToByteArray())
        assertTrue(service.refresh())
        assertEquals("two", service.baseMap())
    }

    @Test fun aFileOfTheLargestSizeIsReadAndALargerOneIsNot() {
        assertEquals("a".repeat(1_000_000), graph(file("full.geojson", ByteArray(1_000_000) { 'a'.code.toByte() })).baseMap())
        assertNoMapButAGraph(file("over.geojson", ByteArray(1_000_001) { 'a'.code.toByte() }))
    }

    @Test fun aFileThatGrowsAfterTheLookAtItsSizeIsNotRead() {
        val map = file("grown.geojson", ByteArray(1_000_001) { 'a'.code.toByte() })
        val staleSize = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun metadataOrNull(path: Path): FileMetadata? = super.metadataOrNull(path)?.copy(size = 10)
        }
        assertNull(readKgBaseMap(map.path, staleSize))
    }

    @Test fun invalidUtf8DoesNotThrow() {
        val text = graph(file("bad.geojson", byteArrayOf('a'.code.toByte(), 0xC3.toByte(), 'b'.code.toByte()))).baseMap()
        assertEquals("a\uFFFDb", text)
    }
}
