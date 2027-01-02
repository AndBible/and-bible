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

package net.bible.service.sword.knowledgegraph

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import net.bible.android.database.WorkspaceEntities
import net.bible.sharedlogic.knowledgegraph.KgKey
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import net.bible.sharedlogic.knowledgegraph.readKnowledgeGraph
import kotlin.concurrent.Volatile

/**
 * The names of the entities whose pages are in windows and in history, in memory, so that a [KnowledgeGraphBookKey] has its
 * name without reading the graph. They are read for a workspace before its windows are made, when a list shows them, and again
 * when the graph has changed.
 */
class KnowledgeGraphNames(private val graph: () -> KnowledgeGraph) {
    /** [text] is null when the graph gave none in [language], which is null when the graph has changed since. */
    private class Name(val text: String?, val language: String?)

    private val lock = SynchronizedObject()

    /** Replaced, never changed, and only under [lock]. */
    @Volatile private var names: Map<String, Name> = emptyMap()

    /** How many times the graph has changed. Under [lock]. */
    private var changes = 0

    /** Taken before a page is read, for [add]. */
    val generation: Int get() = synchronized(lock) { changes }

    /** The name of [entity], in the language in which it was read last; null when it is not known. */
    operator fun get(entity: String): String? = names[entity]?.text

    /** The name that a loaded page gives. Not kept when the graph has changed since [generation]: it may be the old one. */
    fun add(entity: String, name: String, language: String, generation: Int) = synchronized(lock) {
        // Of an entity without a name the page has the key.
        if (name != entity && generation == changes) store(listOf(entity), mapOf(entity to name), language)
    }

    /**
     * Reads the names of those of [entities] that have not been asked for yet, and all again when the language of the app or the
     * graph has changed. Gives up after the time limit of [readKnowledgeGraph]; what could not be read is asked for again the next time.
     * True when any name is another one than before.
     */
    suspend fun load(entities: Collection<String>): Boolean {
        val language = knowledgeGraphLanguage()
        while (true) {
            val (asked, before) = synchronized(lock) {
                (names.keys + entities).filter { names[it]?.language != language } to changes
            }
            if (asked.isEmpty()) return false
            val read = readKnowledgeGraph { graph().names(asked, language) } ?: return false
            synchronized(lock) {
                // Otherwise they may be those of the graph before the change.
                if (changes == before) return store(asked, read, language)
            }
        }
    }

    /** As [load], for the windows and the history of a workspace that is being read. */
    suspend fun loadFor(pages: List<WorkspaceEntities.PageManager?>, history: List<WorkspaceEntities.HistoryItem>) {
        val stored = pages.mapNotNull { it?.generalBookPage }.map { it.document to it.key } + history.map { it.document to it.key }
        load(stored.mapNotNull { (document, key) ->
            if (document == KnowledgeGraphBookManager.INITIALS) key?.let { KgKey.parse(it) }?.entityKey else null
        })
    }

    /** The next [load] reads all names again, also when it is given no others. Until they are read, the old ones stay. */
    fun graphChanged() = synchronized(lock) {
        changes++
        names = names.mapValues { Name(it.value.text, language = null) }
    }

    /** What the graph does not name, or no longer names, keeps the name that it had. */
    private fun store(asked: Collection<String>, read: Map<String, String>, language: String): Boolean = synchronized(lock) {
        val before = names
        names = before + asked.associateWith { Name(read[it] ?: before[it]?.text, language) }
        asked.any { names[it]?.text != before[it]?.text }
    }
}
