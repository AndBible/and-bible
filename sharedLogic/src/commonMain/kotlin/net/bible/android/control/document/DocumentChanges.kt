package net.bible.android.control.document

import androidx.annotation.VisibleForTesting
import net.bible.sharedcore.event.EventSource
import net.bible.sharedcore.event.Events

/** Changes of the installed documents. */
object DocumentChanges {
    private var source = EventSource<Unit>()
    private var strongsAddonSource = EventSource<String>()
    private var knowledgeGraphSource = EventSource<Unit>()

    /** The set of installed documents changed (download, delete, ZIP install, restore). */
    val installedChanged: Events<Unit> get() = source
    fun notifyInstalledChanged() {
        source.emit(Unit)
    }

    /**
     * A Strong's add-on was installed, updated or removed: the Bible with these initials (any case; it may not be
     * installed) now has other numbers, or none. Everything that caches them has been cleared before.
     */
    val strongsAddonChanged: Events<String> get() = strongsAddonSource
    fun notifyStrongsAddonChanged(target: String) {
        strongsAddonSource.emit(target)
    }

    /** The knowledge graph in use, or a language module of it, appeared, changed or went. `KnowledgeGraph.availability` has the new state already. */
    val knowledgeGraphChanged: Events<Unit> get() = knowledgeGraphSource
    fun notifyKnowledgeGraphChanged() {
        knowledgeGraphSource.emit(Unit)
    }

    @VisibleForTesting fun resetSubscribersForTest() {
        source = EventSource()
        strongsAddonSource = EventSource()
        knowledgeGraphSource = EventSource()
    }
}
