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

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.bible.sharedcore.log.Log
import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import net.bible.sharedlogic.platform.KnowledgeGraphLanguageAddon
import kotlin.concurrent.Volatile

sealed interface KgAvailability {
    data object Absent : KgAvailability

    /** [types] and [features] are those of the installed graph that this app knows. */
    data class Available(val types: Set<String>, val features: Set<String>, val datasetVersion: String) : KgAvailability
}

/**
 * The installed Bible knowledge graph. Its functions read a file, and work also when none is installed.
 *
 * In all of them `lang` is the language of the app, a BCP 47 tag. The texts are those of the installed language module for it
 * (`zh-Hant-TW`, else `zh-Hant`, else `zh`), then those of the graph itself in the same order, then the English ones.
 */
interface KnowledgeGraph {
    val availability: StateFlow<KgAvailability>

    /** The initials of the add-on that the graph in use comes from, null when none is installed. */
    val moduleInitials: String? get() = null

    /**
     * The GeoJSON text of the base map of the graph in use, read from its file at every call. Null when there is none or
     * it cannot be read, also when the file is larger than 1,000,000 bytes. The text is unchecked data of the module's
     * author. Never throws, except [CancellationException].
     */
    fun baseMap(): String?

    /**
     * What a tapped word leads to. [verseCodes] are the [KgVerseCodes] of its verse; when they are not exactly one, the verse
     * has no single counterpart in the graph and nothing is found. [strong] is the word's Strong's number in any form that
     * [KgStrongs.normalise] accepts. [occurrence] is the word's 1-based position among the words of the verse with that
     * number, null when it is not known.
     */
    fun lookupWord(verseCodes: List<Int>, strong: String, occurrence: Int?): KgWordResult

    /**
     * The page of [key] with its names and texts in the language [lang], or in English where there are none.
     * Its long sections have only their first rows; [rows] gives all. Never throws, except [CancellationException].
     *
     * [names] writes the verses for the reader. Without it they have their KJVA OSIS ids.
     */
    fun page(key: KgKey, lang: String, names: KgVerseNames? = null): KgPage

    /**
     * At most [limit] rows from the position [offset] of the whole section [section] of the page of [key], in the order of the
     * page. Empty when there is no such page or section, nothing at that position, or when the file cannot be read: an empty answer
     * ends the list, also below its total. [names] are those given to [page].
     */
    fun rows(key: KgKey, section: String, offset: Int, limit: Int, lang: String, names: KgVerseNames? = null): List<KgItem>

    /**
     * The page of [KgKey.Tree] for the entity with the key [entity], with [up] generations of ancestors, [down] of descendants,
     * and with the brothers and sisters when [siblings]. [names] are those given to [page].
     */
    fun tree(entity: String, up: Int, down: Int, siblings: Boolean, lang: String, names: KgVerseNames? = null): KgPage

    /**
     * At most [limit] items of the timeline of [scope] from the position [offset] of the whole timeline. Empty when there is no
     * such timeline, nothing at that position, or when the file cannot be read: an empty answer ends the list, also below
     * its total. [names] are those given to [page].
     */
    fun timelineRows(scope: KgScope, offset: Int, limit: Int, lang: String, names: KgVerseNames? = null): List<KgTimelineItem>

    /**
     * At most [limit] entities of [types] (empty: of all types) with a name in [lang] or English in which a word starts with
     * [query]. Those with a name that itself starts with it come first; otherwise the order is alphabetical. A blank [query]
     * gives all.
     */
    fun search(query: String, types: Set<String>, lang: String, limit: Int): List<KgEntitySummary>

    /**
     * The display names of the entities with the keys [entities], by the key, as [page] gives them. Without those that are not
     * in the graph or have no name; empty when no graph is installed. Null when the graph cannot be read. Reads the file once.
     */
    fun names(entities: Collection<String>, lang: String): Map<String, String>?
}

/**
 * What a tapped word leads to. [entities] and [candidates] are entity keys, in key order and without repetition.
 *
 * [candidates] are all entities that the verse names with this number, also when the word's position picked one of them, so
 * that the others can be offered too. Empty when the result does not come from words that name an entity.
 */
data class KgWordResult(
    val kind: Kind,
    val entities: List<String>,
    val candidates: List<String>,
    /**
     * The word can mean more than one entity here, also when its position picked one of them, and also when it only refers to
     * them and [candidates] is empty. The reader must then be offered the page of [KgKey.Choice].
     */
    val hasOthers: Boolean = false,
    /** The one entity of [Kind.ENTITY] is open to doubt: all that says the word means it is uncertain. */
    val isUncertain: Boolean = false,
    /** The word is a pronoun or a verb that only refers to [entities], and no name of them. */
    val isReferring: Boolean = false,
) {
    enum class Kind {
        /** The one entity to open. */
        ENTITY,

        /** The entities to choose from. */
        CHOICE,

        /** The entities linked to the word itself, normally themes. */
        THEMES,

        NONE,
    }

    companion object {
        val NONE = KgWordResult(Kind.NONE, emptyList(), emptyList())
    }
}

/**
 * The graph of the usable add-on with the newest data, and the texts of its language modules ([languages]). [availability] is `Absent` until the first [refresh], which must
 * also follow every change of the installed books.
 *
 * [addons] and [languages] can take the lock of the installed books, and a thread that holds that one can call [refresh], so
 * they are never called under the lock of this class.
 */
