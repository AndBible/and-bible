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

@file:OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)

package net.bible.sharedui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import net.bible.sharedcore.event.EventSource
import net.bible.sharedcore.event.Events
import net.bible.sharedcore.event.Subscription
import net.bible.sharedlogic.knowledgegraph.KgAvailability
import net.bible.sharedlogic.knowledgegraph.KgEntitySummary
import net.bible.sharedlogic.knowledgegraph.KgItem
import net.bible.sharedlogic.knowledgegraph.KgKey
import net.bible.sharedlogic.knowledgegraph.KgVerseNames
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraphService
import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val FIXTURE = "../sharedLogic/src/commonTest/resources/knowledge-graph/knowledge-graph.sqlite3"

/** The fixture graph while [installed]. */
private class Installation(var installed: Boolean = true) {
    val graph = KnowledgeGraphService {
        if (installed) listOf(KnowledgeGraphAddon("Graph", FIXTURE)) else emptyList()
    }.also { it.refresh() }
}

private fun theme(name: String) = KgEntitySummary("theme:$name", "theme", name, null)
private fun person(name: String) = KgEntitySummary("person:$name", "person", name, null)
private fun item(ref: KgEntitySummary) = KgItem(ref, null, null, null, "stated", null, emptyMap())

/** A graph of the test's own making. [children] maps a theme's name to those below it, null to the top themes. */
private class FakeGraph(
    types: Set<String> = setOf("person", "theme"),
) : KnowledgeGraph by Installation(installed = false).graph {
    override val availability = MutableStateFlow<KgAvailability>(KgAvailability.Available(types, emptySet(), "1"))
    var children: Map<String?, List<String>> = emptyMap()
    var found: (String) -> List<KgEntitySummary> = { emptyList() }

    override fun rows(key: KgKey, section: String, offset: Int, limit: Int, lang: String, names: KgVerseNames?): List<KgItem> {
        val parent = (key as? KgKey.Entity)?.key?.removePrefix("theme:")
        return children[parent].orEmpty().drop(offset).take(limit).map { item(theme(it)) }
    }

    override fun search(query: String, types: Set<String>, lang: String, limit: Int) = found(query).take(limit)
}

private class CountedEvents(private val source: EventSource<Unit> = EventSource()) : Events<Unit> by source {
    var subscribers = 0
    fun emit() = source.emit(Unit)
    override fun subscribe(handler: (Unit) -> Unit): Subscription {
        subscribers++
        val subscription = source.subscribe(handler)
        return Subscription { subscribers--; subscription.cancel() }
    }
}

private val KnowledgeGraphChooserController.names get() = state.value.rows.map { it.ref.name }

/** The tree as "name", indented by depth, with + for a closed and - for an open theme. */
private val KnowledgeGraphChooserController.tree
    get() = state.value.rows.map {
        "  ".repeat(it.depth) + it.ref.name + when (it.isExpanded) { true -> " -"; false -> " +"; null -> "" }
    }

private fun KnowledgeGraphChooserController.toggleFirst(name: String) = toggle(state.value.rows.first { it.ref.name == name }.id)

class KnowledgeGraphChooserTest {
    private val events = CountedEvents()

    private fun TestScope.controller(graph: KnowledgeGraph): KnowledgeGraphChooserController {
        val controller = KnowledgeGraphChooserController(graph, { "en" }, { events }, StandardTestDispatcher(testScheduler))
        backgroundScope.launch(StandardTestDispatcher(testScheduler)) { controller.run() }
        runCurrent()
        return controller
    }

    private fun TestScope.query(controller: KnowledgeGraphChooserController, query: String) {
        controller.setQuery(query)
        runCurrent()
    }

    private fun TestScope.type(controller: KnowledgeGraphChooserController, type: String?) {
        controller.setType(type)
        runCurrent()
    }

