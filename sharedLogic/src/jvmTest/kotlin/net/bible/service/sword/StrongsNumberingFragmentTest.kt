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

import fi.sykero.kdom.output.XMLOutputter
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import net.bible.android.view.activity.settings.SettingsReset
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.search.MultiSearchResults
import net.bible.sharedcore.search.SearchBibleSection
import net.bible.sharedcore.search.SearchRequest
import net.bible.sharedcore.search.SearchResultsCache
import net.bible.sharedcore.search.SearchType
import net.bible.sharedcore.settings.DeviceLocalPrefs
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

/** The Greek numbering setting in the text that `readOsisFragment` gives, with the embedded form table. */
class StrongsNumberingFragmentTest {
    private var numbering: String? = null
    private var afterRead: () -> Unit = {}
    private val settings: AppSettings = proxy { method, args ->
        when (method) {
            "getString" -> if (args[0] == "strongs_greek_numbering") (numbering ?: args[1]).also { afterRead() } else args[1]
            "removeString" -> null.also { if (args[0] == "strongs_greek_numbering") numbering = null }
            "setString" -> null.also { if (args[0] == "strongs_greek_numbering") numbering = args[1] as String? }
            else -> null
        }
    }
    private val searchResults = SearchResultsCache()
    private lateinit var bible: RawTextTestBible

    private inline fun <reified T : Any> proxy(crossinline answer: (method: String, args: Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, args -> answer(m.name, args ?: emptyArray()) } as T

    private val strings = proxy<CoreStrings> { method, _ -> method }

    @BeforeTest fun setUp() {
        startKoin { modules(module { single<AppSettings> { settings }; single { searchResults } }) }
        bible = RawTextTestBible("NumberingFragmentBible", listOf(
            "The lamp <w lemma=\"strong:G2258 lemma.TR:x\" morph=\"robinson:V-IAI-3S\">burned</w>, " +
                "<divineName><w lemma=\"strong:G1492\">still</w></divineName>.",
        ))
    }

    @AfterTest fun tearDown() {
        SwordContentFacade.clearCaches()
        bible.close()
        stopKoin()
    }

    private fun fragment() = SwordContentFacade.readOsisFragment(bible.book, bible.book.getKey("John.1.1"), strings)
    private fun xml() = XMLOutputter().outputString(fragment())

    @Test fun theDefaultLeavesTheFragmentAsItIs() {
        val unset = xml()
        assertContains(unset, "lemma=\"strong:G2258 lemma.TR:x\"")
        assertFalse("strong.base" in unset, unset)
        SwordContentFacade.clearCaches()
        numbering = "AS_IN_BIBLE"
        assertEquals(unset, xml())
    }

    /** Without clearing any cache: a fragment made under one setting is never served under another. */
    @Test fun aReadAfterAChangeGivesTheNewRendering() {
        val plain = xml()
        for (chosen in listOf("DICTIONARY_FORM", "BOTH")) {
            numbering = chosen
            assertEquals(plain.replace("strong:G2258 ", "strong:G2258 strong.base:G1510 "), xml(), chosen)
        }
        numbering = "AS_IN_BIBLE"
        assertEquals(plain, xml())
    }

    /** The setting changes between the start of a read and its end: the result is cached for the setting it was made with. */
    @Test fun aChangeDuringARenderDoesNotMixTheTwoSettings() {
        for ((atStart, during) in listOf("BOTH" to "AS_IN_BIBLE", "AS_IN_BIBLE" to "BOTH")) {
            SwordContentFacade.clearCaches()
            numbering = atStart
            afterRead = { numbering = during }
            fragment()
            afterRead = {}
            for (chosen in listOf(atStart, during)) {
                numbering = chosen
                assertEquals(chosen == "BOTH", "strong.base:G1510" in xml(), "$atStart -> $during, read with $chosen")
            }
        }
    }

    @Test fun theTextIsTheSameWithEverySetting() {
        fun text() = OsisToPlainText.convert(fragment())
        val plain = text()
        assertContains(plain, "The lamp burned, still.")
        for (chosen in listOf("DICTIONARY_FORM", "BOTH")) {
            numbering = chosen
            assertEquals(plain, text(), chosen)
        }
    }

    @Test fun evictingABookDropsItsFragmentsOfEverySetting() {
        for (chosen in listOf("AS_IN_BIBLE", "BOTH")) {
            numbering = chosen
            val cached = fragment()
            assertSame(cached, fragment(), chosen)
            SwordContentFacade.evictBook(bible.book.initials)
            assertNotSame(cached, fragment(), chosen)
        }
    }

    @Test fun aChangeClearsTheFragmentsAndTheSearchResultsAndNoChangeKeepsThem() {
        val request = SearchRequest("strong:g2258", SearchType.ANY_WORDS, SearchBibleSection.ALL, listOf(bible.book.initials), "John")
        val local = proxy<DeviceLocalPrefs> { _, _ -> null }
        fun check(what: String, cleared: Boolean, write: () -> Unit) {
            val cached = fragment()
            searchResults.put(request, MultiSearchResults(emptyList(), emptyList(), 0))
            val before = numbering
            write()
            val after = numbering
            numbering = before // the cache key contains the setting, so look with the same one
            assertEquals(cleared, cached !== fragment(), "$what: fragment")
            assertEquals(cleared, searchResults.get(request) == null, "$what: search results")
            numbering = after
        }
        check("unset", false) { SettingsReset.performReset(settings, local) }
        numbering = "BOTH"
        check("same", false) { settings.applyStrongsNumberingChange(null) { settings.setString("strongs_greek_numbering", "BOTH") } }
        check("change", true) { settings.applyStrongsNumberingChange(null) { settings.setString("strongs_greek_numbering", "DICTIONARY_FORM") } }
        check("reset", true) { SettingsReset.performReset(settings, local) }
    }
}
