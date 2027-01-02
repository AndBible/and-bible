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

import org.crosswire.jsword.book.sword.SwordGenBook
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.book.sword.NullBackend
import org.crosswire.jsword.book.Book
import kotlinx.coroutines.runBlocking
import net.bible.android.control.activity.ActivityTestStrings
import net.bible.android.control.page.KnowledgeGraphDocument
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookKey
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookManager
import net.bible.service.sword.knowledgegraph.isKnowledgeGraph
import net.bible.service.sword.knowledgegraph.knowledgeGraphLanguage
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedlogic.platform.PlatformLocales
import org.crosswire.jsword.book.Books
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The registered book of the knowledge graph: its keys, its registration and its document. */
class KnowledgeGraphBookTest {
    private var language = "en"

    @BeforeTest fun setUp() {
        startKoin { modules(module {
            single<CoreStrings> { ActivityTestStrings() }
            single<PlatformLocales> {
                object : PlatformLocales {
                    override val defaultLanguage get() = language.substringBefore('-')
                    override val languageTag get() = language
                    override fun iso3ByIso2() = emptyMap<String, String>()
                }
            }
        }) }
    }

    @AfterTest fun tearDown() {
        KnowledgeGraphBookManager.syncRegistration { KgAvailability.Absent }
        stopKoin()
    }

    private val available = KgAvailability.Available(setOf("person"), emptySet(), "1")

    private fun installed() = Books.installed().getBook(KnowledgeGraphBookManager.INITIALS)

    @Test fun theBookFollowsTheAvailabilityOfTheGraph() {
        assertNull(installed())
        KnowledgeGraphBookManager.syncRegistration { available }
        val book = installed()!!
        assertSame(KnowledgeGraphBookManager.book, book)
        assertTrue(book.isKnowledgeGraph)
        assertEquals("knowledgeGraphDocumentName", book.name)
        KnowledgeGraphBookManager.syncRegistration { available }
        assertSame(book, installed())
        KnowledgeGraphBookManager.syncRegistration { KgAvailability.Absent }
        assertNull(installed())
        KnowledgeGraphBookManager.syncRegistration { KgAvailability.Absent }
        KnowledgeGraphBookManager.syncRegistration { available }
        assertSame(book, installed())
    }

    /** The graph goes between the reading of the state and the registration. */
    @Test fun aChangeDuringARegistrationIsNotLost() {
        var reads = 0
        KnowledgeGraphBookManager.syncRegistration { if (reads++ == 0) available else KgAvailability.Absent }
        assertNull(installed())
        reads = 0
        KnowledgeGraphBookManager.syncRegistration { if (reads++ == 0) KgAvailability.Absent else available }
        assertNull(installed(), "the first reading matched: the caller of the later change registers")
        KnowledgeGraphBookManager.syncRegistration { available }
        reads = 0
        KnowledgeGraphBookManager.syncRegistration { if (reads++ == 0) KgAvailability.Absent else available }
        assertSame(KnowledgeGraphBookManager.book, installed())
    }

    @Test fun concurrentRegistrationsEndAtTheLastState() {
        repeat(50) { round ->
            val state = AtomicReference<KgAvailability>(KgAvailability.Absent)
            val start = CountDownLatch(1)
            val threads = (0 until 4).map { n ->
                thread {
                    start.await()
                    repeat(20) {
                        state.set(if ((it + n) % 2 == 0) available else KgAvailability.Absent)
                        KnowledgeGraphBookManager.syncRegistration { state.get() }
                    }
                }
            }
            start.countDown()
            threads.forEach { it.join() }
            assertEquals(state.get() == available, installed() != null, "round $round")
        }
    }

    @Test fun theBookIsFoundByItsExactInitialsAlsoWhenNotRegistered() {
        assertSame(KnowledgeGraphBookManager.book, KnowledgeGraphBookManager.bookFor(KnowledgeGraphBookManager.INITIALS))
        assertNull(KnowledgeGraphBookManager.bookFor("andbibleknowledgegraph"))
        assertNull(KnowledgeGraphBookManager.bookFor("KJV"))
        assertNull(KnowledgeGraphBookManager.bookFor(null))
    }

    @Test fun anyStringIsAKeyAndAMalformedOneIsStart() {
        val book = KnowledgeGraphBookManager.book
        for (text in listOf("entity/person:a/b", "verse/1022003-1022019", "word/H1732", "choice/1022003/H85", "start")) {
            val key = book.getKey(text)
            assertEquals(text, key.getOsisRef())
            assertTrue(book.contains(key))
        }
        assertEquals("start", book.getKey("person:alef").getOsisRef())
        assertEquals("start", book.getKey("entity/").getOsisRef())
        assertEquals(listOf("start"), book.getGlobalKeyList().map { it.getOsisRef() })
    }

    @Test fun keysAreComparedByTheirText() {
        val a = KnowledgeGraphBookKey(KgKey.Entity("person:alef"))
        val b = KnowledgeGraphBookKey(KgKey.Entity("person:alef"))
        b.versesTitle = "Joel 3:1"
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertEquals(a, a.clone())
        assertNotEquals(a, KnowledgeGraphBookKey(KgKey.Entity("person:bet")))
        assertFalse(a == KnowledgeGraphBookKey(KgKey.Start))
    }

