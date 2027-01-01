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

package net.bible.android.control.document

import net.bible.service.download.doesNotExist
import net.bible.sharedcore.log.Log
import net.bible.android.common.toV11n
import net.bible.android.control.page.CurrentPageManager
import net.bible.android.control.page.DocumentCategory
import net.bible.android.control.page.window.WindowControl
import net.bible.service.download.FakeBookFactory
import net.bible.service.db.DatabaseContainer
import net.bible.service.download.hideFromSelector
import net.bible.service.sword.SwordDocumentFacade

import net.bible.sharedlogic.platform.installedStrongsAddonsOf
import net.bible.sharedlogic.platform.isBibleInstalled
import org.crosswire.common.util.Filter
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.BookException
import org.crosswire.jsword.book.basic.AbstractPassageBook
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.versification.BibleBook
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.UserNotifier
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.android.database.SwordDocumentInfoDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext


val Book.canDelete: Boolean get () {
    val lastBible = BookCategory.BIBLE == bookCategory && SwordDocumentFacade.bibles.size == 1
    return !lastBible && driver!!.isDeletable(this)
}

/** The file-deleting step of [DocumentControl.deleteDocument] (a named seam, so the DI graph can be verified). */
fun interface DocumentFileDeleter { fun delete(book: Book) }

/** Outcome of [DocumentControl.deleteDocuments]: [skipped] = some documents failed the `canDelete` recheck; [failures] = per-document errors. */
class DeleteDocumentsResult(val skipped: Boolean, val failures: List<Pair<Book, Exception>>)

/** Control use of different documents/books/modules - used by front end
 *
 * @author Martin Denham [mjdenham at gmail dot com]
 */
