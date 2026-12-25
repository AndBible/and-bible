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

import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.UserNotifier
import net.bible.sharedcore.log.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import net.bible.service.download.DownloadManager
import net.bible.service.download.Repository
import net.bible.service.sword.ModuleOpenFailedException
import net.bible.sharedcore.http.DownloadPermanentException
import net.bible.sharedcore.http.DownloadTimeoutException
import net.bible.sharedcore.http.DownloadTransportException
import net.bible.sharedcore.http.InsecureUrlException
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.install.DownloadCancelledException
import org.crosswire.jsword.book.install.DownloadException
import org.crosswire.jsword.book.install.InstallException
import kotlin.coroutines.cancellation.CancellationException
import net.bible.sharedlogic.sync.withMonitor

/**
 * Downloads and installs documents, at most [maxTransfers] at a time; the others wait for their turn in the order they
 * were requested, so that they do not starve each other on a slow connection (#4379).
 *
 * A download whose connection was too slow or was lost is started again from the beginning after each pause of
 * [retryDelaysMs]. It keeps its turn meanwhile. No other failure is tried again: the server's answer, a broken module
 * or a full disk would be the same the next time.
 *
 * When a download gives up because of the connection, an outage begins for every document that is in the queue then.
 * The user gets one dialog for it, not one for each document; the others are only marked as failed. The outage ends
 * when a transfer that started during it succeeds, or a server answers it with an error. A document requested after the dialog does not belong to the outage,
 * so the user who tries again is told again.
 *
 * @author Martin Denham [mjdenham at gmail dot com]
 */
