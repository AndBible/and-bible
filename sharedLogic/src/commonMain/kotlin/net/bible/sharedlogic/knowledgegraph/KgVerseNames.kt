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

import net.bible.android.database.bookmarks.KJVA
import net.bible.sharedcore.log.Log
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.Versification
import org.crosswire.jsword.versification.VersificationsMapper

/**
 * How the verses of a page are written for the reader: in the numbers of [versification], with the texts that [ofRange]
 * and [ofBook] make, and in headings [ofBookInFull]. Only what is shown changes: the numbers and OSIS ids of a
 * [KgVerseRange] stay KJVA.
 */
class KgVerseNames(
    val versification: Versification = KJVA,
    private val ofRange: (VerseRange) -> String,
    private val ofBook: (BibleBook) -> String,
    private val ofBookInFull: (BibleBook) -> String,
) {
    /** The page with the names of its verses and books. */
    internal fun applyTo(page: KgPage): KgPage = when (page) {
        is KgPage.Entity -> page.copy(
            mentionBooks = page.mentionBooks.map { it.copy(name = name(it)) },
            sections = named(page.sections),
        )
        is KgPage.Verses -> page.copy(verses = named(page.verses), sections = named(page.sections))
        is KgPage.Choice -> page.copy(verses = named(page.verses), sections = named(page.sections))
        is KgPage.Word -> page.copy(sections = named(page.sections))
        is KgPage.Start -> page.copy(sections = named(page.sections))
        is KgPage.Tree -> page.copy(kin = applyTo(page.kin))
        is KgPage.Map -> page.verses?.let { named(it) }?.let { page.copy(verses = it, title = it.name) } ?: page
        is KgPage.Timeline -> page.copy(items = applyToTimeline(page.items))
        KgPage.NoVerses, is KgPage.NotFound, is KgPage.Unavailable -> page
    }

    internal fun applyTo(items: List<KgItem>): List<KgItem> =
        items.map { item -> item.verses?.let { item.copy(verses = named(it)) } ?: item }

    internal fun applyToTimeline(items: List<KgTimelineItem>): List<KgTimelineItem> = items.map { item ->
        item.copy(passage = item.passage?.let { named(it) }, bookName = item.book?.let { nameOfBook(it, ofBookInFull) } ?: item.bookName)
    }

    private fun named(sections: List<KgSection>) = sections.map { it.copy(items = applyTo(it.items)) }

    private fun named(range: KgVerseRange): KgVerseRange {
        val first = KgVerseCodes.decode(range.first) ?: return range
        val last = KgVerseCodes.decode(range.last) ?: return range
        return range.copy(name = ofRange(converted(first, last) ?: VerseRange(KJVA, first, last)))
    }

    /** Null when an end of the range has no counterpart. */
    private fun converted(first: Verse, last: Verse): VerseRange? {
        val from = counterparts(first).firstOrNull() ?: return null
        val to = counterparts(last).lastOrNull() ?: return null
        return if (from.ordinal <= to.ordinal) VerseRange(versification, from, to) else null
    }

    /**
     * Not Verse.toV11n: that makes up a similar verse when there is none. Verse 0, which the mapping also gives where a
     * chapter begins elsewhere and for psalm titles, is no verse to a reader.
     */
    private fun counterparts(verse: Verse): List<Verse> = try {
        VersificationsMapper.instance().mapVerse(verse, versification).asSequence().filterIsInstance<Verse>()
            .filter { it.chapter != 0 && it.verse != 0 }
            .sortedBy { it.ordinal }.toList()
    } catch (e: Exception) {
        Log.w(TAG, "No verse of ${versification.name} for ${verse.getOsisID()}", e)
        emptyList()
    }

    private fun name(count: KgBookCount) = nameOfBook(count.book, ofBook) ?: count.name

    private fun nameOfBook(osis: String, name: (BibleBook) -> String): String? = BibleBook.fromExactOSIS(osis)?.let(name)

    private companion object {
        const val TAG = "KgVerseNames"
    }
}
