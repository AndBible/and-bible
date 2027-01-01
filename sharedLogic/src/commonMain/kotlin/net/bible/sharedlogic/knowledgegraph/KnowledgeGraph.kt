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
import kotlin.concurrent.Volatile

sealed interface KgAvailability {
    data object Absent : KgAvailability

    /** [types] and [features] are those of the installed graph that this app knows. */
    data class Available(val types: Set<String>, val features: Set<String>, val datasetVersion: String) : KgAvailability
}

/** The installed Bible knowledge graph. Its functions read a file, and work also when none is installed. */
interface KnowledgeGraph {
    val availability: StateFlow<KgAvailability>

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
     * The page of [key] with its names and texts in the language [lang], a BCP 47 tag, or in English where the graph has none.
     * Its long sections have only their first rows; [rows] gives all. Never throws, except [CancellationException].
     *
     * [names] writes the verses for the reader. Without it they have their KJVA OSIS ids.
     */
    fun page(key: KgKey, lang: String, names: KgVerseNames? = null): KgPage

    /**
     * At most [limit] rows from the position [offset] of the whole section [section] of the page of [key], in the order of the
     * page. Empty when there is no such page or section, or nothing at that position. [names] are those given to [page].
     */
    fun rows(key: KgKey, section: String, offset: Int, limit: Int, lang: String, names: KgVerseNames? = null): List<KgItem>

    /**
     * At most [limit] entities of [types] (empty: of all types) with a name in [lang] or English in which a word starts with
     * [query]. Those with a name that itself starts with it come first; otherwise the order is alphabetical. A blank [query]
     * gives all.
     */
    fun search(query: String, types: Set<String>, lang: String, limit: Int): List<KgEntitySummary>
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
 * The graph of the usable add-on with the newest data. [availability] is `Absent` until the first [refresh], which must
 * also follow every change of the installed books.
 *
 * [addons] can take the lock of the installed books, and a thread that holds that one can call [refresh], so it is never
 * called under the lock of this class.
 */
class KnowledgeGraphService(private val addons: () -> List<KnowledgeGraphAddon>) : KnowledgeGraph {
    private class Graph(val addon: KnowledgeGraphAddon, val database: KgDatabase) {
        fun isSameAs(other: Graph) = addon == other.addon && database.stamp == other.database.stamp
    }

    private val lock = SynchronizedObject()

    /** How many times [refresh] has set the state. Under [lock]. */
    private var updates = 0

    @Volatile private var graph: Graph? = null
    private val state = MutableStateFlow<KgAvailability>(KgAvailability.Absent)

    override val availability: StateFlow<KgAvailability> = state.asStateFlow()

    /** Looks at the installed add-ons again. True when the graph in use changed, appeared or went. */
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
        val installed = try {
            addons()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Listing the knowledge graph add-ons failed", e)
            emptyList()
        }
        return installed
            .mapNotNull { addon -> KgDatabase.open(addon.file)?.let { Graph(addon, it) } }
            .minWithOrNull(compareByDescending<Graph> { it.database.meta.created.orEmpty() }.thenBy { it.addon.initials })
    }

    override fun baseMap(): String? = graph?.addon?.baseMap?.let { readKgBaseMap(it) }

    override fun lookupWord(verseCodes: List<Int>, strong: String, occurrence: Int?): KgWordResult {
        val verse = verseCodes.singleOrNull() ?: return KgWordResult.NONE
        val number = KgStrongs.normalise(strong) ?: return KgWordResult.NONE
        return graph?.database?.read { KgWordLookup(it).lookup(verse, number, occurrence) } ?: KgWordResult.NONE
    }

    override fun page(key: KgKey, lang: String, names: KgVerseNames?): KgPage {
        val page = graph?.database?.read { KgPages(it, lang).page(key) } ?: KgPage.Unavailable(key.toString())
        return names?.applyTo(page) ?: page
    }

    override fun rows(key: KgKey, section: String, offset: Int, limit: Int, lang: String, names: KgVerseNames?): List<KgItem> {
        val rows = graph?.database?.read { KgPages(it, lang).rows(key, section, offset, limit) }.orEmpty()
        return names?.applyTo(rows) ?: rows
    }

    override fun search(query: String, types: Set<String>, lang: String, limit: Int): List<KgEntitySummary> =
        graph?.database?.read { KgPages(it, lang).search(query, types, limit) }.orEmpty()

    private companion object {
        const val TAG = "KnowledgeGraphService"
    }
}