class KnowledgeGraphService(
    private val languages: () -> List<KnowledgeGraphLanguageAddon> = { emptyList() },
    private val addons: () -> List<KnowledgeGraphAddon>,
) : KnowledgeGraph {
    private class Graph(val addon: KnowledgeGraphAddon, val database: KgDatabase, val languages: List<KgLanguageModule> = emptyList()) {
        fun isSameAs(other: Graph) = addon == other.addon && database.stamp == other.database.stamp &&
            languages.size == other.languages.size && languages.indices.all { languages[it].isSameAs(other.languages[it]) }

        /**
         * The result of [block] on the pages with the texts in [lang]; null when the graph cannot be read. A language module
         * that fails is left out of the whole page. When it is the graph that fails, that is logged of both.
         */
        fun <T : Any> read(lang: String, block: (KgPages) -> T): T? = database.read { db ->
            val module = KgLanguageModule.choose(languages, lang)
            module?.database?.read { block(KgPages(db, database.meta, lang, KgLanguage(it, module.addon))) } ?: block(KgPages(db, database.meta, lang))
        }
    }

    private val lock = SynchronizedObject()

    /** How many times [refresh] has set the state. Under [lock]. */
    private var updates = 0

    @Volatile private var graph: Graph? = null
    private val state = MutableStateFlow<KgAvailability>(KgAvailability.Absent)

    override val availability: StateFlow<KgAvailability> = state.asStateFlow()
    override val moduleInitials: String? get() = graph?.addon?.initials

    /** Looks at the installed add-ons again. True when the graph in use, or a language module of it, changed, appeared or went. */
    fun refresh(): Boolean {
        while (true) {
            val before = synchronized(lock) { updates }
            val found = findGraph()
            synchronized(lock) {
                // After an update by another thread meanwhile it is not known whose list of add-ons is newer.
                if (updates == before) return use(found)
            }
        }
    }

    /** Under [lock]. */
    private fun use(found: Graph?): Boolean {
        updates++
        val previous = graph
        val unchanged = if (previous == null || found == null) previous === found else found.isSameAs(previous)
        if (unchanged) return false
        graph = found
        state.value = found?.database?.meta?.let { KgAvailability.Available(it.types, it.features, it.datasetVersion) }
            ?: KgAvailability.Absent
        return true
    }

    private fun findGraph(): Graph? {
        val base = listed(addons)
            .mapNotNull { addon -> KgDatabase.open(addon.file)?.let { Graph(addon, it) } }
            .minWithOrNull(compareByDescending<Graph> { it.database.meta.created.orEmpty() }.thenBy { it.addon.initials })
            ?: return null
        val ofBase = listed(languages).filter { it.forInitials.equals(base.addon.initials, ignoreCase = true) }
        return Graph(base.addon, base.database, ofBase.sortedBy { it.initials }.mapNotNull { KgLanguageModule.open(it) })
    }

    private fun <T> listed(installed: () -> List<T>): List<T> = try {
        installed()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Listing the knowledge graph add-ons failed", e)
        emptyList()
    }

    override fun baseMap(): String? = graph?.addon?.baseMap?.let { readKgBaseMap(it) }

    override fun lookupWord(verseCodes: List<Int>, strong: String, occurrence: Int?): KgWordResult {
        val verse = verseCodes.singleOrNull() ?: return KgWordResult.NONE
        val number = KgStrongs.normalise(strong) ?: return KgWordResult.NONE
        return graph?.database?.read { KgWordLookup(it).lookup(verse, number, occurrence) } ?: KgWordResult.NONE
    }

    override fun page(key: KgKey, lang: String, names: KgVerseNames?): KgPage {
        val page = graph?.read(lang) { it.page(key) } ?: KgPage.Unavailable(key.toString())
        return names?.applyTo(page) ?: page
    }

    override fun rows(key: KgKey, section: String, offset: Int, limit: Int, lang: String, names: KgVerseNames?): List<KgItem> {
        val rows = graph?.read(lang) { it.rows(key, section, offset, limit) }.orEmpty()
        return names?.applyTo(rows) ?: rows
    }

    override fun tree(entity: String, up: Int, down: Int, siblings: Boolean, lang: String, names: KgVerseNames?): KgPage {
        val key = KgKey.Tree(entity).toString()
        val page = graph?.read(lang) { it.tree(entity, up, down, siblings) ?: KgPage.NotFound(key) } ?: KgPage.Unavailable(key)
        return names?.applyTo(page) ?: page
    }

    override fun timelineRows(scope: KgScope, offset: Int, limit: Int, lang: String, names: KgVerseNames?): List<KgTimelineItem> {
        val rows = graph?.read(lang) { it.timelineRows(scope, offset, limit) }.orEmpty()
        return names?.applyToTimeline(rows) ?: rows
    }

    override fun search(query: String, types: Set<String>, lang: String, limit: Int): List<KgEntitySummary> =
        graph?.read(lang) { it.search(query, types, limit) }.orEmpty()

    override fun names(entities: Collection<String>, lang: String): Map<String, String>? {
        val graph = graph
        return if (graph == null || entities.isEmpty()) emptyMap() else graph.read(lang) { it.names(entities) }
    }

    private companion object {
        const val TAG = "KnowledgeGraphService"
    }
}
