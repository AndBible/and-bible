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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import net.bible.service.download.DownloadManager
import net.bible.service.download.ReceivedData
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
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import net.bible.sharedlogic.sync.withMonitor

/**
 * Downloads and installs documents, at most [maxTransfers] at a time; the others wait for their turn in the order they
 * were requested, so that they do not starve each other on a slow connection (#4379).
 *
 * A download whose connection was too slow or was lost is started again from the beginning after each pause of
 * [retryDelaysMs]. It keeps its turn meanwhile. No other failure is tried again: the server's answer, a broken module
 * or a full disk would be the same the next time.
 *
 * When a download gives up because of the connection, its server has a [Trouble]. The user is told about it once, not
 * once for each document; the others are only marked as failed. While the trouble lasts, a transfer from that server that
 * times out is not tried again, unless the server is sending data to one of its transfers. Other servers are not
 * affected. The trouble is over when the server has worked since: it answered a transfer that started later, or has kept
 * sending data to one for longer than [PROOF_OF_DATA]. A document requested after it began does not belong to it, so the
 * user who tries again is told again.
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
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** One requested download. The fields are guarded by the monitor of [requests]. */
    private class Request(val server: String, val requested: ComparableTimeMark) {
        /** Waits for its turn or for the next attempt: no transfer runs, and [job] may be cancelled. */
        var waiting = false
        /** The latest status that was reported says that it waits, for its turn or for its Bible: the start of the transfer has to be reported. */
        var shownAsWaiting = false
        /** The user has cancelled it. */
        var cancelled = false
        /** The scope that the waiting and the transfers run in; never the caller's own job. */
        var job: Job? = null
        /** When the transfer that now runs was started; null while none runs. */
        var transferStarted: ComparableTimeMark? = null
        /** When the transfer that now runs received its first and its latest data; null while it has received nothing. */
        var firstData: ComparableTimeMark? = null
        var latestData: ComparableTimeMark? = null
        /** The user knows already why it failed, from another document of the same server. */
        var alreadyTold = false
    }

    /** Why nothing can be downloaded from [server]; [permanent]: it is reached, but the connection is refused (a certificate). */
    private data class Trouble(val server: String, val permanent: Boolean)

    /** By repoIdentity. Every access holds the map's own monitor. */
    private val requests = HashMap<String, Request>()
    /** The troubles the user has been told about, and since when. Guarded by the monitor of [requests]. */
    private val troubles = HashMap<Trouble, ComparableTimeMark>()
    private val downloadError = HashSet<String>()
    /** The documents whose latest transfer has not installed them: it runs, failed or was cancelled. Every access holds its monitor. */
    private val notCompleted = HashSet<String>()
    /** The Strong's add-ons that wait for their Bible ([startBibleWait]), by repoIdentity. Every access holds its monitor. */
    private val bibleWaits = HashMap<String, BibleWait>()
    /** Changes whenever a transfer has left [requests], or an add-on has stopped [bibleWaits]. */
    private val finished = MutableStateFlow(0)
    private val turns = Semaphore(maxTransfers)
    private val TAG = this::class.simpleName ?: "DownloadQueue"

    suspend fun addDocumentToDownloadQueue(document: Book, repo: Repository, wait: BibleWait? = null) =
        addDocumentToDownloadQueue(document, repo.repoName, wait, repo.server) { repo.downloadDocument(document) }

    /**
     * [transfer] downloads and installs [document] from the repository named [repoName], which is on [server]. With [wait]
     * it takes over from that wait, and does nothing when the user has cancelled it.
     */
    internal suspend fun addDocumentToDownloadQueue(
        document: Book, repoName: String, wait: BibleWait? = null, server: String = repoName, transfer: suspend () -> Unit,
    ) {
        val repoIdentity = document.repoIdentity
        val waitedForBible = isBibleWaiting(repoIdentity)
        if (wait != null && !endBibleWait(wait)) {
            recordBibleWait(document)
            return
        }
        val request = Request(server, timeSource.markNow()).apply { shownAsWaiting = waitedForBible }
        // One atomic test-and-set: a racing duplicate must not start a second transfer, whose finisher would forget
        // the first one's pending record.
        val isNew = withMonitor(requests) {
            if (repoIdentity in requests) false else { requests[repoIdentity] = request; true }
        }
        if (!isNew) return
        withMonitor(downloadError) { downloadError.remove(repoIdentity) }
        withMonitor(notCompleted) { notCompleted.add(repoIdentity) }
        withContext(dispatcher + ReceivedData { dataReceived(request) }) {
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
                withMonitor(notCompleted) { notCompleted.remove(repoIdentity) }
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
                val connectionText = if (e.trouble(server)?.permanent == false) strings.errorDownloadingConnection else null
                withMonitor(downloadError) { downloadError.add(repoIdentity) }
                onProgress(DocumentStatus(repoIdentity, DocumentStatus.DocumentInstallStatus.ERROR_DOWNLOADING, 0, errorText = connectionText))
                if (!withMonitor(requests) { request.alreadyTold }) {
                    if (connectionText == null) showError(e) else notifier.showError(connectionText, e)
                }
            } finally {
                if (settled) {
                    try { pending?.forget(listOf(pendingInstall)) } catch (e: Exception) { Log.e(TAG, "Could not clear the pending install of $document", e) }
                }
                release?.invoke()
                withMonitor(requests) { requests.remove(repoIdentity) }
                finished.update { it + 1 }
            }
        }
    }

    /**
     * Notes that the Strong's add-on [document] waits for its Bible; null when it waits already. Only in memory, so that
     * Main can call it: [recordBibleWait] remembers the request for the next launch.
     */
    fun startBibleWait(document: Book): BibleWait? {
        val wait = BibleWait(document)
        val isNew = withMonitor(bibleWaits) {
            if (document.repoIdentity in bibleWaits) false else { bibleWaits[document.repoIdentity] = wait; true }
        }
        if (!isNew) return null
        withMonitor(downloadError) { downloadError.remove(document.repoIdentity) }
        return wait
    }

    /** Ends [wait]. False when it was over already: a cancel, or the end of the Bible's transfer, came first. */
    fun endBibleWait(wait: BibleWait): Boolean {
        val id = wait.addon.repoIdentity
        val ended = withMonitor(bibleWaits) { if (bibleWaits[id] === wait) { bibleWaits.remove(id); true } else false }
        if (ended) finished.update { it + 1 }
        return ended
    }

    /** Ends the Bible wait of the document [repoIdentity]; returns the add-on when it was waiting and the wait ended now. */
    fun cancelBibleWait(repoIdentity: String): Book? =
        bibleWaitOf(repoIdentity)?.let { wait -> if (endBibleWait(wait)) wait.addon else null }

    /**
     * Brings the remembered requests in line with whether [document] waits for its Bible now: a waiting one is reported by
     * the next launch if the app stops meanwhile. A transfer keeps its own record. Never on the calling thread, see
     * [PendingRepoInstalls].
     */
    suspend fun recordBibleWait(document: Book) {
        val pending = pending ?: return
        withContext(Dispatchers.IO) {
            try {
                pending.follow(document.request) {
                    if (isBibleWaiting(document.repoIdentity)) true else if (isInQueue(document)) null else false
                }
            } catch (e: Exception) {
                Log.e(TAG, "Could not record the pending install of $document", e)
            }
        }
    }

    private fun bibleWaitOf(repoIdentity: String): BibleWait? = withMonitor(bibleWaits) { bibleWaits[repoIdentity] }

    /** Whether the Strong's add-on [repoIdentity] waits for its Bible. */
    fun isBibleWaiting(repoIdentity: String): Boolean = bibleWaitOf(repoIdentity) != null

    /** The name of the document [repoIdentity] that waits for its Bible, or null. */
    fun waitingName(repoIdentity: String): String? = bibleWaitOf(repoIdentity)?.addon?.name

    /**
     * Suspends until [bibleDownload], the request that transfers [bible] (null: another one does), is over and no transfer of
     * [bible] is running, or [wait] has ended. True when [wait] goes on and the latest transfer neither failed nor was cancelled.
     */
    suspend fun awaitEnd(wait: BibleWait, bible: Book, bibleDownload: Job?): Boolean {
        fun goesOn() = bibleWaitOf(wait.addon.repoIdentity) === wait
        bibleDownload?.invokeOnCompletion { finished.update { it + 1 } }
        finished.first { !goesOn() || bibleDownload?.isCompleted != false && !isInQueue(bible) }
        return goesOn() && withMonitor(notCompleted) { bible.repoIdentity !in notCompleted }
    }

    private val Book.request get() = PendingRepoInstall(repo ?: "", initials)

    /**
     * The trouble with the connection to [server] that this failure shows: no server answered or a transfer stopped
     * half-way, including a timeout, or its secure connection cannot be trusted (permanent). Null for any other failure.
     */
    private fun Throwable.trouble(server: String): Trouble? =
        if (causes().none { it is DownloadTransportException }) null
        else Trouble(server, permanent = causes().any { it is InsecureUrlException || it is DownloadPermanentException })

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
                transferEnded(request, answered = true)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val trouble = e.trouble(request.server)
                // A module that was downloaded but cannot be opened has reached the server too.
                val sendsData = transferEnded(request, answered = trouble == null && (e is DownloadException || e is ModuleOpenFailedException))
                if (trouble == null) throw e
                throwIfCancelled(request)
                // A server that stalls costs the whole timeout each time. Once one document has used all its attempts, the
                // others get one each. A failure without a timeout costs only the pauses, in which the connection can return.
                val hopeless = e.isTimeout() && !sendsData && withMonitor(requests) { request.belongsTo(trouble) }
                if (trouble.permanent || hopeless || !delays.hasNext()) {
                    // Before the turn is given to the next document.
                    withMonitor(requests) {
                        if (request.belongsTo(trouble)) request.alreadyTold = true else troubles[trouble] = timeSource.markNow()
                    }
                    throw e
                }
                Log.w(TAG, "The connection was lost while downloading $document, trying again", e)
            }
            startWaiting(request, document)
            delay(delays.next())
        }
    }

    /** The user has been told about [trouble] since this document was requested. The caller holds the monitor of [requests]. */
    private fun Request.belongsTo(trouble: Trouble): Boolean = troubles[trouble]?.let { it >= requested } == true

    private fun dataReceived(request: Request) = withMonitor(requests) {
        val now = timeSource.markNow()
        if (request.firstData == null) request.firstData = now
        request.latestData = now
    }

    /** Data has kept coming to the transfer that runs for longer than [PROOF_OF_DATA], counted from [since] at the earliest. */
    private fun Request.provesData(since: ComparableTimeMark? = null): Boolean {
        val first = firstData ?: return false
        val latest = latestData ?: return false
        return latest - (if (since == null) first else maxOf(first, since)) > PROOF_OF_DATA
    }

    /**
     * The transfer of [request] is over; [answered] when it succeeded or the server refused it. Forgets the troubles of
     * its server that are over by now. What was received before a trouble began tells nothing about it.
     *
     * @return true if the server sends data: this transfer or another one that still runs [provesData]
     */
    private fun transferEnded(request: Request, answered: Boolean): Boolean = withMonitor(requests) {
        val started = request.transferStarted ?: timeSource.markNow()
        val running = requests.values.filter { it.server == request.server && it.transferStarted != null }
        troubles.entries.removeAll { (trouble, since) ->
            trouble.server == request.server &&
                (answered && started >= since || running.any { it.provesData(since) })
        }
        running.any { it.provesData() }.also { request.transferStarted = null }
    }

    private fun throwIfCancelled(request: Request) {
        if (withMonitor(requests) { request.cancelled }) throw DownloadCancelledException(null)
    }

    private fun startWaiting(request: Request, document: Book) {
        withMonitor(requests) { request.waiting = true; request.shownAsWaiting = true }
        // After the flag is set: a cancel that came before it did not cancel the scope.
        throwIfCancelled(request)
        onProgress(DocumentStatus(document.repoIdentity, DocumentStatus.DocumentInstallStatus.BEING_INSTALLED, 0, waiting = true))
    }

    private fun startTransfer(request: Request, document: Book) {
        val wasShownAsWaiting = withMonitor(requests) {
            request.transferStarted = timeSource.markNow()
            request.firstData = null
            request.latestData = null
            request.waiting = false
            request.shownAsWaiting.also { request.shownAsWaiting = false }
        }
        // From here on a cancel leaves the scope alone; one that came earlier is seen here.
        throwIfCancelled(request)
        if (wasShownAsWaiting) onProgress(DocumentStatus(document.repoIdentity, DocumentStatus.DocumentInstallStatus.BEING_INSTALLED, 0))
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

    /** Running, waiting for its turn, or waiting for its Bible. */
    fun isRequested(request: PendingRepoInstall): Boolean =
        isInQueue(request) || isBibleWaiting("${request.repository}--${request.initials}")

    fun isErrorDownloading(document: Book): Boolean = withMonitor(downloadError) { downloadError.contains(document.repoIdentity) }

    companion object {
        /** A large document must not hold up all the small ones, but every transfer more makes each of them slower. */
        const val MAX_TRANSFERS = 3
        /** Two more attempts. */
        val RETRY_DELAYS_MS = listOf(2_000L, 5_000L)
        /**
         * From the first data of a transfer to its latest. As long as the timeout (`WebResource.getTransferTimeout`), so that
         * a few bytes before a stall are not enough. The time a transfer has lasted proves nothing: when a host has several
         * addresses, each of them can take the whole timeout before any data has come.
         */
        private val PROOF_OF_DATA = 30.seconds
    }
}

private fun Throwable.causes(): Sequence<Throwable> = generateSequence(this) { it.cause }.take(16)

private fun Throwable.isTimeout(): Boolean = causes().any { it is DownloadTimeoutException }

/** One wait of the Strong's add-on [addon] for its Bible. It ends once: by a cancel, with the Bible, or as [addon]'s transfer starts. */
class BibleWait internal constructor(val addon: Book)

val Book.repo: String? get() {
    val repo = getProperty(DownloadManager.REPOSITORY_KEY)
    if(repo?.isEmpty() == true) return null
    return repo
}

val Book.repoIdentity: String get() = "${repo}--${initials}"
