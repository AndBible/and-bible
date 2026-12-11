package net.bible.service.cloudsync.webdav

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import net.bible.sharedcore.webdav.DavCertificateInfo
import net.bible.sharedcore.webdav.WebDavClient
import net.bible.sharedcore.webdav.createWebDavHttpClient
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import net.bible.service.cloudsync.CloudFileExistsException
import kotlin.test.assertTrue

/** #4298 follow-up: every join adds a device folder, so a listing of all of them must not open one PROPFIND per folder at once. */
class WebDavCloudAdapterListingTest {
    private fun listing(path: String) = """
        <?xml version="1.0" encoding="utf-8"?>
        <d:multistatus xmlns:d="DAV:">
        <d:response><d:href>$path/</d:href><d:propstat><d:prop>
        <d:resourcetype><d:collection/></d:resourcetype>
        </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
        <d:response><d:href>$path/1.14.sqlite3.gz</d:href><d:propstat><d:prop>
        <d:resourcetype/>
        <d:getcontentlength>10</d:getcontentlength>
        <d:getlastmodified>Thu, 01 Oct 2026 10:05:00 GMT</d:getlastmodified>
        </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
        </d:multistatus>
    """.trimIndent()

    @Test fun manyDeviceFoldersAreListedWithBoundedConcurrency() = runBlocking {
        val inFlight = AtomicInteger()
        val most = AtomicInteger()
        val engine = MockEngine { request ->
            val path = request.url.encodedPath.trimEnd('/')
            if (path != "/dav") {
                most.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
                delay(20)
                inFlight.decrementAndGet()
            }
            respond(listing(path), HttpStatusCode.MultiStatus, headersOf(HttpHeaders.ContentType, "application/xml; charset=utf-8"))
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

        val folders = (1..30).map { "sync/device-$it" }
        val files = adapter.listFiles(parentsIds = folders)

        assertEquals(folders.map { "$it/1.14.sqlite3.gz" }.toSet(), files.map { it.id }.toSet())
        assertTrue(most.get() in 2..WebDavCloudAdapter.MAX_PARALLEL_LISTINGS, "at most ${WebDavCloudAdapter.MAX_PARALLEL_LISTINGS} listings at once, was ${most.get()}")
    }

    /** A folder that answers 500 fails the whole listing: a listing that silently left it out would look complete. */
    @Test fun aFolderAnsweringAServerErrorFailsTheListing() = runBlocking<Unit> {
        val engine = MockEngine { request ->
            val path = request.url.encodedPath.trimEnd('/')
            if (path.endsWith("device-7")) respond("oops", HttpStatusCode.InternalServerError)
            else respond(listing(path), HttpStatusCode.MultiStatus, headersOf(HttpHeaders.ContentType, "application/xml; charset=utf-8"))
        }
        val adapter = adapter(engine)
        adapter.signIn()

        assertFailsWith<okio.IOException> { adapter.listFiles(parentsIds = (1..10).map { "sync/device-$it" }) }
    }

    private fun adapter(engine: MockEngine): WebDavCloudAdapter {
        val state = object : WebDavStateStore { override var propagation = Propagation.UNKNOWN; override var certPin: CertPin? = null }
        val ui = object : WebDavSignInUi {
            override suspend fun confirmCertificate(info: DavCertificateInfo) = true
            override fun message(kind: WebDavMessage) = kind.name
        }
        return WebDavCloudAdapter(WebDavConfig("https://h/dav/", "me", "pw", ""), state, ui, "device", { c, _ ->
            WebDavClient(createWebDavHttpClient(engine, c.username, c.password), c.serverUrl, c.username, c.password, { 0L })
        })
    }

    /**
     * #4298: a patch is uploaded with `If-None-Match: *`, so a number already in the folder is never replaced; the
     * server's 412 is [CloudFileExistsException]. A plain upload (the initial file, documents) still replaces.
     */
    @Test fun uploadNewNeverReplacesAnExistingFile() = runBlocking<Unit> {
        val existing = setOf("/dav/sync/device-1/2.14.sqlite3.gz")
        val puts = mutableListOf<Pair<String, String?>>()
        val engine = MockEngine { request ->
            val path = request.url.encodedPath.trimEnd('/')
            when (request.method.value) {
                "PUT" -> {
                    val ifNoneMatch = request.headers["If-None-Match"]
                    puts += path to ifNoneMatch
                    if (ifNoneMatch == "*" && path in existing) respond("", HttpStatusCode.PreconditionFailed)
                    else respond("", HttpStatusCode.Created)
                }
                else -> respond(listing(path), HttpStatusCode.MultiStatus, headersOf(HttpHeaders.ContentType, "application/xml; charset=utf-8"))
            }
        }
        val adapter = adapter(engine)
        adapter.signIn()
        val file = okio.FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "webdav-upload-new-${System.nanoTime()}.gz"
        okio.FileSystem.SYSTEM.write(file) { writeUtf8("patch") }
        try {
            assertFailsWith<CloudFileExistsException> { adapter.uploadNew("2.14.sqlite3.gz", file, "sync/device-1") }
            adapter.uploadNew("3.14.sqlite3.gz", file, "sync/device-1")
            adapter.upload("2.14.sqlite3.gz", file, "sync/device-1")
        } finally {
            okio.FileSystem.SYSTEM.delete(file)
        }

        assertEquals(listOf(
            "/dav/sync/device-1/2.14.sqlite3.gz" to "*",
            "/dav/sync/device-1/3.14.sqlite3.gz" to "*",
            "/dav/sync/device-1/2.14.sqlite3.gz" to null,
        ), puts)
    }
}