class DownloadQueue(
    private val onProgress: (DocumentStatus) -> Unit,
    private val notifier: UserNotifier,
    private val strings: CoreStrings,
    /** Remembers each request until it reaches an outcome the user has seen (#3973); null keeps nothing. */
    private val pending: PendingRepoInstalls? = null,
    /** Keeps the process running while a request waits or is transferred (iOS: a UIKit background task); none elsewhere. */
    private val keepAlive: DownloadKeepAlive = DownloadKeepAlive.None,
    maxTransfers: Int = MAX_TRANSFERS,
    private val retryDelaysMs: List<Long> = RETRY_DELAYS_MS,
) {
    /** One requested download. The fields are guarded by the monitor of [requests]. */
    private class Request {
        /** Waits for its turn or for the next attempt: no transfer runs, and [job] may be cancelled. */
        var waiting = false
        /** The user has cancelled it. */
        var cancelled = false
        /** The scope that the waiting and the transfers run in; never the caller's own job. */
        var job: Job? = null
        /** It belongs to an outage that the user has been told about. */
        var inOutage = false
        /** The value of [inOutage] when its last transfer started. */
        var startedInOutage = false
        /** Its own failure began the outage, so the dialog is shown for this one. */
        var beganOutage = false
    }

    /** By repoIdentity. Every access holds the map's own monitor. */
    private val requests = HashMap<String, Request>()
    private val downloadError = HashSet<String>()
    private val turns = Semaphore(maxTransfers)
    private val TAG = this::class.simpleName ?: "DownloadQueue"

    suspend fun addDocumentToDownloadQueue(document: Book, repo: Repository) =
        addDocumentToDownloadQueue(document, repo.repoName) { repo.downloadDocument(document) }

    /** [transfer] downloads and installs [document] from the repository named [repoName]. */
    internal suspend fun addDocumentToDownloadQueue(document: Book, repoName: String, transfer: suspend () -> Unit) {
        val repoIdentity = document.repoIdentity
        val request = Request()
        // One atomic test-and-set: a racing duplicate must not start a second transfer, whose finisher would forget
        // the first one's pending record.
        val isNew = withMonitor(requests) {
            if (repoIdentity in requests) false else { requests[repoIdentity] = request; true }
        }
        if (!isNew) return
        withMonitor(downloadError) { downloadError.remove(repoIdentity) }
        withContext(Dispatchers.IO) {
            Log.i(TAG, "Downloading " + document.osisID + " from repo " + repoName)
            val pendingInstall = PendingRepoInstall(repoName, document.initials)
            // Settled = an outcome the user saw: installed, an error (a dialog or the mark on the row) or their own cancel. Only an install
            // stopped with the app (scope cancelled, process suspended or killed) stays pending for the next launch.
            var settled = false
            var release: (() -> Unit)? = null
            try {
                // Bookkeeping must never stop the download itself.
                try { pending?.add(pendingInstall) } catch (e: Exception) { Log.e(TAG, "Could not record the pending install of $document", e) }
                // Held from the start: were it taken at each turn, iOS could suspend the app between two transfers.
                release = keepAlive.hold("download ${document.initials}")
                transferInTurn(request, document, transfer)
                settled = true
                onProgress(DocumentStatus(repoIdentity, DocumentStatus.DocumentInstallStatus.INSTALLED, 100))
            } catch (e: DownloadCancelledException) {
                settled = true
                Log.e(TAG, "Cancelled downloading $document", e)
                onProgress(DocumentStatus(repoIdentity, DocumentStatus.DocumentInstallStatus.INSTALL_CANCELLED, 0))
            } catch (e: CancellationException) {
                // the caller's own coroutine was cancelled (a user cancel arrives as DownloadCancelledException above)
                Log.i(TAG, "Download of $document was cancelled with its caller")
                onProgress(DocumentStatus(repoIdentity, DocumentStatus.DocumentInstallStatus.INSTALL_CANCELLED, 0))
                throw e
            } catch (e: Exception) {
                settled = true
                Log.e(TAG, "Error downloading $document", e)
                val connectionText = if (e.isLostConnection()) strings.errorDownloadingConnection else null
                withMonitor(downloadError) { downloadError.add(repoIdentity) }
                onProgress(DocumentStatus(repoIdentity, DocumentStatus.DocumentInstallStatus.ERROR_DOWNLOADING, 0, errorText = connectionText))
                if (connectionText == null) showError(e)
                else if (withMonitor(requests) { request.beganOutage }) notifier.showError(connectionText, e)
            } finally {
                if (settled) {
                    try { pending?.forget(listOf(pendingInstall)) } catch (e: Exception) { Log.e(TAG, "Could not clear the pending install of $document", e) }
                }
                release?.invoke()
                withMonitor(requests) { requests.remove(repoIdentity) }
            }
        }
    }

    private fun showError(e: Exception) = when (e) {
        is DownloadException ->
            // A successful response followed by a broken transfer is not an HTTP status error.
            if (e.statusCode in 200..299) notifier.showError(strings.errorDownloading, e)
            else notifier.showError(strings.errorDownloadingStatus(e.uri.toString(), strings.httpStatusText(e.statusCode), e.statusCode))
        // A module that downloaded fine but cannot be opened is named as such, not as a download error (#4293).
        is ModuleOpenFailedException -> notifier.showError(strings.moduleOpenFailed(e.moduleName))
        is InstallException -> notifier.showError(strings.errorDownloading)
        else -> notifier.showError(strings.errorOccurred, e)
    }

    /**
     * Waits for a turn, then runs [transfer] until it succeeds or fails for good. A [cancel] of the user ends it with
     * [DownloadCancelledException], a cancelled caller with that caller's own [CancellationException].
     */
    private suspend fun transferInTurn(request: Request, document: Book, transfer: suspend () -> Unit) {
        // Carried out of the scope as is: the coroutines' stack-trace recovery would hand out a copy of the exception.
        var failure: Exception? = null
        try {
            coroutineScope {
                withMonitor(requests) { request.job = coroutineContext[Job] }
                try {
                    if (!turns.tryAcquire()) {
                        startWaiting(request, document)
                        turns.acquire()
                    }
                    try {
                        transferWithRetries(request, document, transfer)
                    } finally {
                        turns.release()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure = e
                }
            }
        } catch (e: CancellationException) {
            // Only the inner scope was cancelled and the caller is still active: that is the user's cancel.
            if (withMonitor(requests) { request.cancelled } && currentCoroutineContext().isActive) throw DownloadCancelledException(null)
            throw e
        }
        failure?.let { throw it }
    }

    private suspend fun transferWithRetries(request: Request, document: Book, transfer: suspend () -> Unit) {
        val delays = retryDelaysMs.iterator()
        while (true) {
            startTransfer(request, document)
            try {
                transfer()
                endOutage(request)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!e.isLostConnection()) {
                    if (e is DownloadException) endOutage(request) // the server answered
                    throw e
                }
                throwIfCancelled(request)
                // A server that stalls costs the whole timeout each time. Once one document has used all its attempts, the
                // others get one each. A failure without a timeout costs only the pauses, in which the connection can return.
                val attemptsUsed = !delays.hasNext() || e.isTimeout() && withMonitor(requests) { request.inOutage }
                if (attemptsUsed) {
                    // Before the turn is given to the next document.
                    beginOutage(request)
                    throw e
                }
                Log.w(TAG, "The connection was lost while downloading $document, trying again", e)
            }
            startWaiting(request, document)
            delay(delays.next())
        }
    }

    private fun beginOutage(request: Request) = withMonitor(requests) {
        if (!request.inOutage) {
            request.beganOutage = true
            requests.values.forEach { it.inOutage = true }
        }
    }

    /** The transfer of [request] has reached the server. One that was running before the outage began tells nothing about it. */
    private fun endOutage(request: Request) = withMonitor(requests) {
        if (!request.inOutage || request.startedInOutage) requests.values.forEach { it.inOutage = false }
    }

    private fun throwIfCancelled(request: Request) {
        if (withMonitor(requests) { request.cancelled }) throw DownloadCancelledException(null)
    }

    private fun startWaiting(request: Request, document: Book) {
        withMonitor(requests) { request.waiting = true }
        // After the flag is set: a cancel that came before it did not cancel the scope.
        throwIfCancelled(request)
        onProgress(DocumentStatus(document.repoIdentity, DocumentStatus.DocumentInstallStatus.BEING_INSTALLED, 0, waiting = true))
    }

    private fun startTransfer(request: Request, document: Book) {
        val hasWaited = withMonitor(requests) {
            request.startedInOutage = request.inOutage
            request.waiting.also { request.waiting = false }
        }
        // From here on a cancel leaves the scope alone; one that came earlier is seen here.
        throwIfCancelled(request)
        if (hasWaited) onProgress(DocumentStatus(document.repoIdentity, DocumentStatus.DocumentInstallStatus.BEING_INSTALLED, 0))
    }

    /**
     * The user no longer wants the document with this [repoIdentity]. A waiting download ends at once. A running
     * transfer is not stopped here, the installer's own job does that; it is only not tried again.
     */
    fun cancel(repoIdentity: String) {
        val job = withMonitor(requests) {
            val request = requests[repoIdentity] ?: return
            request.cancelled = true
            if (request.waiting) request.job else null
        }
        job?.cancel()
    }

    /** True while the requested document waits for its turn, or to be tried again after its connection was lost. */
    fun isWaiting(repoIdentity: String): Boolean = withMonitor(requests) { requests[repoIdentity]?.waiting == true }

    fun isInQueue(document: Book): Boolean = withMonitor(requests) { document.repoIdentity in requests }
    fun isInQueue(request: PendingRepoInstall): Boolean =
        withMonitor(requests) { "${request.repository}--${request.initials}" in requests }
    fun isErrorDownloading(document: Book): Boolean = withMonitor(downloadError) { downloadError.contains(document.repoIdentity) }

    companion object {
        /** A large document must not hold up all the small ones, but every transfer more makes each of them slower. */
        const val MAX_TRANSFERS = 3
        /** Two more attempts. */
        val RETRY_DELAYS_MS = listOf(2_000L, 5_000L)
    }
}

private fun Throwable.causes(): Sequence<Throwable> = generateSequence(this) { it.cause }.take(16)

/**
 * True when no server answered or a transfer stopped half-way, including a timeout; false when a server refused or its
 * secure connection cannot be trusted.
 */
private fun Throwable.isLostConnection(): Boolean =
    causes().any { it is DownloadTransportException } && causes().none { it is InsecureUrlException || it is DownloadPermanentException }

private fun Throwable.isTimeout(): Boolean = causes().any { it is DownloadTimeoutException }

val Book.repo: String? get() {
    val repo = getProperty(DownloadManager.REPOSITORY_KEY)
    if(repo?.isEmpty() == true) return null
    return repo
}

val Book.repoIdentity: String get() = "${repo}--${initials}"