    @Test fun aKeyIsNamedWithoutReadingTheGraph() {
        fun name(key: KgKey) = KnowledgeGraphBookKey(key).getName()
        assertEquals("Alef", name(KgKey.Entity("person:alef")))
        assertEquals("First missionary journey", name(KgKey.Entity("event:first-missionary-journey")))
        assertEquals("knowledgeGraphDocumentName", name(KgKey.Entity("person:")))
        assertEquals("H1732", name(KgKey.Word("H1732")))
        assertEquals("knowledgeGraphDocumentName", name(KgKey.Start))
        assertEquals("Genesis 22:3", name(KgKey.Verses(1022003, 1022003)))
        assertEquals("Genesis 22:3", name(KgKey.Choice(1022003, "H85")))
        assertEquals("Genesis 22:1-19", name(KgKey.Verses(1022001, 1022019)))
    }

    @Test fun aViewSaysWhichOneItIs() {
        fun name(key: KgKey) = KnowledgeGraphBookKey(key).getName()
        assertEquals("knowledgeGraphTree: Alef", name(KgKey.Tree("person:alef")))
        assertEquals("knowledgeGraphMap: Long walk", name(KgKey.Map(KgScope.Entity("event:long-walk"))))
        assertEquals("knowledgeGraphTimeline: Alef", name(KgKey.Timeline(KgScope.Entity("person:alef"), "event:long-walk")))
        assertEquals("knowledgeGraphTimeline", name(KgKey.Timeline(KgScope.All)))
        assertEquals("knowledgeGraphMap: Genesis 22:1-19", name(KgKey.Map(KgScope.Verses(1022001, 1022019))))
        val map = KnowledgeGraphBookKey(KgKey.Map(KgScope.Verses(1022001, 1022019)))
        map.versesTitle = "Genesis 22:2-20"
        assertEquals("knowledgeGraphMap: Genesis 22:2-20", map.clone().getName())
    }

    @Test fun theLanguageKeepsItsScriptAndRegionAndLegacyCodesAreModernised() {
        for ((reported, expected) in listOf(
            "iw" to "he", "in" to "id", "ji" to "yi", "fi" to "fi", "iw-IL" to "he-IL", "in_ID" to "id-ID",
            "pt-BR" to "pt-BR", "zh-Hant-TW" to "zh-Hant-TW", "sr-Latn-RS" to "sr-Latn-RS", "inh-RU" to "inh-RU",
        )) {
            language = reported
            assertEquals(expected, knowledgeGraphLanguage())
        }
    }

    @Test fun theDocumentCarriesThePageAsJson() = runBlocking {
        val page = KgPage.NotFound("entity/person:it's")
        val first = KnowledgeGraphDocument(page, page.key).contentMap()
        assertEquals("`knowledge-graph`", first["type"])
        assertEquals("`entity/person:it's`", first["key"])
        assertEquals(page.toJson(), first["page"])
        assertNotEquals(first["id"], KnowledgeGraphDocument(KgPage.NotFound("start"), "start").contentMap()["id"])
    }

    private fun foreignBook(initials: String): Book = SwordGenBook(
        SwordBookMetaData("""
            [$initials]
            Description=Somebody's module
            ModDrv=RawGenBook
            Category=Generic Books
            Lang=en
            AndBibleKnowledgeGraphBook=1
        """.trimIndent().encodeToByteArray(), initials),
        NullBackend(),
    )

    @Test fun aModuleThatClaimsTheOldPropertyIsNotTheGraph() {
        assertFalse(foreignBook("Claimant").isKnowledgeGraph)
    }

    /** The user's module keeps its place, and the registration ends. */
    @Test fun aForeignModuleWithTheInitialsIsLeftAlone() {
        for (initials in listOf(KnowledgeGraphBookManager.INITIALS, KnowledgeGraphBookManager.INITIALS.lowercase())) {
            val foreign = foreignBook(initials)
            Books.installed().addBook(foreign)
            try {
                for (availability in listOf(available, KgAvailability.Absent)) {
                    var reads = 0
                    KnowledgeGraphBookManager.syncRegistration {
                        // The function catches it, so that a loop that does not end fails here instead of hanging.
                        if (++reads > 10) throw IllegalStateException("no end")
                        availability
                    }
                    assertTrue(reads <= 2, "$initials: $reads reads")
                    assertSame(foreign, installed())
                    assertFalse(Books.installed().getBooks().any { it.isKnowledgeGraph })
                }
            } finally {
                Books.installed().removeBook(foreign)
            }
        }
    }

    /** A foreign module that arrives after the graph's book is registered, with the initials in another case. */
    @Test fun theBookGivesWayToAForeignModule() {
        KnowledgeGraphBookManager.syncRegistration { available }
        val foreign = foreignBook(KnowledgeGraphBookManager.INITIALS.lowercase())
        Books.installed().addBook(foreign)
        try {
            KnowledgeGraphBookManager.syncRegistration { available }
            assertFalse(Books.installed().getBooks().any { it.isKnowledgeGraph })
            assertTrue(Books.installed().getBooks().any { it === foreign })
        } finally {
            Books.installed().removeBook(foreign)
        }
    }

}
