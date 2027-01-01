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

package net.bible.sharedui.navigation

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import net.bible.android.control.document.DocumentChanges
import net.bible.service.sword.knowledgegraph.knowledgeGraphLanguage
import net.bible.sharedcore.event.Events
import net.bible.sharedlogic.knowledgegraph.KgAvailability
import net.bible.sharedlogic.knowledgegraph.KgEntitySummary
import net.bible.sharedlogic.knowledgegraph.KgKey
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph

data class KgChooserRow(
    /** Unique in the list; in the tree it is the way of keys from the top. */
    val id: String,
    val ref: KgEntitySummary,
    val depth: Int = 0,
    /** Null when there is nothing to expand. */
    val isExpanded: Boolean? = null,
)

data class KgChooserState(
    val isAvailable: Boolean,
    /** True until the first result. Later the old rows stay while a query runs. */
    val isLoading: Boolean,
    /** The types to offer as filters. */
    val types: List<String>,
    /** The chosen type, null for all. */
    val type: String?,
    val query: String,
    val rows: List<KgChooserRow>,
    /** The rows are the theme tree. */
    val isTree: Boolean,
    /** When a list in [rows] is cut: how many of it are there. */
    val cutAt: Int?,
    /** The query and type that [rows] belong to. */
    val shown: Pair<String, String?>?,
)

/** The most results of a typed search that are listed. Without a search all are. */
internal const val RESULT_LIMIT = 200

/** The most themes listed at the top, and directly below one theme. */
internal const val THEME_LIMIT = 500

/** The longest text that is searched for, in characters. */
internal const val QUERY_LIMIT = 200

/** [text] up to [QUERY_LIMIT]: it is saved with the screen, and Android crashes an app that saves too much. */
internal fun cutQuery(text: String): String {
    if (text.length <= QUERY_LIMIT) return text
    return text.take(if (text[QUERY_LIMIT - 1].isHighSurrogate()) QUERY_LIMIT - 1 else QUERY_LIMIT)
}

