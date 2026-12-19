package net.bible.service.cloudsync.nextcloud

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import net.bible.android.TestBibleApplication
import net.bible.android.view.activity.base.ActivityBase
import net.bible.test.DatabaseResetter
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
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * #4300: the sync deletes a superseded device folder and forgets it on success, so a DELETE the server refuses
 * (503, 423) must throw instead of passing silently; only "already gone" (404) is a success.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class)
@LooperMode(LooperMode.Mode.LEGACY)
class NextCloudDeleteTest {
    class SignInActivity : ActivityBase()
    @After fun reset() = DatabaseResetter.resetDatabase()

    private val folder = "/sync-bookmarks/device-1"

    @Test fun deleted204DoesNotThrow() = withAdapter { dav, adapter ->
        dav.deleteCode = 204
        awaitOperation { adapter.delete(folder) }
        assertEquals(listOf(folder), dav.deletes.toList())
    }

    @Test fun alreadyGone404DoesNotThrow() = withAdapter { dav, adapter ->
        dav.deleteCode = 404
        awaitOperation { adapter.delete(folder) }
        assertEquals(listOf(folder), dav.deletes.toList())
    }

    @Test fun unavailable503Throws() = withAdapter { dav, adapter ->
        dav.deleteCode = 503
        val e = assertThrows(IOException::class.java) { awaitOperation { adapter.delete(folder) } }
        assertFalse(e is FileNotFoundException)
    }

    @Test fun locked423Throws() = withAdapter { dav, adapter ->
        dav.deleteCode = 423
        val e = assertThrows(IOException::class.java) { awaitOperation { adapter.delete(folder) } }
        assertFalse(e is FileNotFoundException)
    }

    private class Dav : Dispatcher() {
        val deletes = CopyOnWriteArrayList<String>()
        @Volatile var deleteCode = 204

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.url.encodedPath
            return when {
                path == "/remote.php/dav/files/me/" -> MockResponse.Builder().code(207)
                    .addHeader("Content-Type", "application/xml")
                    .body(
                        """<d:multistatus xmlns:d="DAV:"><d:response><d:href>/remote.php/dav/files/me/</d:href>
                        <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop>
                        <d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>"""
                    ).build()
                request.method == "DELETE" -> {
                    deletes += path.substringAfter("/files/me").trimEnd('/')
                    MockResponse.Builder().code(deleteCode).build()
                }
                else -> MockResponse.Builder().code(500).build()
            }
        }
    }

    private fun withAdapter(block: (Dav, NextCloudAdapter) -> Unit) {
        val host = Robolectric.buildActivity(SignInActivity::class.java).setup()
        try {
            MockWebServer().use { server ->
                val dav = Dav(); server.dispatcher = dav; server.start()
                val adapter = NextCloudAdapter(server.url("/").toString(), "me", "pw", httpsOnly = false, storageFullMessage = "full")
                assertTrue(awaitOperation { adapter.signIn() })
                block(dav, adapter)
            }
        } finally {
            host.pause().stop().destroy()
        }
    }
}
