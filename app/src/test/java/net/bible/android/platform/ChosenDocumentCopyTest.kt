package net.bible.android.platform

import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.sharedcore.platform.files.DeliveryResult
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** A backup that could not be copied completely must not stay where it looks like a good one (#4421). */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK], shadows = [ShadowSync::class])
class ChosenDocumentCopyTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val timeout: Timeout = Timeout.seconds(120)

    private val authority = "net.bible.test.documents"
    private val destination = Uri.parse("content://$authority/document/backup.zip")
    private val resolver get() = RuntimeEnvironment.getApplication().contentResolver
    private lateinit var provider: TestDocumentProvider

    @Before fun setup() {
        provider = Robolectric.buildContentProvider(TestDocumentProvider::class.java)
            .create(ProviderInfo().also { it.authority = authority }).get()
        provider.holds(folder.newFile(), "")
    }

    @After fun resetSync() = ShadowSync.reset()

    private fun source() = folder.newFile().apply { writeText("the backup") }

    private fun destinationIs(stream: () -> OutputStream) =
        shadowOf(resolver).registerOutputStreamSupplier(destination, stream)

    private fun failingWith(error: Exception) = destinationIs {
        object : OutputStream() {
            override fun write(b: Int) = throw error
        }
    }

    private fun copy() = runBlocking { copyToChosenDocument(resolver, source(), destination) }

    @Test fun aCompleteCopyIsKept() {
        val written = ByteArrayOutputStream()
        destinationIs { written }
        assertEquals(DeliveryResult.DELIVERED, copy())
        assertArrayEquals("the backup".toByteArray(), written.toByteArray())
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    @Test fun aFullStorageRemovesTheIncompleteDocument() {
        failingWith(IOException("write failed: ENOSPC (No space left on device)"))
        assertEquals(DeliveryResult.DISK_FULL, copy())
        assertEquals(listOf(destination), provider.deleted)
    }

    @Test fun anyOtherWriteFailureRemovesItToo() {
        failingWith(IOException("broken pipe"))
        assertEquals(DeliveryResult.FAILED, copy())
        assertEquals(listOf(destination), provider.deleted)
    }

    @Test fun aFailureOnClosingRemovesIt() {
        destinationIs {
            object : ByteArrayOutputStream() {
                override fun close() = throw IOException("upload failed")
            }
        }
        assertEquals(DeliveryResult.FAILED, copy())
        assertEquals(listOf(destination), provider.deleted)
    }

    @Test fun anUncheckedFailureOfTheProviderRemovesItAndIsNotSwallowed() {
        val failure = SecurityException("access withdrawn")
        failingWith(failure)
        assertEquals(failure, assertThrows(SecurityException::class.java) { copy() })
        assertEquals(listOf(destination), provider.deleted)
    }

    @Test fun aFailedRemovalDoesNotHideTheOriginalError() {
        provider.refuses = true
        failingWith(IOException("No space left on device"))
        assertEquals(DeliveryResult.DISK_FULL, copy())
        assertEquals(listOf(destination), provider.deleted)
    }

    @Test fun aDocumentThatHadContentStaysWhenTheCopyFails() {
        provider.size = 5
        failingWith(IOException("broken pipe"))
        assertEquals(DeliveryResult.FAILED_INCOMPLETE, copy())
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    @Test fun aDocumentOfUnknownSizeStaysWhenTheCopyFails() {
        provider.size = null
        failingWith(IOException("broken pipe"))
        assertEquals(DeliveryResult.FAILED_INCOMPLETE, copy())
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    @Test fun aFailingSizeQueryIsAnUnknownSize() {
        provider.queryFails = true
        failingWith(IOException("No space left on device"))
        assertEquals(DeliveryResult.DISK_FULL_INCOMPLETE, copy())
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    @Test fun aNewDocumentThatCannotBeOpenedIsRemoved() {
        destinationIs { throw IllegalStateException("cannot open") }
        assertEquals(DeliveryResult.FAILED, copy())
        assertEquals(listOf(destination), provider.deleted)
    }

    @Test fun aFullStorageIsRecognisedWhenOpening() {
        destinationIs { throw IOException("open failed: ENOSPC (No space left on device)") }
        assertEquals(DeliveryResult.DISK_FULL, copy())
        assertEquals(listOf(destination), provider.deleted)
    }

    /** Since Android 10 the mode "w" leaves the rest of a longer file after the new content (#4462). */
    @Test fun aLargerDocumentIsReplacedCompletely() {
        val document = provider.holds(folder.newFile(), "an older and much longer backup")
        assertEquals(DeliveryResult.DELIVERED, copy())
        assertEquals("the backup", document.readText())
    }

    @Test fun aNewDocumentIsWrittenAlsoWhenTheProviderCannotTruncate() {
        val document = provider.holds(folder.newFile(), "")
        provider.refusesTruncation = true
        assertEquals(DeliveryResult.DELIVERED, copy())
        assertEquals("the backup", document.readText())
    }

    @Test fun aDocumentWithContentIsLeftAloneWhenTheProviderCannotTruncate() {
        val document = provider.holds(folder.newFile(), "an older and much longer backup")
        provider.refusesTruncation = true
        assertEquals(DeliveryResult.FAILED, copy())
        assertEquals("an older and much longer backup", document.readText())
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    /** Android's stream drops the errors of its `close()`, so only a sync tells that the storage failed (#4463). */
    @Test fun aStorageThatFailsAfterTheLastWriteIsAFailedCopy() {
        ShadowSync.errno = OsConstants.EIO
        assertEquals(DeliveryResult.FAILED, copy())
        assertEquals(listOf(destination), provider.deleted)
    }

    @Test fun aStorageThatIsFullOnlyAtTheSyncIsReportedAsFull() {
        ShadowSync.errno = OsConstants.ENOSPC
        assertEquals(DeliveryResult.DISK_FULL, copy())
        assertEquals(listOf(destination), provider.deleted)
    }

    @Test fun aFailedSyncKeepsADocumentThatHadContent() {
        provider.holds(folder.newFile(), "older")
        ShadowSync.errno = OsConstants.EIO
        assertEquals(DeliveryResult.FAILED_INCOMPLETE, copy())
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    @Test fun aStorageThatCannotSyncStillSaves() {
        for (errno in listOf(OsConstants.EINVAL, OsConstants.ENOTSUP, OsConstants.EOPNOTSUPP, OsConstants.ENOSYS)) {
            val document = provider.holds(folder.newFile(), "")
            ShadowSync.errno = errno
            ShadowSync.synced = 0
            assertEquals("errno $errno", DeliveryResult.DELIVERED, copy())
            assertEquals("the backup", document.readText())
            assertEquals("the sync was tried", 1, ShadowSync.synced)
        }
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    /** `FuseAppLoop` answers `EBADF` for any failure of a proxy descriptor's provider that is not an errno. */
    @Test fun aSyncAnsweredWithABadDescriptorIsAFailedCopy() {
        ShadowSync.errno = OsConstants.EBADF
        assertEquals(DeliveryResult.FAILED, copy())
        assertEquals(listOf(destination), provider.deleted)
    }

    @Test fun aDocumentBehindAPipeIsSaved() {
        val (readEnd, writeEnd) = ParcelFileDescriptor.createReliablePipe()
        provider.pipe = writeEnd
        ShadowSync.errno = OsConstants.EINVAL // what a pipe answers
        assertEquals(DeliveryResult.DELIVERED, copy())
        assertEquals("the backup", ParcelFileDescriptor.AutoCloseInputStream(readEnd).use { it.readBytes().decodeToString() })
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    /** A cloud provider may tell the size 0 of an upload that it has not finished (#4463). */
    @Test fun aDocumentWithContentStaysAlsoWhenItsSizeIsToldAsZero() {
        val document = provider.holds(folder.newFile(), "older")
        provider.size = 0
        failingWith(IOException("broken pipe"))
        assertEquals(DeliveryResult.FAILED_INCOMPLETE, copy())
        assertEquals(emptyList<Uri>(), provider.deleted)
        assertEquals("older", document.readText())
    }

    @Test fun aDocumentWithContentAndSizeZeroIsNotOpenedWithoutTruncation() {
        val document = provider.holds(folder.newFile(), "an older and much longer backup")
        provider.size = 0
        provider.refusesTruncation = true
        assertEquals(DeliveryResult.FAILED, copy())
        assertEquals("an older and much longer backup", document.readText())
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    @Test fun aDocumentThatCannotBeReadIsNotKnownToBeEmpty() {
        provider.refusesReading = true
        failingWith(IOException("broken pipe"))
        assertEquals(DeliveryResult.FAILED_INCOMPLETE, copy())
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    @Test fun aCopyThatFailsPartwayKeepsADocumentThatHadContent() {
        val document = provider.holds(folder.newFile(), "older")
        destinationIs {
            object : FileOutputStream(document) {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    super.write(b, off, 3)
                    throw IOException("write failed: EIO (I/O error)")
                }
            }
        }
        assertEquals(DeliveryResult.FAILED_INCOMPLETE, copy())
        assertEquals("the", document.readText())
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    @Test fun aDocumentWithContentThatCannotBeOpenedStays() {
        provider.holds(folder.newFile(), "older")
        destinationIs { throw IllegalStateException("cannot open") }
        assertEquals(DeliveryResult.FAILED, copy())
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    /** A limit within which the check's thread surely gets to the document, also on a loaded machine. */
    private val REACHES_THE_READ = 2.seconds

    /** Lets a test block the provider and tells whether what the check had opened was closed again. */
    private inner class BlockedRead {
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val closed = CountDownLatch(1)

        init {
            shadowOf(resolver).registerInputStreamSupplier(destination) {
                object : InputStream() {
                    override fun read(): Int {
                        started.countDown()
                        release.await()
                        return -1
                    }
                    override fun close() = closed.countDown()
                }
            }
        }
    }

    /**
     * A save that fails while writing. It is not a child of the test's scope, which would wait for it before the test
     * could release a blocked provider: a hang must be a failure and not a stuck run.
     */
    private fun failingSave(limit: Duration) = CoroutineScope(Dispatchers.IO).async {
        runCatching { resolver.replaceDocument(destination, limit) { throw IOException("broken pipe") } }
    }

    private fun assertFailedSaveKeepsTheDocument(limit: Duration = 100.milliseconds) = runBlocking {
        val result = withTimeoutOrNull(5.seconds) { failingSave(limit).await() }
        assertEquals("the save finished", "broken pipe", result?.exceptionOrNull()?.message)
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    @Test fun aReadThatNeverAnswersDoesNotHoldTheSave() {
        val read = BlockedRead()
        try {
            assertFailedSaveKeepsTheDocument(REACHES_THE_READ)
            read.release.countDown()
            assertTrue("the late stream is closed", read.closed.await(5, TimeUnit.SECONDS))
            assertEquals("a late answer has no effect", emptyList<Uri>(), provider.deleted)
        } finally {
            read.release.countDown()
        }
    }

    /** Lets the blocked size query go on and waits until the check's thread has done all that it will do. */
    private fun endBlockedQuery(release: CountDownLatch) {
        // A loaded machine may start the check's thread only after the save's limit.
        assertTrue(provider.queryStarted.await(5, TimeUnit.SECONDS))
        release.countDown()
        val check = checkNotNull(provider.queryThread)
        check.join(5_000)
        assertFalse("the check ended", check.isAlive)
    }

    /** Counts the reads of the document that the check starts. */
    private fun countingReads(): AtomicInteger {
        val opened = AtomicInteger()
        shadowOf(resolver).registerInputStreamSupplier(destination) {
            opened.incrementAndGet()
            ByteArrayInputStream(ByteArray(0))
        }
        return opened
    }

    @Test fun aSizeQueryThatNeverAnswersDoesNotHoldTheSave() {
        val release = CountDownLatch(1)
        provider.queryWaitsFor = release
        try {
            assertFailedSaveKeepsTheDocument()
            endBlockedQuery(release)
        } finally {
            release.countDown()
        }
    }

    /** The save writes the document by then. */
    @Test fun aSizeAnsweredAfterTheLimitStartsNoRead() {
        val release = CountDownLatch(1)
        provider.queryWaitsFor = release
        val opened = countingReads()
        try {
            assertFailedSaveKeepsTheDocument()
            endBlockedQuery(release)
            assertEquals(0, opened.get())
        } finally {
            release.countDown()
        }
    }

    @Test fun aSizeAnsweredAfterACancelledSaveStartsNoRead() {
        val release = CountDownLatch(1)
        provider.queryWaitsFor = release
        val opened = countingReads()
        try {
            runBlocking {
                val save = failingSave(1.minutes)
                assertTrue(provider.queryStarted.await(5, TimeUnit.SECONDS))
                save.cancel()
                assertNotNull("cancelled at once", withTimeoutOrNull(5.seconds) { save.join() })
            }
            endBlockedQuery(release)
            assertEquals(0, opened.get())
        } finally {
            release.countDown()
        }
    }

    @Test fun aStreamOpenedAfterTheLimitIsClosedUnread() {
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val reads = AtomicInteger()
        shadowOf(resolver).registerInputStreamSupplier(destination) {
            release.await()
            object : InputStream() {
                override fun read(): Int {
                    reads.incrementAndGet()
                    return -1
                }
                override fun close() = closed.countDown()
            }
        }
        try {
            assertFailedSaveKeepsTheDocument(REACHES_THE_READ)
            release.countDown()
            assertTrue("the late stream is closed", closed.await(5, TimeUnit.SECONDS))
            assertEquals(0, reads.get())
        } finally {
            release.countDown()
        }
    }

    /** What the check's own thread does not catch goes to the app's crash handler, and the save waits out its limit. */
    @Test fun anErrorInTheCheckIsAnUnknownContentAndNotACrash() {
        shadowOf(resolver).registerInputStreamSupplier(destination) { throw AssertionError("provider bug") }
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            runBlocking {
                val save = failingSave(1.minutes)
                val result = withTimeoutOrNull(5.seconds) { save.await() }
                save.cancel()
                assertEquals("nothing uncaught", emptyList<Throwable>(), uncaught)
                assertEquals("the save finished", "broken pipe", result?.exceptionOrNull()?.message)
            }
            assertEquals(emptyList<Uri>(), provider.deleted)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(handler)
        }
    }

    @Test fun aSaveCanBeCancelledWhileTheStorageDoesNotAnswer() {
        val read = BlockedRead()
        try {
            runBlocking {
                val save = failingSave(1.minutes)
                assertTrue(read.started.await(5, TimeUnit.SECONDS))
                save.cancel()
                assertNotNull("cancelled at once", withTimeoutOrNull(5.seconds) { save.join() })
                assertEquals(emptyList<Uri>(), provider.deleted)
            }
        } finally {
            read.release.countDown()
        }
    }

    @Test fun aProviderThatGivesNoStreamIsAFailedCopy() {
        provider.givesNoStream = true
        assertEquals(DeliveryResult.FAILED, copy())
        assertEquals(listOf(destination), provider.deleted)
    }

    @Test fun aFullStorageWhileOverwritingIsToldToLeaveTheFileIncomplete() {
        val document = provider.holds(folder.newFile(), "older")
        destinationIs {
            object : FileOutputStream(document) {
                override fun write(b: ByteArray, off: Int, len: Int) =
                    throw IOException("write failed: ENOSPC (No space left on device)")
            }
        }
        assertEquals(DeliveryResult.DISK_FULL_INCOMPLETE, copy())
    }

    /** A document that was known to be empty had nothing to lose, also when it cannot be removed. */
    @Test fun anEmptyDocumentThatCannotBeRemovedIsNotToldAsIncomplete() {
        provider.refuses = true
        failingWith(IOException("broken pipe"))
        assertEquals(DeliveryResult.FAILED, copy())
    }
}
