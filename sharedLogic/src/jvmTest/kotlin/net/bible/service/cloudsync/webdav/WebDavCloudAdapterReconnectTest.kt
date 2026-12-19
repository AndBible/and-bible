package net.bible.service.cloudsync.webdav

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import net.bible.service.cloudsync.CloudSyncUserFacingException
import net.bible.sharedcore.webdav.DavCertificateInfo
import net.bible.sharedcore.webdav.WebDavClient
import net.bible.sharedcore.webdav.createWebDavHttpClient
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * #4281: the password is changed on the server after sign-in. Every adapter operation then gets 401, which must reach
 * the sync layer as a [CloudSyncUserFacingException] with `requiresReconnect` (so the pass drops the adapter and the
 * next one signs in again and reports it), never as an IOException, which the sync layer retries quietly.
 */
class WebDavCloudAdapterReconnectTest {
    private val rootListing = """
        <?xml version="1.0" encoding="utf-8"?>
        <d:multistatus xmlns:d="DAV:">
        <d:response><d:href>/dav/</d:href><d:propstat><d:prop>
        <d:resourcetype><d:collection/></d:resourcetype>
        </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
        </d:multistatus>
    """.trimIndent()

    private suspend fun signedInAdapter(afterSignIn: () -> HttpStatusCode): WebDavCloudAdapter {
        var signedIn = false
        val engine = MockEngine {
            if (!signedIn) respond(rootListing, HttpStatusCode.MultiStatus, headersOf(HttpHeaders.ContentType, "application/xml; charset=utf-8"))
            else respond("", afterSignIn())
        }
        val state = object : WebDavStateStore { override var propagation = Propagation.UNKNOWN; override var certPin: CertPin? = null }
        val ui = object : WebDavSignInUi {
            override suspend fun confirmCertificate(info: DavCertificateInfo) = true
            override fun message(kind: WebDavMessage) = kind.name
        }
        val adapter = WebDavCloudAdapter(WebDavConfig("https://h/dav/", "me", "pw", ""), state, ui, "device", { c, _ ->
            WebDavClient(createWebDavHttpClient(engine, c.username, c.password), c.serverUrl, c.username, c.password, { 0L })
        })
        adapter.signIn()
        signedIn = true
        return adapter
    }

    /** Runs [block] with a unique temp file that is always deleted afterwards. */
    private suspend fun withTempFile(block: suspend (okio.Path) -> Unit) {
        val tmp = java.nio.file.Files.createTempFile("webdav-reconnect-test", ".bin").toString().toPath()
        try { block(tmp) } finally { FileSystem.SYSTEM.delete(tmp) }
    }

    private suspend fun operations(adapter: WebDavCloudAdapter, tmp: okio.Path): List<Pair<String, suspend () -> Unit>> {
        FileSystem.SYSTEM.write(tmp) { writeUtf8("x") }
        return listOf(
            "get" to { adapter.get("docs/a"); Unit },
            "listFiles" to { adapter.listFiles(parentsIds = listOf("docs")); Unit },
            "getFolders" to { adapter.getFolders("docs"); Unit },
            "createNewFolder" to { adapter.createNewFolder("n", "docs"); Unit },
            "upload" to { adapter.upload("1.sqlite3.gz", tmp, "docs"); Unit },
            "download" to { adapter.download("docs/a", okio.Buffer()) },
            "delete" to { adapter.delete("docs/a") },
        )
    }

    @Test fun a401AfterSignInIsAReconnectFailureInEveryOperation() = runBlocking {
        withTempFile { tmp ->
            for (status in listOf(HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden)) {
                val adapter = signedInAdapter { status }
                for ((name, op) in operations(adapter, tmp)) {
                    val e = assertFailsWith<CloudSyncUserFacingException>("$name with $status") { op() }
                    assertTrue(e.requiresReconnect, "$name with $status")
                }
            }
        }
    }

    @Test fun aServerErrorStaysAnIoException() = runBlocking {
        val adapter = signedInAdapter { HttpStatusCode.ServiceUnavailable }
        withTempFile { tmp ->
            for ((name, op) in operations(adapter, tmp)) {
                assertFailsWith<IOException>(name) { op() }
            }
        }
    }
}
