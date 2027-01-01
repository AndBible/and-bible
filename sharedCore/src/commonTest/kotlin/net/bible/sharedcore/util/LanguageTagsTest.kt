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
package net.bible.sharedcore.util

import kotlin.test.Test
import kotlin.test.assertEquals

class LanguageTagsTest {
    @Test fun aTagIsShortenedByOnePartAtATime() {
        assertEquals(listOf("zh-Hant-TW", "zh-Hant", "zh"), languageTagFallbacks("zh-Hant-TW"))
        assertEquals(listOf("sr-Latn-RS", "sr-Latn", "sr"), languageTagFallbacks(" sr_Latn_RS "))
        assertEquals(listOf("fi"), languageTagFallbacks("fi"))
        assertEquals(emptyList(), languageTagFallbacks(" "))
        assertEquals(listOf("-x"), languageTagFallbacks("-x"))
    }

    @Test fun oldCodesOfLanguagesAreReplacedAndTheRestOfTheTagIsKept() {
        val expected = mapOf("iw" to "he", "iw_IL" to "he-IL", "IN" to "id", "ji" to "yi", "inh-RU" to "inh-RU", "zh-Hant-TW" to "zh-Hant-TW", "" to "")
        assertEquals(expected, expected.mapValues { modernLanguageTag(it.key) })
    }
}
