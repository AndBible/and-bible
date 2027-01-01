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

import net.bible.android.database.bookmarks.KJVA
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedlogic.knowledgegraph.KgKey
import net.bible.sharedlogic.knowledgegraph.KgScope
import net.bible.sharedlogic.knowledgegraph.KgVerseCodes
import org.crosswire.jsword.passage.DefaultLeafKeyList
import org.crosswire.jsword.passage.VerseRange
import org.koin.mp.KoinPlatform
import kotlin.concurrent.Volatile

/** A page of the knowledge graph. Equal, and stored, by the string of [kgKey]. */
class KnowledgeGraphBookKey(val kgKey: KgKey) : DefaultLeafKeyList(kgKey.toString(), kgKey.toString()) {
    /** The name that the loaded page gave; until then one that needs no reading of the graph. */
    @Volatile var title: String? = null

    override fun getName(): String = title ?: defaultName()

    private fun defaultName(): String = when (val key = kgKey) {
        is KgKey.Entity -> entityName(key.key)
        is KgKey.Tree -> entityName(key.entity)
        is KgKey.Map -> scopeName(key.scope)
        is KgKey.Timeline -> scopeName(key.scope)
        is KgKey.Word -> key.strong
        is KgKey.Verses -> verseName(key.first, key.last)
        is KgKey.Choice -> verseName(key.verse, key.verse)
        else -> null
    } ?: KoinPlatform.getKoin().get<CoreStrings>().knowledgeGraphDocumentName

    private fun entityName(key: String) = key.substringAfter(':')

    private fun scopeName(scope: KgScope): String? = when (scope) {
        KgScope.All -> null
        is KgScope.Entity -> entityName(scope.key)
        is KgScope.Verses -> verseName(scope.first, scope.last)
    }

    private fun verseName(first: Int, last: Int): String? {
        val start = KgVerseCodes.decode(first) ?: return null
        val end = KgVerseCodes.decode(last)
        return if (end == null || first == last) start.getName() else VerseRange(KJVA, start, end).getName()
    }

    override fun clone(): DefaultLeafKeyList = KnowledgeGraphBookKey(kgKey).also { it.title = title }
}
