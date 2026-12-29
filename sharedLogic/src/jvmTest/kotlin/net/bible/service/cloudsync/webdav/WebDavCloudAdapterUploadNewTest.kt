package net.bible.service.cloudsync.webdav

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import net.bible.service.cloudsync.CloudFileExistsException
import net.bible.sharedcore.webdav.DavCertificateInfo
import net.bible.sharedcore.webdav.WebDavClient
import net.bible.sharedcore.webdav.createWebDavHttpClient
import okio.FileSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * #4298 review: [WebDavCloudAdapter.uploadNew] sends `If-None-Match: *` so a taken patch number is never replaced. A
 * server that does not support the conditional PUT must not stall the uploads, and a refusal must not let a plain PUT
 * overwrite a file that is really there.
 */
class WebDavCloudAdapterUploadNewTest {
    private val folder = "sync/dev"
    private val name = "2.1.sqlite3.gz"
    private val path = "$folder/$name"
    private val local = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "upload-new-${System.nanoTime()}.gz"

    @AfterTest fun cleanUp() { FileSystem.SYSTEM.delete(local) }

    private class Put(val path: String, val conditional: Boolean)

    /** A server holding the files in [existing] (paths below /dav/), answering a conditional PUT with [conditionalStatus]. */
    private inner class Server(
        val existing: MutableSet<String> = mutableSetOf(),
        val conditionalStatus: HttpStatusCode? = null,
        /** The href base of a file's PROPFIND answer: a proxy that rewrites paths answers with another one. */
        val fileHrefBase: String = "/dav/",
        /** Answers for the next plain PUTs, in order (then 201). */
        val plainStatuses: MutableList<HttpStatusCode> = mutableListOf(),
    ) {
        val puts = mutableListOf<Put>()
        val engine = MockEngine { request ->
            val p = request.url.encodedPath.removePrefix("/dav/").trimEnd('/')
            when (request.method.value) {
                "PROPFIND" -> when {
                    p == "" || p == folder -> respond(collection(p), HttpStatusCode.MultiStatus, xml)
                    // Strict, as the server of #4420: a file is not addressed as a folder.
                    p in existing && request.url.encodedPath.endsWith("/") -> respond("", HttpStatusCode.BadRequest)
                    p in existing -> respond(file(p), HttpStatusCode.MultiStatus, xml)
                    else -> respond("", HttpStatusCode.NotFound)
                }
                "PUT" -> {
                    val conditional = request.headers[HttpHeaders.IfNoneMatch] == "*"
                    puts += Put(p, conditional)
                    when {
                        conditional && conditionalStatus != null -> respond("", conditionalStatus)
                        conditional && p in existing -> respond("", HttpStatusCode.PreconditionFailed)
                        !conditional && plainStatuses.isNotEmpty() -> respond("", plainStatuses.removeAt(0))
                        else -> { existing += p; respond("", HttpStatusCode.Created) }
                    }
                }
                else -> respond("", HttpStatusCode.MethodNotAllowed)
            }
        }
        private val xml = headersOf(HttpHeaders.ContentType, "application/xml; charset=utf-8")
        private fun collection(p: String) = multistatus("/dav/$p/".replace("//", "/"), "<d:resourcetype><d:collection/></d:resourcetype>")
        private fun file(p: String) = multistatus("$fileHrefBase$p", "<d:resourcetype/><d:getcontentlength>3</d:getcontentlength>")
        private fun multistatus(href: String, props: String) = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:multistatus xmlns:d="DAV:"><d:response><d:href>$href</d:href><d:propstat><d:prop>$props
            <d:getlastmodified>Thu, 01 Oct 2026 10:05:00 GMT</d:getlastmodified>
            </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>
        """.trimIndent()

        suspend fun adapter(): WebDavCloudAdapter {
            val state = object : WebDavStateStore { override var propagation = Propagation.UNKNOWN; override var certPin: CertPin? = null }
            val ui = object : WebDavSignInUi {
                override suspend fun confirmCertificate(info: DavCertificateInfo) = true
                override fun message(kind: WebDavMessage) = kind.name
            }
            return WebDavCloudAdapter(WebDavConfig("https://h/dav/", "me", "pw", ""), state, ui, "device", { c, _ ->
                WebDavClient(createWebDavHttpClient(engine, c.username, c.password), c.serverUrl, c.username, c.password, { 0L })
            }).also { it.signIn() }
        }
    }

    private fun localFile() = local.also { FileSystem.SYSTEM.write(it) { writeUtf8("abc") } }

    @Test fun takenNameIsRefused() = runBlocking {
        val server = Server(existing = mutableSetOf(path))
        val adapter = server.adapter()
        assertFailsWith<CloudFileExistsException> { adapter.uploadNew(name, localFile(), folder) }
        assertEquals(listOf(true), server.puts.map { it.conditional }, "one conditional PUT, no plain one")
    }

    /** A 412 for a name that is not there: the server mishandles the header. The upload goes on without it. */
    @Test fun preconditionFailedForAnAbsentNameUploadsWithoutTheCheck() = runBlocking {
        val server = Server(conditionalStatus = HttpStatusCode.PreconditionFailed)
        val adapter = server.adapter()
        adapter.uploadNew(name, localFile(), folder)
        assertEquals(listOf(true, false), server.puts.map { it.conditional })
        assertTrue(path in server.existing)
    }

    /** A 412 for a name that IS there, though no listing showed it (a lagging listing): never overwritten. */
    @Test fun preconditionFailedForAPresentNameIsRefusedEvenWhenTheServerMisbehaves() = runBlocking {
        val server = Server(existing = mutableSetOf(path), conditionalStatus = HttpStatusCode.PreconditionFailed)
        val adapter = server.adapter()
        assertFailsWith<CloudFileExistsException> { adapter.uploadNew(name, localFile(), folder) }
        assertEquals(listOf(true), server.puts.map { it.conditional })
    }

    private fun conditionalPutUnsupported(status: HttpStatusCode) = runBlocking {
        val server = Server(conditionalStatus = status)
        val adapter = server.adapter()
        adapter.uploadNew(name, localFile(), folder)
        assertEquals(listOf(true, false), server.puts.map { it.conditional }, "HTTP ${status.value}: falls back to a plain PUT")
        assertTrue(path in server.existing)

        // Remembered for this adapter: the next upload checks the name itself and sends no header.
        adapter.uploadNew("3.1.sqlite3.gz", localFile(), folder)
        assertEquals(listOf(true, false, false), server.puts.map { it.conditional })

        // And still never replaces a file that is there.
        assertFailsWith<CloudFileExistsException> { adapter.uploadNew(name, localFile(), folder) }
        assertEquals(3, server.puts.size, "no PUT over the existing file")
    }

    @Test fun badRequestMeansConditionalPutUnsupported() = conditionalPutUnsupported(HttpStatusCode.BadRequest)
    @Test fun methodNotAllowedMeansConditionalPutUnsupported() = conditionalPutUnsupported(HttpStatusCode.MethodNotAllowed)
    @Test fun expectationFailedMeansConditionalPutUnsupported() = conditionalPutUnsupported(HttpStatusCode.ExpectationFailed)
    @Test fun notImplementedMeansConditionalPutUnsupported() = conditionalPutUnsupported(HttpStatusCode.NotImplemented)

    /**
     * Branch review: a server without the header whose PROPFIND answers with hrefs this client cannot map to the path (a
     * proxy rewriting them) still has the file: any answer but not-found counts as there.
     */
    @Test fun unmappableHrefStillCountsAsThere() = runBlocking {
        val server = Server(existing = mutableSetOf(path), conditionalStatus = HttpStatusCode.BadRequest, fileHrefBase = "/proxied/")
        val adapter = server.adapter()
        assertFailsWith<CloudFileExistsException> { adapter.uploadNew(name, localFile(), folder) }
        assertEquals(listOf(true), server.puts.map { it.conditional }, "no plain PUT over the file")
    }

    /** A plain upload is untouched by any of this: no header, no check. */
    @Test fun plainUploadSendsNoHeader() = runBlocking {
        val server = Server(existing = mutableSetOf(path))
        server.adapter().upload(name, localFile(), folder)
        assertEquals(listOf(false), server.puts.map { it.conditional })
    }

    /** A 503 to the conditional PUT is the server failing, not refusing the header: no plain PUT follows. */
    @Test fun serviceUnavailableToTheConditionalPutSendsNoPlainPut() = runBlocking {
        val server = Server(conditionalStatus = HttpStatusCode.ServiceUnavailable)
        val adapter = server.adapter()
        val e = assertFails { adapter.uploadNew(name, localFile(), folder) }
        assertTrue(e !is CloudFileExistsException, "$e")
        assertEquals(listOf(true), server.puts.map { it.conditional })
        assertTrue(path !in server.existing)
    }

    /**
     * The plain PUT after a refused header fails: the refusal may have been a passing failure of the server, so the
     * header is not marked unsupported and the next upload sends it again.
     */
    @Test fun failedPlainPutAfterARefusalLeavesTheHeaderSupported() = runBlocking {
        val server = Server(conditionalStatus = HttpStatusCode.BadRequest, plainStatuses = mutableListOf(HttpStatusCode.ServiceUnavailable))
        val adapter = server.adapter()
        assertFails { adapter.uploadNew(name, localFile(), folder) }
        assertEquals(listOf(true, false), server.puts.map { it.conditional })

        adapter.uploadNew(name, localFile(), folder)
        assertEquals(listOf(true, false, true, false), server.puts.map { it.conditional }, "the header is sent again")
        assertTrue(path in server.existing)
    }
}
