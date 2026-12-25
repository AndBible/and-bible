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

    /** A change is about to be sent to the page; [resend] sends it again. Not kept when nothing is loading. */
    fun record(resend: () -> Unit) = lock.withLock {
        if (loads.isNotEmpty() || awaitingDelivery()) changes += resend
    }

    /** A document was just sent to the page. */
    fun resend() = lock.withLock { changes.toList() }.forEach { it() }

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
