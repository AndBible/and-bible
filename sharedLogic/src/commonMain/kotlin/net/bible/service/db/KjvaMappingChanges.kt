/*
 * Copyright (c) 2026-2027 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.service.db

import net.bible.android.common.toV11n
import net.bible.android.database.bookmarks.KJVA
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.Versification
import org.crosswire.jsword.versification.system.Versifications
import kotlin.math.max

/**
 * The verses whose KJVA verse changed when errors in kotlin-sword's mapping tables were corrected (#4471, #4449), with the
 * KJVA verse they had before.
 *
 * A Bible bookmark stores the KJVA ordinals of its first and last verse, computed when it was made, and is found by them.
 * Rows made before the correction, here or on a device that still has the old tables, therefore carry the former values:
 * [repairKjvaOrdinals] recomputes them, and the importers of such data recognise them with [formerKjvaRange].
 *
 * A later correction of a table adds its verses here, in the same release. `KjvaMappingChangesTest` fails when a verse changes
 * its KJVA verse without that, and derives the list from the corrections recorded in it.
 *
 * Correcting a verse a second time takes more than a new entry, because there is one former value per verse and old data then
 * holds either of two. The repair needs nothing: it recomputes whatever a listed verse has. But [formerKjvaOrdinal] and
 * [formerKjvaRange] must give all former values, and the CSV and iOS imports must accept any of them. Any later correction,
 * of a new verse too, also ends the CSV import's assumption that a row that names its versification has current ordinals:
 * files with that column then exist from before it.
 */
object KjvaMappingChanges {
    private const val HOSEA_12 = "Hos.12.2=Hos.1.1 Hos.12.3=Hos.1.2 Hos.12.4=Hos.1.3 Hos.12.5=Hos.1.4 Hos.12.6=Hos.1.5 " +
        "Hos.12.7=Hos.1.6 Hos.12.8=Hos.1.7 Hos.12.9=Hos.1.8 Hos.12.10=Hos.1.9 Hos.12.11=Hos.1.10 Hos.12.12=Hos.1.11 " +
        "Hos.12.13=Hos.2.0 Hos.12.14=Hos.2.1 Hos.12.15=Hos.2.2"
    private const val CORINTHIANS = "2Cor.13.13=2Cor.13.13"
    private const val GERMAN = "Ps.51.2=Ps.51.1 Ps.52.2=Ps.52.1 Ps.54.2=Ps.54.1 Ps.60.2=Ps.60.1 2Cor.13.12=2Cor.13.13"
    private const val HEBREW = "Neh.7.68=Neh.7.68"
    private const val SYNODAL = "Ps.12.6=Ps.12.6 2Cor.13.12=2Cor.13.13"

    /** Per versification: its verse = the KJVA verse it was mapped to. */
    internal val formerVerses: Map<String, String> = mapOf(
        "Catholic" to "$HOSEA_12 $CORINTHIANS",
        "Catholic2" to "$HOSEA_12 $CORINTHIANS",
        "Segond" to "Ps.22.1=Ps.21.1 Ps.22.2=Ps.21.1 Ps.54.2=Ps.54.2 Ps.68.2=Ps.68.2 Ps.69.2=Ps.69.2 Isa.64.1=Isa.64.1",
        "German" to GERMAN,
        "Luther" to GERMAN,
        "Leningrad" to HEBREW,
        "MT" to HEBREW,
        "Synodal" to SYNODAL,
        "SynodalProt" to SYNODAL,
        "Vulg" to "Ps.3.9=Ps.4.0 Ps.4.1=Ps.4.1 Ps.4.2=Ps.4.2 Ps.4.3=Ps.4.3 Ps.4.4=Ps.4.4 Ps.4.5=Ps.4.5 Ps.4.6=Ps.4.6 " +
            "Ps.4.7=Ps.4.7 Ps.4.8=Ps.4.8 Ps.98.1=Ps.98.1 Ps.98.2=Ps.98.2 Ps.98.3=Ps.98.3 Ps.98.4=Ps.98.4 Ps.98.5=Ps.98.5 " +
            "Ps.98.6=Ps.98.6 Ps.98.7=Ps.98.7 Ps.98.8=Ps.98.8 Ps.98.9=Ps.98.9 $CORINTHIANS",
    )

    /** The names of the versifications that have changed verses. */
    val versifications: Set<String> get() = formerVerses.keys

    /** Per versification: ordinal = former KJVA ordinal. Each is built on first use: most users have none of these Bibles. */
    private val formerOrdinals: Map<String, Lazy<Map<Int, Int>>> = formerVerses.mapValues { (name, verses) ->
        lazy {
            val v11n = Versifications.instance().getVersification(name)!!
            verses.split(' ').associate { entry ->
                val (verse, former) = entry.split('=')
                verse(v11n, verse).ordinal to verse(KJVA, former).ordinal
            }
        }
    }

    private fun verse(v11n: Versification, osisId: String): Verse {
        val (book, chapter, verse) = osisId.split('.')
        return Verse(v11n, BibleBook.fromOSIS(book), chapter.toInt(), verse.toInt())
    }

    /** The ordinals of the changed verses in [versification], ascending; empty when it has none. */
    fun changedOrdinals(versification: String): List<Int> = formerOrdinals[versification]?.value?.keys?.sorted().orEmpty()

    /** The KJVA ordinal that [verse] was mapped to before the correction, or null when its mapping did not change. */
    fun formerKjvaOrdinal(verse: Verse): Int? = formerOrdinals[verse.versification.name]?.value?.get(verse.ordinal)

    /**
     * What `range.toV11n(KJVA)` gave before the correction, or null when neither end of [range] is a changed verse. Like
     * that function, it takes verse 0 of a chapter as verse 1 and orders the ends by their KJVA places.
     */
    fun formerKjvaRange(range: VerseRange): VerseRange? {
        if (range.versification.name !in formerVerses) return null
        fun numbered(verse: Verse) = Verse(verse.versification, verse.book, max(verse.chapter, 1), max(verse.verse, 1))
        val start = numbered(range.start)
        val end = numbered(range.end)
        val formerStart = formerKjvaOrdinal(start)
        val formerEnd = formerKjvaOrdinal(end)
        if (formerStart == null && formerEnd == null) return null
        return VerseRange(
            KJVA,
            formerStart?.let { Verse(KJVA, it) } ?: start.toV11n(KJVA),
            formerEnd?.let { Verse(KJVA, it) } ?: end.toV11n(KJVA),
        )
    }
}
