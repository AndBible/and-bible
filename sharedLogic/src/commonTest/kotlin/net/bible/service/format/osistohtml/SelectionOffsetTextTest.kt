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
package net.bible.service.format.osistohtml

import fi.sykero.kdom.input.KdomBuilder
import net.bible.service.format.SaxTextPolicy
import net.bible.service.format.osistohtml.osishandlers.OsisToCanonicalTextSaxHandler
import net.bible.sharedcore.reading.PAGE_GAP
import org.crosswire.common.xml.JDOMSAXEventProvider
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Selection and bookmark offsets are counted by the page (`contentLength` in dom.ts), so the text they are applied to
 * must have the same length up to every point. `selection-offsets.spec.js` pins the page's side of the same verses.
 */
class SelectionOffsetTextTest {
    private fun text(verse: String, compatibleOffsets: Boolean, policy: SaxTextPolicy): String {
        val handler = OsisToCanonicalTextSaxHandler(compatibleOffsets, policy)
        val document = KdomBuilder().build("<div><verse osisID=\"Gen.1.1\">$verse</verse></div>")
        JDOMSAXEventProvider(document).provideSAXEvents(handler)
        return handler.toString().removeSuffix(" ") // the separator between verses
    }

    private fun assertText(expected: String, verse: String, compatibleOffsets: Boolean = true) {
        for (policy in SaxTextPolicy.entries) assertEquals(expected, text(verse, compatibleOffsets, policy), "$policy: $verse")
    }

    @Test
    fun myBibleMarkupThatThePageDoesNotCountIsLeftOut() {
        for (compatibleOffsets in listOf(true, false)) {
            assertText("one two", "one<f>①</f> two", compatibleOffsets)
            assertText("one two", "one<f>[<i>1</i>]</f> two", compatibleOffsets)
            assertText("one two", "one<m>N-NSM</m> two", compatibleOffsets)
            assertText("one two", "one<n>a note</n> two", compatibleOffsets)
            assertText("one two", "one<h>Heading</h> two", compatibleOffsets)
        }
    }

    @Test
    fun strongsNumbersOfMyBibleLeaveOnlyTheGapThatThePageCounts() {
        assertText("one$PAGE_GAP two", "one<S>7225</S> two")
        assertText("one\u00a0 two", "one\u00a0 two")
        assertText("one two", "one<S>7225</S> two", compatibleOffsets = false)
    }

    @Test
    fun paragraphBreakOfMyBibleIsOneCharacterAsOnThePage() {
        assertText("one. two", "one.<pb/>two")
        assertText("one.  two", "one. <pb/>two")
        assertText("one. two", "one. <pb/>two", compatibleOffsets = false)
    }

    @Test
    fun quotationInsideANoteStaysInTheNote() {
        for (compatibleOffsets in listOf(true, false)) {
            assertText("one two", "one<note>Or <q marker=\"“\">other</q><milestone marker=\"”\"/></note> two", compatibleOffsets)
        }
        assertText("“one” two", "<q marker=\"“\">one</q><milestone marker=\"”\"/> two")
    }

    @Test
    fun textWithoutNotesIsUnchanged() {
        assertText("one two three", "one <i>two</i> <J>three</J>")
        assertText("one two three", "one <w lemma=\"strong:H1\">two</w> three")
    }

    /** MySword's notes are unknown elements for the page: it shows and counts their text. */
    @Test
    fun noteOfMySwordStaysInTheTextAsOnThePage() = assertText("one [note] two", "one<RF q=\"1\"> [note]</RF> two")
}
