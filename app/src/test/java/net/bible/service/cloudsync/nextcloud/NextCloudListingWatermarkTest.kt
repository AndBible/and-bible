package net.bible.service.cloudsync.nextcloud

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import net.bible.android.TestBibleApplication
import net.bible.android.view.activity.base.ActivityBase
import net.bible.service.cloudsync.PatchFolderQuery
import net.bible.service.cloudsync.documents.mergeCloudListing
import net.bible.test.DatabaseResetter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.IOException
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class)
@LooperMode(LooperMode.Mode.LEGACY)
class NextCloudListingWatermarkTest {
    class SignInActivity : ActivityBase()

    @After fun reset() { DatabaseResetter.resetDatabase() }

    @Test
    fun searchWithoutCreationTimeAdvancesDocumentWatermarkFromModificationTime() {
        assertSearchWatermark(creationProperty = "")
    }

    @Test
    fun searchWithOldCreationTimeStillUsesNewModificationTime() {
        // Library 2.20.0 reads Nextcloud's creation_time property, not DAV creationdate.
        assertSearchWatermark(creationProperty = "<nc:creation_time>1577836800</nc:creation_time>")
    }

    @Test
    fun patchSearchReturnsModificationTimesInsteadOfReversedCreationTimes() {
        val responses = fileResponse("device/2.1.sqlite3.gz", "Wed, 03 Jan 2024 03:04:05 GMT", creation = "1577836800") +
            fileResponse("device/1.1.sqlite3.gz", "Tue, 02 Jan 2024 03:04:05 GMT", creation = "1609459200")
        withListingServer(responses) { adapter ->
            val files = awaitOperation { adapter.listFiles(listOf("/sync-documents"), null, null, 0L) }
            assertEquals(
                mapOf("1.1.sqlite3.gz" to 1_704_164_645_000L, "2.1.sqlite3.gz" to 1_704_251_045_000L),
                files.associate { it.name to it.createdTime },
            )
        }
    }

    @Test
    fun incrementalListingRejectsUnknownModificationTime() {
        val failures = mutableListOf<String>()
        for (modified in listOf("", "not-a-date", "Thu, 01 Jan 1970 00:00:00 GMT")) {
            withListingServer(fileResponse("bad/meta.json", modified) + fileResponse("good/meta.json", "Tue, 02 Jan 2024 03:04:05 GMT")) { adapter ->
                try {
                    assertThrows("Invalid modification time: $modified", IOException::class.java) {
                        awaitOperation { adapter.listFiles(listOf("/sync-documents"), "meta.json", null, 0L) }
                    }
                } catch (e: AssertionError) {
                    failures.add(e.message ?: modified)
                }
            }
        }
        assertTrue(failures.joinToString("; "), failures.isEmpty())
    }

    @Test
    fun unfilteredFoldersDoNotRequireModificationTime() {
        withListingServer(fileResponse("folder/", "", folder = true)) { adapter ->
            val files = awaitOperation { adapter.listFiles(listOf("/sync-documents"), null, null, null) }
            assertEquals("folder", files.single().name)
        }
    }

    @Test
    fun irrelevantInvalidFileDoesNotFailMetadataListing() {
        withListingServer(fileResponse("bad/other.txt", "") + fileResponse("good/meta.json", "Tue, 02 Jan 2024 03:04:05 GMT")) { adapter ->
            val files = awaitOperation { adapter.listFiles(listOf("/sync-documents"), "meta.json", "application/json", 0L) }
            assertEquals("/sync-documents/good/meta.json", files.single().id)
        }
    }

    @Test
    fun mismatchedMimeWithRequestedNameDoesNotFailMetadataListing() {
        withListingServer(
            fileResponse("bad/meta.json", "", mimeType = "text/plain") +
                fileResponse("good/meta.json", "Tue, 02 Jan 2024 03:04:05 GMT")
        ) { adapter ->
            val files = awaitOperation { adapter.listFiles(listOf("/sync-documents"), "meta.json", "application/json", 0L) }
            assertEquals("/sync-documents/good/meta.json", files.single().id)
        }
    }

    private fun patchResponses(numbers: IntRange, modified: (Int) -> String) =
        numbers.joinToString("") { fileResponse("dev/$it.1.sqlite3.gz", modified(it), mimeType = "application/gzip") }

