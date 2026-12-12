package net.bible.sharedui.search

import kotlin.test.Test
import kotlin.test.assertEquals

class FitAbbreviationsTest {
    private val all = listOf("KJV", "ESV", "NIV", "BSB", "WEB")

    @Test fun everythingFitsShowsAllWithoutCounter() =
        assertEquals("KJV, ESV, NIV, BSB, WEB", fitAbbreviations(all) { true })

    @Test fun overflowShowsPrefixAndRemainingCount() =
        assertEquals("KJV, ESV +3", fitAbbreviations(all) { it.length <= 11 })

    @Test fun onlyFirstWithCounterFits() =
        assertEquals("KJV +4", fitAbbreviations(all) { it.length <= 6 })

    @Test fun nothingFitsGivesTheTranslationCount() =
        assertEquals("5", fitAbbreviations(all) { false })

    @Test fun emptyAndSingle() {
        assertEquals("", fitAbbreviations(emptyList()) { true })
        assertEquals("KJV", fitAbbreviations(listOf("KJV")) { false })
    }
}