    @Test fun startsWithAllEntitiesFromTheStartOfTheAlphabet() = runTest {
        val controller = controller(Installation().graph)
        val state = controller.state.value
        assertTrue(state.isAvailable)
        assertFalse(state.isLoading)
        assertFalse(state.isTree)
        assertNull(state.cutAt)
        assertEquals("" to null, state.shown)
        assertEquals(listOf("person", "place", "event", "theme", "group", "being", "thing"), state.types)
        assertEquals(22, state.rows.size)
        assertEquals(listOf("Alef", "Alef the smith", "Bet", "Black Tarn"), controller.names.take(4))
    }

    @Test fun namesThatStartWithTheQueryComeFirstThenTheAlphabet() = runTest {
        val controller = controller(Installation().graph)
        query(controller, "b")
        assertEquals(listOf("Bet", "Black Tarn", "The bell", "The bell feast"), controller.names)
        query(controller, "alef")
        assertEquals(listOf("Alef", "Alef the smith"), controller.names)
    }

    @Test fun findsByAliasAndByALaterWord() = runTest {
        val controller = controller(Installation().graph)
        query(controller, "alfon")
        assertEquals(listOf("Alef"), controller.names)
        query(controller, "tarn")
        assertEquals(listOf("Black Tarn"), controller.names)
    }

    @Test fun theChipFilters() = runTest {
        val controller = controller(Installation().graph)
        type(controller, "place")
        assertEquals(listOf("Black Tarn", "Holm", "Reed Ford"), controller.names)
        assertEquals("" to "place", controller.state.value.shown)
        query(controller, "ho")
        assertEquals(listOf("Holm"), controller.names)
        type(controller, null)
        assertEquals(listOf("Holm", "The homeward walk"), controller.names)
    }

    @Test fun chipsAreOnlyTheKnownTypesOfTheGraph() = runTest {
        val controller = controller(FakeGraph(types = setOf("relic", "thing", "person")))
        assertEquals(listOf("person", "thing"), controller.state.value.types)
    }

    @Test fun queryAndChipAreEchoedAtOnce() = runTest {
        val controller = controller(Installation().graph)
        controller.setQuery("ho")
        controller.setType("place")
        assertEquals("ho", controller.state.value.query)
        assertEquals("place", controller.state.value.type)
        assertEquals("" to null, controller.state.value.shown)
        assertEquals(22, controller.state.value.rows.size)
        assertFalse(controller.state.value.isLoading)
    }

    @Test fun themesWithoutAQueryAreATree() = runTest {
        val controller = controller(Installation().graph)
        type(controller, "theme")
        assertTrue(controller.state.value.isTree)
        assertEquals(listOf("Craft +"), controller.tree)
        controller.toggleFirst("Craft")
        runCurrent()
        assertEquals(listOf("Craft -", "  Forging", "  Music"), controller.tree)
        query(controller, "  ")
        assertTrue(controller.state.value.isTree, "blank counts as empty")
        assertEquals("" to "theme", controller.state.value.shown, "a blank query is the same list: no scroll to the top")
        query(controller, "mu")
        assertFalse(controller.state.value.isTree)
        assertEquals(listOf("Music"), controller.names)
        query(controller, "")
        type(controller, null)
        type(controller, "theme")
        assertEquals(listOf("Craft -", "  Forging", "  Music"), controller.tree, "stays expanded")
        controller.toggleFirst("Craft")
        runCurrent()
        assertEquals(listOf("Craft +"), controller.tree)
    }