    private fun httpDate(epochSeconds: Long): String =
        java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(java.time.Instant.ofEpochSecond(epochSeconds).atZone(java.time.ZoneOffset.UTC))

    /**
     * #4294 review (critical): Nextcloud caps a SEARCH without a limit at 100 results. An incremental listing sends an
     * explicit limit; a response that reaches it is not trusted: the folder is listed with PROPFIND (complete) and
     * filtered by modification time here, with SEARCH's one-second resolution.
     */
    @Test
    fun incrementalListingThatReachesTheSearchLimitListsTheFolderInstead() {
        val since = 1_704_164_645_000L + 500 // 2024-01-02 03:04:05.500
        val sinceSeconds = since / 1000
        val search = patchResponses(1..512) { httpDate(sinceSeconds + it) }
        // Patches 1..3 are at or below the bound (in whole seconds), 4..600 above it.
        val folder = fileResponse("dev/", "Tue, 02 Jan 2024 03:04:05 GMT", folder = true) +
            patchResponses(1..600) { httpDate(sinceSeconds - 3 + it) }
        withListingServer(listOf(search, folder)) { adapter, server ->
            val files = awaitOperation { adapter.listFiles(listOf("/sync-documents/dev"), null, null, since) }
            val first = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("SEARCH", first.method)
            assertTrue(first.body!!.utf8().contains("<d:nresults>512</d:nresults>"))
            assertEquals("PROPFIND", server.takeRequest(5, TimeUnit.SECONDS)!!.method)
            assertEquals((4..600).map { "$it.1.sqlite3.gz" }.toSet(), files.map { it.name }.toSet())
            assertEquals(597, files.size)
        }
    }

    /** A SEARCH answer below Nextcloud's default cap of 100 is complete and used as it is. */
    @Test
    fun incrementalListingBelowTheSearchLimitUsesTheSearchAnswer() {
        withListingServer(listOf(patchResponses(1..99) { "Tue, 02 Jan 2024 03:04:05 GMT" })) { adapter, server ->
            val files = awaitOperation { adapter.listFiles(listOf("/sync-documents/dev"), null, null, 0L) }
            assertEquals("SEARCH", server.takeRequest(5, TimeUnit.SECONDS)!!.method)
            assertEquals(99, files.size)
            assertEquals("no further request", 2, server.requestCount)
        }
    }

    /**
     * #4294 review: a server that ignores or clamps d:nresults to Nextcloud's default 100 answers 100 results, oldest
     * first, with no error element: the newest patches would be cut silently. A page of 100 or more lists the folder.
     */
    @Test
    fun incrementalListingAtTheServerDefaultCapListsTheFolderInstead() {
        val folder = fileResponse("dev/", "Tue, 02 Jan 2024 03:04:05 GMT", folder = true) +
            patchResponses(1..130) { "Tue, 02 Jan 2024 03:04:05 GMT" }
        withListingServer(listOf(patchResponses(1..100) { "Tue, 02 Jan 2024 03:04:05 GMT" }, folder)) { adapter, server ->
            val files = awaitOperation { adapter.listFiles(listOf("/sync-documents/dev"), null, null, 0L) }
            assertEquals("SEARCH", server.takeRequest(5, TimeUnit.SECONDS)!!.method)
            assertEquals("PROPFIND", server.takeRequest(5, TimeUnit.SECONDS)!!.method)
            assertEquals(130, files.size)
        }
    }

    /**
     * #4299 rework: each device folder is listed from its own bound (its newest file time less the overlap), so a quiet
     * folder costs one SEARCH answering about one file: no PROPFIND fallback (that comes at 100 results).
     */
    @Test
    fun quietPatchFoldersCostOneSearchEach() {
        val newest = 1_704_164_645_000L
        val one = patchResponses(7..7) { httpDate(newest / 1000) }
        withListingServer(listOf(one, one)) { adapter, server ->
            val listing = awaitOperation {
                adapter.listPatchFolders(listOf(
                    PatchFolderQuery("/sync-documents/dev", newest - 15 * 60_000L),
                    PatchFolderQuery("/sync-documents/dev2", newest - 16 * 60_000L),
                ))
            }
            assertEquals(listOf("SEARCH", "SEARCH"), (1..2).map { server.takeRequest(5, TimeUnit.SECONDS)!!.method })
            assertEquals("no further request", 3, server.requestCount)
            assertEquals(2, listing.files.size)
        }
    }

