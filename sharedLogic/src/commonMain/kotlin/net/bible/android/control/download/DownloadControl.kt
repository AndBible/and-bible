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
package net.bible.android.control.download

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import net.bible.sharedcore.log.Log
import net.bible.android.control.download.DocumentStatus.DocumentInstallStatus
import net.bible.service.download.DownloadManager
import net.bible.service.download.RepoFactory
import net.bible.service.download.Repository
import net.bible.service.sword.SwordDocumentFacade
import net.bible.service.sword.isSupportedByApp
import net.bible.sharedcore.event.EventSource
import net.bible.sharedcore.event.Events
import net.bible.sharedlogic.platform.isBibleInstalled
import org.crosswire.common.progress.JobManager
import org.crosswire.common.progress.Progress.Companion.INSTALL_BOOK
import org.crosswire.common.util.Language
import org.crosswire.common.util.LucidException
import org.crosswire.common.util.Version
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookException
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBookMetaData

/** Free storage (MB) a download needs; the one definition, used by Android's `SharedConstants` and the welcome flow too. */
const val REQUIRED_MEGS_FOR_DOWNLOADS: Long = 50

/** Support the download screen
 *
 * @author Martin Denham [mjdenham at gmail dot com]
 */
class DownloadControl(
    private val notifier: net.bible.sharedcore.platform.UserNotifier,
    private val strings: net.bible.sharedcore.platform.CoreStrings,
    private val env: net.bible.sharedcore.platform.AppEnvironment,
    /** Requested repository installs not yet settled (#3973); null where the host keeps no device-local prefs. */
    private val pendingInstalls: PendingRepoInstalls? = null,
    keepAlive: DownloadKeepAlive = DownloadKeepAlive.None,
    retryDelaysMs: List<Long> = DownloadQueue.RETRY_DELAYS_MS,
)
{
    /** Here because the download page builds its download manager anew at every opening. */
    val repositoryFailures = net.bible.service.download.RepositoryFailures()

    private val _progress = EventSource<DocumentStatus>()
    /** Every per-document install status change: progress from JSword jobs and the queue's outcome (replaces `DocumentDownloadEvent`). */
    val progress: Events<DocumentStatus> get() = _progress

    internal val downloadQueue = DownloadQueue(_progress::emit, notifier, strings, pendingInstalls, keepAlive, retryDelaysMs = retryDelaysMs)
    private val documentDownloadProgressCache = DocumentDownloadProgressCache(_progress::emit)

    /** pre-download document checks
     */
    fun checkDownloadOkay(): Boolean {
        var okay = true
        if (env.megabytesFree < REQUIRED_MEGS_FOR_DOWNLOADS) {
            notifier.showError(strings.storageSpaceWarning)
            okay = false
        }
        return okay
    }

    /** @return a list of all available docs that have not already been downloaded, have no lang, or don't work
     */
    suspend fun getDownloadableDocuments(repoFactory: RepoFactory, refresh: Boolean): List<Book> = try {
        val availableDocs = SwordDocumentFacade.getDownloadableDocuments(repoFactory, refresh)

        // there are a number of books we need to filter out of the download list for various reasons
        val iter = availableDocs.iterator()
        while (iter.hasNext()) {
            val doc = iter.next()
            if (doc.language == null) {
                Log.i(TAG, "Ignoring " + doc.initials + " because it has no language")
                iter.remove()
            } else if (doc.isQuestionable) {
                Log.i(TAG, "Ignoring " + doc.initials + " because it is questionable")
                iter.remove()
            } else if (doc.initials.equals("westminster", ignoreCase = true)) {
                Log.i(TAG, "Ignoring " + doc.initials + " because some sections are too large for a mobile phone e.g. Q91-150")
                iter.remove()
            } else if (doc.initials.equals("BDBGlosses_Strongs", ignoreCase = true)) {
                Log.i(TAG, "Ignoring " + doc.initials + " because I still need to make it work")
                iter.remove()
            } else if (doc.initials.equals("passion", ignoreCase = true)) {
                Log.i(TAG, "Ignoring " + doc.initials)
                iter.remove()
            } else if (doc.initials == "WebstersDict") {
                Log.i(TAG, "Ignoring " + doc.initials + " because it is too big and crashes dictionary code")
                iter.remove()
            }
        }

        // get fonts.properties at the same time as repo list, or if not yet downloaded
        // the download happens in another thread
        availableDocs.sort()
        availableDocs
    } catch (e: Exception) {
        // The caller was cancelled: not a failure, and not an empty list. A timeout inside the load is one.
        currentCoroutineContext().ensureActive()
        Log.e(TAG, "Error downloading document list", e)
        ArrayList()
    }

    fun sortLanguages(languages: Collection<Language>?): List<Language> {
        val languageList: MutableList<Language> = ArrayList()
        if (languages != null) {
            languageList.addAll(languages)

            RelevantLanguageSorter.sort(languageList, Books.installed().getBooks())
        }
        return languageList
    }

    private val namesLock = SynchronizedObject()
    private val documentNames = HashMap<String, String>()

    /** The display name of a document whose download was requested ([downloadDocument], [waitForBible]), by repoIdentity; null if unknown. */
    fun documentName(repoIdentity: String): String? =
        synchronized(namesLock) { documentNames[repoIdentity] } ?: downloadQueue.waitingName(repoIdentity)

    /**
     * With [wait] this is the download after a successful [bibleArrived]; it does nothing when the user cancelled the wait. The
     * wait ends here in any case: the transfer takes it over, or whatever is thrown before that ends it.
     */
    suspend fun downloadDocument(repoFactory: RepoFactory, document: Book, wait: BibleWait? = null) {
        val repo = try {
            repoForDownload(repoFactory, document)
        } catch (e: CancellationException) {
            // As when a transfer is cancelled with its caller: the request stays remembered for the next launch. Nothing
            // may suspend here.
            wait?.let { endWaitWithoutTransfer(it) }
            throw e
        } catch (e: Throwable) {
            wait?.let { giveUp(it) }
            throw e
        }
        if (repo == null) {
            // Another request transfers it already, and reports it.
            wait?.let { downloadQueue.endBibleWait(it) }
            return
        }
        // the download happens in another thread
        downloadQueue.addDocumentToDownloadQueue(document, repo, wait)
    }

    /** The repository to download [document] from, its metadata fully loaded; null when it is being transferred already. */
    private suspend fun repoForDownload(repoFactory: RepoFactory, document: Book): Repository? {
        Log.i(TAG, "Download requested")
        synchronized(namesLock) { documentNames[document.repoIdentity] = document.name }

        // ensure SBMD is fully, not just partially, loaded
        val bmd = document.bookMetaData
        if (bmd != null && bmd is SwordBookMetaData) {
            // load full bmd but must retain repo key
            val repoKey = bmd.getProperty(DownloadManager.REPOSITORY_KEY)
            try {bmd.reload()} catch (e: BookException) {
                Log.e(TAG, "Could not reload book metadata", e)
            }
            bmd.setProperty(DownloadManager.REPOSITORY_KEY, repoKey)
        }
        return if (downloadQueue.isInQueue(document)) null else repoFactory.getRepoForBook(document)
    }

    /**
     * Notes that the Strong's add-on [addon] is to be downloaded once its Bible is installed: until its own transfer starts, or
     * the wait ends without one, it counts as being installed, and is marked as waiting like a download that waits for its
     * turn. The caller goes on with [bibleArrived]. Null when it waits already, or is being transferred.
     */
    fun waitForBible(addon: Book): BibleWait? {
        if (downloadQueue.isInQueue(addon)) return null
        val wait = downloadQueue.startBibleWait(addon) ?: return null
        _progress.emit(getDocumentStatus(addon))
        return wait
    }

    /**
     * Suspends until no transfer of [bible] is running and answers whether to download the waiting add-on now, with
     * [downloadDocument]; until then the wait goes on, and can be cancelled. No when that transfer failed or was cancelled (also
     * an update, which leaves the old version installed), when the Bible is not installed, or when the user has cancelled the
     * add-on meanwhile; the add-on then is what it was before [waitForBible]. [bibleDownload] is the job that requested the
     * Bible, null when another request did.
     */
    suspend fun bibleArrived(wait: BibleWait, bible: Book, bibleDownload: Job? = null): Boolean {
        downloadQueue.recordBibleWait(wait.addon)
        val arrived = downloadQueue.awaitEnd(wait, bible, bibleDownload) && isBibleInstalled(bible.initials)
        if (!arrived) {
            Log.i(TAG, "${wait.addon.initials} is not downloaded: cancelled, or its Bible ${bible.initials} was not installed")
            giveUp(wait)
        }
        return arrived
    }

    private suspend fun giveUp(wait: BibleWait) {
        endWaitWithoutTransfer(wait)
        downloadQueue.recordBibleWait(wait.addon)
    }

    private fun endWaitWithoutTransfer(wait: BibleWait) {
        if (downloadQueue.endBibleWait(wait)) emitWaitCancelled(wait.addon)
    }

    /** The activity list drops its row at the cancel, and ignores the status that the document's own row needs. */
    private fun emitWaitCancelled(addon: Book) {
        _progress.emit(DocumentStatus(addon.repoIdentity, DocumentInstallStatus.INSTALL_CANCELLED, 0))
        _progress.emit(getDocumentStatus(addon))
    }

    /**
     * Repository installs requested in an earlier run that were stopped with the app before they finished (#3973),
     * minus any whose module is installed by now. Excludes downloads running in this process.
     */
    fun interruptedInstalls(): List<PendingRepoInstall> {
        val store = pendingInstalls ?: return emptyList()
        return store.interrupted { initials -> SwordDocumentFacade.getDocumentByInitials(initials) != null }
            .filterNot { downloadQueue.isRequested(it) }
    }

    /** Stops reporting [requests] (the user declined to download them again). */
    fun forgetInterruptedInstalls(requests: Collection<PendingRepoInstall>) {
        pendingInstalls?.forget(requests)
    }

    /**
     * Forgets the interrupted [requests] that [catalogue] (a successfully loaded repository book list; empty = not
     * loaded, nothing forgotten) no longer offers, so a removed module or renamed repository does not bring the notice
     * back at every launch.
     */
    fun forgetInterruptedInstallsMissingFrom(requests: Collection<PendingRepoInstall>, catalogue: Collection<Book>) {
        pendingInstalls?.forgetNotInCatalogue(requests, catalogue.map { PendingRepoInstall(it.repo ?: "", it.initials) })
    }

    fun cancelDownload(document: Book) = cancelDownload(document.repoIdentity)

    private fun cancelDownload(repoIdentity: String) {
        // A Strong's add-on that waits for its Bible ends its wait here: no transfer is started for it.
        downloadQueue.cancelBibleWait(repoIdentity)?.let { emitWaitCancelled(it); return }
        // The queue first: a transfer that fails while it is being cancelled must not be tried again.
        downloadQueue.cancel(repoIdentity)
        JobManager.findJob(INSTALL_BOOK.replace("%s", repoIdentity))?.cancel()
    }

    /** Cancels the download of the document with this repoIdentity; null while it cannot be cancelled. */
    fun cancelActionFor(repoIdentity: String): (() -> Unit)? {
        val cancelable = downloadQueue.isWaiting(repoIdentity) || downloadQueue.isBibleWaiting(repoIdentity) ||
            JobManager.findJob(INSTALL_BOOK.replace("%s", repoIdentity))?.isCancelable == true
        return if (cancelable) ({ cancelDownload(repoIdentity) }) else null
    }

    /**
     * return install status - installed, not inst, or upgrade. Of an installed add-on, a copy that needs a newer app is
     * reported as installed: it is no update, and no other repository's offer either.
     */
    fun getDocumentStatus(document: Book): DocumentStatus {
        val id = document.repoIdentity
        if (downloadQueue.isWaiting(id)) {
            // Not the cached percentage: it is the one of the last attempt, or of an earlier download.
            return DocumentStatus(id, DocumentInstallStatus.BEING_INSTALLED, 0, waiting = true)
        }
        if (downloadQueue.isInQueue(document)) {
            return DocumentStatus(id, DocumentInstallStatus.BEING_INSTALLED, documentDownloadProgressCache.getPercentDone(document))
        }
        if (downloadQueue.isBibleWaiting(id)) {
            return DocumentStatus(id, DocumentInstallStatus.BEING_INSTALLED, 0, waiting = true)
        }
        if (downloadQueue.isErrorDownloading(document)) {
            return DocumentStatus(id, DocumentInstallStatus.ERROR_DOWNLOADING, 0)
        }
        val installedBook = SwordDocumentFacade.getDocumentByInitials(document.initials)
        if (installedBook != null && !document.isSupportedByApp { env.versionNumber }) {
            return DocumentStatus(id, DocumentInstallStatus.INSTALLED, 100)
        }
        val differentRepo = installedBook?.repo != null && installedBook.repo != document.repo
        return if (installedBook != null && !differentRepo) {
            // see if the new document is a later version
            try {
                val newVersionObj = Version(document.bookMetaData.getProperty("Version"))
                val installedVersionObj = Version(installedBook.bookMetaData.getProperty("Version"))
                if (newVersionObj > installedVersionObj) {
                    return DocumentStatus(id, DocumentInstallStatus.UPGRADE_AVAILABLE, 100)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error comparing versions", e)
                // probably not the same version if an error occurred comparing
                return DocumentStatus(id, DocumentInstallStatus.UPGRADE_AVAILABLE, 100)
            }
            // otherwise same document is already installed
            DocumentStatus(id, DocumentInstallStatus.INSTALLED, 100)
        } else {
            DocumentStatus(id, DocumentInstallStatus.NOT_INSTALLED, 0)
        }
    }

    fun startMonitoringDownloads() {
        documentDownloadProgressCache.startMonitoringDownloads()
    }

    fun stopMonitoringDownloads() {
        documentDownloadProgressCache.stopMonitoringDownloads()
    }

    companion object {
        private const val TAG = "DownloadControl"
    }
}
