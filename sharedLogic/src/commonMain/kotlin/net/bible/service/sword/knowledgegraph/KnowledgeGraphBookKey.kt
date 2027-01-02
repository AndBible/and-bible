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
    /** The name of the verses of a map in the versification of the loaded page; until then they have their KJVA one. */
    @Volatile var versesTitle: String? = null

    private val strings get() = KoinPlatform.getKoin().get<CoreStrings>()

    /** Does not read the graph: an entity has its name from [KnowledgeGraphNames]. A view says which one it is. */
    override fun getName(): String = when (val key = kgKey) {
        is KgKey.Entity -> entityName(key.key)
        is KgKey.Tree -> viewName(strings.knowledgeGraphTree, entityName(key.entity))
        is KgKey.Map -> viewName(strings.knowledgeGraphMap, versesTitle ?: scopeName(key.scope))
        is KgKey.Timeline -> viewName(strings.knowledgeGraphTimeline, scopeName(key.scope))
        is KgKey.Word -> key.strong
        is KgKey.Verses -> verseName(key.first, key.last)
        is KgKey.Choice -> verseName(key.verse, key.verse)
        else -> null
    } ?: strings.knowledgeGraphDocumentName

    private fun viewName(view: String, subject: String?) = if (subject == null) view else strings.knowledgeGraphViewOf(view, subject)

    /** Without a name from the graph, its English key in a readable form: "First missionary journey". */
    private fun entityName(key: String): String? = KoinPlatform.getKoin().getOrNull<KnowledgeGraphNames>()?.get(key)
        ?: key.substringAfter(':').replace('-', ' ').trim().replaceFirstChar { it.uppercaseChar() }.ifEmpty { null }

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

    override fun clone(): DefaultLeafKeyList = KnowledgeGraphBookKey(kgKey).also { it.versesTitle = versesTitle }
}
