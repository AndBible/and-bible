/*
 * Copyright (c) 2026 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.service.device.speak.audio

import org.crosswire.jsword.versification.BibleBook

/** One recorded chapter of an audio Bible. */
data class AudioChapter(val book: BibleBook, val chapter: Int) : Comparable<AudioChapter> {
    override fun compareTo(other: AudioChapter): Int =
        compareValuesBy(this, other, { it.book.ordinal }, { it.chapter })
}

/**
 * Recognises Bible Brain (Faith Comes By Hearing) chapter file names.
 *
 * Bible Brain numbers books per testament: `A01`..`A39` for the Old Testament and `B01`..`B27` for the
 * New Testament (Protestant order). Two layouts are used by its downloads:
 *  - `ENGESHO1DA_A01_GEN_001.mp3` (fileset, testament+book, USFM code, chapter)
 *  - `B01___01_Matthew_____ENGESHN1DA.mp3` (testament+book, chapter, padded name, fileset)
 *
 * Own recordings may also be named `01_GEN_001.mp3` (book order number, USFM book code, chapter). There the USFM
 * code alone picks the book; the number only keeps the files sorted, so any numbering of it is accepted.
 */
object AudioBibleFileNames {
    private val codeLayout = Regex("""(?:^|_)([AB])(\d{2})_[0-9A-Z]{3}_(\d{1,3})\.mp3$""", RegexOption.IGNORE_CASE)
    private val nameLayout = Regex("""^([AB])(\d{2})_+(\d{1,3})_.*\.mp3$""", RegexOption.IGNORE_CASE)
    private val usfmLayout = Regex("""^\d{1,3}_([0-9A-Z]{3})_(\d{1,3})\.mp3$""", RegexOption.IGNORE_CASE)

    private val oldTestament = BibleBook.entries.subList(BibleBook.GEN.ordinal, BibleBook.MAL.ordinal + 1)
    private val newTestament = BibleBook.entries.subList(BibleBook.MATT.ordinal, BibleBook.REV.ordinal + 1)

    /** USFM book codes in Protestant order, matching [oldTestament] followed by [newTestament]. */
    private val usfmCodes = (
        "GEN EXO LEV NUM DEU JOS JDG RUT 1SA 2SA 1KI 2KI 1CH 2CH EZR NEH EST JOB PSA PRO ECC SNG ISA JER LAM " +
            "EZK DAN HOS JOL AMO OBA JON MIC NAM HAB ZEP HAG ZEC MAL " +
            "MAT MRK LUK JHN ACT ROM 1CO 2CO GAL EPH PHP COL 1TH 2TH 1TI 2TI TIT PHM HEB JAS 1PE 2PE 1JN 2JN 3JN JUD REV"
        ).split(" ")

    /** The chapter a file holds, or null if the name is not a recognised chapter file. */
    fun parse(fileName: String): AudioChapter? {
        usfmLayout.find(fileName)?.let { match ->
            val (code, chapterNo) = match.destructured
            val book = (oldTestament + newTestament).getOrNull(usfmCodes.indexOf(code.uppercase())) ?: return null
            val chapter = chapterNo.toInt().takeIf { it > 0 } ?: return null
            return AudioChapter(book, chapter)
        }
        val match = codeLayout.find(fileName) ?: nameLayout.find(fileName) ?: return null
        val (testament, bookNo, chapterNo) = match.destructured
        val books = if (testament.equals("A", ignoreCase = true)) oldTestament else newTestament
        val book = books.getOrNull(bookNo.toInt() - 1) ?: return null
        val chapter = chapterNo.toInt().takeIf { it > 0 } ?: return null
        return AudioChapter(book, chapter)
    }
}

/**
 * When each verse starts in each chapter recording, from a `verse_timings.tsv` file made by
 * `scripts/audio-bible/align_verses.py`: one `OSIS-book<TAB>chapter<TAB>verse<TAB>start-ms` line per verse.
 */
class AudioVerseTimings(private val starts: Map<AudioChapter, List<Pair<Int, Long>>>) {
    val chapterCount: Int get() = starts.size

    /** The verse being read at [positionMs] of [chapter]'s recording; null before the first verse or without timings. */
    fun verseAt(chapter: AudioChapter, positionMs: Long): Int? =
        starts[chapter]?.lastOrNull { it.second <= positionMs }?.first

    /** Where [verse] starts in [chapter]'s recording, if known. */
    fun startOf(chapter: AudioChapter, verse: Int): Long? = starts[chapter]?.firstOrNull { it.first == verse }?.second

    companion object {
        val EMPTY = AudioVerseTimings(emptyMap())
        const val FILE_NAME = "verse_timings.tsv"

        fun parse(text: String): AudioVerseTimings {
            val starts = HashMap<AudioChapter, MutableList<Pair<Int, Long>>>()
            for (line in text.lineSequence()) {
                val parts = line.trim().split('\t')
                if (parts.size != 4) continue
                val book = BibleBook.fromExactOSIS(parts[0]) ?: continue
                val chapter = parts[1].toIntOrNull() ?: continue
                val verse = parts[2].toIntOrNull() ?: continue
                val startMs = parts[3].toLongOrNull() ?: continue
                starts.getOrPut(AudioChapter(book, chapter)) { mutableListOf() } += verse to startMs
            }
            return AudioVerseTimings(starts.mapValues { (_, verses) -> verses.sortedBy { it.second } })
        }
    }
}

/**
 * Maps chapters to the location (a platform URI or path) of their audio file, and gives the playing order.
 */
class AudioBibleIndex(private val locations: Map<AudioChapter, String>) {
    private val ordered: List<AudioChapter> = locations.keys.sorted()

    val size: Int get() = locations.size
    fun locationOf(chapter: AudioChapter): String? = locations[chapter]
    fun contains(chapter: AudioChapter): Boolean = chapter in locations

    /** The next recorded chapter in Bible order, crossing into the next book; null after the last one. */
    fun next(chapter: AudioChapter): AudioChapter? = ordered.firstOrNull { it > chapter }

    /** The previous recorded chapter in Bible order; null before the first one. */
    fun previous(chapter: AudioChapter): AudioChapter? = ordered.lastOrNull { it < chapter }

    /** One `OSIS-book<TAB>chapter<TAB>location` line per chapter, for caching a scan. */
    fun serialize(): String = ordered.joinToString("\n") { "${it.book.osis}\t${it.chapter}\t${locations[it]}" }

    companion object {
        /** Builds an index from `(fileName, location)` pairs, ignoring files that are not chapter recordings. */
        fun fromFiles(files: Iterable<Pair<String, String>>): AudioBibleIndex =
            AudioBibleIndex(files.mapNotNull { (name, location) -> AudioBibleFileNames.parse(name)?.let { it to location } }.toMap())

        fun deserialize(text: String): AudioBibleIndex = AudioBibleIndex(
            text.lineSequence().mapNotNull { line ->
                val parts = line.split('\t', limit = 3)
                if (parts.size != 3) return@mapNotNull null
                val book = BibleBook.fromExactOSIS(parts[0]) ?: return@mapNotNull null
                val chapter = parts[1].toIntOrNull() ?: return@mapNotNull null
                AudioChapter(book, chapter) to parts[2]
            }.toMap()
        )
    }
}