    @Test fun aThemeIsShownUnderEachParentAndNeverBelowItself() = runTest {
        val graph = FakeGraph().apply {
            children = mapOf(null to listOf("a", "b"), "a" to listOf("c"), "b" to listOf("c"), "c" to listOf("a", "c"))
        }
        val controller = controller(graph)
        type(controller, "theme")
        for (name in listOf("a", "b")) {
            controller.toggleFirst(name)
            runCurrent()
        }
        assertEquals(listOf("a -", "  c", "b -", "  c +"), controller.tree)
        controller.toggle(controller.state.value.rows.last().id)
        runCurrent()
        assertEquals(listOf("a -", "  c", "b -", "  c -", "    a"), controller.tree)
        val ids = controller.state.value.rows.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test fun aSearchShowsTheFirstTwoHundredAndBrowsingAll() = runTest {
        val graph = FakeGraph().apply { found = { query -> List(if (query == "x") 200 else 300) { person("$it") } } }
        val controller = controller(graph)
        for (blank in listOf("", "  ")) {
            query(controller, blank)
            assertEquals(300, controller.state.value.rows.size)
            assertNull(controller.state.value.cutAt)
        }
        query(controller, "x")
        assertEquals(200, controller.state.value.rows.size)
        assertNull(controller.state.value.cutAt)
        query(controller, "y")
        assertEquals(200, controller.state.value.rows.size)
        assertEquals(200, controller.state.value.cutAt)
        assertEquals("199", controller.names.last())
    }

    @Test fun aCutLevelOfTheThemesIsToldWhileItIsShown() = runTest {
        val graph = FakeGraph().apply {
            children = mapOf(null to listOf("a", "b"), "a" to List(501) { "a$it" }, "b" to List(500) { "b$it" })
        }
        val controller = controller(graph)
        type(controller, "theme")
        assertNull(controller.state.value.cutAt)
        controller.toggleFirst("b")
        runCurrent()
        assertEquals(502, controller.state.value.rows.size)
        assertNull(controller.state.value.cutAt)
        controller.toggleFirst("a")
        runCurrent()
        assertEquals(1002, controller.state.value.rows.size)
        assertEquals(500, controller.state.value.cutAt)
        graph.children = mapOf(null to List(501) { "$it" })
        events.emit()
        runCurrent()
        assertEquals(500, controller.state.value.rows.size)
        assertEquals(500, controller.state.value.cutAt)
    }

    @Test fun anOutdatedQueryIsNeverPublishedAndNoneRunsOnTheCallersThread() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val threads = mutableListOf<Thread>()
        var running = 0
        var mostRunning = 0
        val graph = FakeGraph().apply {
            found = { query ->
                synchronized(threads) { threads += Thread.currentThread(); running++; mostRunning = maxOf(mostRunning, running) }
                if (query == "slow") {
                    entered.complete(Unit)
                    release.await(10, TimeUnit.SECONDS)
                }
                synchronized(threads) { running-- }
                listOf(person(query))
            }
        }
        val controller = KnowledgeGraphChooserController(graph, { "en" }, { events }, Dispatchers.Default)
        val published = mutableListOf<Pair<String, String?>?>()
        val collector = launch(Dispatchers.Unconfined) {
            controller.state.collect { synchronized(published) { published += it.shown } }
        }
        val worker = launch { controller.run() }
        withTimeout(10_000) {
            controller.state.first { !it.isLoading }
            controller.setQuery("slow")
            entered.await()
            controller.setQuery("fast")
            release.countDown()
            controller.state.first { it.shown?.first == "fast" }
        }
        worker.cancelAndJoin()
        collector.cancelAndJoin()
        assertFalse(published.any { it?.first == "slow" })
        assertEquals(listOf("fast"), controller.names)
        assertEquals(1, mostRunning)
        for (thread in threads) assertNotEquals(Thread.currentThread(), thread)
    }

    @Test fun theModuleCanBeRemovedAndInstalledWhileOpen() = runTest {
        val installation = Installation(installed = false)
        val controller = controller(installation.graph)
        var state = controller.state.value
        assertFalse(state.isAvailable)
        assertFalse(state.isLoading)
        assertEquals(emptyList(), state.types)
        assertEquals(emptyList(), state.rows)

        installation.installed = true
        installation.graph.refresh()
        events.emit()
        runCurrent()
        assertTrue(controller.state.value.isAvailable)
        assertEquals(22, controller.state.value.rows.size)

        type(controller, "place")
        query(controller, "ho")
        installation.installed = false
        installation.graph.refresh()
        events.emit()
        runCurrent()
        state = controller.state.value
        assertFalse(state.isAvailable)
        assertEquals(emptyList(), state.types)
        assertEquals(emptyList(), state.rows)
        assertNull(state.type)
        assertEquals("ho", state.query)
    }