/** Browsing and searching the entities of the knowledge graph. Nothing is read before [run]. */
class KnowledgeGraphChooserController(
    private val graph: KnowledgeGraph,
    private val language: () -> String = ::knowledgeGraphLanguage,
    private val changes: () -> Events<Unit> = { DocumentChanges.knowledgeGraphChanged },
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** What the rows must show. [version] grows when the graph may have changed. */
    private data class Request(
        val query: String = "",
        val type: String? = null,
        val expanded: Set<String> = emptySet(),
        val version: Int = 0,
    )

    private class Level(val themes: List<KgEntitySummary>, val isCut: Boolean)

    private class Result(val rows: List<KgChooserRow>, val isTree: Boolean = false, val cutAt: Int? = null)

    private val requests = MutableStateFlow(Request())

    private val mutableState = MutableStateFlow(
        KgChooserState(
            isAvailable = graph.availability.value is KgAvailability.Available,
            isLoading = true,
            types = typesOf(graph.availability.value),
            type = null,
            query = "",
            rows = emptyList(),
            isTree = false,
            cutAt = null,
            shown = null,
        )
    )
    val state: StateFlow<KgChooserState> = mutableState.asStateFlow()

    fun setQuery(text: String) {
        val q = cutQuery(text)
        mutableState.update { it.copy(query = q) }
        requests.update { it.copy(query = q) }
    }

    fun setType(type: String?) {
        mutableState.update { it.copy(type = type) }
        requests.update { it.copy(type = type) }
    }

    fun toggle(rowId: String) {
        if (state.value.rows.none { it.id == rowId && it.isExpanded != null }) return
        requests.update { it.copy(expanded = if (rowId in it.expanded) it.expanded - rowId else it.expanded + rowId) }
    }

    /** What the reader has typed, chosen and opened, for [restore]. */
    fun save(): List<String?> = requests.value.let { listOf(it.query, it.type) + it.expanded }

    /** Brings back what [save] gave, before [run]. */
    fun restore(saved: List<String?>) {
        setQuery(saved[0].orEmpty())
        setType(saved[1])
        requests.update { it.copy(expanded = saved.drop(2).filterNotNull().toSet()) }
    }

    /** Works until cancelled. */
    suspend fun run() {
        val subscription = changes().subscribe { reload() }
        try {
            reload() // changes while not running were missed
            // The themes below each theme (null: the top ones), for one version of the graph.
            val levels = mutableMapOf<String?, Level>()
            var levelsVersion = -1
            requests.collectLatest { request ->
                val availability = graph.availability.value
                val types = typesOf(availability)
                if (request.type != null && request.type !in types) {
                    if (requests.compareAndSet(request, request.copy(type = null))) {
                        mutableState.update { it.copy(type = null) }
                    }
                    return@collectLatest
                }
                val result = if (availability !is KgAvailability.Available) Result(emptyList()) else {
                    withContext(dispatcher) {
                        if (levelsVersion != request.version) {
                            levels.clear()
                            levelsVersion = request.version
                        }
                        find(request, levels)
                    }
                }
                // The cancellation by a newer request may not have arrived yet.
                if (requests.value != request) return@collectLatest
                mutableState.update {
                    it.copy(
                        isAvailable = availability is KgAvailability.Available,
                        isLoading = false,
                        types = types,
                        rows = result.rows,
                        isTree = result.isTree,
                        cutAt = result.cutAt,
                        shown = request.query.ifBlank { "" } to request.type,
                    )
                }
            }
        } finally {
            subscription.cancel()
        }
    }

    private fun reload() = requests.update { it.copy(version = it.version + 1) }

    private fun typesOf(availability: KgAvailability): List<String> {
        val present = (availability as? KgAvailability.Available)?.types.orEmpty()
        return TYPES.filter { it in present }
    }

    private suspend fun find(request: Request, levels: MutableMap<String?, Level>): Result {
        val lang = language()
        if (request.type == THEME && request.query.isBlank()) {
            return tree(request.expanded, levels, lang)
        }
        val types = setOfNotNull(request.type)
        if (request.query.isBlank()) {
            // All are listed. A limit would save only the summaries of the rest: all names are read and sorted in any case.
            return Result(graph.search("", types, lang, Int.MAX_VALUE).distinctBy { it.key }.map { KgChooserRow(it.key, it) })
        }
        val found = graph.search(request.query, types, lang, RESULT_LIMIT + 1)
        val rows = found.take(RESULT_LIMIT).distinctBy { it.key }.map { KgChooserRow(it.key, it) }
        return Result(rows, cutAt = RESULT_LIMIT.takeIf { found.size > it })
    }

    private suspend fun tree(
        expanded: Set<String>,
        levels: MutableMap<String?, Level>,
        lang: String,
    ): Result {
        val rows = mutableListOf<KgChooserRow>()
        var isCut = false

        suspend fun level(parent: String?): Level {
            currentCoroutineContext().ensureActive()
            return levels.getOrPut(parent) { themes(parent, lang) }
        }

        suspend fun add(themes: List<KgEntitySummary>, path: List<String>, ofCutLevel: Boolean) {
            if (ofCutLevel) isCut = true
            for (theme in themes) {
                val way = path + theme.key
                val id = way.joinToString(ID_SEPARATOR)
                // The data can have cycles.
                val level = level(theme.key)
                val below = level.themes.filter { it.key !in way }
                val isExpanded = if (below.isEmpty()) null else id in expanded
                rows += KgChooserRow(id, theme, path.size, isExpanded)
                if (isExpanded == true) add(below, way, level.isCut)
            }
        }

        level(null).let { add(it.themes, emptyList(), it.isCut) }
        return Result(rows, isTree = true, cutAt = THEME_LIMIT.takeIf { isCut })
    }

    /** The themes directly below [parent], or the top ones. */
    private fun themes(parent: String?, lang: String): Level {
        val key = if (parent == null) KgKey.Start else KgKey.Entity(parent)
        val section = if (parent == null) "themes" else "narrower"
        val found = graph.rows(key, section, 0, THEME_LIMIT + 1, lang)
        return Level(found.take(THEME_LIMIT).mapNotNull { it.ref }.distinctBy { it.key }, isCut = found.size > THEME_LIMIT)
    }

    private companion object {
        const val THEME = "theme"
        val TYPES = listOf("person", "place", "event", THEME, "group", "being", "thing")
        const val ID_SEPARATOR = "\u001F"
    }
}
