package net.bible.service.cloudsync.nextcloud

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import net.bible.android.TestBibleApplication
import net.bible.android.view.activity.base.ActivityBase
import net.bible.service.cloudsync.CloudFileExistsException
import net.bible.service.cloudsync.CloudSyncUserFacingException
import net.bible.test.DatabaseResetter
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * #4298: a PUT the Nextcloud server refuses (409 into a deleted folder, 507) passed as an upload, and the sync then
 * recorded a patch that was never stored. [NextCloudAdapter.upload] must throw, and [NextCloudAdapter.uploadNew] must
 * not replace a file that already exists.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class)
@LooperMode(LooperMode.Mode.LEGACY)
class NextCloudUploadTest {
    class SignInActivity : ActivityBase()
    @After fun reset() = DatabaseResetter.resetDatabase()

    private val parent = "/sync-bookmarks/device-1"
    private val target = "$parent/1.1.sqlite3.gz"

    @Test fun refusedPutThrows() = withAdapter { dav, adapter, file ->
        dav.putCode = 409
        val e = assertThrows(IOException::class.java) {
            awaitOperation { adapter.upload("1.1.sqlite3.gz", file, parent) }
        }
        assertFalse(e is CloudFileExistsException)
        assertEquals(listOf(target), dav.puts.toList())
    }

    @Test fun uploadNewRefusesAnExistingFileWithoutAPut() = withAdapter { dav, adapter, file ->
        dav.targetExists = true
        assertThrows(CloudFileExistsException::class.java) {
            awaitOperation { adapter.uploadNew("1.1.sqlite3.gz", file, parent) }
        }
        assertTrue("no PUT may be sent", dav.puts.isEmpty())
    }

    @Test fun uploadNewUploadsAnAbsentFile() = withAdapter { dav, adapter, file ->
        dav.targetExists = false
        val uploaded = awaitOperation { adapter.uploadNew("1.1.sqlite3.gz", file, parent) }
        assertEquals(listOf(target), dav.puts.toList())
        assertEquals(target, uploaded.id)
        assertEquals("1.1.sqlite3.gz", uploaded.name)
        assertEquals(parent, uploaded.parentId)
    }

    /**
     * #4294 follow-up: a full server (507) was a plain IOException, retried silently in background passes and shown as
     * the generic error in the foreground. It is the storage-full error WebDAV shows.
     */
    @Test fun fullServerIsTheStorageFullError() = withAdapter { dav, adapter, file ->
        dav.putCode = 507
        val e = assertThrows(CloudSyncUserFacingException::class.java) {
            awaitOperation { adapter.upload("1.1.sqlite3.gz", file, parent) }
        }
        assertEquals(STORAGE_FULL, e.message)
        assertFalse(e.requiresReconnect)
    }

    /**
     * #4294 follow-up: a failed MKCOL passed as a made folder, so a device folder made again stored the id of a folder
     * that was never there, and every pass made another under a new name. Only "already there" (405) is a made folder.
     */
    @Test fun refusedFolderCreationThrows() = withAdapter { dav, adapter, _ ->
        dav.mkcolCode = 500
        val e = assertThrows(IOException::class.java) {
            awaitOperation { adapter.createNewFolder("device-2", "/sync-bookmarks") }
        }
        assertFalse(e is java.io.FileNotFoundException)
        assertEquals(listOf("/sync-bookmarks/device-2"), dav.mkcols.toList())
    }

    @Test fun fullServerRefusingAFolderIsTheStorageFullError() = withAdapter { dav, adapter, _ ->
        dav.mkcolCode = 507
        val e = assertThrows(CloudSyncUserFacingException::class.java) {
            awaitOperation { adapter.createNewFolder("device-2", "/sync-bookmarks") }
        }
        assertEquals(STORAGE_FULL, e.message)
    }

    @Test fun existingFolderIsMade() = withAdapter { dav, adapter, _ ->
        dav.mkcolCode = 405
        val folder = awaitOperation { adapter.createNewFolder("device-2", "/sync-bookmarks") }
        assertEquals("/sync-bookmarks/device-2", folder.id)
        assertEquals("/sync-bookmarks", folder.parentId)
    }

    @Test fun newFolderIsMade() = withAdapter { dav, adapter, _ ->
        dav.mkcolCode = 201
        val folder = awaitOperation { adapter.createNewFolder("device-2", "/sync-bookmarks") }
        assertEquals("/sync-bookmarks/device-2", folder.id)
    }

    private inner class Dav : Dispatcher() {
        val puts = CopyOnWriteArrayList<String>()
        val mkcols = CopyOnWriteArrayList<String>()
        @Volatile var putCode = 201
        @Volatile var mkcolCode = 201
        @Volatile var targetExists = false

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.url.encodedPath
            val davPath = path.substringAfter("/files/me").trimEnd('/')
            return when {
                path == "/remote.php/dav/files/me/" -> multistatus(entry("", folder = true))
                request.method == "PROPFIND" ->
                    if (targetExists && davPath == target) multistatus(entry(target, folder = false))
                    else MockResponse.Builder().code(404).build()
                request.method == "MKCOL" -> {
                    mkcols += davPath
                    MockResponse.Builder().code(mkcolCode).build()
                }
                request.method == "PUT" -> {
                    puts += davPath
                    MockResponse.Builder().code(putCode).build()
                }
                else -> MockResponse.Builder().code(500).build()
            }
        }

        private fun entry(path: String, folder: Boolean) = """
            <d:response><d:href>/remote.php/dav/files/me$path${if (folder) "/" else ""}</d:href><d:propstat><d:prop>
            <d:resourcetype>${if (folder) "<d:collection/>" else ""}</d:resourcetype>
            <d:getcontenttype>${if (folder) "httpd/unix-directory" else "application/gzip"}</d:getcontenttype>
            <d:getcontentlength>3</d:getcontentlength>
            <d:getlastmodified>Tue, 02 Jan 2024 03:04:05 GMT</d:getlastmodified>
            </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
        """.trimIndent()
    }

    private fun multistatus(body: String) = MockResponse.Builder().code(207)
        .addHeader("Content-Type", "application/xml")
        .body("""<d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">$body</d:multistatus>""").build()

    private fun withAdapter(block: (Dav, NextCloudAdapter, okio.Path) -> Unit) {
        val host = Robolectric.buildActivity(SignInActivity::class.java).setup()
        val file = File.createTempFile("upload4298", ".gz").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        try {
            MockWebServer().use { server ->
                val dav = Dav(); server.dispatcher = dav; server.start()
                val adapter = NextCloudAdapter(server.url("/").toString(), "me", "pw", httpsOnly = false, storageFullMessage = STORAGE_FULL)
                assertTrue(awaitOperation { adapter.signIn() })
                block(dav, adapter, file.toOkioPath())
            }
        } finally {
            file.delete()
            host.pause().stop().destroy()
        }
    }

    private companion object {
        const val STORAGE_FULL = "The server is full (test)"
    }
}
