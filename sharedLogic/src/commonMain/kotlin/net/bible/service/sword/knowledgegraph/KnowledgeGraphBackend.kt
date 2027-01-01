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

import net.bible.sharedlogic.knowledgegraph.KgKey
import org.crosswire.jsword.book.sword.AbstractKeyBackend
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.book.sword.SwordGenBook
import org.crosswire.jsword.book.sword.state.OpenFileState
import org.crosswire.jsword.passage.DefaultKeyList
import org.crosswire.jsword.passage.Key

/** There is no file behind the book. */
private class NoFile(private val metadata: SwordBookMetaData) : OpenFileState {
    private var lastAccessTime = 0L
    override fun getBookMetaData() = metadata
    override fun releaseResources() = Unit
    override fun close() = Unit
    override fun getLastAccess(): Long = lastAccessTime
    override fun setLastAccess(lastAccess: Long) { lastAccessTime = lastAccess }
}

/**
 * Lists only the start page, and has no content of its own: pages are made from the graph. Who reads the book as OSIS
 * gets an empty text.
 */
class KnowledgeGraphBackend(private val metadata: SwordBookMetaData) : AbstractKeyBackend<OpenFileState>(metadata) {
    private fun start() = KnowledgeGraphBookKey(KgKey.Start)

    override fun initState(): OpenFileState = NoFile(metadata)
    override fun getCardinality(): Int = 1
    override fun get(index: Int): Key =
        if (index == 0) start() else throw IndexOutOfBoundsException("Index $index out of bounds for 1 key")
    override fun indexOf(that: Key?): Int = if (that == start()) 0 else -1
    override fun contains(key: Key?): Boolean = key is KnowledgeGraphBookKey
    override fun readIndex(): Key = getGlobalKeyList()
    override fun getGlobalKeyList(): Key = DefaultKeyList(null, bookMetaData.name).apply { addAll(start()) }
    override fun readRawContent(state: OpenFileState, key: Key?): String = "<div></div>"
}

/** A general book in which every string is a key: see [KnowledgeGraphBookManager]. */
class KnowledgeGraphBook(metadata: SwordBookMetaData, backend: KnowledgeGraphBackend) : SwordGenBook(metadata, backend) {
    /** The key that [name] stands for, or the start page's. Never a partial match, unlike a general book. */
    override fun getKey(name: String?): Key = KnowledgeGraphBookKey(name?.let { KgKey.parse(it) } ?: KgKey.Start)

    override fun getGlobalKeyList(): Key = backend!!.getGlobalKeyList()
}
