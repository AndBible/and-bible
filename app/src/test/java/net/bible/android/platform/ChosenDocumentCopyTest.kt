package net.bible.android.platform

import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import kotlinx.coroutines.runBlocking
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.sharedcore.platform.files.DeliveryResult
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/** A backup that could not be copied completely must not stay where it looks like a good one (#4421). */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK], shadows = [ShadowSync::class])
class ChosenDocumentCopyTest {
    @get:Rule val folder = TemporaryFolder()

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
