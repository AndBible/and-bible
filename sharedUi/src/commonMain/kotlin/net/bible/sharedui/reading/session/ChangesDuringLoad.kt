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

package net.bible.sharedui.reading.session

import net.bible.sharedcore.bibleview.SessionLock

/**
 * The bookmark, StudyPad and AI document changes made while a document is on its way to the page (#4376).
 *
 * A document is read from the database some time before it replaces the page's. A change made in between is not in it,
 * and the event about it went to the outgoing page, so the new page would show the old data; for a note, the next edit
 * would then write the old text over the newer one. [DocumentLoader] therefore sends these changes again, in their
 * order, right after the document.
 *
 * A change may reach the page twice, or be in the document already. That is harmless: every later change follows it.
 *
 * [awaitingDelivery]: a document that no load is working on any more still waits for its page to start.
 */
internal class ChangesDuringLoad(private val awaitingDelivery: () -> Boolean) {
    private val lock = SessionLock()
    private val loads = mutableSetOf<Any>()
    private val changes = mutableListOf<() -> Unit>()

    /** [load] is about to read its document. */
    fun started(load: Any) = lock.withLock { loads += load }

    /** [load] ended, delivered or not. */
    fun ended(load: Any) = lock.withLock {
        loads -= load
        // Another load may have read its document before these changes, so they are kept until the last one ends.
        if (loads.isEmpty() && !awaitingDelivery()) changes.clear()
    }

    /**
     * Sends a change to the page with [queue], and again after the document if one is loading.
     *
     * [queue] runs under this class's lock, so that a change made during [resend] goes after the older ones. It may
     * therefore only queue the sending: a page start holds the JS channel's lock when it gets here, so sending
     * directly from another thread could deadlock.
     */
    fun send(queue: () -> Unit) = lock.withLock {
        if (loads.isNotEmpty() || awaitingDelivery()) changes += queue
        queue()
    }

    /** A document was just sent to the page. */
    fun resend() = lock.withLock { changes.toList().forEach { it() } }

    /** The page is handed to another window, whose documents these changes do not concern. */
    fun forget() = lock.withLock { changes.clear() }

    inline fun <T> during(block: () -> T): T {
        val load = Any()
        started(load)
        try {
            return block()
        } finally {
            ended(load)
        }
    }
}
