package net.bible.android.control.download

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.bible.android.control.download.DocumentStatus.DocumentInstallStatus
import net.bible.sharedcore.http.DownloadTimeoutException
import net.bible.sharedcore.http.DownloadTransportException
import net.bible.sharedcore.http.InsecureUrlException
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.UserNotifier
import net.bible.sharedcore.settings.DeviceLocalPrefs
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
        if (method.returnType == String::class.java) (listOf(method.name) + args.orEmpty()).joinToString(" ") else null
    } as CoreStrings
    private val prefs = MapPrefs()
    private val statuses = CopyOnWriteArrayList<DocumentStatus>()
    private val held = AtomicInteger()
    private val released = AtomicInteger()

    private fun queue(maxTransfers: Int = 3, retryDelaysMs: List<Long> = listOf(1L, 1L)) = DownloadQueue(
        statuses::add, notifier, strings, PendingRepoInstalls(prefs),
        { held.incrementAndGet(); { released.incrementAndGet() } }, maxTransfers, retryDelaysMs,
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
    fun retriesEndWithOneErrorThatNamesTheConnection() = runBlocking {
        val attempts = AtomicInteger()
        val queue = queue()
        queue.addDocumentToDownloadQueue(book, "R") { attempts.incrementAndGet(); throw timeout() }
        assertEquals(3, attempts.get())
        assertEquals(listOf(DocumentInstallStatus.ERROR_DOWNLOADING), outcomes(book))
        assertEquals(listOf("errorDownloadingConnection ${book.name}"), errors.toList())
        assertEquals("errorDownloadingConnection ${book.name}", statuses.last().errorText, "the activity list tells the same reason")
        assertTrue(queue.isErrorDownloading(book))
        assertFalse(queue.isInQueue(book))
        assertEquals(emptyList(), pending(), "the user has seen the error")
        assertEquals(held.get(), released.get())
    }

    @Test
    fun aConnectionThatNeverAnsweredIsAlsoReportedAsTheConnection() = runBlocking {
        queue().addDocumentToDownloadQueue(book, "R") { throw noAnswer() }
        assertEquals(listOf("errorDownloadingConnection ${book.name}"), errors.toList())
    }

    @Test
    fun onlyALostConnectionIsTriedAgain() {
        val failures = mapOf(
            "HTTP error" to DownloadException(URI("https://example.org/m.zip"), 404),
            "broken module" to InstallException("broken zip"),
            "disk" to InstallException("disk", okio.IOException("No space left on device")),
            "insecure redirect" to InstallException("x", InsecureUrlException("http://example.org/m.zip")),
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
}
