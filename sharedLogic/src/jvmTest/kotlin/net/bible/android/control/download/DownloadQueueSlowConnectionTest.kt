package net.bible.android.control.download

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.bible.android.control.download.DocumentStatus.DocumentInstallStatus
import net.bible.service.download.ReceivedData
import net.bible.sharedcore.http.DownloadPermanentException
import net.bible.sharedcore.http.DownloadTimeoutException
import net.bible.sharedcore.http.DownloadTransportException
import net.bible.sharedcore.http.InsecureUrlException
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.UserNotifier
import net.bible.sharedcore.settings.DeviceLocalPrefs
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
import net.bible.sharedlogic.platform.host.HostUserNotifier
import net.bible.sharedlogic.addons.fakeAddonBook
import org.crosswire.common.util.LucidException
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.install.DownloadCancelledException
import org.crosswire.jsword.book.install.DownloadException
import org.crosswire.jsword.book.install.InstallException
import java.lang.reflect.Proxy
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlin.time.TimeSource

/** Issue #4379: downloads on a slow connection wait for their turn, are tried again, and can be cancelled meanwhile. */
class DownloadQueueSlowConnectionTest {
    private class MapPrefs : DeviceLocalPrefs {
        val map = ConcurrentHashMap<String, Any>()
        override fun getString(key: String, default: String?) = map[key] as? String ?: default
        override fun getBoolean(key: String, default: Boolean) = map[key] as? Boolean ?: default
        override fun setString(key: String, value: String) { map[key] = value }
        override fun setStringDurably(key: String, value: String) = setString(key, value)
        override fun setBoolean(key: String, value: Boolean) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }

    private val errors = CopyOnWriteArrayList<String>()
    private val notifier = object : UserNotifier {
        override fun showInfo(message: String, long: Boolean) = Unit
        override fun showError(message: String, cause: Throwable?) { errors.add(message) }
    }
    private val strings = Proxy.newProxyInstance(CoreStrings::class.java.classLoader, arrayOf(CoreStrings::class.java)) { _, method, args ->
        if (method.returnType == String::class.java) (listOf(method.name.removePrefix("get").replaceFirstChar(Char::lowercase)) + args.orEmpty()).joinToString(" ") else null
    } as CoreStrings
    private val prefs = MapPrefs()
    private val statuses = CopyOnWriteArrayList<DocumentStatus>()
    private val held = AtomicInteger()
    private val released = AtomicInteger()

    /** Runs one piece of code at a time, in the order they came, which [requestAll] needs. */
    private val oneAtATime = Dispatchers.IO.limitedParallelism(1)

    private fun queue(maxTransfers: Int = 3, retryDelaysMs: List<Long> = listOf(1L, 1L), time: TimeSource.WithComparableMarks = TimeSource.Monotonic) = DownloadQueue(
        statuses::add, notifier, strings, PendingRepoInstalls(prefs),
        { held.incrementAndGet(); { released.incrementAndGet() } }, maxTransfers, retryDelaysMs, time, oneAtATime,
    )

    private fun pending() = PendingRepoInstalls(prefs).interrupted(isInstalled = { false }).map { it.initials }
    private fun outcomes(book: Book) = statuses
        .filter { it.id == book.repoIdentity && it.documentInstallStatus != DocumentInstallStatus.BEING_INSTALLED }
        .map { it.documentInstallStatus }

    private fun DownloadQueue.waits(book: Book) = isWaiting(book.repoIdentity)