class DocumentControl constructor(
    private val fakeBookFactory: FakeBookFactory,
    private val windowControl: WindowControl,
    private val settings: AppSettings,
    private val notifier: UserNotifier,
    private val strings: CoreStrings,
    private val appScope: AppCoroutineScope,
    /** Bound in CoreModule (L1a: no platform defaults); seam for the file-deleting step of [deleteDocument]. */
    private val deleteFiles: DocumentFileDeleter,
    /** Bound in CoreModule. */
    private val backupDaoProvider: () -> SwordDocumentInfoDao,
    /** Bound in CoreModule to `SwordEnvironmentInitialisation::enableDefaultAndManualInstallFolder`. */
    private val enableManualInstallFolder: () -> Unit,
)
{
    private val documentBackupDao get() = backupDaoProvider()

    val isNewTestament get() = windowControl.activeWindowPageManager.currentVersePage.currentBibleVerse.currentBibleBook.ordinal >= BibleBook.MATT.ordinal

    /**
     * Suggest an alternative dictionary to view or return null
     */
    // very occasionally the below has thrown an Exception and I don't know why, so I wrap all this in a try/catch
    val isStrongsInBook get() = windowControl.activeWindowPageManager.hasStrongs

    /**
     * Are we currently in Bible, Commentary, Dict, or Gen Book mode
     */
    val currentCategory: DocumentCategory
        get() = windowControl.activeWindowPageManager.currentPage.documentCategory

    /**
     * Suggest an alternative bible to view or return null
     */
    // only show bibles that contain verse

    private val bookFilter = Filter<Book> { book ->
        if (book !is AbstractPassageBook) {
            Log.w(TAG, "bookFilter: unexpected non-AbstractPassageBook: ${book.initials}")
            false
        } else {
            try {
                book.contains(requiredVerseForSuggestions.toV11n(book.versification))
            } catch (e: BookException) {
                // Module may have missing/corrupted data files (see issue #788)
                false
            }
        }
    }

    private val commentaryFilter = Filter<Book> { book ->
        if (book !is AbstractPassageBook) {
            Log.w(TAG, "commentaryFilter: unexpected non-AbstractPassageBook: ${book.initials}")
            false
        } else {
            try {
                val verse = requiredVerseForSuggestions.toV11n(book.versification)
                if (!book.contains(verse)) {
                    false
                } else book.initials != "TDavid" || verse.book == BibleBook.PS
            } catch (e: BookException) {
                // Module may have missing/corrupted data files (see issue #788)
                false
            }
        }
    }

    /**
     * All unlocked Bibles, those containing the current verse FIRST. Intentionally NOT filtered (#578): the
     * toolbar must keep offering every document (sparse commentaries such as Quoting Passages would
     * vanish otherwise), and its show/hide and direct-switch logic counts these lists. For a list of only
     * the documents that have the verse use [biblesContainingVerse].
     */
    val biblesForVerse : List<Book>
        get () = SwordDocumentFacade.unlockedBibles.matchingFirst(bookFilter)

    /**
     * Whether [biblesForVerse] has anything. For the toolbar, which asks on every verse change while scrolling: no book
     * is asked for the verse, which is a database query per MyBible, MySword or e-Sword module (#4437).
     */
    val hasBibles: Boolean
        get() = SwordDocumentFacade.unlockedBibles.isNotEmpty()

    /** Unlocked Bibles that actually contain the current verse (#4085); used by the "This verse" tab only. */
    val biblesContainingVerse : List<Book>
        get () = SwordDocumentFacade.unlockedBibles.filter { bookFilter.test(it) }

    /**
     * All unlocked commentaries, those containing the current verse FIRST, plus the pseudo-documents
     * (My Notes, Journal, ...). Intentionally NOT filtered (#578); see [biblesForVerse].
     */
    val commentariesForVerse: List<Book>
        get () {
            val docs = SwordDocumentFacade.getBooks(BookCategory.COMMENTARY).filter { !it.isLocked }.matchingFirst(commentaryFilter).toMutableList()
            docs.addAll(pseudoCommentaries())
            return docs
        }

    /** Whether [commentariesForVerse] has anything; like [hasBibles], asks no book for the verse (#4437). */
    val hasCommentaries: Boolean
        get() = pseudoCommentaries().isNotEmpty() || SwordDocumentFacade.getBooks(BookCategory.COMMENTARY).any { !it.isLocked }

    /** Unlocked commentaries that contain the current verse, plus the pseudo-documents (they have no verse index); "This verse" tab only (#4085). */
    val commentariesContainingVerse: List<Book>
        get () {
            val docs = SwordDocumentFacade.getBooks(BookCategory.COMMENTARY).filter { !it.isLocked && commentaryFilter.test(it) }.toMutableList()
            docs.addAll(pseudoCommentaries())
            return docs
        }

    /** The books [filter] accepts, then the others, each group in its old order. Tests each book once; a sort would test two per comparison. */
    private fun List<Book>.matchingFirst(filter: Filter<Book>): List<Book> {
        val (matching, others) = partition { filter.test(it) }
        return matching + others
    }

    private fun pseudoCommentaries() =
        fakeBookFactory.pseudoDocuments.filter { it.bookCategory == BookCategory.COMMENTARY && !it.hideFromSelector }

    val isBibleBook: Boolean
        get () = currentDocument?.bookCategory == BookCategory.BIBLE

    val isCommentary: Boolean
        get () = currentDocument?.bookCategory == BookCategory.COMMENTARY

    val currentPage: CurrentPageManager
        get () = windowControl.activeWindowPageManager

    val currentDocument: Book?
        get () = windowControl.activeWindowPageManager.currentPage.currentDocument

    val suggestedBible: Book?
        get() {
            val currentPageManager = windowControl.activeWindowPageManager
            val currentBible = currentPageManager.currentBible.currentDocument

            return getSuggestedBook(SwordDocumentFacade.bibles, currentBible, bookFilter, currentPageManager.isBibleShown)
        }

    /** Suggest an alternative commentary to view or return null
     */
    // only show commentaries that contain verse - extra checks for TDavid because it always returns true
    // book claims to contain the verse but
    // TDavid has a flawed index and incorrectly claims to contain contents for all books of the
    // bible so only return true if !TDavid or is Psalms
    val suggestedCommentary: Book?
        get() {
            val currentPageManager = windowControl.activeWindowPageManager
            val currentCommentary = currentPageManager.currentCommentary.currentDocument

            return getSuggestedBook(SwordDocumentFacade.getBooks(BookCategory.COMMENTARY),
                    currentCommentary, commentaryFilter, currentPageManager.isCommentaryShown)
        }

    /**
     * Possible books will often not include the current verse but most will include chap 1 verse 1
     */
    private val requiredVerseForSuggestions: Verse
        get() = windowControl.activeWindowPageManager.currentBible.singleKey

    /**
     * user wants to change to a different document/module
     */
    fun changeDocument(newDocument: Book) {
        windowControl.activeWindowPageManager.setCurrentDocument(newDocument)
    }

    fun enableManualInstallFolder() {
        try {
            this.enableManualInstallFolder.invoke()
        } catch (e: BookException) {
            notifier.showError(strings.errorOccurred)
        }

    }

    fun turnOffManualInstallFolderSetting() {
        settings.setBoolean("request_sdcard_permission_pref", false)
    }

    /**
     * Book is deletable according to the driver if it is in the download dir i.e. not sdcard\jsword
     * and according to AndBible if it is not currently selected
     */
    fun canDelete(document: Book?): Boolean = document?.canDelete?: false

    /** delete selected document, even of current doc (Map and Gen Book only currently) and tidy up CurrentPage
     */
    suspend fun deleteDocument(document: Book): Unit = withContext(appScope.coroutineContext) {
        // The files, the backup row and the page tidy-up go together or not at all: all run in the app scope so
        // that a caller that goes away mid-delete (back, finish) cannot leave a deleted book with a stale backup
        // row or a window still showing it.
        deleteFiles.delete(document)
        if (document.bookCategory == BookCategory.AND_BIBLE) return@withContext
        documentBackupDao.deleteByOsisId(document.initials)
        // Window/page state belongs to the main thread (it was always tidied there).
        withContext(Dispatchers.Main) {
            windowControl.activeWindowPageManager.getBookPage(document, null)?.checkCurrentDocumenInstalled()
        }
    }

    /**
     * What [deleteDocuments] removes for [documents], for the question before it: each Bible is followed by the installed
     * Strong's add-ons made for it, which are useless without it. Each module once.
     */
    fun withStrongsAddons(documents: List<Book>): List<Book> =
        documents.flatMap { listOf(it) + deletableStrongsAddonsOf(it) }.distinctBy { it.initials.lowercase() }

    private fun deletableStrongsAddonsOf(document: Book): List<Book> =
        if (document.bookCategory != BookCategory.BIBLE) emptyList()
        else installedStrongsAddonsOf(document.initials).filter { canDelete(it) }

    /**
     * Delete [documents] in order, each Bible followed by those of its Strong's add-ons that the question before it [named]
     * (the answer of [withStrongsAddons] then): one installed since stays. The add-ons of a Bible that was not deleted stay too,
     * unless they are in [documents] themselves. [canDelete] is re-checked for each (deleting one
     * of two installed Bibles flips the other's flag). The whole loop, the per-document tidy-up and the installed-changed
     * notification run in the app scope: a screen going away mid-way (cancelling the caller) cannot leave the remaining
     * documents installed or other observers of the installed list stale. The per-document tidy-up and the notification run
     * on the main thread (their observers are UI state), still inside the app-scope block. Per-document failures are
     * collected in the result, not thrown.
     */
    suspend fun deleteDocuments(documents: List<Book?>, named: List<Book>): DeleteDocumentsResult = withContext(appScope.coroutineContext) {
        val namedInitials = named.mapTo(mutableSetOf()) { it.initials.lowercase() }
        var skipped = false
        val failures = mutableListOf<Pair<Book, Exception>>()
        val deleted = mutableSetOf<String>()
        suspend fun delete(document: Book): Boolean = try {
            deleteDocument(document)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failures += document to e
            false
        } finally {
            deleted += document.initials.lowercase()
        }
        for (document in documents) {
            // Selected together with its Bible, or as the copies of two repositories.
            if (document != null && document.initials.lowercase() in deleted) continue
            if (document == null || !canDelete(document)) { skipped = true; continue }
            val addons = deletableStrongsAddonsOf(document).filter { it.initials.lowercase() in namedInitials }
            if (delete(document) || !isBibleInstalled(document.initials)) {
                addons.filter { it.initials.lowercase() !in deleted }.forEach { delete(it) }
            }
        }
        withContext(Dispatchers.Main) { DocumentChanges.notifyInstalledChanged() }
        DeleteDocumentsResult(skipped, failures)
    }

    /**
     * Suggest an alternative document to view or return null
     */
    private fun getSuggestedBook(books: List<Book>, currentDocument: Book?,
                                 filter: Filter<Book>?, isBookTypeShownNow: Boolean): Book? {
        var suggestion: Book? = null
        if (!isBookTypeShownNow && currentDocument != null && !currentDocument.doesNotExist) {
            // allow easy switch back to current doc (not when it is a placeholder for a document that is not
            // installed here, e.g. synced from another device: switching to it would do nothing, #4271)
            suggestion = currentDocument
        } else {
            // find index of current document (-1: not installed here, e.g. synced from another device, #4271)
            var currentDocIndex = -1
            for (i in books.indices) {
                if (books[i] == currentDocument) {
                    currentDocIndex = i
                }
            }

            // only suggest alternative if more than 1, or if the current document is not among the books
            if (books.size > 1 || (books.isNotEmpty() && currentDocIndex < 0)) {
                // find the next doc containing related content e.g. if in NT then don't show TDavid
                var i = 0
                // current document not among the books (not installed): any of them is an alternative
                val candidates = if (currentDocIndex < 0) books.size else books.size - 1
                while (i < candidates && suggestion == null) {
                    val possibleDoc = books[(currentDocIndex + i + 1) % books.size]

                    if (filter == null || filter.test(possibleDoc)) {
                        suggestion = possibleDoc
                    }
                    i++
                }
            }
        }

        return suggestion
    }

    companion object {

        private const val TAG = "DocumentControl"
    }
}
