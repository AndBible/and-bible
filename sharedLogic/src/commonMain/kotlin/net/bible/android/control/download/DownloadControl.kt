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

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import net.bible.sharedcore.log.Log
import net.bible.android.control.download.DocumentStatus.DocumentInstallStatus
import net.bible.service.download.DownloadManager
import net.bible.service.download.RepoFactory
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
)
{
    private val _progress = EventSource<DocumentStatus>()
    /** Every per-document install status change: progress from JSword jobs and the queue's outcome (replaces `DocumentDownloadEvent`). */
    val progress: Events<DocumentStatus> get() = _progress

    internal val downloadQueue = DownloadQueue(_progress::emit, notifier, strings, pendingInstalls, keepAlive)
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

    /** The display name of a document whose download was requested through [downloadDocument], by repoIdentity; null if unknown. */
    fun documentName(repoIdentity: String): String? = synchronized(namesLock) { documentNames[repoIdentity] }

    suspend fun downloadDocument(repoFactory: RepoFactory, document: Book) {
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
        if (!downloadQueue.isInQueue(document)) {

            // the download happens in another thread
            val repo = repoFactory.getRepoForBook(document)
            downloadQueue.addDocumentToDownloadQueue(document, repo)
        }
    }

    /**
     * Notes that the Strong's add-on [addon] is to be downloaded once its Bible is installed: until [bibleArrived] or a
     * cancel it counts as being installed, at 0 %. False when it waits already, or is being transferred.
     */
    fun waitForBible(addon: Book): Boolean {
        if (downloadQueue.isInQueue(addon) || !downloadQueue.startWaiting(addon)) return false
        _progress.emit(getDocumentStatus(addon))
        return true
    }

    /**
     * Suspends until no transfer of [bible] is running and answers whether to download the waiting [addon] now. No when that
     * transfer failed or was cancelled (also an update, which leaves the old version installed), when the Bible is not
     * installed, or when the user has cancelled the add-on meanwhile; the add-on then is what it was before [waitForBible].
     */
    suspend fun bibleArrived(addon: Book, bible: Book): Boolean {
        val arrived = downloadQueue.awaitEnd(bible) && isBibleInstalled(bible.initials)
        if (!downloadQueue.stopWaiting(addon, downloadFollows = arrived)) return false
        if (!arrived) {
            Log.i(TAG, "${addon.initials} is not downloaded: its Bible ${bible.initials} was not installed")
            _progress.emit(getDocumentStatus(addon))
        }
        return arrived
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

    fun cancelDownload(document: Book) {
        if (downloadQueue.stopWaiting(document)) {
            _progress.emit(getDocumentStatus(document))
            return
        }
        val job = JobManager.findJob(INSTALL_BOOK.replace("%s", document.repoIdentity))
        job?.cancel()
    }

    /**
     * return install status - installed, not inst, or upgrade. Of an installed add-on, a copy that needs a newer app is
     * reported as installed: it is no update, and no other repository's offer either.
     */
    fun getDocumentStatus(document: Book): DocumentStatus {
        val id = document.repoIdentity
        if (downloadQueue.isInQueue(document)) {
            return DocumentStatus(id, DocumentInstallStatus.BEING_INSTALLED, documentDownloadProgressCache.getPercentDone(document))
        }
        if (downloadQueue.isWaiting(document)) {
            return DocumentStatus(id, DocumentInstallStatus.BEING_INSTALLED, 0)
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