    private suspend fun until(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!condition()) {
            assertTrue(System.nanoTime() < end, "never happened: $what")
            delay(5)
        }
    }

    private suspend fun List<Job>.joinSoon() = withTimeout(10_000) { joinAll() }

    /** As the installer reports a transfer that stopped after its headers. */
    private fun timeout() = DownloadException(URI("https://example.org/m.zip"), 200, DownloadTimeoutException(null))

    /** As the installer reports a connection that never answered. */
    private fun noAnswer() = InstallException("Unable to find", LucidException("Unable to find", DownloadTransportException("no route")))

    private val book = fakeAddonBook("KJV", null)

    @Test
    fun aTimeoutIsTriedAgainAndThenSucceeds() = runBlocking {
        val attempts = AtomicInteger()
        queue().addDocumentToDownloadQueue(book, "R") {
            when (attempts.incrementAndGet()) { 1 -> throw timeout(); 2 -> throw noAnswer() }
        }
        assertEquals(3, attempts.get())
        assertEquals(listOf(DocumentInstallStatus.INSTALLED), outcomes(book))
        assertEquals(emptyList(), errors.toList())
        assertEquals(emptyList(), pending())
        assertEquals(1 to 1, held.get() to released.get(), "one hold covers every attempt and the pauses between them")
        assertTrue(statuses.any { it.waiting && it.percentDone == 0 }, "the row does not keep the progress of the failed attempt")
    }

    @Test
    fun retriesEndWithOneErrorThatTellsOfTheConnection() = runBlocking {
        val attempts = AtomicInteger()
        val queue = queue()
        queue.addDocumentToDownloadQueue(book, "R") { attempts.incrementAndGet(); throw timeout() }
        assertEquals(3, attempts.get())
        assertEquals(listOf(DocumentInstallStatus.ERROR_DOWNLOADING), outcomes(book))
        assertEquals(listOf("errorDownloadingConnection"), errors.toList())
        assertEquals("errorDownloadingConnection", statuses.last().errorText, "the activity list tells the same reason")
        assertTrue(queue.isErrorDownloading(book))
        assertFalse(queue.isInQueue(book))
        assertEquals(emptyList(), pending(), "the user has seen the error")
        assertEquals(held.get(), released.get())
    }

    @Test
    fun aConnectionThatNeverAnsweredIsAlsoReportedAsTheConnection() = runBlocking {
        queue().addDocumentToDownloadQueue(book, "R") { throw noAnswer() }
        assertEquals(listOf("errorDownloadingConnection"), errors.toList())
    }

    @Test
    fun onlyALostConnectionIsTriedAgain() {
        val failures = mapOf(
            "HTTP error" to DownloadException(URI("https://example.org/m.zip"), 404),
            "broken module" to InstallException("broken zip"),
            "disk" to InstallException("disk", okio.IOException("No space left on device")),
            "insecure redirect" to InstallException("x", InsecureUrlException("http://example.org/m.zip")),
            "bad certificate" to InstallException("x", LucidException("x", DownloadPermanentException(Exception("PKIX")))),
            "user cancel" to DownloadCancelledException(URI("https://example.org/m.zip")),
            "programming error" to IllegalStateException("x"),
        )
        for ((name, failure) in failures) runBlocking {
            val attempts = AtomicInteger()
            queue().addDocumentToDownloadQueue(book, "R") { attempts.incrementAndGet(); throw failure }
            assertEquals(1, attempts.get(), name)
        }
        assertFalse(errors.any { it.startsWith("errorDownloadingConnection") }, errors.toString())
    }

    /** Starts [count] downloads whose transfers run until the returned gate opens. */
    private class Running(val books: List<Book>, val jobs: List<Job>, val gate: CompletableDeferred<Unit>, val started: MutableList<String>, val most: AtomicInteger)

    private fun CoroutineScope.start(queue: DownloadQueue, count: Int): Running {
        val gate = CompletableDeferred<Unit>()
        val started = CopyOnWriteArrayList<String>()
        val now = AtomicInteger()
        val most = AtomicInteger()
        val books = (1..count).map { fakeAddonBook("B$it", null) }
        val jobs = books.map { b ->
            launch(Dispatchers.Default) {
                queue.addDocumentToDownloadQueue(b, "R") {
                    started.add(b.initials)
                    val running = now.incrementAndGet()
                    most.updateAndGet { maxOf(it, running) }
                    try { gate.await() } finally { now.decrementAndGet() }
                }
            }
        }
        return Running(books, jobs, gate, started, most)
    }

    @Test
    fun onlySomeTransfersRunAtOnceAndTheOthersWait() = runBlocking {
        val queue = queue(maxTransfers = 3)
        val r = start(queue, 8)
        until("5 downloads wait") { r.books.count { queue.waits(it) } == 5 }
        delay(50) // a transfer that starts too early would show now
        assertEquals(3, r.started.size)
        assertTrue(r.books.all(queue::isInQueue))
        assertEquals(8, pending().size, "a download that waits is remembered as well, should the app be closed")
        assertEquals(r.books.filter { queue.waits(it) }.map { it.repoIdentity }.toSet(), statuses.filter { it.waiting }.map { it.id }.toSet())

        r.gate.complete(Unit)
        r.jobs.joinSoon()
        assertEquals(8, r.started.size)
        assertEquals(3, r.most.get())
        assertTrue(r.books.all { outcomes(it) == listOf(DocumentInstallStatus.INSTALLED) })
        assertTrue(r.books.none { queue.waits(it) })
        assertEquals(emptyList(), pending())
        assertEquals(8 to 8, held.get() to released.get())
    }

    @Test
    fun aWaitingDownloadCanBeCancelledAndNeverStarts() = runBlocking {
        val queue = queue(maxTransfers = 1)
        val r = start(queue, 3)
        until("2 downloads wait") { r.books.count { queue.waits(it) } == 2 }
        val cancelled = r.books.first { queue.waits(it) }
        queue.cancel(cancelled.repoIdentity)
        until("the cancelled download leaves the queue") { !queue.isInQueue(cancelled) }

        assertEquals(listOf(DocumentInstallStatus.INSTALL_CANCELLED), outcomes(cancelled))
        assertFalse(cancelled.initials in pending(), "the user's own cancel is settled")
        assertFalse(queue.isErrorDownloading(cancelled))
        assertEquals(emptyList(), errors.toList())

        r.gate.complete(Unit)
        r.jobs.joinSoon()
        assertEquals(r.books.map { it.initials }.toSet() - cancelled.initials, r.started.toSet(), "the turn goes to the next one")
        // The queue still works for the document that was cancelled.
        withTimeout(10_000) { queue.addDocumentToDownloadQueue(cancelled, "R") {} }
        assertEquals(listOf(DocumentInstallStatus.INSTALL_CANCELLED, DocumentInstallStatus.INSTALLED), outcomes(cancelled))
    }

    @Test
    fun aDownloadThatWaitsToBeTriedAgainCanBeCancelled() = runBlocking {
        val attempts = AtomicInteger()
        val queue = queue(maxTransfers = 1, retryDelaysMs = listOf(60_000L))
        val job = launch(Dispatchers.Default) {
            queue.addDocumentToDownloadQueue(book, "R") { attempts.incrementAndGet(); throw timeout() }
        }
        until("the pause before the retry") { queue.waits(book) }
        queue.cancel(book.repoIdentity)
        listOf(job).joinSoon()
        assertEquals(1, attempts.get())
        assertEquals(listOf(DocumentInstallStatus.INSTALL_CANCELLED), outcomes(book))
        assertEquals(emptyList(), errors.toList())
        assertEquals(emptyList(), pending())
        // Its turn is free again.
        withTimeout(10_000) { queue.addDocumentToDownloadQueue(fakeAddonBook("NEXT", null), "R") {} }
    }

    @Test
    fun aCancelDuringATransferThatThenFailsIsNotTriedAgain() = runBlocking {
        val attempts = AtomicInteger()
        val queue = queue(retryDelaysMs = listOf(60_000L))
        withTimeout(10_000) {
            queue.addDocumentToDownloadQueue(book, "R") {
                attempts.incrementAndGet()
                queue.cancel(book.repoIdentity)
                throw timeout()
            }
        }
        assertEquals(1, attempts.get())
        assertEquals(listOf(DocumentInstallStatus.INSTALL_CANCELLED), outcomes(book))
        assertEquals(emptyList(), errors.toList())
    }

    @Test
    fun cancellingATransferThatStillFinishesReportsItInstalled() = runBlocking {
        val queue = queue()
        // Too late: the module was being unpacked, which the installer does not stop.
        queue.addDocumentToDownloadQueue(book, "R") { queue.cancel(book.repoIdentity) }
        assertEquals(listOf(DocumentInstallStatus.INSTALLED), outcomes(book))
    }

    @Test
    fun aDownloadThatWaitsWhenTheAppGoesAwayIsPendingAtTheNextLaunch() = runBlocking {
        val queue = queue(maxTransfers = 1)
        val r = start(queue, 2)
        until("a download waits") { r.books.any { queue.waits(it) } }
        val index = r.books.indexOfFirst { queue.waits(it) }
        r.jobs[index].cancelAndJoin()
        assertTrue(r.books[index].initials in pending())
        assertFalse(queue.isInQueue(r.books[index]))
        r.gate.complete(Unit)
        r.jobs.joinSoon()
    }

    /**
     * Downloads that were all requested, in this order, before the first of them fails; [transfer] gets the initials and
     * [server] the repository of each. The [queue] runs on [oneAtATime].
     */
    private suspend fun CoroutineScope.requestAll(
        queue: DownloadQueue, books: List<Book>, server: (String) -> String = { "R" }, transfer: suspend (String) -> Unit,
    ) {
        val allRequested = CompletableDeferred<Unit>()
        val started = ConcurrentHashMap.newKeySet<String>()
        val jobs = books.map { b ->
            launch(Dispatchers.Default) {
                queue.addDocumentToDownloadQueue(b, server(b.initials)) {
                    started.add(b.initials)
                    allRequested.await()
                    transfer(b.initials)
                }
            }.also {
                until("${b.initials} has its place in the queue") { b.initials in started || queue.waits(b) }
                // It is marked as waiting just before it takes its place, without giving up the thread between them.
                withContext(oneAtATime) {}
            }
        }
        allRequested.complete(Unit)
        jobs.joinSoon()
    }

    private fun books(count: Int) = (1..count).map { fakeAddonBook("B$it", null) }

    @Test
    fun oneOutageIsToldOnceAndEveryFailedDocumentIsMarked() = runBlocking {
        val queue = queue()
        val books = books(20)
        requestAll(queue, books) { throw noAnswer() }
        assertEquals(listOf("errorDownloadingConnection"), errors.toList())
        assertTrue(books.all(queue::isErrorDownloading))
        assertEquals(books.map { it.repoIdentity }.toSet(), statuses.filter { it.errorText == "errorDownloadingConnection" }.map { it.id }.toSet())
        assertEquals(emptyList(), pending())
    }

    /** iOS and desktop: the user answers the dialog while the other downloads are still failing. */
    @Test
    fun oneOutageGivesOneDialogOnIosAndDesktopEvenWhenItIsAnsweredAtOnce() = runBlocking {
        val dialogs = AppDialogController()
        val shown = AtomicInteger()
        val host = HostUserNotifier(dialogs)
        val answering = object : UserNotifier by host {
            override fun showError(message: String, cause: Throwable?) {
                host.showError(message, cause)
                dialogs.pending.value?.let {
                    assertEquals("errorDownloadingConnection", (it.request as AppDialogRequest.Message).message)
                    shown.incrementAndGet()
                    dialogs.respond(it.id, AppDialogResult.Ok)
                }
            }
        }
        val queue = DownloadQueue({}, answering, strings, retryDelaysMs = listOf(1L), dispatcher = oneAtATime)
        requestAll(queue, books(6)) { throw noAnswer() }
        assertEquals(1, shown.get())
        queue.addDocumentToDownloadQueue(book, "R") { throw noAnswer() }
        assertEquals(2, shown.get(), "the user asked again after the dialog, and is told again")
    }

    @Test
    fun aDocumentRequestedAfterTheDialogIsToldAgain() = runBlocking {
        val queue = queue()
        repeat(2) { queue.addDocumentToDownloadQueue(book, "R") { throw noAnswer() } }
        assertEquals(2, errors.size)
    }

    @Test
    fun anotherOutageAfterTheConnectionWorkedIsToldAgain() = runBlocking {
        // One at a time: fails, fails, succeeds, fails, fails.
        val turn = AtomicInteger()
        requestAll(queue(maxTransfers = 1, retryDelaysMs = emptyList()), books(5)) {
            if (turn.incrementAndGet() != 3) throw noAnswer()
        }
        assertEquals(5, turn.get())
        assertEquals(2, errors.size, "one for each outage")
    }

    @Test
    fun anAnswerOfAServerEndsTheOutageToo() = runBlocking {
        val turn = AtomicInteger()
        requestAll(queue(maxTransfers = 1, retryDelaysMs = emptyList()), books(3)) {
            throw if (turn.incrementAndGet() == 2) DownloadException(URI("https://example.org/m.zip"), 404) else noAnswer()
        }
        assertEquals(2, errors.count { it == "errorDownloadingConnection" })
    }

    @Test
    fun aTransferFromBeforeTheOutageDoesNotEndIt() = runBlocking {
        val queue = queue(maxTransfers = 2, retryDelaysMs = emptyList())
        val books = books(3)
        val lastBytes = CompletableDeferred<Unit>()
        val order = AtomicInteger()
        requestAll(queue, books) {
            when (order.incrementAndGet()) {
                1 -> lastBytes.await() // had received nearly everything when the connection was lost
                2 -> throw noAnswer()
                else -> {
                    lastBytes.complete(Unit)
                    until("the old transfer is installed") { statuses.any { it.documentInstallStatus == DocumentInstallStatus.INSTALLED } }
                    throw noAnswer()
                }
            }
        }
        assertEquals(1, errors.size)
    }

    @Test
    fun otherErrorsAreToldDuringAnOutageToo() = runBlocking {
        val turn = AtomicInteger()
        requestAll(queue(maxTransfers = 1, retryDelaysMs = emptyList()), books(3)) {
            throw if (turn.incrementAndGet() == 2) InstallException("broken zip") else noAnswer()
        }
        assertEquals(listOf("errorDownloading", "errorDownloadingConnection"), errors.sorted())
    }

    /** A server that stalls costs 30 s for each attempt; after one document has used them all, the others get one. */
    @Test
    fun afterADocumentHasGivenUpATimeoutOfTheOthersIsNotTriedAgain() = runBlocking {
        val attempts = ConcurrentHashMap<String, AtomicInteger>()
        requestAll(queue(maxTransfers = 1), books(4)) { initials ->
            attempts.getOrPut(initials) { AtomicInteger() }.incrementAndGet()
            throw timeout()
        }
        assertEquals(listOf(1, 1, 1, 3), attempts.values.map { it.get() }.sorted())
    }

    /** No connection at all fails at once: the pauses are what gives the connection time to come back. */
    @Test
    fun aConnectionThatFailsAtOnceIsStillTriedAgainDuringAnOutage() = runBlocking {
        val attempts = AtomicInteger()
        requestAll(queue(maxTransfers = 1), books(4)) { attempts.incrementAndGet(); throw noAnswer() }
        assertEquals(12, attempts.get())
    }

    /** Counts the attempts of each document. */
    private class Attempts {
        private val counts = ConcurrentHashMap<String, AtomicInteger>()
        fun next(initials: String) = counts.getOrPut(initials) { AtomicInteger() }.incrementAndGet()
        val all get() = counts.mapValues { it.value.get() }
    }

    /** Where the transport reports the data of the transfer that calls this. */
    private suspend fun receivedData() = currentCoroutineContext()[ReceivedData]!!

    /**
     * A transfer that receives data for [flow] (none at all if zero) and then nothing until the timeout. [meanwhile] is
     * another transfer, which receives data all that time.
     */
    private suspend fun TestTimeSource.stallAfter(flow: Duration, meanwhile: ReceivedData? = null): Nothing {
        val own = receivedData().takeIf { flow > Duration.ZERO }
        own?.received()
        this += flow
        own?.received()
        this += 30.seconds
        meanwhile?.received()
        throw timeout()
    }

    @Test
    fun aFailureAfterDataFlowedAgainIsTriedAgainAndToldAgain() = runBlocking {
        val time = TestTimeSource()
        val attempts = Attempts()
        requestAll(queue(maxTransfers = 1, time = time), books(3)) { initials ->
            val attempt = attempts.next(initials)
            time.stallAfter(if (initials == "B2" && attempt == 1) 10.minutes else Duration.ZERO)
        }
        assertEquals(mapOf("B1" to 3, "B2" to 3, "B3" to 1), attempts.all)
        assertEquals(2, errors.size, "B1 and B2; B3 failed in the same trouble as B2")
    }

    @Test
    fun aTransferThatWasRunningWhenAnotherGaveUpIsTriedAgainButNotToldAgain() = runBlocking {
        val time = TestTimeSource()
        val attempts = Attempts()
        val queue = queue(maxTransfers = 2, time = time)
        val books = books(2)
        val dataOfB2 = CompletableDeferred<ReceivedData>()
        requestAll(queue, books) { initials ->
            val attempt = attempts.next(initials)
            if (initials == "B2" && attempt == 1) {
                dataOfB2.complete(receivedData().also { it.received() })
                until("B1 gives up") { queue.isErrorDownloading(books[0]) }
                time += 20.seconds // the rest of its own timeout: the last data came before B1 gave up
                throw timeout()
            }
            if (attempt == 1) time.stallAfter(5.minutes, meanwhile = dataOfB2.await())
            time.stallAfter(Duration.ZERO)
        }
        assertEquals(mapOf("B1" to 3, "B2" to 2), attempts.all)
        assertEquals(1, errors.size)
    }

    @Test
    fun aRunningTransferShowsThatItsServerWorks() = runBlocking {
        val time = TestTimeSource()
        val attempts = Attempts()
        val queue = queue(maxTransfers = 2, time = time)
        val books = books(3)
        val lastBytes = CompletableDeferred<Unit>()
        val dataOfB1 = CompletableDeferred<ReceivedData>()
        requestAll(queue, books) { initials ->
            val attempt = attempts.next(initials)
            if (initials == "B1") {
                dataOfB1.complete(receivedData().also { it.received() })
                lastBytes.await()
            } else {
                if (initials == "B3" && attempt == 1) {
                    time += 2.minutes
                    dataOfB1.await().received()
                }
                if (initials == "B3" && attempt == 3) lastBytes.complete(Unit) else time.stallAfter(Duration.ZERO)
            }
        }
        assertEquals(mapOf("B1" to 1, "B2" to 3, "B3" to 3), attempts.all)
        assertFalse(queue.isErrorDownloading(books[2]))
    }

    /** Documents of a dead server X and a working but unsteady server Y take turns. */
    @Test
    fun aDeadServerAndAWorkingOneDoNotAffectEachOther() = runBlocking {
        val time = TestTimeSource()
        val attempts = Attempts()
        val queue = queue(maxTransfers = 1, time = time)
        val books = books(10)
        val dead = books.map { it.initials }.filterIndexed { i, _ -> i % 2 == 0 }
        requestAll(queue, books, server = { if (it in dead) "X" else "Y" }) { initials ->
            if (attempts.next(initials) == 1 || initials in dead) time.stallAfter(Duration.ZERO)
        }
        assertEquals(1, errors.size, "only X has a trouble to tell about")
        assertEquals(dead.toSet(), books.filter(queue::isErrorDownloading).map { it.initials }.toSet())
        assertEquals(listOf(3, 1, 1, 1, 1), dead.map { attempts.all[it] })
        assertEquals(List(5) { 2 }, books.map { it.initials }.minus(dead.toSet()).map { attempts.all[it] })
    }

    @Test
    fun aFewBytesBeforeEachStallDoNotBringTheDialogBack() = runBlocking {
        val time = TestTimeSource()
        val attempts = Attempts()
        requestAll(queue(maxTransfers = 1, time = time), books(20)) { initials ->
            attempts.next(initials)
            time.stallAfter(5.seconds)
        }
        assertEquals(1, errors.size)
        assertEquals(22, attempts.all.values.sum(), "3 for the first document and 1 for each of the others")
    }

    @Test
    fun manyCertificateFailuresOfOneServerAreToldOnce() = runBlocking {
        val queue = queue()
        val books = books(20)
        val attempts = Attempts()
        val refused = InstallException("x", LucidException("x", DownloadPermanentException(Exception("PKIX"))))
        requestAll(queue, books) { attempts.next(it); throw refused }
        assertEquals(listOf("errorDownloading"), errors.toList())
        assertEquals(20, attempts.all.values.sum())
        assertTrue(books.all(queue::isErrorDownloading))
        assertTrue(books.all { outcomes(it) == listOf(DocumentInstallStatus.ERROR_DOWNLOADING) })
        queue.addDocumentToDownloadQueue(books[0], "R") { throw refused }
        assertEquals(2, errors.size, "the user tried again")
    }

    /** A captive portal refuses, and once the user is through it the connection is lost: another trouble. */
    @Test
    fun aLostConnectionAfterACertificateFailureIsToldAndTriedAgain() = runBlocking {
        val attempts = Attempts()
        requestAll(queue(maxTransfers = 1), books(2)) { initials ->
            attempts.next(initials)
            throw if (initials == "B1") InstallException("x", DownloadPermanentException(Exception("PKIX"))) else timeout()
        }
        assertEquals(mapOf("B1" to 1, "B2" to 3), attempts.all)
        assertEquals(listOf("errorDownloading", "errorDownloadingConnection"), errors.toList())
    }

    /** The running transfer proves it at once, not only a minute after the trouble began. */
    @Test
    fun whileOneTransferReceivesDataTheOthersKeepTheirRetries() = runBlocking {
        val time = TestTimeSource()
        val attempts = Attempts()
        val lastBytes = CompletableDeferred<Unit>()
        val dataOfB1 = CompletableDeferred<ReceivedData>()
        requestAll(queue(maxTransfers = 2, time = time), books(3)) { initials ->
            if (attempts.next(initials) == 3 && initials == "B3") lastBytes.complete(Unit)
            if (initials == "B1") {
                dataOfB1.complete(receivedData().also { it.received() })
                lastBytes.await()
            } else time.stallAfter(Duration.ZERO, meanwhile = dataOfB1.await())
        }
        assertEquals(mapOf("B1" to 1, "B2" to 3, "B3" to 3), attempts.all)
    }

    @Test
    fun aNewRequestDoesNotGiveTheOlderOnesTheirRetriesAndDialogBack() = runBlocking {
        val time = TestTimeSource()
        val attempts = Attempts()
        val queue = queue(maxTransfers = 1, time = time)
        val books = books(4)
        val again = CompletableDeferred<Job>()
        requestAll(queue, books.take(3)) { initials ->
            if (attempts.next(initials) == 1 && initials == "B2") {
                time += 1.seconds
                again.complete(this@runBlocking.launch(Dispatchers.Default) {
                    queue.addDocumentToDownloadQueue(books[3], "R") { attempts.next("B4"); time.stallAfter(Duration.ZERO) }
                })
                until("the new request waits") { queue.waits(books[3]) }
            }
            time.stallAfter(Duration.ZERO)
        }
        listOf(again.await()).joinSoon()
        assertEquals(mapOf("B1" to 3, "B2" to 1, "B3" to 1, "B4" to 3), attempts.all)
        assertEquals(2, errors.size, "B1, and B4 that was requested after it")
    }

    /** A host with several addresses that all accept the connection and then stall: each address costs the whole timeout. */
    @Test
    fun aLongTransferThatReceivedNothingIsNoProofThatTheServerWorks() = runBlocking {
        val time = TestTimeSource()
        val attempts = Attempts()
        requestAll(queue(maxTransfers = 1, time = time), books(20)) { initials ->
            attempts.next(initials)
            time += 90.seconds
            throw timeout()
        }
        assertEquals(1, errors.size)
        assertEquals(22, attempts.all.values.sum(), "3 for the first document and 1 for each of the others")
    }

    @Test
    fun aFewBytesAfterALongConnectAreNoProofEither() = runBlocking {
        val time = TestTimeSource()
        val attempts = Attempts()
        requestAll(queue(maxTransfers = 1, time = time), books(4)) { initials ->
            attempts.next(initials)
            time += 60.seconds
            time.stallAfter(5.seconds)
        }
        assertEquals(mapOf("B1" to 3, "B2" to 1, "B3" to 1, "B4" to 1), attempts.all)
        assertEquals(1, errors.size)
    }

    @Test
    fun dataThatKeptComingForAMinuteIsProof() = runBlocking {
        val time = TestTimeSource()
        val attempts = Attempts()
        requestAll(queue(maxTransfers = 1, time = time), books(2)) { initials ->
            time.stallAfter(if (attempts.next(initials) == 1 && initials == "B2") 61.seconds else Duration.ZERO)
        }
        assertEquals(mapOf("B1" to 3, "B2" to 3), attempts.all)
        assertEquals(2, errors.size)
    }
}
