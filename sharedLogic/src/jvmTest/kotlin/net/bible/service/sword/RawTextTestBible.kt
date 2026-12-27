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

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import okio.Path.Companion.toOkioPath
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBookPath
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.system.Versifications

/** An installed on-disk RawText Bible whose John 1 holds [verses] (OSIS, from verse 1); [close] uninstalls and deletes it. */
class RawTextTestBible(private val initials: String, private val verses: List<String>) : AutoCloseable {
    private val dir = Files.createTempDirectory("raw-text-bible").toFile()
    private val savedPath = SwordBookPath.getAugmentPath()

    val book: Book

    init {
        write()
        SwordBookPath.setAugmentPath(arrayOf(dir.toOkioPath()))
        book = checkNotNull(Books.installed().getBook(initials))
    }

    override fun close() {
        Books.installed().removeBook(book)
        SwordBookPath.setAugmentPath(savedPath)
        dir.deleteRecursively()
    }

    /** `nt` holds the verses, `nt.vss` one (offset, size) pair per NT ordinal. */
    private fun write() {
        File(dir, "mods.d").mkdirs()
        File(dir, "mods.d/${initials.lowercase()}.conf").writeText(
            "[$initials]\nDataPath=./modules/texts/rawtext/$initials/\nModDrv=RawText\nDescription=Test Bible\nSourceType=OSIS\n" +
                "Lang=en\nVersification=KJV\nEncoding=UTF-8\nGlobalOptionFilter=OSISStrongs\nFeature=StrongsNumbers\n",
        )
        val data = File(dir, "modules/texts/rawtext/$initials").apply { mkdirs() }
        val v11n = Versifications.instance().getVersification("KJV")!!
        val text = ByteArrayOutputStream()
        val entries = verses.withIndex().associate { (i, verse) ->
            val bytes = verse.toByteArray()
            val entry = text.size() to bytes.size
            text.write(bytes)
            v11n.getTestamentOrdinal(v11n.getOrdinal(Verse(v11n, BibleBook.JOHN, 1, i + 1))) to entry
        }
        val vss = ByteBuffer.allocate(6 * (v11n.getTestamentOrdinal(v11n.maximumOrdinal()) + 1)).order(ByteOrder.LITTLE_ENDIAN)
        while (vss.hasRemaining()) {
            val (offset, size) = entries[vss.position() / 6] ?: (0 to 0)
            vss.putInt(offset).putShort(size.toShort())
        }
        File(data, "nt").writeBytes(text.toByteArray())
        File(data, "nt.vss").writeBytes(vss.array())
        File(data, "ot").writeBytes(ByteArray(0))
        File(data, "ot.vss").writeBytes(ByteArray(6))
    }
}
