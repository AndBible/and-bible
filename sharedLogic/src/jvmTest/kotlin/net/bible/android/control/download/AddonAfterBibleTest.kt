package net.bible.android.control.download

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.bible.android.control.activity.ActivityCenter
import net.bible.android.control.activity.ActivityState
import net.bible.android.control.activity.DownloadActivitySource
import net.bible.android.control.download.DocumentStatus.DocumentInstallStatus
import net.bible.service.download.DownloadManager
import net.bible.service.download.RepoFactory
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.UserNotifier
import net.bible.sharedcore.settings.DeviceLocalPrefs
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookMetaData
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.install.DownloadCancelledException
import org.crosswire.jsword.book.install.InstallException
import org.crosswire.jsword.book.sword.NullBackend
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.book.sword.SwordBookMetaData
import java.lang.reflect.Proxy
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A Strong's add-on waits for its Bible (#3576): the part of the chain that outlives the download page. */
class AddonAfterBibleTest {
    private val prefs = object : DeviceLocalPrefs {
        val map = java.util.concurrent.ConcurrentHashMap<String, Any>()
        override fun getString(key: String, default: String?) = map[key] as? String ?: default
        override fun getBoolean(key: String, default: Boolean) = map[key] as? Boolean ?: default
        /** The threads that wrote. */
        val writers = java.util.concurrent.CopyOnWriteArrayList<String>()
        override fun setString(key: String, value: String) { writers += Thread.currentThread().name; map[key] = value }
        override fun setStringDurably(key: String, value: String) = setString(key, value)
        override fun setBoolean(key: String, value: Boolean) { map[key] = value }
        override fun remove(key: String) { writers += Thread.currentThread().name; map.remove(key) }
    }
    private inline fun <reified T : Any> stub(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ ->
            when (m.returnType) { String::class.java -> m.name; java.lang.Long.TYPE -> 1000L; else -> null }
        } as T

    private val control = DownloadControl(stub<UserNotifier>(), stub<CoreStrings>(), stub<AppEnvironment>(), PendingRepoInstalls(prefs))

    private fun book(initials: String, vararg conf: String) = SwordBook(
        SwordBookMetaData(
            (listOf("[$initials]", "Description=Name of $initials", "Lang=en", "Version=1.0") + conf).joinToString("\n").encodeToByteArray(), initials,
        ).apply { setProperty(DownloadManager.REPOSITORY_KEY, "R1") },
        NullBackend(),
    )
    private val bible = book("WaitBible", "ModDrv=RawText", "Versification=KJV")
    private val addon = book("WaitStrongs", "ModDrv=RawGenBook", "Category=And Bible", "AndBibleStrongsFor=waitbible")

    private fun install(book: Book) = Books.installed().addBook(book)

    @AfterTest fun uninstall() {
        for (book in listOf(bible, addon)) if (Books.installed().getBook(book.initials) != null) Books.installed().removeBook(book)
    }

    private val events = mutableListOf<Pair<String, DocumentInstallStatus>>().also { list ->
        control.progress.subscribe { synchronized(list) { list += it.id to it.documentInstallStatus } }
    }
    private fun statusOfAddon() = control.getDocumentStatus(addon).documentInstallStatus
    private fun pendingAtTheNextLaunch() = PendingRepoInstalls(prefs).interrupted { false }.map { it.initials }

    private lateinit var latestWait: BibleWait