    @Test fun theModuleCanBeRemovedWhileAQueryIsInFlight() = runBlocking {
        val installation = Installation()
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val graph = object : KnowledgeGraph by installation.graph {
            override fun search(query: String, types: Set<String>, lang: String, limit: Int): List<KgEntitySummary> {
                if (query == "slow") {
                    entered.complete(Unit)
                    release.await(10, TimeUnit.SECONDS)
                }
                return installation.graph.search(query, types, lang, limit)
            }
        }
        val controller = KnowledgeGraphChooserController(graph, { "en" }, { events }, Dispatchers.Default)
        val worker = launch { controller.run() }
        withTimeout(10_000) {
            controller.state.first { !it.isLoading }
            controller.setQuery("slow")
            entered.await()
            installation.installed = false
            installation.graph.refresh()
            events.emit()
            release.countDown()
            controller.state.first { !it.isAvailable && it.shown?.first == "slow" }
        }
        assertTrue(worker.isActive)
        assertEquals(emptyList(), controller.state.value.rows)
        assertFalse(controller.state.value.isLoading)
        worker.cancelAndJoin()
    }

    @Test fun aSupersededQueryThatHasNotStartedIsNeverRun() = runTest {
        val searched = mutableListOf<String>()
        val graph = FakeGraph().apply { found = { searched += it; listOf(person("p")) } }
        // The reads wait here until the test runs them.
        val reads = ArrayDeque<Runnable>()
        val held = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { reads.addLast(block) }
        }
        val controller = KnowledgeGraphChooserController(graph, { "en" }, { events }, held)
        backgroundScope.launch(StandardTestDispatcher(testScheduler)) { controller.run() }
        fun settle() {
            runCurrent()
            while (reads.isNotEmpty()) {
                reads.removeFirst().run()
                runCurrent()
            }
        }
        settle()
        controller.setQuery("a")
        runCurrent()
        assertEquals(1, reads.size, "the read of \"a\" is waiting")
        controller.setQuery("b")
        settle()
        assertEquals(listOf("", "b"), searched)
        assertEquals("b" to null, controller.state.value.shown)
    }

    @Test fun aReplacedModuleIsReadAgain() = runTest {
        val graph = FakeGraph().apply { children = mapOf(null to listOf("a"), "a" to listOf("b")) }
        val controller = controller(graph)
        type(controller, "theme")
        controller.toggleFirst("a")
        runCurrent()
        graph.children = mapOf(null to listOf("a"), "a" to listOf("c"))
        events.emit()
        runCurrent()
        assertEquals(listOf("a -", "  c"), controller.tree)
    }

    @Test fun aChosenTypeThatIsGoneBecomesAll() = runTest {
        val graph = FakeGraph().apply { found = { listOf(person("p")) } }
        val controller = controller(graph)
        type(controller, "theme")
        graph.availability.value = KgAvailability.Available(setOf("person"), emptySet(), "2")
        events.emit()
        runCurrent()
        val state = controller.state.value
        assertNull(state.type)
        assertEquals("" to null, state.shown)
        assertFalse(state.isTree)
        assertEquals(listOf("p"), controller.names)
    }

    /** What is typed is saved with the screen, and Android limits how much an app can save. */
    @Test fun aHugeTextIsCutWhereItIsSetAndSaved() = runTest {
        val controller = controller(Installation().graph)
        query(controller, "x".repeat(100_000))
        assertEquals(QUERY_LIMIT, controller.state.value.query.length)
        assertEquals(QUERY_LIMIT, controller.save().first()!!.length)
        // Not through the middle of a surrogate pair.
        query(controller, "x".repeat(QUERY_LIMIT - 1) + "\uD83D\uDE00")
        assertEquals("x".repeat(QUERY_LIMIT - 1), controller.state.value.query)
    }

    @Test fun listensBeforeTheFirstLoadAndStopsWhenCancelled() = runTest {
        var reads = 0
        val graph = FakeGraph().apply {
            found = {
                if (reads++ == 0) events.emit()
                listOf(person("$reads"))
            }
        }
        val controller = KnowledgeGraphChooserController(graph, { "en" }, { events }, StandardTestDispatcher(testScheduler))
        val worker = launch(StandardTestDispatcher(testScheduler)) { controller.run() }
        runCurrent()
        assertEquals(listOf("2"), controller.names)
        assertEquals(1, events.subscribers)
        worker.cancelAndJoin()
        assertEquals(0, events.subscribers)
    }

    // Screen

    private val strings = iosStrings("en")

    private fun ComposeUiTest.mount(content: @Composable () -> Unit) = setContent {
        CompositionLocalProvider(LocalStrings provides strings) { AbTheme(darkTheme = false) { content() } }
    }

    private val selected = mutableListOf<KgKey>()

    /** The screen on a controller, as its host runs it. */
    private fun ComposeUiTest.show(graph: KnowledgeGraph): KnowledgeGraphChooserController {
        val controller = KnowledgeGraphChooserController(graph, { "en" }, { events }, Dispatchers.Unconfined)
        mount {
            LaunchedEffect(controller) { controller.run() }
            val state by controller.state.collectAsState()
            KnowledgeGraphChooserScreen(
                "Knowledge graph", state, controller::setQuery, controller::setType, controller::toggle,
                onSelect = { selected += it }, onBack = {},
            )
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.count(text: String) = onAllNodesWithText(text).fetchSemanticsNodes().size
    private fun ComposeUiTest.scrollTo(text: String) = onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
    private fun ComposeUiTest.click(text: String) {
        onNodeWithText(text).performClick()
        waitForIdle()
    }

    @Test fun selectingAResultGivesItsKey() = runComposeUiTest {
        show(Installation().graph)
        onNode(hasSetTextAction()).performTextInput("alfon")
        waitForIdle()
        onNodeWithText("Person · Herdsman of Holm, son of Bet, who gave the bell.").assertIsDisplayed()
        click("Alef")
        assertEquals(listOf<KgKey>(KgKey.Entity("person:alef")), selected)
    }

    /** The field saves its text too, and must show what is searched for. */
    @Test fun theFieldTakesNoMoreThanIsSearchedFor() = runComposeUiTest {
        show(Installation().graph)
        val field = onNode(hasSetTextAction())
        fun length(): Int {
            waitForIdle()
            return field.fetchSemanticsNode().config[SemanticsProperties.EditableText].length
        }
        field.performTextInput("x".repeat(QUERY_LIMIT + 100))
        assertEquals(QUERY_LIMIT, length())
        field.performTextInput("y") // one more changes nothing in the controller
        assertEquals(QUERY_LIMIT, length())
    }

    @Test fun chipsAndTheTree() = runComposeUiTest {
        show(Installation().graph)
        click("Themes")
        onNodeWithText("Themes").assertIsSelected()
        click("Craft")
        assertEquals(listOf<KgKey>(KgKey.Entity("theme:craft")), selected)
        assertEquals(0, count("Music"), "a tap on the row does not expand")
        onNodeWithContentDescription("Expand Craft").performClick()
        waitForIdle()
        onNodeWithText("Music").assertIsDisplayed()
        onNodeWithText("Bells and songs.").assertIsDisplayed()
        assertEquals(1, selected.size, "the button only toggles")
        assertEquals(1, onAllNodesWithContentDescription("Collapse Craft").fetchSemanticsNodes().size)
        onNodeWithContentDescription("Collapse Craft").performClick()
        waitForIdle()
        assertEquals(0, count("Music"))
    }

    @Test fun aScreenReaderIsToldTheLevelOfAThemeAndWhetherItIsOpen() = runComposeUiTest {
        show(Installation().graph)
        click("Themes")
        fun row(name: String) = onNodeWithText(name).fetchSemanticsNode().config
        assertEquals("Level 1", row("Craft")[SemanticsProperties.StateDescription])
        assertTrue(SemanticsActions.Expand in row("Craft"))
        assertFalse(SemanticsActions.Collapse in row("Craft"))
        onNodeWithText("Craft").performSemanticsAction(SemanticsActions.Expand)
        waitForIdle()
        assertTrue(SemanticsActions.Collapse in row("Craft"))
        assertFalse(SemanticsActions.Expand in row("Craft"))
        assertEquals("Level 2", row("Music")[SemanticsProperties.StateDescription])
        assertFalse(SemanticsActions.Expand in row("Music") || SemanticsActions.Collapse in row("Music"))
    }

    private val chipNames = listOf("All", "People", "Places", "Events", "Themes", "Groups", "Spiritual beings", "Things")

    /** The screen as wide as a phone. */
    private fun ComposeUiTest.showNarrow(
        type: String? = null,
        direction: LayoutDirection = LayoutDirection.Ltr,
        fontScale: Float = 1f,
        width: Dp = 360.dp,
    ) {
        val controller = KnowledgeGraphChooserController(Installation().graph, { "en" }, { events }, Dispatchers.Unconfined)
        controller.restore(listOf("", type))
        mount {
            LaunchedEffect(controller) { controller.run() }
            val state by controller.state.collectAsState()
            CompositionLocalProvider(
                LocalLayoutDirection provides direction,
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
            ) {
                Box(Modifier.size(width, 640.dp)) {
                    KnowledgeGraphChooserScreen(
                        "Knowledge graph", state, controller::setQuery, controller::setType, controller::toggle,
                        onSelect = { selected += it }, onBack = {},
                    )
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.chip(name: String) = onNode(hasText(name) and isSelectable())
    private fun SemanticsNodeInteraction.whole() = fetchSemanticsNode().let { Rect(it.positionInRoot, it.size.toSize()) }
    private fun ComposeUiTest.hasMore(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.assertWhollyVisible(name: String) {
        waitForIdle()
        val chip = chip(name)
        assertEquals(chip.whole(), chip.fetchSemanticsNode().boundsInRoot, "$name is cut")
        for (tag in listOf(CHIPS_BEFORE, CHIPS_AFTER).filter { hasMore(it) }) {
            assertFalse(chip.whole().overlaps(onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot), "$name is under $tag")
        }
    }

    @Test fun theChipsAreOneRowThatStaysWhileTheListScrolls() = runComposeUiTest {
        showNarrow()
        assertEquals(1, chipNames.map { chip(it).whole().top }.distinct().size)
        scrollTo("The homeward walk")
        onNodeWithText("Alef").assertDoesNotExist()
        assertWhollyVisible("All")
        onNode(hasSetTextAction()).assertIsDisplayed()
    }

    @Test fun theRowOfChipsSaysOnWhichSidesItGoesOn() = runComposeUiTest {
        showNarrow()
        assertFalse(hasMore(CHIPS_BEFORE))
        assertTrue(hasMore(CHIPS_AFTER))
        onNodeWithTag(CHIPS_AFTER).performClick()
        waitForIdle()
        assertTrue(hasMore(CHIPS_BEFORE))
        repeat(3) {
            if (hasMore(CHIPS_AFTER)) onNodeWithTag(CHIPS_AFTER).performClick()
            waitForIdle()
        }
        assertFalse(hasMore(CHIPS_AFTER))
        assertWhollyVisible("Things")
        repeat(3) {
            if (hasMore(CHIPS_BEFORE)) onNodeWithTag(CHIPS_BEFORE).performClick()
            waitForIdle()
        }
        assertFalse(hasMore(CHIPS_BEFORE))
        assertWhollyVisible("All")
    }

    @Test fun theRowScrollsAlsoWhenTheSwipeStartsOnAnArrow() = runComposeUiTest {
        showNarrow()
        onNodeWithTag(CHIPS_AFTER).performTouchInput { swipe(center, center - Offset(200f, 0f)) }
        waitForIdle()
        assertTrue(hasMore(CHIPS_BEFORE))
        onNodeWithTag(CHIPS_BEFORE).performTouchInput { swipe(center, center + Offset(300f, 0f)) }
        waitForIdle()
        assertFalse(hasMore(CHIPS_BEFORE))
    }

    @Test fun aRowOfChipsThatFitsSaysNothing() = runComposeUiTest {
        showNarrow(width = 1000.dp)
        assertWhollyVisible("Things")
        assertFalse(hasMore(CHIPS_BEFORE) || hasMore(CHIPS_AFTER))
    }

    @Test fun theChosenChipIsVisibleWhenTheScreenComesBack() = runComposeUiTest {
        showNarrow(type = "thing")
        assertWhollyVisible("Things")
        assertTrue(hasMore(CHIPS_BEFORE))
    }

    @Test fun theChosenChipIsVisibleInTheMiddleOfTheRow() = runComposeUiTest {
        showNarrow(type = "theme")
        assertWhollyVisible("Themes")
    }

    @Test fun theChosenChipIsVisibleFromRightToLeft() = runComposeUiTest {
        showNarrow(type = "thing", direction = LayoutDirection.Rtl)
        assertWhollyVisible("Things")
        assertTrue(chip("Things").whole().left < chip("Groups").whole().left)
        assertTrue(onNodeWithTag(CHIPS_BEFORE).fetchSemanticsNode().boundsInRoot.left > 180)
    }

    @Test fun theChosenChipIsVisibleInALargeFont() = runComposeUiTest {
        showNarrow(type = "group", fontScale = 2f)
        assertWhollyVisible("Groups")
    }

    @Test fun aChipThatTheKeyboardReachesIsVisible() = runComposeUiTest {
        showNarrow()
        for (name in chipNames + chipNames.reversed()) {
            chip(name).performSemanticsAction(SemanticsActions.RequestFocus)
            assertWhollyVisible(name)
        }
    }

    /** As on Android with "Disable animations" on. */
    private val instantMotion = object : MotionDurationScale { override val scaleFactor = 0f }

    @Test fun everyChosenChipIsVisibleWithoutAnimations() {
        for (type in listOf(null, "person", "place", "event", "theme", "group", "being", "thing").withIndex()) {
            runComposeUiTest(effectContext = instantMotion) {
                showNarrow(type = type.value, width = 320.dp)
                assertWhollyVisible(chipNames[type.index])
            }
        }
    }

    @Test fun aChipThatTheKeyboardReachesIsVisibleWithoutAnimations() = runComposeUiTest(effectContext = instantMotion) {
        showNarrow(width = 320.dp)
        for (name in chipNames + chipNames.reversed()) {
            chip(name).performSemanticsAction(SemanticsActions.RequestFocus)
            assertWhollyVisible(name)
        }
    }

    /** The arrows are for the eye and the pointer: a screen reader finds all chips without them. */
    @Test fun theArrowsAreNothingToAScreenReader() = runComposeUiTest {
        showNarrow()
        val arrow = onNodeWithTag(CHIPS_AFTER).fetchSemanticsNode()
        assertFalse(SemanticsActions.OnClick in arrow.config)
        assertFalse(SemanticsProperties.ContentDescription in arrow.config)
        for (name in chipNames) chip(name).assertExists()
    }

    @Test fun noMatches() = runComposeUiTest {
        show(Installation().graph)
        onNode(hasSetTextAction()).performTextInput("qqq")
        waitForIdle()
        onNodeWithText("No matches").assertIsDisplayed()
    }

    @Test fun unavailableHasNoChips() = runComposeUiTest {
        show(Installation(installed = false).graph)
        onNodeWithText("The Bible Knowledge Graph is not installed.").assertIsDisplayed()
        assertEquals(0, count("All"))
    }

    @Test fun aCutListSaysSo() = runComposeUiTest {
        show(FakeGraph().apply { found = { List(201) { person("name $it") } } })
        onNode(hasSetTextAction()).performTextInput("n")
        waitForIdle()
        val footer = "Only the first 200 are shown. Type more letters to narrow the list."
        scrollTo(footer)
        onNodeWithText(footer).assertIsDisplayed()
    }

    @Test fun aCutListOfThemesSaysSo() = runComposeUiTest {
        show(FakeGraph().apply { children = mapOf(null to List(501) { "theme $it" }) })
        click("Themes")
        val footer = "Some lists of themes show only their first 500. Search to find the others."
        scrollTo(footer)
        onNodeWithText(footer).assertIsDisplayed()
    }

    @Test fun aCutListWithDuplicatesStillNamesTheLimit() = runComposeUiTest {
        show(FakeGraph().apply { found = { List(201) { person("name ${it / 2}") } } })
        onNode(hasSetTextAction()).performTextInput("n")
        waitForIdle()
        val footer = "Only the first 200 are shown. Type more letters to narrow the list."
        scrollTo(footer)
        onNodeWithText(footer).assertIsDisplayed()
    }

    @Test fun theOldRowsStayWithoutTheLoadingIndicatorWhileAQueryRuns() = runComposeUiTest {
        val entered = List(2) { CountDownLatch(1) }
        val release = List(2) { CountDownLatch(1) }
        val graph = FakeGraph().apply {
            found = { query ->
                val step = if (query == "x") 1 else 0
                entered[step].countDown()
                release[step].await(10, TimeUnit.SECONDS)
                listOf(person(if (step == 0) "old row" else "new row"))
            }
        }
        val controller = KnowledgeGraphChooserController(graph, { "en" }, { events }, Dispatchers.Default)
        mainClock.autoAdvance = false // the indicator animates for ever
        mount {
            LaunchedEffect(controller) { controller.run() }
            val state by controller.state.collectAsState()
            KnowledgeGraphChooserScreen("Knowledge graph", state, {}, {}, {}, {}, {})
        }
        fun indicators() = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
            .fetchSemanticsNodes().size
        mainClock.advanceTimeBy(1000)
        assertTrue(entered[0].await(10, TimeUnit.SECONDS))
        assertEquals(1, indicators(), "the first load shows it, so its absence below means something")
        release[0].countDown()
        mainClock.autoAdvance = true
        waitUntil(timeoutMillis = 10_000) { count("old row") == 1 }

        controller.setQuery("x")
        waitForIdle() // the collector runs on the test thread
        assertTrue(entered[1].await(10, TimeUnit.SECONDS))
        onNodeWithText("old row").assertIsDisplayed()
        assertEquals(0, indicators())
        release[1].countDown()
        waitUntil(timeoutMillis = 10_000) { count("new row") == 1 }
    }

    @Test fun aListAtItsTopStaysThereWhenTheGraphGetsANewFirstEntity() = runComposeUiTest {
        var names = List(50) { "n${it + 10}" }
        show(FakeGraph().apply { found = { names.map { person(it) } } })
        onNodeWithText("n10").assertIsDisplayed()
        names = listOf("first") + names
        events.emit()
        waitForIdle()
        onNodeWithText("first").assertIsDisplayed()
    }

    @Test fun newResultsStartAtTheTopAndTogglingDoesNotScroll() = runComposeUiTest {
        val names = List(40) { "theme $it" }
        val graph = FakeGraph().apply {
            children = mapOf(null to names, "theme 30" to listOf("child"))
            found = { query -> List(40) { person("$query row $it") } + person("last") }
        }
        val controller = show(graph)
        controller.setType("theme")
        waitForIdle()
        scrollTo("theme 30")
        onNodeWithContentDescription("Expand theme 30").performClick()
        waitForIdle()
        onNodeWithText("theme 30").assertIsDisplayed()
        onNodeWithText("child").assertExists()
        assertEquals(0, count("theme 0"))

        controller.setType(null)
        waitForIdle()
        scrollTo("last")
        controller.setQuery("x")
        waitForIdle()
        onNodeWithText("x row 0").assertIsDisplayed()
    }
}
