/*
 * Copyright (c) 2020-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
package net.bible.service.sword

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import net.bible.sharedcore.platform.AppCoroutineScope

import net.bible.sharedcore.log.Log
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import net.bible.sharedcore.platform.AppSettings
import net.bible.service.download.FakeBookFactory
import net.bible.service.download.RepoBookDeduplicator
import net.bible.service.download.RepoFactory
import net.bible.service.sword.epub.epubBackend
import net.bible.service.sword.epub.isEpub
import net.bible.sharedlogic.platform.SearchIndexScheduler
import net.bible.sharedlogic.sync.withMonitor
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.BookException
import org.crosswire.jsword.book.BookFilter
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.FeatureType
import org.crosswire.jsword.book.install.InstallException
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.index.IndexManagerFactory
import org.crosswire.jsword.index.IndexStatus
import net.bible.service.sword.index.isInProgress

/** JSword facade
 *
 * @author Martin Denham [mjdenham at gmail dot com]
 */
object SwordDocumentFacade {

    val bibles: List<Book>
        get() {
            Log.d(TAG, "Getting bibles")
            val documents = Books.installed().getBooks { it.bookCategory == BookCategory.BIBLE }
            Log.d(TAG, "Got bibles, Num=" + documents.size)
            return documents
        }

    val unlockedBibles: List<Book>
        get() {
            Log.d(TAG, "Getting bibles")
            val documents = Books.installed().getBooks { it.bookCategory == BookCategory.BIBLE && !it.isLocked }
            Log.d(TAG, "Got bibles, Num=" + documents.size)
            return documents
        }

    fun getBooks(bookCategory: BookCategory): List<Book> {
        Log.d(TAG, "Getting books of type " + bookCategory.getName())
        val documents = Books.installed().getBooks { it.bookCategory == bookCategory }
        Log.d(TAG, "Got books, Num=" + documents.size)
        return documents
    }

	// currently only bibles and commentaries are supported
    /** return all supported documents - bibles and commentaries for now
     */
    val documents: List<Book>
        get() {
            Log.d(TAG, "Getting books")
            // currently only bibles and commentaries are supported
            val allDocuments = Books.installed().getBooks(SUPPORTED_DOCUMENT_TYPES)
            Log.d(TAG, "Got books, Num=" + allDocuments.size)
            return allDocuments
        }

    private fun getDictionaries(keyName: String, fakeBookName: String, type: FeatureType, fakeBookFactory: FakeBookFactory, settings: AppSettings): List<Book> {
        val bookInitials = settings.getStringSet(keyName )
        // The stored set may name only dictionaries that have since been deleted (#4253): then nothing is
        // selected in effect, so fall back to every installed dictionary of the kind, as for an empty set.
        val selected = bookInitials.mapNotNull { Books.installed().getBook(it) }
        if(selected.isNotEmpty()) return selected
        return allDictionaries(fakeBookName, type, fakeBookFactory)
    }

    /** Every installed dictionary of the kind, or a stand-in for [fakeBookName], which offers to download it. */
    private fun allDictionaries(fakeBookName: String, type: FeatureType, fakeBookFactory: FakeBookFactory): List<Book> =
        Books.installed().getBooks().filter { it.hasFeature(type) }
            .ifEmpty { listOf(fakeBookFactory.giveDoesNotExist(fakeBookName, BookCategory.DICTIONARY)) }

    /** There is no setting to choose among them: OSHM is the only one of its kind. */
    fun hebrewMorphologyDictionaries(fakeBookFactory: FakeBookFactory): List<Book> =
        allDictionaries("OSHM", FeatureType.HEBREW_PARSE, fakeBookFactory)

    fun defaultRobinsonGreekMorphology(fakeBookFactory: FakeBookFactory, settings: AppSettings): List<Book> =
        getDictionaries("robinson_greek_morphology","Robinson", FeatureType.GREEK_PARSE, fakeBookFactory, settings)
    fun defaultStrongsGreekDictionary(fakeBookFactory: FakeBookFactory, settings: AppSettings): List<Book> =
        getDictionaries("strongs_greek_dictionary", "StrongsGreek", FeatureType.GREEK_DEFINITIONS, fakeBookFactory, settings)
    fun defaultStrongsHebrewDictionary(fakeBookFactory: FakeBookFactory, settings: AppSettings): List<Book> =
        getDictionaries("strongs_hebrew_dictionary", "StrongsHebrew", FeatureType.HEBREW_DEFINITIONS, fakeBookFactory, settings)

    fun wordLookupDictionaries(settings: AppSettings): List<Book> {
        // Get disabled dictionaries (inverse logic - stores what is NOT selected)
        val disabledInitials = settings.getStringSet("disabled_word_lookup_dictionaries")
        // Return all plain dictionaries minus the disabled ones
        return Books.installed().getBooks().filter {
            it.bookCategory == BookCategory.DICTIONARY &&
            !it.hasFeature(FeatureType.GREEK_DEFINITIONS) &&
            !it.hasFeature(FeatureType.HEBREW_DEFINITIONS) &&
            !it.hasFeature(FeatureType.GREEK_PARSE) &&
            !it.hasFeature(FeatureType.HEBREW_PARSE) &&
            !disabledInitials.contains(it.initials)
        }
    }

