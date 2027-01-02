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
import org.crosswire.jsword.passage.VerseRangeFactory
import org.crosswire.jsword.versification.FileVersificationMapping
import org.crosswire.jsword.versification.QualifiedKey
import org.crosswire.jsword.versification.Versification
import org.crosswire.jsword.versification.VersificationToKJVMapper
import org.crosswire.jsword.versification.system.Versifications
import java.util.zip.CRC32
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [KjvaMappingChanges] is exactly what the corrections of the mapping tables (#4471, #4449) changed.
 *
 * Two tests hold that together. [theListIsWhatTheCorrectionsOfTheTablesChanged] derives the list from the [corrections]
 * written here, but it builds the former table from the current one, so a change of any other rule is on both sides and
 * invisible to it. [noVerseChangesItsKjvaPlaceUnnoticed] sees such a change: it compares every verse with a frozen checksum.
 */
class KjvaMappingChangesTest {
    /** One correction of a table: the rules that were there, and the current ones in their place. */
    private class Correction(val former: List<String>, val current: List<String>)

    private fun twoVerseTitle(psalm: Int) = Correction(
        listOf("Ps.$psalm.1=Ps.$psalm.0", "Ps.$psalm.2=Ps.$psalm.1!a", "Ps.$psalm.3=Ps.$psalm.1!b"),
        listOf("Ps.$psalm.1=Ps.$psalm.0!a", "Ps.$psalm.2=Ps.$psalm.0!b", "Ps.$psalm.3=Ps.$psalm.1"),
    )
    private fun change(former: String, current: String) = Correction(listOf(former), listOf(current))

    private val corinthians = Correction(emptyList(), listOf("2Cor.13.12=2Cor.13.12-2Cor.13.13", "2Cor.13.13=2Cor.13.14"))
    private val catholic = listOf(change("Hos.12.2-Hos.12.15=Hos.1.1-Hos.1.14", "Hos.12.2-Hos.12.15=Hos.12.1-Hos.12.14"), corinthians)
    private val german = listOf(51, 52, 54, 60).map(::twoVerseTitle) + listOf(
        Correction(listOf("1Sam.21.2-1Sam.21.15=1Sam.21.1-1Sam.21.14", "1Sam.21.15=1Sam.21.15"), emptyList()),
        change("2Cor.13.12=2Cor.13.13", "2Cor.13.12=2Cor.13.12-2Cor.13.13"),
    )
    private val hebrew = listOf(change("Neh.7.68=Neh.7.68-Neh.7.69", "Neh.7.68=Neh.7.69"))
    private val synodal = listOf(
        change("Ps.12.6=Ps.13.5-Ps.12.6", "Ps.12.6=Ps.13.5-Ps.13.6"),
        Correction(listOf("2Cor.13.12-2Cor.13.13=2Cor.13.13-2Cor.13.14"), listOf("2Cor.13.12=2Cor.13.12-2Cor.13.13", "2Cor.13.13=2Cor.13.14")),
    )
    private val corrections = mapOf(
        "Catholic" to catholic, "Catholic2" to catholic, "German" to german, "Luther" to german,
        "Leningrad" to hebrew, "MT" to hebrew, "Synodal" to synodal, "SynodalProt" to synodal,
        "Segond" to listOf(
            change("Ps.22.1=Ps.21.1!pv", "Ps.22.1=Ps.22.1!pv"), change("Ps.22.2=Ps.21.1!v", "Ps.22.2=Ps.22.1!v"),
            change("Isa.64.2-Isa.64.11=Isa.64.3-Isa.64.12", "Isa.64.1-Isa.64.11=Isa.64.2-Isa.64.12"),
            change("Ps.54.2=Ps.54.2!pv", "Ps.54.2=Ps.54.1!pv"), change("Ps.68.2=Ps.68.2!v", "Ps.68.2=Ps.68.1!v"),
            change("Ps.69.2=Ps.69.2!v", "Ps.69.2=Ps.69.1!v"), Correction(listOf("Mark.10.53=Mark.10.52!b"), emptyList()),
        ),
        "Vulg" to listOf(
            Correction(emptyList(), listOf("Ps.98.1-Ps.98.9=Ps.99.1-Ps.99.9")), change("Ps.28.1=Ps.29.0-Ps.29.0", "Ps.28.1=Ps.29.0-Ps.29.1"),
            Correction(listOf("Ps.3.1-Ps.3.8=Ps.3.0-Ps.3.7"), listOf("Ps.3.1-Ps.3.9=Ps.3.0-Ps.3.8", "Ps.4.1-Ps.4.8=Ps.4.0-Ps.4.7")), corinthians,
        ),
    )

    private fun v11n(name: String) = Versifications.instance().getVersification(name)!!

    private fun mapper(v11n: Versification, rules: List<String>) =
        VersificationToKJVMapper(v11n, FileVersificationMapping(KJVA).apply { for (rule in rules) addProperty(rule.substringBefore('='), rule.substringAfter('=')) })

    private fun currentRules(v11n: Versification) = FileVersificationMapping(v11n).mappings.map { "${it.key}=${it.value}" }

    /** What `VersificationConverter` makes of a table: the first KJVA verse, or the same numbers when there is none. */
    private fun VersificationToKJVMapper.kjvaOrdinal(verse: Verse): Int =
        map(QualifiedKey(verse)).mapNotNull { it.key }.flatMap { key -> key.iterator().asSequence().map { (it as Verse).ordinal }.toList() }.minOrNull()
            ?.takeIf { it > 0 } ?: Verse(KJVA, verse.book, verse.chapter, verse.verse).ordinal

    private fun numberedVerses(v11n: Versification) = (1..v11n.maximumOrdinal()).map { Verse(v11n, it) }.filter { it.chapter > 0 && it.verse > 0 }

    @Test
    fun theListIsWhatTheCorrectionsOfTheTablesChanged() {
        assertEquals(corrections.keys, KjvaMappingChanges.versifications)
        for ((name, changes) in corrections) {
            val v11n = v11n(name)
            val current = currentRules(v11n)
            val expectedRules = changes.flatMap { it.current }
            assertEquals(expectedRules, expectedRules.filter { it in current }, "rules of $name")
            val former = mapper(v11n, current - expectedRules.toSet() + changes.flatMap { it.former })
            val changed = numberedVerses(v11n).mapNotNull { verse ->
                val before = former.kjvaOrdinal(verse)
                if (before == verse.toV11n(KJVA).ordinal) null else "${verse.getOsisID()}=${Verse(KJVA, before).getOsisID()}"
            }
            val listed = KjvaMappingChanges.formerVerses.getValue(name).split(' ')
            assertEquals(changed.toSet(), listed.toSet(), name)
            assertEquals(listed.size, listed.toSet().size, name)
        }
        assertEquals(71, KjvaMappingChanges.formerVerses.values.sumOf { it.split(' ').size })
    }

    /**
     * CRC-32 of the KJVA place of every verse, per versification, as the tables of kotlin-sword give it now. Ordinals go in on
     * both sides, so a changed canon shows as well.
     */
    private val frozenPlaces = mapOf(
        "Calvin" to "be35f7c4", "Catholic" to "2289631d", "Catholic2" to "7086663b", "DarbyFr" to "3e348c98",
        "German" to "73ea152d", "KJV" to "6d5d6b39", "KJVA" to "673ba44b", "LXX" to "a9052f40",
        "Leningrad" to "44d55882", "Luther" to "9a79ab5a", "MT" to "b8abb5a5", "NRSV" to "758c76bc",
        "NRSVA" to "b6ba6eb9", "Orthodox" to "d000ea4f", "Segond" to "5fb433df", "Synodal" to "12b5fee2",
        "SynodalProt" to "f875992b", "Vulg" to "189ca4cf",
    )

    private fun checksumOfPlaces(v11n: Versification): String {
        val crc = CRC32()
        for (verse in numberedVerses(v11n)) crc.update("${verse.ordinal}=${verse.toV11n(KJVA).ordinal}\n".encodeToByteArray())
        return crc.value.toString(16).padStart(8, '0')
    }

    @Test
    fun noVerseChangesItsKjvaPlaceUnnoticed() {
        val current = Versifications.instance().iterator().asSequence().associateWith { checksumOfPlaces(v11n(it)) }
        val changed = (frozenPlaces.keys + current.keys).filter { frozenPlaces[it] != current[it] }.sorted()
        assertEquals(
            emptyList(), changed.map { "\"$it\" to \"${current[it]}\"" },
            "Verses of $changed have another KJVA place than when this was frozen. Bookmarks store that place, so those made on " +
                "these verses are now looked for in the wrong one. Not intended: take the table change back. Intended: " +
                "(1) add the old and the new rules to `corrections` here; (2) add each verse with its former KJVA verse to " +
                "KjvaMappingChanges.formerVerses (theListIsWhatTheCorrectionsOfTheTablesChanged names the missing ones), which gives " +
                "them to the repair and to the CSV and iOS imports; a verse that is there already needs more, see the KDoc of " +
                "KjvaMappingChanges; (3) release the table and the list together; (4) put the checksums below into frozenPlaces. " +
                "A changed canon (System*.kt) also shifts the stored ordinals themselves: the repair cannot undo that. A new " +
                "versification only needs step 4.",
        )
    }

    private fun range(name: String, ref: String) = VerseRangeFactory.fromString(v11n(name), ref)
    private fun former(name: String, ref: String) = KjvaMappingChanges.formerKjvaRange(range(name, ref))?.getOsisRef()

    @Test
    fun theFormerRangeIsWhatTheEntityComputedThen() {
        assertEquals("Hos.1.1-Hos.1.3", former("Catholic", "Hos.12.2-Hos.12.4"))
        // One end only. Hos 12:1 was KJV 11:12 all along, so the ends changed places.
        assertEquals("Hos.1-Hos.11", former("Catholic", "Hos.12.1-Hos.12.2"))
        assertEquals("Ps.51.1-Ps.51.3", former("German", "Ps.51.2-Ps.51.5"))
        assertEquals("Ps.50.3-Ps.51.1", former("German", "Ps.50.3-Ps.51.2"))
        // Verse 0 of a chapter counts as verse 1.
        val isaiah = v11n("Segond")
        val first = range("Segond", "Isa.64.1").start
        assertEquals("Isa.64.1", KjvaMappingChanges.formerKjvaRange(VerseRange(isaiah, Verse(isaiah, first.ordinal - 1), first))?.getOsisRef())
    }

    @Test
    fun anUnchangedRangeHasNoFormerOne() {
        assertNull(former("Catholic", "Hos.11.1-Hos.13.1"))
        assertNull(former("KJV", "Hos.12.2"))
        assertNull(former("KJVA", "Hos.1.1"))
        assertTrue(KjvaMappingChanges.changedOrdinals("KJVA").isEmpty())
    }
}
