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

package net.bible.sharedui.reading.bridge

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.bible.android.control.page.knowledgeGraphVerseNames
import net.bible.service.sword.knowledgegraph.knowledgeGraphLanguage
import net.bible.sharedcore.bibleview.BibleViewEvents
import net.bible.sharedcore.bibleview.JsCall
import net.bible.sharedcore.bibleview.JsExpr
import net.bible.sharedcore.log.Log
import net.bible.sharedlogic.knowledgegraph.KgKey
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.settings.STRONGS_LAST_TAB_KIND_KEY
import net.bible.sharedcore.settings.StrongsTabKind
import net.bible.sharedcore.settings.strongsLastTabKind
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import net.bible.sharedlogic.knowledgegraph.timelineToJson
import net.bible.sharedlogic.knowledgegraph.toJson
import net.bible.sharedui.reading.session.BibleWindowSession

/** The knowledge graph calls of the JS bridge: reads that answer the page itself, and the memory of its tabs. */
internal class KnowledgeGraphBridgeFamily(
    private val session: BibleWindowSession,
    private val knowledgeGraph: () -> KnowledgeGraph,
    private val settings: () -> AppSettings,
) {
    /**
     * Remembers the kind of tab the user chose, see [StrongsTabKind]; an unknown [kind] is ignored. The pages keep
     * their config from one document to the next, so every window gets the new one.
     */
    fun setStrongsLastTabKind(kind: String) {
        val chosen = StrongsTabKind.entries.firstOrNull { it.value == kind } ?: return
        val settings = settings()
        if (settings.strongsLastTabKind() == chosen) return
        settings.setString(STRONGS_LAST_TAB_KIND_KEY, chosen.value)
        session.scope.launch(Dispatchers.Main) {
            session.window.windowRepository.windowList.forEach { it.bibleView?.updateTextDisplaySettings() }
        }
    }

    /**
     * Answers the JS promise [callId] with the text of the base map, or `null` when there is none or the read fails or
     * is cancelled. The text is a file of an add-on's author: it is sent only as an escaped string, never as code.
     */
    fun kgBaseMap(callId: Long) = answer(callId, "kgBaseMap") {
        withContext(Dispatchers.IO) { knowledgeGraph().baseMap() }?.let { BibleViewEvents.responseString(callId, it) }
    }

    /** Answers [callId] with the page of the family tree of [entity]: see [KnowledgeGraph.tree]. A file that cannot be read gives a page that says so. */
    fun kgTree(callId: Long, entity: String, up: Int, down: Int, siblings: Boolean) = answer(callId, "kgTree") {
        val names = verseNames()
        json(callId) { knowledgeGraph().tree(entity, up, down, siblings, knowledgeGraphLanguage(), names).toJson() }
    }

    /**
     * Answers [callId] with at most [limit] and [MAX_KG_ROWS] items of the timeline of the page [key], from [offset] on. The list
     * is empty for a request that has none and for a file that cannot be read, as [KnowledgeGraph.timelineRows] says. `null` is
     * answered only when something else fails.
     */
    fun kgTimelineRows(callId: Long, key: String, offset: Int, limit: Int) = answer(callId, "kgTimelineRows") {
        val names = verseNames()
        json(callId) {
            (KgKey.parse(key) as? KgKey.Timeline)?.let {
                knowledgeGraph().timelineRows(it.scope, offset, minOf(limit, MAX_KG_ROWS), knowledgeGraphLanguage(), names)
            }.orEmpty().timelineToJson()
        }
    }

    /** As on the page that the window shows. */
    private fun verseNames() = session.window.pageManager.run {
        knowledgeGraphVerseNames(currentGeneralBook.knowledgeGraphVersification ?: currentBible.versification)
    }

    /** The answer with the JSON that [read] makes of the file. */
    private suspend fun json(callId: Long, read: () -> String): JsCall =
        BibleViewEvents.response(callId, JsExpr(withContext(Dispatchers.IO) { read() }))

    /** Answers [callId] with what [read] gives, and with `null` when that is null, fails or is cancelled. */
    @OptIn(DelicateCoroutinesApi::class)
    private fun answer(callId: Long, name: String, read: suspend () -> JsCall?) {
        // ATOMIC: runs even if the scope is cancelled first, so the promise is always answered.
        session.scope.launch(start = CoroutineStart.ATOMIC) {
            var answer: JsCall? = null
            try {
                answer = read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "$name failed", e)
            } finally {
                // On the channel itself: it answers also after the session is disposed.
                session.jsChannel.execute(answer ?: BibleViewEvents.response(callId, null))
            }
        }
    }

    private companion object {
        const val TAG = "KnowledgeGraphBridgeFamily"

        /** As many as one call of `kgRows` gives. */
        const val MAX_KG_ROWS = 500
    }
}
