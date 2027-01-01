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
import net.bible.sharedcore.bibleview.BibleViewEvents
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.settings.STRONGS_LAST_TAB_KIND_KEY
import net.bible.sharedcore.settings.StrongsTabKind
import net.bible.sharedcore.settings.strongsLastTabKind
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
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
    @OptIn(DelicateCoroutinesApi::class)
    fun kgBaseMap(callId: Long) {
        // ATOMIC: runs even if the scope is cancelled first, so the promise is always answered.
        session.scope.launch(start = CoroutineStart.ATOMIC) {
            var text: String? = null
            try {
                text = withContext(Dispatchers.IO) { knowledgeGraph().baseMap() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "kgBaseMap failed", e)
            } finally {
                // On the channel itself: it answers also after the session is disposed.
                session.jsChannel.execute(
                    text?.let { BibleViewEvents.responseString(callId, it) } ?: BibleViewEvents.response(callId, null)
                )
            }
        }
    }

    private companion object {
        const val TAG = "KnowledgeGraphBridgeFamily"
    }
}
