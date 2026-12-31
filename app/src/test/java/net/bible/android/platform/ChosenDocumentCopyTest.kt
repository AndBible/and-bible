package net.bible.android.platform

import android.content.pm.ProviderInfo
import android.net.Uri
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.sharedcore.platform.files.DeliveryResult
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
import java.io.IOException
import java.io.OutputStream

/** A backup that could not be copied completely must not stay where it looks like a good one (#4421). */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class ChosenDocumentCopyTest {
    @get:Rule val folder = TemporaryFolder()

    private val authority = "net.bible.test.documents"
    private val destination = Uri.parse("content://$authority/document/backup.zip")
    private val resolver get() = RuntimeEnvironment.getApplication().contentResolver
    private lateinit var provider: TestDocumentProvider

    @Before fun setup() {
        provider = Robolectric.buildContentProvider(TestDocumentProvider::class.java)
            .create(ProviderInfo().also { it.authority = authority }).get()
    }

    private fun source() = folder.newFile().apply { writeText("the backup") }

    private fun destinationIs(stream: () -> OutputStream) =
        shadowOf(resolver).registerOutputStreamSupplier(destination, stream)

    private fun failingWith(error: Exception) = destinationIs {
        object : OutputStream() {
            override fun write(b: Int) = throw error
        }
    }

    private fun copy() = copyToChosenDocument(resolver, source(), destination)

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
        assertEquals(DeliveryResult.FAILED, copy())
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    @Test fun aDocumentOfUnknownSizeStaysWhenTheCopyFails() {
        provider.size = null
        failingWith(IOException("broken pipe"))
        assertEquals(DeliveryResult.FAILED, copy())
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    @Test fun aFailingSizeQueryIsAnUnknownSize() {
        provider.queryFails = true
        failingWith(IOException("No space left on device"))
        assertEquals(DeliveryResult.DISK_FULL, copy())
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    @Test fun aDocumentThatCannotBeOpenedIsAFailedCopy() {
        destinationIs { throw IllegalStateException("cannot open") }
        assertEquals(DeliveryResult.FAILED, copy())
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    @Test fun aFullStorageIsRecognisedWhenOpening() {
        destinationIs { throw IOException("open failed: ENOSPC (No space left on device)") }
        assertEquals(DeliveryResult.DISK_FULL, copy())
        assertEquals(emptyList<Uri>(), provider.deleted)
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
}
