package net.bible.android.platform

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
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
import java.io.FileNotFoundException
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
    private lateinit var provider: DeletingProvider

    @Before fun setup() {
        provider = Robolectric.buildContentProvider(DeletingProvider::class.java)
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

    @Test fun nothingIsRemovedWhenTheDocumentCannotBeOpened() {
        destinationIs { throw IllegalStateException("cannot open") }
        assertThrows(IllegalStateException::class.java) { copy() }
        assertEquals(emptyList<Uri>(), provider.deleted)
    }

    class DeletingProvider : ContentProvider() {
        val deleted = mutableListOf<Uri>()
        var refuses = false
        override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
            @Suppress("DEPRECATION")
            deleted += extras!!.getParcelable<Uri>("uri")!!
            if (refuses) throw FileNotFoundException("cannot delete")
            return Bundle()
        }
        override fun onCreate() = true
        override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
        override fun getType(uri: Uri): String = DocumentsContract.Document.MIME_TYPE_DIR
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }
}
