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

import org.crosswire.jsword.versification.system.Versifications
import kotlin.test.Test
import kotlin.test.assertEquals

class KgVerseNamesTest {
    private fun names(versification: String) = KgVerseNames(
        Versifications.instance().getVersification(versification)!!, { "${it.versification.name} ${it.getOsisRef()}" }, { "<${it.osis}>" }, { "<<${it.osis}>>" },
    )

    private fun item(first: Int, last: Int = first) =
        KgItem(null, kgVerseRange(first, last), null, null, "stated", null, emptyMap())

    private fun name(versification: String, first: Int, last: Int = first): String {
        val range = names(versification).applyTo(listOf(item(first, last))).single().verses!!
        // What links are made of does not change.
        assertEquals(kgVerseRange(first, last), range.copy(name = range.osis))
        return range.name
    }

    @Test
    fun aPsalmHasTheNumbersOfAHebrewNumberedBible() {
        // The title is a verse of its own there, or two.
        assertEquals("MT Ps.3.2", name("MT", 19003001))
        assertEquals("MT Ps.51.3-Ps.51.5", name("MT", 19051001, 19051003))
    }

    @Test
    fun aRangeAcrossChapters() {
        // Joel 2:28-32 is chapter 3 in MT, and chapter 3 is chapter 4.
        assertEquals("MT Joel.3.5-Joel.4.2", name("MT", 29002032, 29003002))
        assertEquals("KJVA Gen.11.31-Gen.12.3", name("KJVA", 1011031, 1012003))
    }

    /** At a moved chapter border the mapping also gives the verse 0 of the other Bible's chapter, which nobody can read. */
    @Test
    fun verseZeroIsNotShown() {
        assertEquals("MT Exod.8.1", name("MT", 2008005))
        assertEquals("MT Isa.9.1-Isa.9.2", name("MT", 23009002, 23009003))
        assertEquals("Synodal Josh.6.1", name("Synodal", 6006002))
        assertEquals("KJVA Song.1.1", name("Synodal", 22001001), "only verse 0 there")
    }

    @Test
    fun aVerseWithoutCounterpartKeepsItsKjvaNumbers() {
        // MT has no New Testament.
        assertEquals("KJVA John.3.16", name("MT", 43003016))
        assertEquals("KJVA Mal.4.6-Matt.1.1", name("MT", 39004006, 40001001))
    }

    @Test
    fun aVerseThatKjvaLacksKeepsItsOsisId() {
        assertEquals("Gen.1.99", name("MT", 1001099))
    }

    @Test
    fun allVersesAndBooksOfAPageAreNamed() {
        val sections = listOf(KgSection("s", listOf(item(19003001), item(1001001).copy(verses = null)), 2, emptyList()))
        val page = KgPage.Entity("k", "person", "n", emptyList(), emptyList(), null, null, emptyList(), emptyList(),
            listOf(KgBookCount("Ps", 1, 0), KgBookCount("Nowhere", 1, 1)), sections, emptyList())
        val named = names("MT").applyTo(page) as KgPage.Entity
        assertEquals(listOf("<Ps>", "Nowhere"), named.mentionBooks.map { it.name })
        assertEquals(listOf("MT Ps.3.2", null), named.sections.single().items.map { it.verses?.name })

        val range = kgVerseRange(19003001, 19003001)
        assertEquals("MT Ps.3.2", (names("MT").applyTo(KgPage.Verses(range, sections, emptyList())) as KgPage.Verses).verses.name)
        assertEquals("MT Ps.3.2", (names("MT").applyTo(KgPage.Choice(range, "H1", false, sections, emptyList())) as KgPage.Choice).verses.name)
    }

    @Test
    fun theVersesOfTheViewsAreNamed() {
        val range = kgVerseRange(19003001, 19003001)
        val map = KgPage.Map(null, range, range.name, emptyList(), emptyList(), emptyList(), emptyList())
        assertEquals("MT Ps.3.2" to "MT Ps.3.2", (names("MT").applyTo(map) as KgPage.Map).run { title to verses?.name })
        assertEquals("Ur", (names("MT").applyTo(map.copy(verses = null, title = "Ur")) as KgPage.Map).title)

        val ref = KgRef("event:e", "event", "E", null)
        val item = KgTimelineItem(ref, "event", 1, null, null, "stated", "stated", "Ps", "Ps", range)
        val timeline = KgPage.Timeline(null, null, 2, 0, listOf(item, item.copy(book = null, bookName = null, passage = null)), null, emptyList())
        val named = names("MT").applyTo(timeline) as KgPage.Timeline
        assertEquals(listOf("<<Ps>>" to "MT Ps.3.2", null to null), named.items.map { it.bookName to it.passage?.name })

        val tree = KgPage.Tree(ref, emptyList(), emptyList(), emptyList(), listOf(item(19003001)), 2, 1, false, false, false, emptyList())
        assertEquals("MT Ps.3.2", (names("MT").applyTo(tree) as KgPage.Tree).kin.single().verses?.name)
    }
}
