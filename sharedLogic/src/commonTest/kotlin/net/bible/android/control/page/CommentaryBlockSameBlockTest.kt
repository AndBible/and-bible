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

package net.bible.android.control.page

import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.system.Versifications
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [CommentaryBlockResolver.inSameBlock], which tells a scroll report of a linked entry from a move (#4270). */
class CommentaryBlockSameBlockTest {
    private val kjv = Versifications.instance().getVersification("KJV")!!

    private class ListWalker(private val verses: List<Verse>, private val content: (Verse) -> String?) : CommentaryWalker {
        var renders = 0
        override fun next(verse: Verse): Verse? = verses.getOrNull(verses.indexOf(verse) + 1)
        override fun prev(verse: Verse): Verse? = verses.indexOf(verse).let { if (it > 0) verses[it - 1] else null }
        override fun render(verse: Verse): String? { renders++; return content(verse) }
    }

    private fun psalm(chapter: Int) = (1..kjv.getLastVerse(BibleBook.PS, chapter)).map { Verse(kjv, BibleBook.PS, chapter, it) }

    @Test fun versesOfOneChapterEntryAreOneBlockInEitherOrder() {
        val vs = psalm(33)
        val r = CommentaryBlockResolver(ListWalker(vs) { "Psalm 33" })
        assertTrue(r.inSameBlock(vs[4], vs[0]))
        assertTrue(r.inSameBlock(vs[0], vs[4]))
        assertTrue(r.inSameBlock(vs[4], vs[4]))
        assertTrue(r.inSameBlock(vs.first(), vs.last()))
    }

    /** Longer than [CommentaryBlockResolver.resolveBlock]'s expansion budget of 100 verses. */
    @Test fun psalm119AsOneEntryIsOneBlock() {
        val vs = psalm(119)
        val r = CommentaryBlockResolver(ListWalker(vs) { "Psalm 119" })
        assertTrue(r.inSameBlock(vs.last(), vs.first()))
    }

    @Test fun differentEntriesAreDifferentBlocks() {
        val vs = psalm(34)
        val r = CommentaryBlockResolver(ListWalker(vs) { "verse ${it.verse}" })
        assertFalse(r.inSameBlock(vs[0], vs[1]))
    }

    @Test fun equalTextAcrossAnEmptyVerseIsTwoBlocks() {
        val vs = psalm(35)
        val r = CommentaryBlockResolver(ListWalker(vs) { if (it.verse == 2) null else "same" })
        assertFalse(r.inSameBlock(vs[0], vs[2]))
    }

    @Test fun emptyVersesAreNoBlock() {
        val vs = psalm(35)
        val r = CommentaryBlockResolver(ListWalker(vs) { null })
        assertFalse(r.inSameBlock(vs[0], vs[0]))
    }

    /** Different ends are told apart from their own renders, without walking the verses between them. */
    @Test fun differentEndsAreAnsweredWithoutAWalk() {
        val vs = psalm(119)
        val walker = ListWalker(vs) { if (it.verse == 176) "other" else "same" }
        assertFalse(CommentaryBlockResolver(walker).inSameBlock(vs.first(), vs.last()))
        assertTrue(walker.renders <= 2, "rendered ${walker.renders} verses")
    }

    /** The walk between two far-apart verses of a repeated placeholder gives up instead of rendering them all. */
    @Test fun theWalkIsBounded() {
        val first = Verse(kjv, BibleBook.GEN, 1, 1).ordinal
        val vs = (first until first + 1000).map { Verse(kjv, it) }
        val walker = ListWalker(vs) { "No comment on this verse." }
        assertFalse(CommentaryBlockResolver(walker).inSameBlock(vs.first(), vs.last()))
        assertTrue(walker.renders < 300, "rendered ${walker.renders} verses")
    }

    /** A walker whose `render` is the expensive operation and `identity` the cheap one, counting both. */
    private class CostlyWalker(private val verses: List<Verse>, private val entry: (Verse) -> String?) : CommentaryWalker {
        var renders = 0
        var identities = 0
        override fun next(verse: Verse): Verse? = verses.getOrNull(verses.indexOf(verse) + 1)
        override fun prev(verse: Verse): Verse? = verses.indexOf(verse).let { if (it > 0) verses[it - 1] else null }
        override fun render(verse: Verse): String? { renders++; return entry(verse) }
        override fun identity(verse: Verse): String? { identities++; return entry(verse) }
    }

    /** The scroll path must not render (read, write XML, parse) per verse: Ps 119 is 176 of them on the UI thread. */
    @Test fun sameBlockCheckNeverRenders() {
        val vs = psalm(119)
        val walker = CostlyWalker(vs) { "Psalm 119" }
        assertTrue(CommentaryBlockResolver(walker).inSameBlock(vs.last(), vs.first()))
        assertEquals(0, walker.renders)
        assertEquals(vs.size, walker.identities)
    }

    /** Navigation still compares rendered content. */
    @Test fun resolveBlockStillRenders() {
        val vs = psalm(33)
        val walker = CostlyWalker(vs) { "Psalm 33" }
        CommentaryBlockResolver(walker).resolveBlock(vs[3])
        assertTrue(walker.renders > 0)
        assertEquals(0, walker.identities)
    }
}
