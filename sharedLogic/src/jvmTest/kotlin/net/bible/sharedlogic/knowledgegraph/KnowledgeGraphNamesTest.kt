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

import kotlinx.coroutines.runBlocking
import net.bible.android.database.DbDate
import net.bible.android.database.IdType
import net.bible.android.database.WorkspaceEntities
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookManager
import net.bible.service.sword.knowledgegraph.KnowledgeGraphNames
import net.bible.sharedlogic.platform.PlatformLocales
import net.bible.sharedlogic.platform.desktop.DesktopPlatformLocales
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.util.concurrent.CountDownLatch
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** What [KnowledgeGraphNames] asks of the graph, and what it keeps. */
class KnowledgeGraphNamesTest {
    private val asked = mutableListOf<Set<String>>()
    private var answer: (Collection<String>) -> Map<String, String>? = { keys -> keys.associateWith { "name of $it" } }
    private val names = KnowledgeGraphNames {
        object : KnowledgeGraph by KnowledgeGraphService(addons = { emptyList() }) {
            override fun names(entities: Collection<String>, lang: String): Map<String, String>? {
                asked += entities.toSet()
                return answer(entities)
            }
        }
    }
    private val limit = knowledgeGraphReadLimit

    @BeforeTest fun setUp() {
        startKoin { modules(module { single<PlatformLocales> { DesktopPlatformLocales(languageTagProvider = { "en" }) } }) }
    }

    @AfterTest fun tearDown() {
        knowledgeGraphReadLimit = limit
        stopKoin()
    }

    private fun item(document: String, key: String) = WorkspaceEntities.HistoryItem(IdType(), DbDate(1), document, key, null)

    /** One read for all, and only for pages of the graph that are about an entity. */
    @Test fun theNamesOfAWorkspaceAreReadAtOnce() = runBlocking {
        val graph = KnowledgeGraphBookManager.INITIALS
        val history = listOf("entity/a", "tree/b", "map/entity/c", "timeline/entity/a", "timeline/all", "start", "verse/1001001-1001002")
        names.loadFor(listOf(null), history.map { item(graph, it) } + item("KJV", "entity/d"))
        assertEquals(listOf(setOf("a", "b", "c")), asked)
        assertEquals("name of c", names["c"])
        names.loadFor(emptyList(), listOf(item("KJV", "Gen.1.1")))
        assertEquals(1, asked.size)
    }

    @Test fun aFailedReadIsTriedAgainAndAMissingNameIsNot() = runBlocking {
        answer = { null }
        assertFalse(names.load(listOf("a")))
        answer = { emptyMap() }
        assertFalse(names.load(listOf("a")))
        assertFalse(names.load(listOf("a")))
        assertEquals(2, asked.size)
    }

    /** The change itself reads nothing, so that it cannot be held up; [KnowledgeGraphNames.load] has the time limit. */
    @Test fun afterAChangeAllNamesAreAskedForUntilTheyAreRead() = runBlocking {
        names.load(listOf("a", "b"))
        answer = { null }
        names.graphChanged()
        assertEquals(1, asked.size)
        assertFalse(names.load(listOf("a")))
        assertEquals("name of a", names["a"], "the old one until there is a new one")
        answer = { keys -> keys.associateWith { "new $it" } }
        assertTrue(names.load(listOf("a")))
        assertEquals("new a" to "new b", names["a"] to names["b"])
        assertFalse(names.load(listOf("a")))
        assertEquals(List(3) { setOf("a", "b") }, asked)
    }

    /** The read after the first change ends last, with the names from before the second. */
    @Test fun ofTwoChangesAtOnceTheLaterOneGivesTheNames() = runBlocking {
        names.load(listOf("a"))
        answer = { keys ->
            answer = { all -> all.associateWith { "newest $it" } }
            runBlocking { change() }
            keys.associateWith { "older $it" }
        }
        change()
        assertEquals("newest a", names["a"])
    }

    /** As the watcher of the installed books does it. */
    private suspend fun change() {
        names.graphChanged()
        names.load(emptyList())
    }

    /** The workspace is loaded without the names. */
    @Test fun aReadThatRunsOutOfMemoryGivesNoNames() = runBlocking {
        answer = { throw OutOfMemoryError("too many names") }
        names.loadFor(emptyList(), listOf(item(KnowledgeGraphBookManager.INITIALS, "entity/a")))
        assertEquals(listOf(setOf("a")), asked)
        assertNull(names["a"])
    }

    @Test fun aSlowReadIsGivenUp() = runBlocking {
        knowledgeGraphReadLimit = 50.milliseconds
        val end = CountDownLatch(1)
        answer = { end.await(); mapOf("a" to "A") }
        try {
            assertFalse(names.load(listOf("a")))
            assertNull(names["a"])
        } finally {
            end.countDown()
        }
    }

    /** The names of the graph before the change are not kept. */
    @Test fun aChangeDuringTheReadReadsAgain() = runBlocking {
        names.load(listOf("a"))
        var isFirst = true
        answer = { keys ->
            if (isFirst) {
                isFirst = false
                answer = { all -> all.associateWith { "new $it" } }
                names.graphChanged()
                keys.associateWith { "old $it" }
            } else {
                error("replaced above")
            }
        }
        assertTrue(names.load(listOf("b")))
        assertEquals("new a" to "new b", names["a"] to names["b"])
    }

    /** A page without a name has the key in its place. */
    @Test fun aLoadedPageGivesItsName() {
        names.add("a", "a", "en", names.generation)
        assertNull(names["a"])
        names.add("a", "A", "en", names.generation)
        assertEquals("A", names["a"])
    }

    /** Its name is that of the graph before the change, and would not be asked for again. */
    @Test fun aPageThatWasReadBeforeAChangeDoesNotGiveItsName() = runBlocking {
        names.load(listOf("a"))
        val before = names.generation
        change()
        names.add("a", "old", "en", before)
        assertEquals("name of a", names["a"])
    }
}