    /** The requests are remembered on another thread. */
    private fun eventually(condition: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!condition()) { assertTrue(System.nanoTime() < end, "timeout"); Thread.sleep(5) }
    }

    /** What [DownloadControl.bibleArrived] answers when the Bible's transfer, running when it is asked, ends with [end]. */
    private fun arrivesAfter(duringTransfer: () -> Unit = {}, end: () -> Unit): Boolean = runBlocking {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val transfer = async(Dispatchers.Default) {
            control.downloadQueue.addDocumentToDownloadQueue(bible, "R1") { started.complete(Unit); gate.await(); end() }
        }
        withTimeout(10_000) { started.await() }
        val wait = assertNotNull(control.waitForBible(addon)).also { latestWait = it }
        val arrived = async(Dispatchers.Default) { control.bibleArrived(wait, bible) }
        eventually { "WaitStrongs" in pendingAtTheNextLaunch() }
        duringTransfer()
        if (control.downloadQueue.isBibleWaiting(addon.repoIdentity)) assertFalse(arrived.isCompleted, "the Bible is still being transferred")
        gate.complete(Unit)
        withTimeout(10_000) { transfer.await(); arrived.await() }
    }

    @Test fun theAddonIsDownloadedOnceTheBibleIsInstalled() {
        val arrived = arrivesAfter(duringTransfer = {
            assertEquals(DocumentInstallStatus.BEING_INSTALLED, statusOfAddon())
            assertTrue("R1--WaitStrongs" to DocumentInstallStatus.BEING_INSTALLED in events)
            assertEquals(setOf("WaitBible", "WaitStrongs"), pendingAtTheNextLaunch().toSet(), "the app can be stopped now")
            assertEquals(emptyList(), control.interruptedInstalls(), "but they are not interrupted yet")
            assertNull(control.waitForBible(addon), "a second tap")
        }) { install(bible) }
        assertTrue(arrived)
        assertEquals(listOf("WaitStrongs"), pendingAtTheNextLaunch(), "the app can be stopped before the add-on's transfer")
    }

    @Test fun withoutItsBibleTheAddonReturnsToNotInstalled() {
        val ends = mapOf<String, () -> Unit>(
            "failed" to { throw InstallException("broken zip") },
            "cancelled" to { throw DownloadCancelledException(java.net.URI("https://example.org/a.zip")) },
        )
        for ((name, end) in ends) {
            events.clear()
            assertFalse(arrivesAfter(end = end), name)
            assertEquals(DocumentInstallStatus.NOT_INSTALLED, statusOfAddon(), name)
            assertEquals(DocumentInstallStatus.NOT_INSTALLED, events.last { it.first == "R1--WaitStrongs" }.second, name)
            assertEquals(emptyList(), pendingAtTheNextLaunch(), name)
        }
    }

    /** The old version is still there, but what was asked for with the add-on did not happen. */
    @Test fun aFailedOrCancelledUpdateOfAnInstalledBibleStopsTheAddonToo() {
        install(bible)
        assertFalse(arrivesAfter { throw InstallException("broken zip") }, "failed")
        assertFalse(arrivesAfter { throw DownloadCancelledException(java.net.URI("https://example.org/a.zip")) }, "cancelled")
        assertEquals(DocumentInstallStatus.NOT_INSTALLED, statusOfAddon())
        assertEquals(emptyList(), pendingAtTheNextLaunch())
        assertTrue(arrivesAfter { }, "the next update succeeds")
    }

    @Test fun theWaitingAddonCanBeCancelledByItself() {
        val arrived = arrivesAfter(duringTransfer = {
            control.cancelDownload(addon)
            assertEquals(DocumentInstallStatus.NOT_INSTALLED, statusOfAddon())
            assertEquals("R1--WaitStrongs" to DocumentInstallStatus.NOT_INSTALLED, events.last())
            // While the Bible's transfer goes on: the app can be stopped before it ends.
            eventually { pendingAtTheNextLaunch() == listOf("WaitBible") }
        }) { install(bible) }
        assertFalse(arrived)
    }

    @Test fun aBibleThatIsNotBeingTransferredIsNotWaitedFor() = runBlocking {
        assertFalse(withTimeout(10_000) { control.bibleArrived(assertNotNull(control.waitForBible(addon)), bible) })
        install(bible)
        assertTrue(withTimeout(10_000) { control.bibleArrived(assertNotNull(control.waitForBible(addon)), bible) })
    }

    /** The first wait must neither end the second nor forget its request. */
    @Test fun anAddonCancelledAndRequestedAgainAtOnceWaits() = runBlocking {
        install(bible)
        val first = assertNotNull(control.waitForBible(addon))
        control.cancelDownload(addon)
        val second = assertNotNull(control.waitForBible(addon))
        assertTrue(control.bibleArrived(second, bible))
        assertFalse(control.bibleArrived(first, bible))
        assertEquals(DocumentInstallStatus.BEING_INSTALLED, statusOfAddon())
        assertEquals(listOf("WaitStrongs"), pendingAtTheNextLaunch())
    }

    /** The page's own request of the Bible may not have reached the queue when the add-on starts to wait. */
    @Test fun theRequestOfTheBibleIsWaitedForBeforeItsTransferStarts() = runBlocking {
        val request = Job()
        val wait = assertNotNull(control.waitForBible(addon))
        val arrived = async(Dispatchers.Default) { control.bibleArrived(wait, bible, request) }
        eventually { "WaitStrongs" in pendingAtTheNextLaunch() }
        kotlinx.coroutines.delay(50)
        assertFalse(arrived.isCompleted)
        install(bible)
        request.complete()
        assertTrue(withTimeout(10_000) { arrived.await() })
    }

    // --- The add-on's row in the activity list ---

    private var now = 0L
    private val center = ActivityCenter(CoroutineScope(Job() + Dispatchers.Unconfined)) { now }
    private val activity = DownloadActivitySource(
        center, control.progress, titleOf = { control.documentName(it) ?: it.substringAfter("--") }, failedText = { "$it failed" },
        cancelFor = control::cancelActionFor,
    )

    /** The add-on's rows (title, state) once a row is old enough to be shown. */
    private fun rowsOfAddon(): List<Pair<String, ActivityState>> {
        now += 2 * ActivityCenter.DEBOUNCE_MS
        center.markAllRead() // looks at the clock again
        return center.items.value.filter { it.id == "download:R1--WaitStrongs" }.map { it.title to it.state }
    }
    private val waitingRow = listOf("Name of WaitStrongs" to ActivityState.RUNNING)

    @Test fun theRowOfAWaitingAddonEndsWhenItsBibleFailsOrIsCancelled() {
        val ends = mapOf<String, () -> Unit>(
            "failed" to { throw InstallException("broken zip") },
            "cancelled" to { throw DownloadCancelledException(java.net.URI("https://example.org/a.zip")) },
        )
        for ((name, end) in ends) {
            assertFalse(arrivesAfter(duringTransfer = { assertEquals(waitingRow, rowsOfAddon(), name) }, end = end), name)
            assertEquals(emptyList(), rowsOfAddon(), name)
        }
    }

    @Test fun theRowOfAWaitingAddonEndsWhenTheWaitIsCancelled() {
        arrivesAfter(duringTransfer = {
            assertEquals(waitingRow, rowsOfAddon())
            control.cancelDownload(addon)
            assertEquals(emptyList(), rowsOfAddon())
        }) { install(bible) }
        assertEquals(emptyList(), rowsOfAddon())
    }

    @Test fun theAddonHasOneRowFromTheWaitToTheEndOfItsTransfer() {
        assertTrue(arrivesAfter(duringTransfer = { assertEquals(waitingRow, rowsOfAddon()) }) { install(bible) })
        assertEquals(waitingRow, rowsOfAddon())
        transferAddon { assertEquals(waitingRow, rowsOfAddon()) }
        assertEquals(listOf("Name of WaitStrongs" to ActivityState.SUCCEEDED), rowsOfAddon())
        assertEquals(emptyList(), pendingAtTheNextLaunch())
    }

    private fun transferAddon(transfer: () -> Unit) = runBlocking {
        control.downloadQueue.addDocumentToDownloadQueue(addon, "R1", latestWait) { transfer() }
    }

    /** Whether the status and the activity row of the add-on say that it waits, and the percentage of that row. */
    private fun waitingOfAddon(): Triple<Boolean, Boolean, Int?> {
        rowsOfAddon()
        val row = center.items.value.single { it.id == "download:R1--WaitStrongs" }
        return Triple(control.getDocumentStatus(addon).waiting, row.waiting, row.progress)
    }

    /** The mark of any download that waits for its turn. A turn is free here, so the add-on's own transfer never waits for one. */
    @Test fun theAddonIsMarkedAsWaitingUntilItsTransferStarts() {
        val waits = Triple(true, true, null)
        assertTrue(arrivesAfter(duringTransfer = {
            assertEquals(waits, waitingOfAddon())
            assertNotNull(control.cancelActionFor(addon.repoIdentity), "it can be cancelled")
            assertNotNull(center.items.value.single { it.id == "download:R1--WaitStrongs" }.cancel, "also from the activity list")
        }) { install(bible) })
        assertEquals(waits, waitingOfAddon(), "its transfer has not started yet")
        var transferred = false
        transferAddon {
            assertEquals(Triple(false, false, 0), waitingOfAddon(), "before the transfer reports any progress")
            transferred = true
        }
        assertTrue(transferred)
    }

    @Test fun aCancelBetweenTheBiblesArrivalAndTheAddonsTransferIsNotLost() {
        assertTrue(arrivesAfter { install(bible) })
        control.cancelDownload(addon)
        var transferred = false
        transferAddon { transferred = true }
        assertFalse(transferred)
        assertEquals(DocumentInstallStatus.NOT_INSTALLED, statusOfAddon())
        assertEquals(emptyList(), rowsOfAddon())
        assertEquals(emptyList(), pendingAtTheNextLaunch())
    }

    /** Never asked: [downloadThatFails] fails before. */
    private fun unusedRepoFactory(): RepoFactory {
        val unsafe = Class.forName("sun.misc.Unsafe")
        val instance = unsafe.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return unsafe.getMethod("allocateInstance", Class::class.java).invoke(instance, RepoFactory::class.java) as RepoFactory
    }

    /** The add-on's own download after its Bible has arrived; [failure] is thrown where its metadata is reloaded. */
    private suspend fun downloadThatFails(failure: () -> Throwable) {
        val unreadable = object : Book by addon {
            override var bookMetaData: BookMetaData
                get() = throw failure()
                set(value) = Unit
        }
        control.downloadDocument(unusedRepoFactory(), unreadable, latestWait)
    }

    @Test fun anyExceptionBeforeTheTransferEndsTheWait() {
        for (failure in listOf(NullPointerException("metadata"), NoClassDefFoundError("driver"))) {
            assertTrue(arrivesAfter { install(bible) })
            assertEquals(waitingRow, rowsOfAddon())
            assertSame(failure, runBlocking { runCatching { downloadThatFails { failure } }.exceptionOrNull() })
            assertEquals(DocumentInstallStatus.NOT_INSTALLED, statusOfAddon(), "$failure")
            assertEquals(emptyList(), rowsOfAddon(), "$failure")
            assertEquals(emptyList(), pendingAtTheNextLaunch(), "$failure")
        }
    }

    /** As when a transfer is cancelled with its caller: over here, and the next launch reports the request. */
    @Test fun aCancelledCallerEndsTheWaitAndKeepsTheRequest() = runBlocking {
        assertTrue(withContext(Dispatchers.IO) { arrivesAfter { install(bible) } })
        val caller = launch(Dispatchers.Default) {
            downloadThatFails { coroutineContext.cancel(); CancellationException("caller gone") }
        }
        withTimeout(10_000) { caller.join() }
        assertTrue(caller.isCancelled)
        assertEquals(DocumentInstallStatus.NOT_INSTALLED, statusOfAddon())
        assertEquals(emptyList(), rowsOfAddon())
        assertEquals(listOf("WaitStrongs"), pendingAtTheNextLaunch())
    }

    /** Main must never write there: on iOS another thread's write waits for Main while it holds the store's lock (#3973). */
    @Test fun theCallingThreadWritesNoPendingInstall() = runBlocking {
        val main = Executors.newSingleThreadExecutor { Thread(it, "test-main") }.asCoroutineDispatcher()
        try {
            withContext(main) {
                for (cancel in listOf(true, false)) {
                    val wait = assertNotNull(control.waitForBible(addon))
                    if (cancel) control.cancelDownload(addon)
                    control.bibleArrived(wait, bible)
                }
            }
        } finally { main.close() }
        assertEquals(emptyList(), prefs.writers.filter { it.startsWith("test-main") })
        assertTrue(prefs.writers.isNotEmpty())
        assertEquals(emptyList(), pendingAtTheNextLaunch())
    }
}
