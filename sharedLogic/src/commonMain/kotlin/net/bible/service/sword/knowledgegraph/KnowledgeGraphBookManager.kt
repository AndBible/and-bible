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

import kotlinx.coroutines.CancellationException
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.util.modernLanguageTag
import net.bible.sharedlogic.knowledgegraph.KgAvailability
import net.bible.sharedlogic.platform.PlatformLocales
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBookDriver
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.koin.mp.KoinPlatform

private const val TAG = "KnowledgeGraphBook"

/** By the class, not by anything in the conf, which any module can claim. */
val Book.isKnowledgeGraph: Boolean
    get() = this is KnowledgeGraphBook

/** The app's language as the graph's texts name it: a BCP 47 tag with the script and region that are known. */
fun knowledgeGraphLanguage(): String = modernLanguageTag(KoinPlatform.getKoin().get<PlatformLocales>().languageTag)

/*
 * How the pages of the knowledge graph fit the app's documents:
 *
 * - A registered book, not a pseudo book, so that a window's page and the history keep it like any other document
 *   (a pseudo book is not in Books.installed(), and HistoryManager drops such items). It is a plain SwordGenBook
 *   subclass ([KnowledgeGraphBook]); kotlin-sword needs no change.
 * - A key is any entity or verse, so it cannot come from an index: getKey parses the string itself.
 * - The content is decided in CurrentGeneralBookPage.getPageContent(key, document), which returns a
 *   KnowledgeGraphDocument for this book. Not in currentPageContent: infinite scroll calls getPageContent directly.
 * - The book can be registered after windows and history have been restored, so those find it with [bookFor].
 *   A window keeps it after removal and shows the page "unavailable" until the graph is back.
 */

/** The one book of the knowledge graph, registered while a usable graph is installed. */
object KnowledgeGraphBookManager {
    const val INITIALS = "AndBibleKnowledgeGraph"

    val book: KnowledgeGraphBook by lazy { createBook() }

    /** The book when [initials] are its, also while it is not registered. */
    fun bookFor(initials: String?): Book? = if (initials == INITIALS) book else null

    /**
     * Registers the book when [availability] says there is a graph, and removes it otherwise. A module of somebody else
     * with these initials, in any case, keeps its place: then the book is not registered. Never throws, except
     * [CancellationException].
     *
     * No lock of its own: [Books] calls listeners under its lock, and a thread holding that one can come here. Instead
     * the state is read again after every change, so that concurrent calls end at the latest one.
     */
    fun syncRegistration(availability: () -> KgAvailability) {
        try {
            while (true) {
                val available = availability() is KgAvailability.Available
                val books = Books.installed().getBooks()
                val installed = books.firstOrNull { it.isKnowledgeGraph }
                val taken = books.any { !it.isKnowledgeGraph && it.initials.equals(INITIALS, ignoreCase = true) }
                val wanted = available && !taken
                if (wanted == (installed != null)) return
                if (wanted) {
                    Books.installed().addBook(book)
                } else {
                    try {
                        Books.installed().removeBook(installed!!)
                    } catch (e: org.crosswire.jsword.book.BookException) {
                        Log.w(TAG, "The book was removed already", e)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Registering the knowledge graph book failed", e)
        }
    }

    private fun createBook(): KnowledgeGraphBook {
        val name = KoinPlatform.getKoin().get<CoreStrings>().knowledgeGraphDocumentName
        val conf = "[$INITIALS]\n" +
            "Description=$name\n" +
            "Abbreviation=$name\n" +
            "Category=Generic Books\n" +
            "Lang=${knowledgeGraphLanguage().substringBefore('-')}\n" +
            "Version=1.0\n" +
            "Encoding=UTF-8\n" +
            "SourceType=OSIS\n" +
            "ModDrv=RawGenBook"
        val metadata = SwordBookMetaData(conf.encodeToByteArray(), INITIALS).also { it.setDriver(SwordBookDriver.instance()) }
        return KnowledgeGraphBook(metadata, KnowledgeGraphBackend(metadata))
    }
}
