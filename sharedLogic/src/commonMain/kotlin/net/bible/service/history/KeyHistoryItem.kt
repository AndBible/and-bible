/*
 * Copyright (c) 2020-2022 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.service.history

import net.bible.sharedcore.log.Log
import net.bible.android.control.page.OrdinalRange

import net.bible.android.control.page.window.Window

import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.passage.Key
import org.crosswire.jsword.passage.Verse
import net.bible.service.common.titleName
import net.bible.android.database.DbDate
import net.bible.sharedlogic.util.currentTimeMillis
import net.bible.service.sword.knowledgegraph.isKnowledgeGraph
import net.bible.service.sword.mydocument.isMyDocument

/**
 * A normal item in the history list that relates to a document being shown in the main activity view
 *
 * @author Martin Denham [mjdenham at gmail dot com]
 */
class KeyHistoryItem(
    val document: Book,
    val key: Key,
    val anchorOrdinal: OrdinalRange?,
    window: Window,
    override val createdAt: DbDate = DbDate(currentTimeMillis())
) : HistoryItemBase(window) {

    override val description: String
        get() {
            val desc = StringBuilder()
            try {
                val verseDesc = keyDescription(key)
                desc.append(verseDesc).append(" ").append(document.abbreviation)
            } catch (e: Exception) {
                Log.e(TAG, "Error getting description", e)
            }

            return desc.toString()
        }

    // Use the refreshed backend's exact key, not getKey(), which also accepts partial matches.
    internal val isAvailable: Boolean
        get() {
            // Kept but not shown while there is no knowledge graph.
            if (document.isKnowledgeGraph) return Books.installed().getBook(document.initials) != null
            if (!document.isMyDocument) return true
            return try {
                document.contains(key)
            } catch (e: Exception) {
                // A transient read failure is not proof of deletion.
                Log.e(TAG, "Could not check history page in ${document.initials}", e)
                true
            }
        }

    override fun revertTo() {
        tryRevertTo()
    }

    override fun tryRevertTo(): Boolean {
        // A sheet may hold this item after the page was deleted; validate at replay too.
        if (!isAvailable) return false
        window.pageManager.setCurrentDocumentAndKey(document, key, anchorOrdinal=anchorOrdinal)
        return true
    }

    override fun toString(): String {
        return description
    }

    override fun hashCode(): Int {
        val prime = 31
        var result = 1
        result = prime * result + (document.initials?.hashCode() ?: 0)
        result = prime * result + key.hashCode()
        return result
    }

    //TODO use Book.equals and Key.equals in the below
    override fun equals(obj: Any?): Boolean {
        if (this === obj)
            return true
        if (obj == null)
            return false
        if (this::class != obj::class)
            return false
        val other = obj as KeyHistoryItem?
        if (document.initials == null) {
            if (other!!.document.initials != null)
				return false
		} else if (document.initials != other!!.document.initials)
			return false
		if (key != other.key)
			return false
        return true
    }

    companion object {

        private val TAG = "KeyHistoryItem"
    }
}

/** Display name of a [Key]; a verse 0 loses its trailing " 0" (chapter introductions). */
fun keyDescription(key: Key): String {
    var name: String
    try {
        name = key.titleName

        // do not show verse 0
        if (key is Verse) {
            if (key.verse == 0 && name.endsWith("0")) {
                val verse0 = "[\\W]0$"
                name = name.replace(verse0.toRegex(), "")
            }
        }
    } catch (e: Exception) {
        Log.e("KeyHistoryItem", "Error getting key name - could that Versification does not contain book")
        // but this normally works
        name = key.getOsisRef().replace('.', ' ')
    }

    return name
}
