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
     * What a tapped word leads to. [verseCodes] are the [KgVerseCodes] of its verse; when they are not exactly one, the verse
     * has no single counterpart in the graph and nothing is found. [strong] is the word's Strong's number in any form that
     * [KgStrongs.normalise] accepts. [occurrence] is the word's 1-based position among the words of the verse with that
     * number, null when it is not known.
     */
    fun lookupWord(verseCodes: List<Int>, strong: String, occurrence: Int?): KgWordResult
}

/**
 * What a tapped word leads to. [entities] and [candidates] are entity keys, in key order and without repetition.
 *
 * [candidates] are all entities that the verse names with this number, also when the word's position picked one of them, so
 * that the others can be offered too. Empty when the result does not come from words that name an entity.
 */
data class KgWordResult(val kind: Kind, val entities: List<String>, val candidates: List<String>) {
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

    override fun lookupWord(verseCodes: List<Int>, strong: String, occurrence: Int?): KgWordResult {
        val verse = verseCodes.singleOrNull() ?: return KgWordResult.NONE
        val number = KgStrongs.normalise(strong) ?: return KgWordResult.NONE
        return graph?.database?.read { KgWordLookup(it).lookup(verse, number, occurrence) } ?: KgWordResult.NONE
    }

    private companion object {
        const val TAG = "KnowledgeGraphService"
    }
}