    val defaultBibleWithStrongs: Book? get() = bibles
        .sortedWith(compareBy({ !it.hasFeature(FeatureType.STRONGS_NUMBERS) }, { it.indexStatus != IndexStatus.DONE }))
        .firstOrNull()

    fun getDocumentByInitials(initials: String?): Book? {
        return Books.installed().getBook(initials)
    }

    suspend fun getDownloadableDocuments(repoFactory: RepoFactory, refresh: Boolean): MutableList<Book>  = coroutineScope{
        Log.d(TAG, "Getting downloadable documents.  Refresh:$refresh")
        return@coroutineScope try {
			// there are so many sbmd's to load that we can only load what is required for the display list.
			// If About is selected or a document is downloaded the sbmd is then loaded fully.
            SwordBookMetaData.setPartialLoading(true)
            val repoBookDeduplicator = RepoBookDeduplicator()

            val promises = repoFactory.repositories()
                .map { async { it.getRepoBooks(refresh) } }
                .toList()

            for(l in promises.awaitAll()) {
                repoBookDeduplicator.addAll(l)
            }

            val bookList = repoBookDeduplicator.books
            // get them in the correct order
            bookList.sort()
            bookList
        } finally {
            SwordBookMetaData.setPartialLoading(false)
        }
    }

    fun deleteDocument(document: Book) { // make sure we have the correct Book and not just a copy e.g. one from a Download Manager
        val realDocument = getDocumentByInitials(document.initials)
        // Drop a queued index build and cancel a running one first (deleteIndex is safe when nothing exists: it cancels
        // the job and deletes nothing; a first build has no final file yet, so `isIndexed` must not gate it). Wrapped in
        // try to ensure an attempt is made to delete the document.
        try {
            org.koin.mp.KoinPlatform.getKoin().get<SearchIndexScheduler>().dequeue(document.initials)
            IndexManagerFactory.getIndexManager().deleteIndex(realDocument)
        } catch (e: Exception) { // just log index delete error, deleting doc is the important thing
            Log.e(TAG, "Error deleting document index", e)
        }
        // the previous search engine's index directory goes with the document (best effort)
        try {
            (IndexManagerFactory.getIndexManager() as? org.crosswire.jsword.index.fts.FtsIndexManager)?.deleteLegacyLuceneIndex(realDocument!!)
        } catch (e: Exception) {
            Log.e(TAG, "Error deleting legacy index", e)
        }
        document.driver!!.delete(realDocument!!)
    }

    fun deleteDocumentIndex(document: Book?) { // make sure we have the correct Book and not just a copy e.g. one from a Download Manager
        val realDocument = getDocumentByInitials(document?.initials)
        if(realDocument?.isEpub == true) {
            realDocument.epubBackend?.stateOrNull?.deleteSearchIndex()
            return
        }
        document?.initials?.let { org.koin.mp.KoinPlatform.getKoin().get<SearchIndexScheduler>().dequeue(it) }
        if (realDocument == null) return // nothing to delete (callers may pass null or a book that is no longer installed)
        // unconditional: during a first build no final file exists yet, and the running build must still be cancelled
        IndexManagerFactory.getIndexManager().deleteIndex(realDocument)
    }

    fun hasIndex(document: Book?): Boolean { // make sure we have the correct Book and not just a copy e.g. one from a Download Manager
        val realDocument = getDocumentByInitials(document?.initials)
        if(realDocument?.isEpub == true) {
            return realDocument.epubBackend?.isIndexed == true
        }
        return IndexManagerFactory.getIndexManager().hasUsableIndex(realDocument)
    }

    /** How many index builds this process has asked for; see [searchIndexesOf]. */
    private val indexBuilds = atomic(0)

    /**
     * Tells apart the search indexes that the documents [initials] have at different times: a value that is equal only
     * while no index was built and the same documents are searchable. Cheap, it opens no index. It changes when a build
     * is asked for and not when it ends, because the document is not searchable in between.
     */
    fun searchIndexesOf(initials: List<String>): Any =
        indexBuilds.value to initials.map { getDocumentByInitials(it)?.indexStatus == IndexStatus.DONE }

    /** this custom index creation has been optimised for slow, low memory devices
     * If an index is in progress then nothing will happen
     */
    fun ensureIndexCreation(book: Book, appScope: AppCoroutineScope) {
        Log.d(TAG, "ensureIndexCreation")
        // ensure this isn't just the user re-clicking the Index button
        withMonitor(book) {
            if (!book.indexStatus.isInProgress) {
                book.indexStatus = IndexStatus.SCHEDULED
                indexBuilds.incrementAndGet()
                scheduleIndexCreation(book, appScope)
            }
        }
    }

    private fun scheduleIndexCreation(book: Book, appScope: AppCoroutineScope) {
        appScope.launch {
            try {
                if(book.isEpub) {
                    book.epubBackend!!.state.buildSearchIndex()
                } else {
                    // Built by the foreground indexing service, one book at a time; the index manager sets the status.
                    org.koin.mp.KoinPlatform.getKoin().get<SearchIndexScheduler>().enqueue(book)
                }
            } catch (e: Exception) {
                book.indexStatus = IndexStatus.UNDONE
                if (e is CancellationException) throw e
                Log.e(TAG, "Index creation failed for ${book.initials}", e)
            }
        }
    }

    private val SUPPORTED_DOCUMENT_TYPES: BookFilter = AcceptableBookTypeFilter()
    private val TAG = "DocFacade"
}
