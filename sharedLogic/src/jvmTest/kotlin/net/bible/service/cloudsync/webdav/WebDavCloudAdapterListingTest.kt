package net.bible.service.cloudsync.webdav

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import net.bible.service.cloudsync.PatchFolderQuery
import kotlin.test.assertNull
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

    /** A fake WebDAV server with one sync folder of device folders; times are epoch seconds, whole as getlastmodified. */
    private class PatchServer {
        /** Device folder name to its files (name to mtime seconds) and its own mtime (seconds). */
        val folders = java.util.concurrent.ConcurrentHashMap<String, Pair<Map<String, Long>, Long>>()
        val propfinds = java.util.concurrent.CopyOnWriteArrayList<String>()
        /** Every PROPFIND as `<depth> <path>`. */
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        /** Device folder name to its etag (none: the server gives no etag). */
        val etags = java.util.concurrent.ConcurrentHashMap<String, String>()
        var propagation = Propagation.YES

        private fun date(s: Long) = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
            .format(java.time.Instant.ofEpochSecond(s).atZone(java.time.ZoneOffset.UTC))
        private fun entry(href: String, mtime: Long, collection: Boolean, etag: String? = null) = """
            <d:response><d:href>$href</d:href><d:propstat><d:prop>
            <d:resourcetype>${if (collection) "<d:collection/>" else ""}</d:resourcetype>
            ${etag?.let { "<d:getetag>$it</d:getetag>" } ?: ""}
            ${if (collection) "" else "<d:getcontentlength>10</d:getcontentlength>"}
            <d:getlastmodified>${date(mtime)}</d:getlastmodified>
            </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"""

        val engine = MockEngine { request ->
            val path = request.url.encodedPath.trimEnd('/')
            propfinds += path
            requests += "${request.headers["Depth"]} $path"
            val body = when {
                path == "/dav" -> entry("/dav/", 1L, true)
                path == "/dav/sync" -> entry("/dav/sync/", 1L, true) +
                    folders.entries.joinToString("") { (name, f) -> entry("/dav/sync/$name/", f.second, true, etags[name]) }
                else -> {
                    val name = path.substringAfterLast('/')
                    val (files, mtime) = folders.getValue(name)
                    entry("$path/", mtime, true, etags[name]) + files.entries.joinToString("") { (n, t) -> entry("$path/$n", t, false) }
                }
            }
            respond("""<?xml version="1.0" encoding="utf-8"?><d:multistatus xmlns:d="DAV:">$body</d:multistatus>""",
                HttpStatusCode.MultiStatus, headersOf(HttpHeaders.ContentType, "application/xml; charset=utf-8"))
        }

        /** A new adapter (one per sync run, as CloudSync makes them), on a server that propagates child mtimes. */
        fun adapter(nowSeconds: Long): WebDavCloudAdapter = adapter { nowSeconds * 1000 }

        /** A new adapter whose clock (and the server's: no offset) is [nowMs]. */
        fun adapter(nowMs: () -> Long): WebDavCloudAdapter {
            val state = object : WebDavStateStore { override var propagation = this@PatchServer.propagation; override var certPin: CertPin? = null }
            val ui = object : WebDavSignInUi {
                override suspend fun confirmCertificate(info: DavCertificateInfo) = true
                override fun message(kind: WebDavMessage) = kind.name
            }
            return WebDavCloudAdapter(WebDavConfig("https://h/dav/", "me", "pw", ""), state, ui, "device", { c, _ ->
                WebDavClient(createWebDavHttpClient(engine, c.username, c.password), c.serverUrl, c.username, c.password, nowMs)
            }, nowMs = nowMs)
        }
    }

    /** One sync run: sign in, list the device folders, list [folder]'s patches with [token]. */
    private suspend fun PatchServer.pass(nowSeconds: Long, folder: String, since: Long?, token: String?) =
        adapter(nowSeconds).run {
            signIn()
            getFolders("sync")
            propfinds.clear()
            listPatchFolders(listOf(PatchFolderQuery("sync/$folder", since, token)))
        }

    /**
     * #4299 rework: a folder's bound is its watermark (its newest file time) less 17 minutes, so the folder mtime is
     * always above it and the mtime check alone listed every quiet folder on every pass. The token of a listing (the
     * folder's mtime) lets the next run leave an unchanged folder out: no PROPFIND. A new file moves the folder mtime
     * and is listed.
     */
    @Test fun quietFolderCostsNoPropfindOnceListed() = runBlocking {
        val server = PatchServer()
        val t0 = 1_790_000_000L
        server.folders["device-1"] = mapOf("1.14.sqlite3.gz" to t0) to t0
        val since = (t0 - 17 * 60) * 1000

        val first = server.pass(t0 + 3600, "device-1", since, token = null)
        assertEquals(listOf("/dav/sync/device-1"), server.propfinds.toList())
        assertEquals(listOf("sync/device-1/1.14.sqlite3.gz"), first.files.map { it.id })
        val token = first.tokens.getValue("sync/device-1")

        val quiet = server.pass(t0 + 7200, "device-1", since, token)
        assertEquals(emptyList(), server.propfinds.toList(), "a quiet folder costs no request")
        assertEquals(emptyList(), quiet.files)
        assertEquals(token, quiet.tokens["sync/device-1"], "the token stays")

        server.folders["device-1"] = mapOf("1.14.sqlite3.gz" to t0, "2.14.sqlite3.gz" to t0 + 7300) to t0 + 7300
        val active = server.pass(t0 + 9000, "device-1", since, token)
        assertEquals(listOf("/dav/sync/device-1"), server.propfinds.toList())
        assertEquals(setOf("sync/device-1/1.14.sqlite3.gz", "sync/device-1/2.14.sqlite3.gz"), active.files.map { it.id }.toSet())
        assertTrue(active.tokens.getValue("sync/device-1") != token, "a new token")
    }

    /**
     * Whole-second mtimes: a file written in the same second as the listing leaves the folder mtime unchanged. A
     * listing of a folder changed within [WebDavCloudAdapter.CLOCK_MARGIN_MS] of the server's now gives no token, so
     * the next run lists it again.
     */
    @Test fun recentlyChangedFolderGetsNoToken() = runBlocking {
        val server = PatchServer()
        val t0 = 1_790_000_000L
        server.folders["device-1"] = mapOf("1.14.sqlite3.gz" to t0) to t0
        val listed = server.pass(t0 + 30, "device-1", (t0 - 17 * 60) * 1000, token = null)
        assertEquals(listOf("sync/device-1/1.14.sqlite3.gz"), listed.files.map { it.id })
        assertNull(listed.tokens["sync/device-1"])
    }

    /**
     * A folder without a watermark (it never had a file) has no bound, but its token still leaves it out while unchanged;
     * a query without a token (CloudSync's full listings: held, a gap to confirm) lists it.
     */
    @Test fun tokenLeavesOutAnUnchangedFolderWithoutABound() = runBlocking {
        val server = PatchServer()
        val t0 = 1_790_000_000L
        server.folders["device-1"] = emptyMap<String, Long>() to t0
        val token = server.pass(t0 + 3600, "device-1", since = null, token = null).tokens.getValue("sync/device-1")
        server.pass(t0 + 7200, "device-1", since = null, token = token)
        assertEquals(emptyList(), server.propfinds.toList())
        server.pass(t0 + 7200, "device-1", since = null, token = null)
        assertEquals(listOf("/dav/sync/device-1"), server.propfinds.toList())
    }

    /**
     * #4299 review: a server clock stepped back (or a storage clock behind the `Date` clock) can leave a folder's mtime
     * unchanged by a new file. Nextcloud changes the folder's etag on every change below it: the token holds the etag
     * too, so the folder is listed.
     */
    @Test fun etagChangeUnderAnUnchangedMtimeIsListed() = runBlocking {
        val server = PatchServer()
        val t0 = 1_790_000_000L
        server.folders["device-1"] = mapOf("1.14.sqlite3.gz" to t0) to t0
        server.etags["device-1"] = "\"e1\""
        val since = (t0 - 17 * 60) * 1000
        val token = server.pass(t0 + 3600, "device-1", since, token = null).tokens.getValue("sync/device-1")
        server.pass(t0 + 7200, "device-1", since, token)
        assertEquals(emptyList(), server.propfinds.toList(), "sanity: unchanged, left out")

        server.folders["device-1"] = mapOf("1.14.sqlite3.gz" to t0, "2.14.sqlite3.gz" to t0) to t0
        server.etags["device-1"] = "\"e2\""
        val changed = server.pass(t0 + 7300, "device-1", since, token)
        assertEquals(listOf("/dav/sync/device-1"), server.propfinds.toList())
        assertTrue(changed.files.any { it.id == "sync/device-1/2.14.sqlite3.gz" })
    }

    /** Without mtime propagation a folder's mtime says nothing about its files: no token, and a stored one is ignored. */
    @Test fun noTokenWithoutPropagation() = runBlocking {
        val server = PatchServer()
        val t0 = 1_790_000_000L
        server.folders["device-1"] = mapOf("1.14.sqlite3.gz" to t0) to t0
        val since = (t0 - 17 * 60) * 1000
        val token = server.pass(t0 + 3600, "device-1", since, token = null).tokens.getValue("sync/device-1")
        server.propagation = Propagation.NO
        val listed = server.pass(t0 + 7200, "device-1", since, token)
        assertEquals(listOf("/dav/sync/device-1"), server.propfinds.toList())
        assertTrue(listed.tokens.isEmpty())
    }

    /** Folders listed with their own bounds run at most [WebDavCloudAdapter.MAX_PARALLEL_LISTINGS] PROPFINDs at once. */
    @Test fun patchFoldersAreListedWithBoundedConcurrency() = runBlocking {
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
        val adapter = adapter(engine)
        adapter.signIn()
        val folders = (1..30).map { "sync/device-$it" }
        val files = adapter.listPatchFolders(folders.mapIndexed { i, id -> PatchFolderQuery(id, if (i % 2 == 0) null else i * 1000L) }).files
        assertEquals(folders.map { "$it/1.14.sqlite3.gz" }.toSet(), files.map { it.id }.toSet())
        assertTrue(most.get() in 2..WebDavCloudAdapter.MAX_PARALLEL_LISTINGS, "at most ${WebDavCloudAdapter.MAX_PARALLEL_LISTINGS} listings at once, was ${most.get()}")
    }

    /**
     * #4299 follow-up review B7: the PROPFINDs hold the caller's slots, so two calls sharing them (two categories of one
     * pass) keep at most [WebDavCloudAdapter.MAX_PARALLEL_LISTINGS] in flight together, not that many each.
     */
    @Test fun patchFolderListingsOfTwoCallsShareTheCallersSlots() = runBlocking {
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
        val adapter = adapter(engine)
        adapter.signIn()
        val slots = net.bible.service.cloudsync.newFolderListingSlots()
        val listed = kotlinx.coroutines.coroutineScope {
            listOf("a", "b").map { c ->
                async(kotlinx.coroutines.Dispatchers.Default) {
                    adapter.listPatchFolders((1..15).map { PatchFolderQuery("sync/$c-$it", null) }, slots).files
                }
            }.awaitAll().flatten()
        }
        assertEquals(30, listed.size)
        assertTrue(most.get() in 2..WebDavCloudAdapter.MAX_PARALLEL_LISTINGS, "at most ${WebDavCloudAdapter.MAX_PARALLEL_LISTINGS} listings at once over both calls, was ${most.get()}")
    }

    /**
     * #4299 follow-up review (F2's other half): a bound is converted back to the server's clock with the offset CloudSync
     * converted it with ([PatchFolderQuery.listingClockOffsetMs]), not the client's live one. Here a response from a node
     * whose clock is an hour ahead moved the client's offset since: read live, it put the bound an hour late and hid
     * that hour's patches.
     */
    @Test fun boundIsConvertedBackWithTheOffsetItWasConvertedWith() = runBlocking {
        val bound = 1_790_000_000_000L
        fun date(ms: Long) = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
            .format(java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneOffset.UTC))
        val engine = MockEngine { request ->
            val path = request.url.encodedPath.trimEnd('/')
            val body = """<?xml version="1.0" encoding="utf-8"?><d:multistatus xmlns:d="DAV:">
                <d:response><d:href>$path/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype>
                </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
                <d:response><d:href>$path/1.14.sqlite3.gz</d:href><d:propstat><d:prop><d:resourcetype/>
                <d:getcontentlength>10</d:getcontentlength><d:getlastmodified>${date(bound + 10 * 60_000L)}</d:getlastmodified>
                </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>"""
            respond(body, HttpStatusCode.MultiStatus, headersOf(HttpHeaders.ContentType to listOf("application/xml; charset=utf-8"),
                HttpHeaders.Date to listOf(date(bound + 60 * 60_000L))))
        }
        val state = object : WebDavStateStore { override var propagation = Propagation.UNKNOWN; override var certPin: CertPin? = null }
        val ui = object : WebDavSignInUi {
            override suspend fun confirmCertificate(info: DavCertificateInfo) = true
            override fun message(kind: WebDavMessage) = kind.name
        }
        val adapter = WebDavCloudAdapter(WebDavConfig("https://h/dav/", "me", "pw", ""), state, ui, "device", { c, _ ->
            WebDavClient(createWebDavHttpClient(engine, c.username, c.password), c.serverUrl, c.username, c.password, { bound })
        }, nowMs = { bound })
        adapter.signIn()
        assertEquals(60 * 60_000L, adapter.listingClockOffsetMs, "sanity: a response moved the offset")
        val files = adapter.listPatchFolders(listOf(PatchFolderQuery("sync/b", bound, listingClockOffsetMs = 0L))).files
        assertEquals(listOf("sync/b/1.14.sqlite3.gz"), files.map { it.id })
    }

    /**
     * #4299 follow-up: a folder left out because its mtime lies below the bound is unchanged as surely as one whose
     * token matches. It keeps a token (when its mtime is older than the margin), so CloudSync does not drop the stored
     * one (the next pass's bound would leave it out without one too).
     */
    @Test fun folderSkippedByItsBoundKeepsAToken() = runBlocking {
        val server = PatchServer()
        val t0 = 1_790_000_000L
        server.folders["device-1"] = mapOf("1.14.sqlite3.gz" to t0) to t0
        server.etags["device-1"] = "\"e1\""
        val since = (t0 + 600) * 1000
        val skipped = server.pass(t0 + 3600, "device-1", since, token = null)
        assertEquals(emptyList(), server.propfinds.toList(), "sanity: left out by the bound")
        assertEquals(emptyList(), skipped.files)
        val token = skipped.tokens["sync/device-1"]
        assertEquals("mtime:${t0 * 1000} etag:\"e1\"", token)

        server.pass(t0 + 7200, "device-1", since, token)
        assertEquals(emptyList(), server.propfinds.toList())
    }

    /** A folder left out by its bound but changed within the margin of the server's now gets no token. */
    @Test fun recentlyChangedFolderSkippedByItsBoundGetsNoToken() = runBlocking {
        val server = PatchServer()
        val t0 = 1_790_000_000L
        server.folders["device-1"] = mapOf("1.14.sqlite3.gz" to t0) to t0
        val skipped = server.pass(t0 + 30, "device-1", (t0 + 600) * 1000, token = null)
        assertEquals(emptyList(), skipped.files)
        assertNull(skipped.tokens["sync/device-1"])
    }

    /**
     * The folder mtimes of the pass-start folder list are trusted for [WebDavCloudAdapter.CACHE_TTL_MS] only. A listing
     * later than that checks the folder with one Depth-0 PROPFIND: unchanged (the token matches), nothing more.
     */
    @Test fun staleFolderMtimeIsCheckedWithADepth0PropfindAndAnUnchangedFolderIsLeftOut() = runBlocking {
        val server = PatchServer()
        val t0 = 1_790_000_000L
        server.folders["device-1"] = mapOf("1.14.sqlite3.gz" to t0) to t0
        server.etags["device-1"] = "\"e1\""
        val since = (t0 - 17 * 60) * 1000
        val token = server.pass(t0 + 3600, "device-1", since, token = null).tokens.getValue("sync/device-1")

        var now = (t0 + 7200) * 1000
        val adapter = server.adapter { now }
        adapter.signIn()
        adapter.getFolders("sync")
        now += WebDavCloudAdapter.CACHE_TTL_MS + 1_000
        server.requests.clear()
        val listed = adapter.listPatchFolders(listOf(PatchFolderQuery("sync/device-1", since, token)))
        assertEquals(listOf("0 /dav/sync/device-1"), server.requests.toList())
        assertEquals(emptyList(), listed.files)
        assertEquals(token, listed.tokens["sync/device-1"])
    }

    /** A stale mtime whose Depth-0 check shows the folder changed (a file uploaded since the folder list) is listed. */
    @Test fun staleFolderMtimeThatChangedIsListed() = runBlocking {
        val server = PatchServer()
        val t0 = 1_790_000_000L
        server.folders["device-1"] = mapOf("1.14.sqlite3.gz" to t0) to t0
        server.etags["device-1"] = "\"e1\""
        val since = (t0 - 17 * 60) * 1000
        val token = server.pass(t0 + 3600, "device-1", since, token = null).tokens.getValue("sync/device-1")

        var now = (t0 + 7200) * 1000
        val adapter = server.adapter { now }
        adapter.signIn()
        adapter.getFolders("sync")
        server.folders["device-1"] = mapOf("1.14.sqlite3.gz" to t0, "2.14.sqlite3.gz" to t0 + 7230) to t0 + 7230
        server.etags["device-1"] = "\"e2\""
        now += WebDavCloudAdapter.CACHE_TTL_MS + 1_000
        server.requests.clear()
        val listed = adapter.listPatchFolders(listOf(PatchFolderQuery("sync/device-1", since, token)))
        assertEquals(listOf("0 /dav/sync/device-1", "1 /dav/sync/device-1"), server.requests.toList())
        assertTrue(listed.files.any { it.id == "sync/device-1/2.14.sqlite3.gz" }, "${listed.files.map { it.id }}")
    }

    /** A stale mtime whose Depth-0 check shows it below the bound skips the listing (and keeps a token). */
    @Test fun staleFolderMtimeBelowTheBoundSkipsTheListing() = runBlocking {
        val server = PatchServer()
        val t0 = 1_790_000_000L
        server.folders["device-1"] = mapOf("1.14.sqlite3.gz" to t0) to t0
        var now = (t0 + 7200) * 1000
        val adapter = server.adapter { now }
        adapter.signIn()
        adapter.getFolders("sync")
        now += WebDavCloudAdapter.CACHE_TTL_MS + 1_000
        server.requests.clear()
        val listed = adapter.listPatchFolders(listOf(PatchFolderQuery("sync/device-1", (t0 + 600) * 1000, null)))
        assertEquals(listOf("0 /dav/sync/device-1"), server.requests.toList())
        assertEquals(emptyList(), listed.files)
        assertEquals("mtime:${t0 * 1000}", listed.tokens["sync/device-1"])
    }
}