    /**
     * #4299 follow-up: many device folders, several sharing a bound. The default would list each bound's folders in one
     * listFiles call, which runs its own 6 requests at once per bound; the Nextcloud override sends one request per
     * folder and keeps at most [net.bible.service.cloudsync.MAX_PARALLEL_FOLDER_LISTINGS] in flight over all of them,
     * also over two calls sharing the caller's slots (review B7).
     */
    @Test
    fun manyPatchFoldersSharingBoundsKeepAtMostSixRequestsInFlight() {
        val host = Robolectric.buildActivity(SignInActivity::class.java).setup()
        try {
            MockWebServer().use { server ->
                val inFlight = java.util.concurrent.atomic.AtomicInteger()
                val most = java.util.concurrent.atomic.AtomicInteger()
                val listings = java.util.concurrent.atomic.AtomicInteger()
                server.dispatcher = object : mockwebserver3.Dispatcher() {
                    override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                        if (request.url.encodedPath.trimEnd('/').endsWith("/files/me")) return multistatus("""
                            <d:response><d:href>/remote.php/dav/files/me/</d:href>
                            <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype>
                            <d:getcontenttype>httpd/unix-directory</d:getcontenttype></d:prop>
                            <d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
                        """)
                        listings.incrementAndGet()
                        most.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
                        try { Thread.sleep(150) } finally { inFlight.decrementAndGet() }
                        // A full listing (PROPFIND) answers the folder itself first; a SEARCH finds nothing.
                        val folder = request.url.encodedPath.trimEnd('/').substringAfterLast('/')
                        return multistatus(if (request.method == "PROPFIND") fileResponse("$folder/", "Tue, 02 Jan 2024 03:04:05 GMT", folder = true) else "")
                    }
                }
                server.start()
                val adapter = NextCloudAdapter(server.url("/").toString(), "me", "pw", httpsOnly = false)
                assertTrue(awaitOperation { adapter.signIn() })
                val bound = 1_704_164_645_000L
                val queries = (1..10).map { PatchFolderQuery("/sync-documents/a$it", bound) } +
                    (1..8).map { PatchFolderQuery("/sync-documents/b$it", bound - 60_000L) } +
                    (1..6).map { PatchFolderQuery("/sync-documents/c$it", null) }
                // Two calls (two categories of one pass) share one set of slots: an override that ignored them and
                // made its own would keep 6 in flight per call, 12 together.
                val slots = net.bible.service.cloudsync.newFolderListingSlots()
                awaitOperation {
                    kotlinx.coroutines.coroutineScope {
                        queries.chunked(queries.size / 2 + 1).map { part ->
                            async(kotlinx.coroutines.Dispatchers.IO) { adapter.listPatchFolders(part, slots) }
                        }.awaitAll()
                    }
                }
                assertEquals("one request per folder", queries.size, listings.get())
                assertTrue("at most 6 requests in flight over both calls, was ${most.get()}", most.get() in 2..6)
            }
        } finally {
            host.pause().stop().destroy()
        }
    }

    /** A full listing (no lower time bound) is a PROPFIND of the folder: complete, whatever its size. */
    @Test
    fun fullListingListsTheFolder() {
        val folder = fileResponse("dev/", "Tue, 02 Jan 2024 03:04:05 GMT", folder = true) +
            patchResponses(1..150) { "Tue, 02 Jan 2024 03:04:05 GMT" }
        withListingServer(listOf(folder)) { adapter, server ->
            val files = awaitOperation { adapter.listFiles(listOf("/sync-documents/dev"), null, null, null) }
            assertEquals("PROPFIND", server.takeRequest(5, TimeUnit.SECONDS)!!.method)
            assertEquals((1..150).map { "$it.1.sqlite3.gz" }.toSet(), files.map { it.name }.toSet())
        }
    }

    private fun fileResponse(path: String, modified: String, folder: Boolean = false, mimeType: String = "application/json", creation: String = "1577836800"): String = """
        <d:response><d:href>/remote.php/dav/files/me/sync-documents/$path</d:href>
          <d:propstat><d:prop><oc:fileid>42</oc:fileid>
            <d:displayname>${path.trimEnd('/').substringAfterLast('/')}</d:displayname>
            <d:getcontenttype>${if (folder) "httpd/unix-directory" else mimeType}</d:getcontenttype>
            <d:resourcetype>${if (folder) "<d:collection/>" else ""}</d:resourcetype>
            ${if (modified.isEmpty()) "" else "<d:getlastmodified>$modified</d:getlastmodified>"}
            <nc:creation_time>$creation</nc:creation_time>
          </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
        </d:response>
    """

    private fun withListingServer(responses: String, block: (NextCloudAdapter) -> Unit) =
        withListingServer(listOf(responses)) { adapter, _ -> block(adapter) }

    /** Signs in against a fake server, then answers the listing requests with [responses] in turn. */
    private fun withListingServer(responses: List<String>, block: (NextCloudAdapter, MockWebServer) -> Unit) {
        val host = Robolectric.buildActivity(SignInActivity::class.java).setup()
        try {
            MockWebServer().use { server ->
                server.start()
                server.enqueue(multistatus("""
                    <d:response><d:href>/remote.php/dav/files/me/</d:href>
                    <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype>
                    <d:getcontenttype>httpd/unix-directory</d:getcontenttype></d:prop>
                    <d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
                """))
                responses.forEach { server.enqueue(multistatus(it)) }
                val adapter = NextCloudAdapter(server.url("/").toString(), "me", "pw", httpsOnly = false)
                assertTrue(awaitOperation { adapter.signIn() })
                server.takeRequest(5, TimeUnit.SECONDS) // the sign-in
                block(adapter, server)
            }
        } finally {
            host.pause().stop().destroy()
        }
    }

    private fun assertSearchWatermark(creationProperty: String) {
        val host = Robolectric.buildActivity(SignInActivity::class.java).setup()
        try {
            MockWebServer().use { server ->
                server.start()
                server.enqueue(multistatus("""
                    <d:response>
                      <d:href>/remote.php/dav/files/me/</d:href>
                      <d:propstat><d:prop>
                        <d:resourcetype><d:collection/></d:resourcetype>
                        <d:getcontenttype>httpd/unix-directory</d:getcontenttype>
                      </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
                    </d:response>
                """))
                server.enqueue(multistatus("""
                    <d:response>
                      <d:href>/remote.php/dav/files/me/sync-documents/A/meta.json</d:href>
                      <d:propstat><d:prop>
                        <oc:fileid>42</oc:fileid>
                        <d:displayname>meta.json</d:displayname>
                        <oc:size>120</oc:size>
                        <d:getcontentlength>120</d:getcontentlength>
                        <d:getcontenttype>application/json</d:getcontenttype>
                        <d:resourcetype/>
                        <d:getlastmodified>Tue, 02 Jan 2024 03:04:05 GMT</d:getlastmodified>
                        $creationProperty
                      </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
                    </d:response>
                """))
                val adapter = NextCloudAdapter(server.url("/").toString(), "me", "pw", httpsOnly = false)
                assertTrue(awaitOperation { adapter.signIn() })
                val files = awaitOperation {
                    adapter.listFiles(
                        parentsIds = listOf("/sync-documents/A"),
                        name = "meta.json",
                        mimeType = null,
                        createdTimeAtLeast = 0L,
                    )
                }
                assertEquals("PROPFIND", server.takeRequest(5, TimeUnit.SECONDS)!!.method)
                val search = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("SEARCH", search.method)
                assertTrue(search.body!!.utf8().contains("<d:getlastmodified"))
                assertEquals("/sync-documents/A/meta.json", files.single().id)
                // These are real CloudFiles from SEARCH -> GenericRemoteOperation -> library parser -> adapter.
                val merged = mergeCloudListing(
                    oldCache = emptyList(), changed = emptyList(), currentInitials = setOf("A"),
                    oldWatermark = 0L, matchedCreatedTimes = files.map { it.createdTime },
                    failedCreatedTimes = emptyList(),
                )
                assertEquals("Document watermark must use the SEARCH modification clock", 1_704_164_645_000L, merged.watermark)
            }
        } finally {
            host.pause().stop().destroy()
        }
    }

    private fun multistatus(responses: String) = MockResponse.Builder().code(207)
        .addHeader("Content-Type", "application/xml; charset=utf-8")
        .body("""
            <d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns" xmlns:nc="http://nextcloud.org/ns">
              $responses
            </d:multistatus>
        """.trimIndent()).build()

}
