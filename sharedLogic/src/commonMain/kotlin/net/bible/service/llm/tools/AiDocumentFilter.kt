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

package net.bible.service.llm.tools

import net.bible.service.llm.AiSettings
import org.koin.core.component.KoinComponent
import net.bible.service.sword.SwordDocumentFacade
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookManager
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books

/**
 * Centralized filter for AI document access.
 *
 * Uses a blacklist approach: documents in [aiSettings.aiExcludedDocuments]
 * are excluded from AI tool access. New documents are allowed by default.
 */
object AiDocumentFilter : KoinComponent {
    private val aiSettings: AiSettings get() = getKoin().get()
    /**
     * [initials] may be in any case, or a document's name, as `Books.getBook` takes them. The knowledge graph's pages
     * are not text that the document tools can read.
     */
    fun isAllowed(initials: String): Boolean {
        val found = Books.installed().getBook(initials)?.initials ?: initials
        return !found.equals(KnowledgeGraphBookManager.INITIALS, ignoreCase = true) &&
            aiSettings.aiExcludedDocuments.none { it.equals(found, ignoreCase = true) }
    }

    fun <T : Book> filterAllowed(books: List<T>): List<T> {
        return books.filter { isAllowed(it.initials) }
    }

    fun preferredStrongsGreek(): String? =
        SwordDocumentFacade.defaultStrongsGreekDictionary(getKoin().get<net.bible.service.download.FakeBookFactory>(), getKoin().get<net.bible.sharedcore.platform.AppSettings>())
            .firstOrNull { isAllowed(it.initials) }?.initials

    fun preferredStrongsHebrew(): String? =
        SwordDocumentFacade.defaultStrongsHebrewDictionary(getKoin().get<net.bible.service.download.FakeBookFactory>(), getKoin().get<net.bible.sharedcore.platform.AppSettings>())
            .firstOrNull { isAllowed(it.initials) }?.initials

    fun preferredRobinsonMorphology(): String? =
        SwordDocumentFacade.defaultRobinsonGreekMorphology(getKoin().get<net.bible.service.download.FakeBookFactory>(), getKoin().get<net.bible.sharedcore.platform.AppSettings>())
            .firstOrNull { isAllowed(it.initials) }?.initials
}
