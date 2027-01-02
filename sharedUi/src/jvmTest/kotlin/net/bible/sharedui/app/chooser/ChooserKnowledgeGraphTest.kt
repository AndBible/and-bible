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

package net.bible.sharedui.app.chooser

import androidx.navigation.NavHostController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import net.bible.android.control.download.DownloadControl
import net.bible.android.view.activity.navigation.DocRowMapper
import net.bible.service.download.FakeBookFactory
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookManager
import net.bible.sharedcore.navigation.DocTypeFilter
import net.bible.sharedcore.navigation.DocumentSelectionController
import net.bible.sharedcore.navigation.anySelectedSearchable
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedlogic.knowledgegraph.KgAvailability
import net.bible.sharedlogic.platform.PlatformLocales
import net.bible.sharedlogic.platform.desktop.DesktopPlatformLocales
import net.bible.sharedui.app.HostShell
import net.bible.sharedui.nav.NavResultChannel
import net.bible.sharedui.strings.iosStrings
import org.crosswire.jsword.book.Book
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The pages of the knowledge graph in Choose Document. */
class ChooserKnowledgeGraphTest {
    private val available = KgAvailability.Available(setOf("person"), emptySet(), "1")
    private val initials = KnowledgeGraphBookManager.INITIALS

    private inline fun <reified T : Any> stub(crossinline answer: (String, Array<out Any?>) -> Any? = { _, _ -> null }): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, args ->
            answer(m.name, args ?: emptyArray()) ?: when (m.returnType) {
                String::class.java -> args?.getOrNull(1) as? String ?: m.name
                java.lang.Boolean.TYPE -> args?.getOrNull(1) as? Boolean ?: false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 1000L
                else -> null
            }
        } as T

    @BeforeTest fun start() {
        startKoin { modules(module {
            single<PlatformLocales> { DesktopPlatformLocales(languageTagProvider = { "en" }) }
            single<CoreStrings> { stub() }
        }) }
    }

    @AfterTest fun stop() {
        KnowledgeGraphBookManager.syncRegistration { KgAvailability.Absent }
        stopKoin()
    }

    private val downloads = DownloadControl(stub(), stub(), stub())

    private fun withOpenList(block: suspend (DocumentSelectionController) -> Unit) = runBlocking {
        val shell = stub<HostShell> { name, _ -> if (name == "getHostScope") CoroutineScope(Job() + Dispatchers.Unconfined) else null }
        val host = ChooserHost(
            shell, iosStrings("en"), { stub() }, stub(),
            stub { name, args ->
                @Suppress("UNCHECKED_CAST")
                if (name == "docRows") (args[0] as List<Book>).let { books -> DocRowMapper(downloads, books).let { m -> books.map(m::toDocRow) } } else null
            },
            { _, _, _ -> }, { error("unused") }, { error("unused") }, { downloads }, { FakeBookFactory(stub()) }, { stub() }, { stub() },
        )
        val deps = host.navDeps(NavHostController(), NavResultChannel { }, NavResultChannel { }).chooseDocument
        val controller = deps.controllerFor(DocTypeFilter.ALL) { }
        val entry = launch(Dispatchers.Default) { deps.loadDocuments() }
        try {
            block(controller)
        } finally {
            entry.cancelAndJoin()
        }
    }

    private suspend fun DocumentSelectionController.awaitPages(shown: Boolean) {
        withTimeoutOrNull(10_000) {
            while (loading.value || displayed.value.any { it.docId == initials } != shown) delay(10)
        }
        assertEquals(shown, displayed.value.any { it.docId == initials })
    }

    @Test fun theRowOfThePagesGoesAndComesWithTheGraphWhileTheListIsOpen() {
        KnowledgeGraphBookManager.syncRegistration { available }
        withOpenList { controller ->
            controller.awaitPages(shown = true)
            KnowledgeGraphBookManager.syncRegistration { KgAvailability.Absent }
            controller.awaitPages(shown = false)
            KnowledgeGraphBookManager.syncRegistration { available }
            controller.awaitPages(shown = true)
        }
    }

    @Test fun theRowOfThePagesSaysTheNameOnceAndWhatThePagesAre() {
        val book = KnowledgeGraphBookManager.book
        val row = DocRowMapper(downloads, listOf(book)).toDocRow(book)
        assertEquals(book.abbreviation, row.abbreviation)
        assertNotEquals(row.abbreviation, row.name)
        assertTrue(row.name.isNotBlank())
    }

    /** Alone it offers no deletion of an index; with another document only that one is asked about. */
    @Test fun thePagesHaveNoSearchIndexToDelete() {
        val pages = DocRowMapper(downloads, listOf(KnowledgeGraphBookManager.book)).toDocRow(KnowledgeGraphBookManager.book)
        val other = pages.copy(docId = "Other", name = "Other book", searchable = true)
        assertFalse(anySelectedSearchable(listOf(pages, other), setOf(initials)))
        assertTrue(anySelectedSearchable(listOf(pages, other), setOf(initials, "Other")))
        val deleted = mutableListOf<String>()
        val controller = DocumentSelectionController(
            langComparator = compareBy { it.displayName }, onSelect = {}, onDelete = {}, onAbout = {}, onUnlock = {}, onStickyLanguage = {},
            onConfirmDeleteIndex = { deleted += it }, scope = CoroutineScope(Job() + Dispatchers.Unconfined),
        )
        controller.setDocuments(listOf(pages, other))
        controller.enterSelection()
        controller.toggle(initials)
        controller.toggle("Other")
        controller.deleteIndex()
        controller.confirmDialog()
        assertEquals(listOf("Other"), deleted)
    }
}
