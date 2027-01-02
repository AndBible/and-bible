package net.bible.service.sword.mybible

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import okio.Path.Companion.toOkioPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import net.bible.android.SharedConstants
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.service.db.exec
import net.bible.service.db.openSqlite
import net.bible.service.download.GenericFileDownloader
import net.bible.sharedcore.http.DownloadHttp
import net.bible.sharedcore.http.HttpHeaders
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.UserNotifier
import net.bible.sharedlogic.platform.ReadOnlyModuleDbOpener
import net.bible.test.KoinFactorySnapshot
import okio.Path
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.crosswire.common.util.HttpBody
import org.crosswire.common.util.HttpHead
import org.crosswire.common.util.HttpTransport
import org.crosswire.common.util.WebResource
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.install.InstallException
import org.crosswire.jsword.passage.DefaultLeafKeyList
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.java.KoinJavaComponent.get
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class MyBibleInstallerTest {
    private lateinit var temp: File
    private lateinit var previousBooks: List<Book>
    private var previousTransport: HttpTransport? = null
    private val root get() = File(SharedConstants.modulesDir, "mybible")
    private var manifestBytes = mapOf<String, ByteArray>()
    private val id = "dl15${System.nanoTime()}"
    private val base = "https://$id.test"
    private val settings get() = get<AppSettings>(AppSettings::class.java)
    private val bodies = mutableMapOf<String, ByteArray>()
    private var cancelled: CancellationException? = null
    private var downloadCancelled = false
    private var readFailure: java.io.IOException? = null
    private var beforeRead: suspend () -> Unit = {}
    private var offline = false
    private lateinit var fileDownloader: GenericFileDownloader

    @Before fun setUp() {
        temp = Files.createTempDirectory("dl15").toFile()
        root.mkdirs()
        ShadowStatFs.registerStats(root.path, 4096, 10000, 10000)
        ShadowStatFs.registerStats(File(temp, "mybible").path, 4096, 10000, 10000)
        previousBooks = Books.installed().getBooks().toList()
        previousTransport = WebResource.transport
        manifestBytes = manifestFiles().associate { it.name to it.readBytes() }
        WebResource.transport = object : HttpTransport {
            override suspend fun head(uri: URI, timeoutMs: Int) = HttpHead(200, null, -1, 0)
            override suspend fun get(uri: URI, timeoutMs: Int): HttpBody {
                if (offline) throw java.io.IOException("offline")
                val bytes = bodies.getValue(uri.path)
                val input = bytes.inputStream()
                return object : HttpBody {
                    override suspend fun status() = 200
                    override suspend fun contentLength() = bytes.size
                    override suspend fun prepareRead() {}
                    override suspend fun read(buf: ByteArray): Int {
                        if (uri.path == "/module") {
                            cancelled?.let { throw it }
                            readFailure?.let { throw it }
                            beforeRead()
                            if (downloadCancelled) throw org.crosswire.common.util.TransportCancelledException()
                        }
                        return input.read(buf)
                    }
                    override fun close() = input.close()
                }
            }
        }
    }

    @After fun tearDown() {
        Books.installed().getBooks().filter { it !in previousBooks }.forEach { book ->
            org.crosswire.common.activate.Activator.deactivate(book)
            ((book as? org.crosswire.jsword.book.sword.SwordBook)?.backend as? SqliteBackend)?.state?.close()
            Books.installed().removeBook(book)
        }
        WebResource.transport = previousTransport
        listOf("manifest", "module").forEach { settings.removeLong("last-downloaded-$base/$it") }
        root.listFiles()?.filter { it.name.contains(id) }?.forEach { it.deleteRecursively() }
        manifestFiles().forEach { it.delete() }
        manifestBytes.forEach { (name, bytes) -> File(root, name).writeBytes(bytes) }
        ShadowStatFs.unregisterStats(root.path)
        ShadowStatFs.unregisterStats(File(temp, "mybible").path)
        temp.deleteRecursively()
    }

    private fun manifestFiles() = root.listFiles().orEmpty().filter { it.name.startsWith("manifest") }

    private fun sqlite(supported: Boolean = true): ByteArray {
        val file = File(temp, "fixture.SQLite3")
        openSqlite(file.path).use {
            it.exec("CREATE TABLE info (name TEXT, value TEXT)")
            it.exec("INSERT INTO info VALUES ('description', 'DL15 dictionary')")
            if (supported) {
                it.exec("CREATE TABLE dictionary (topic TEXT, definition TEXT)")
                it.exec("INSERT INTO dictionary VALUES ('alpha', 'first definition')")
            }
        }
        return file.readBytes()
    }

    private fun zip(name: String, bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
    }.toByteArray()

    private fun zip(entries: List<Pair<String, ByteArray>>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }.toByteArray()

    /**
     * A STORED entry with a data descriptor (flag bit 3, sizes and CRC after the data). ZipOutputStream cannot write
     * this, so the archive is assembled by hand.
     */
    private fun storedZipWithDataDescriptor(name: String, bytes: ByteArray): ByteArray = buildStoredDescriptorZip(name, bytes)

    private fun buildStoredDescriptorZip(name: String, data: ByteArray): ByteArray {
        val crc = java.util.zip.CRC32().also { it.update(data) }.value
        val nameBytes = name.toByteArray()
        val out = ByteArrayOutputStream()
        fun le(v: Long, n: Int) { for (i in 0 until n) out.write(((v shr (8 * i)) and 0xff).toInt()) }
        // local header: flag bit 3 (data descriptor), method 0 (STORED), crc/sizes zero
        le(0x04034b50, 4); le(20, 2); le(8, 2); le(0, 2); le(0, 2); le(0x21, 2)
        le(0, 4); le(0, 4); le(0, 4); le(nameBytes.size.toLong(), 2); le(0, 2)
        out.write(nameBytes); out.write(data)
        le(0x08074b50, 4); le(crc, 4); le(data.size.toLong(), 4); le(data.size.toLong(), 4)
        val cdStart = out.size()
        le(0x02014b50, 4); le(20, 2); le(20, 2); le(8, 2); le(0, 2); le(0, 2); le(0x21, 2)
        le(crc, 4); le(data.size.toLong(), 4); le(data.size.toLong(), 4)
        le(nameBytes.size.toLong(), 2); le(0, 2); le(0, 2); le(0, 2); le(0, 2); le(0, 4); le(0, 4)
        out.write(nameBytes)
        val cdSize = out.size() - cdStart
        le(0x06054b50, 4); le(0, 2); le(0, 2); le(1, 2); le(1, 2); le(cdSize.toLong(), 4); le(cdStart.toLong(), 4); le(0, 2)
        return out.toByteArray()
    }

    private val environment by lazy {
        object : AppEnvironment by get<AppEnvironment>(AppEnvironment::class.java) {
            override val cacheDir = temp.path
        }
    }

    private suspend fun installer(filename: String, payload: ByteArray, downloadUrl: String = "$base/module"): Pair<MyBibleInstaller, Book> {
        bodies["/manifest"] = """{"url":"$base","file_name":"registry.json","description":"test","modules":[{"file_name":"$filename","description":"DL15 dictionary","download_url":"$downloadUrl"}]}""".toByteArray()
        bodies["/module"] = payload
        val http = object : DownloadHttp by get<DownloadHttp>(DownloadHttp::class.java) {
            override suspend fun headers(url: String) = HttpHeaders(200, -1, 0)
        }
        val downloader = GenericFileDownloader(settings = settings, notifier = get(UserNotifier::class.java), strings = get(CoreStrings::class.java), http = http, copyFile = net.bible.service.download.testCopyFile)
        fileDownloader = downloader
        val installer = MyBibleInstaller("$base/manifest", downloader, environment)
        installer.reloadBookList()
        return installer to installer.getBooks().single()
    }

    /** #4408: it counted as loaded, so an unreachable repository was never named; also with an earlier list on the device. */
    @Test fun aRepositoryWhoseManifestCannotBeDownloadedFailsToReload() = runBlocking {
        val (installer, _) = installer("$id.dictionary.SQLite3", sqlite())
        offline = true
        for (earlierList in listOf(true, false)) {
            if (!earlierList) manifestFiles().forEach { it.delete() }
            val error = runCatching { installer.reloadBookList() }.exceptionOrNull()
            assertTrue("earlier list: $earlierList, got $error", error is InstallException)
            // The page names the repository; its address would stay in "Download errors" after a retry that finds
            // the list unchanged and so does not download it.
            assertTrue(fileDownloader.errors.isEmpty())
        }
    }

    /** #4408: for example the block page of a network filter. */
    @Test fun aRepositoryWhoseManifestIsUnreadableFailsToReload() = runBlocking {
        val (installer, _) = installer("$id.dictionary.SQLite3", sqlite())
        bodies["/manifest"] = "<html>blocked</html>".toByteArray()
        val error = runCatching { installer.reloadBookList() }.exceptionOrNull()
        assertTrue("got $error", error is InstallException)
    }

    /** #4408: a bad answer names the repository, but does not take the earlier list from the device. */
    @Test fun aFailedManifestNamesTheRepositoryAndKeepsItsEarlierList() = runBlocking {
        val (_, book) = installer("$id.dictionary.SQLite3", sqlite())
        val manifest = bodies.getValue("/manifest")
        val name = "MyBible fixture $id"
        val dao = net.bible.service.db.DatabaseContainer.instance.repoDb.customRepositoryDao()
        dao.insert(net.bible.android.database.CustomRepository(name = name, type = "mybible-https", manifestUrl = "$base/manifest"))
        val manager = net.bible.service.download.DownloadManager(
            settings, get(net.bible.android.control.versification.BookInstallWatcher::class.java), fileDownloader, environment,
        )
        suspend fun load(refresh: Boolean): List<String> {
            manager.refreshInstallManager() // reads the list on the device anew
            return manager.getDownloadableBooks(null, name, refresh).map { it.initials }
        }
        try {
            for (failure in listOf("unreadable", "offline")) {
                if (failure == "offline") offline = true else bodies["/manifest"] = "<html>blocked</html>".toByteArray()
                for (refresh in listOf(true, false, true)) {
                    assertEquals("$failure, refresh $refresh", listOf(book.initials), load(refresh))
                    assertEquals(listOf(name), manager.failedRepos)
                }
                assertEquals(emptyList<String>(), root.list()!!.filter { it.endsWith(".tmp") })
            }
            offline = false
            bodies["/manifest"] = manifest
            assertEquals(listOf(book.initials), load(refresh = true))
            assertTrue(manager.failedRepos.isEmpty())
        } finally {
            dao.delete(dao.all().single { it.name == name })
            settings.removeLong("repo-$name-updated")
        }
    }

    private fun assertInstalledDictionary() {
        val book = Books.installed().getBook("MyBible-${id}_dictionary")
        assertNotNull("Downloaded MyBible dictionary must be registered", book)
        assertEquals("first definition", book!!.getRawText(DefaultLeafKeyList("alpha")))
    }

    @Test fun installerBeforeStartupPinsLegacyBibleButDetectsNewImport() = runBlocking {
        val source = File(temp, "german.SQLite3")
        openSqlite(source.path).use { db ->
            db.exec("CREATE TABLE info (name TEXT, value TEXT)")
            db.exec("INSERT INTO info VALUES ('language', 'de')")
            db.exec("CREATE TABLE verses (book_number INTEGER, chapter INTEGER, verse INTEGER, text TEXT)")
            listOf(14, 17, 24).forEachIndexed { chapter, verse ->
                db.exec("INSERT INTO verses VALUES (460, ${chapter + 1}, $verse, 'Chapter end')")
            }
        }
        File(root, "$id.legacy.SQLite3").writeBytes(source.readBytes())
        // TestBibleApplication already scanned its empty root: model an upgrade before that first scan.
        File(SharedConstants.internalFilesDir, "mybible-versification-v2").deleteRecursively()
        val (installer, book) = installer("$id.fresh.SQLite3", source.readBytes())
        installer.install(book)
        assertEquals("KJVA", (Books.installed().getBook("MyBible-${id}_legacy") as org.crosswire.jsword.book.sword.SwordBook).versification.name)
        assertEquals("German", (Books.installed().getBook("MyBible-${id}_fresh") as org.crosswire.jsword.book.sword.SwordBook).versification.name)
    }

    @Test fun validationCleanupFailureDoesNotMaskUnsupportedModuleError() = runBlocking {
        val (installer, book) = installer("$id.invalid.SQLite3", sqlite(supported = false))
        val original = get<ReadOnlyModuleDbOpener>(ReadOnlyModuleDbOpener::class.java)
        val snapshot = KoinFactorySnapshot.of<ReadOnlyModuleDbOpener>()
        var blocked: File? = null
        // The staging name is generated during install: inject the I/O failure when the real database opens.
        loadKoinModules(module {
            single<ReadOnlyModuleDbOpener> {
                object : ReadOnlyModuleDbOpener {
                    override fun open(path: Path): SQLiteConnection {
                        val connection = original.open(path)
                        val identity = "external/${path.normalized()}"
                        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
                            .joinToString("") { "%02x".format(it) }
                        blocked = File(SharedConstants.internalFilesDir, "mybible-versifications/$hash").apply {
                            mkdirs()
                            File(this, "block-delete").writeText("nonempty directory cannot be removed")
                        }
                        return connection
                    }
                }
            }
        })
        try {
            try {
                installer.install(book)
                fail("Unsupported module must fail validation")
            } catch (expected: InstallException) {
                assertEquals("Unsupported MyBible module", expected.message)
            }
            assertNull(Books.installed().getBook("MyBible-${id}_invalid"))
        } finally {
            snapshot.restore()
            blocked?.deleteRecursively()
        }
    }

    /** #4293: a download that validates but cannot be opened where it is installed is reported as a failure. */
    @Test fun downloadThatCannotBeOpenedInPlaceFailsAndIsNotRegistered() = runBlocking {
        val (installer, book) = installer("$id.dictionary.SQLite3", sqlite())
        val original = get<ReadOnlyModuleDbOpener>(ReadOnlyModuleDbOpener::class.java)
        val snapshot = KoinFactorySnapshot.of<ReadOnlyModuleDbOpener>()
        val installedDir = root.toOkioPath().normalized()
        // Validation opens the staged copy; only the installed location fails, as a read-only WAL module would.
        loadKoinModules(module {
            single<ReadOnlyModuleDbOpener> {
                object : ReadOnlyModuleDbOpener {
                    override fun open(path: Path): SQLiteConnection =
                        if (path.normalized().toString().startsWith(installedDir.toString()))
                            throw SQLiteException("unable to open database file")
                        else original.open(path)
                }
            }
        })
        try {
            val thrown = runCatching { installer.install(book) }.exceptionOrNull()
            assertTrue("install must fail: $thrown", thrown is net.bible.service.sword.ModuleOpenFailedException)
            assertEquals("$id.dictionary.SQLite3", (thrown as net.bible.service.sword.ModuleOpenFailedException).moduleName)
            assertTrue("no module of this download is registered",
                Books.installed().getBooks().none { it.initials.contains(id) })
            assertTrue("the unopenable copy is removed",
                root.walkTopDown().none { it.isFile && it.name.startsWith("$id.dictionary.SQLite3") })
        } finally {
            snapshot.restore()
        }
    }

    /** #4379: the queue must see the reason, to try again and to tell it; it was reported as the user's cancel. */
    @Test fun aLostConnectionIsAnErrorWithItsReasonAndNotACancel() = runBlocking {
        val (installer, book) = installer("$id.dictionary.SQLite3", sqlite())
        readFailure = net.bible.sharedcore.http.DownloadTimeoutException(null)
        val error = runCatching { installer.install(book, "INSTALL_BOOK-lost-$id") }.exceptionOrNull()
        assertTrue("got $error", error is InstallException && error !is org.crosswire.jsword.book.install.DownloadCancelledException)
        assertTrue(generateSequence(error) { it.cause }.any { it is net.bible.sharedcore.http.DownloadTimeoutException })
        // The next attempt starts clean.
        readFailure = null
        installer.install(book, "INSTALL_BOOK-lost-$id")
        assertInstalledDictionary()
    }

    @Test fun cancellingTheJobStopsTheTransfer() = runBlocking {
        val (installer, book) = installer("$id.dictionary.SQLite3", sqlite())
        val jobId = "INSTALL_BOOK-cancel-$id"
        beforeRead = {
            org.crosswire.common.progress.JobManager.findJob(jobId)!!.cancel()
            kotlinx.coroutines.awaitCancellation()
        }
        val error = runCatching { kotlinx.coroutines.withTimeout(10_000) { installer.install(book, jobId) } }.exceptionOrNull()
        assertTrue("got $error", error is org.crosswire.jsword.book.install.DownloadCancelledException)
        assertEquals(null, Books.installed().getBook("MyBible-${id}_dictionary"))
    }

    @Test fun rawSqliteDownloadRegistersReadableDictionary() = runBlocking {
        val (installer, book) = installer("$id.dictionary.SQLite3", sqlite())
        installer.install(book)
        assertInstalledDictionary()
    }

    @Test fun zipDownloadStillRegistersReadableDictionary() = runBlocking {
        val (installer, book) = installer("$id.dictionary.zip", zip(".SQLite3", sqlite()))
        installer.install(book)
        assertInstalledDictionary()
    }

    @Test fun zipEntryInSubfolderIsStagedUnderThePrefixedPath() = runBlocking {
        val (installer, book) = installer("$id.dictionary.zip", zip("sub/$id.dictionary.SQLite3", sqlite()))
        installer.install(book)
        assertInstalledDictionary()
    }

    @Test fun zipEntryWithBackslashesIsTreatedAsFolders() = runBlocking {
        val (installer, book) = installer("$id.dictionary.zip", zip("sub\\$id.dictionary.SQLite3", sqlite()))
        installer.install(book)
        assertInstalledDictionary()
    }

    @Test fun zipTraversalEntryIsRejectedAndInstallsNothing() = runBlocking {
        val module = sqlite()
        val (installer, book) = installer("$id.dictionary.zip", zip(listOf("../../evil.SQLite3" to module, "x/$id.dictionary.SQLite3" to module)))
        try {
            installer.install(book)
            fail("Traversal entry must fail installation")
        } catch (expected: InstallException) {
        }
        assertNull(Books.installed().getBook("MyBible-${id}_dictionary"))
        assertFalse(root.walkTopDown().any { it.isFile && it.name.contains(id) })
        assertFalse(File(temp, "evil.SQLite3").exists())
        assertFalse(temp.walkTopDown().any { it.isFile && it.name == "evil.SQLite3" })
        assertFalse(temp.parentFile.walkTopDown().maxDepth(2).any { it.isFile && it.name == "evil.SQLite3" })
    }

    @Test fun storedEntryWithDataDescriptorFailsCleanly() = runBlocking {
        val (installer, book) = installer("$id.dictionary.zip", storedZipWithDataDescriptor("x/$id.dictionary.SQLite3", sqlite()))
        try {
            installer.install(book)
            fail("A STORED entry with a data descriptor must fail installation")
        } catch (expected: InstallException) {
            assertFalse(expected is org.crosswire.jsword.book.install.DownloadCancelledException)
        }
        assertNull(Books.installed().getBook("MyBible-${id}_dictionary"))
        assertFalse(root.walkTopDown().any { it.isFile && it.name.contains(id) })
        assertTrue("staging left behind", File(temp, "mybible").walkTopDown().none { it.isFile && it.name.endsWith(".SQLite3", true) })
    }

    private suspend fun assertRejected(payload: ByteArray) {
        val (installer, book) = installer("$id.dictionary.SQLite3", payload)
        try {
            installer.install(book)
            fail("Unsupported payload must fail installation")
        } catch (expected: InstallException) {
            assertFalse("Invalid bytes are not user cancellation", expected is org.crosswire.jsword.book.install.DownloadCancelledException)
        }
        assertNull(Books.installed().getBook("MyBible-${id}_dictionary"))
        assertFalse(root.walkTopDown().any { it.isFile && it.name.contains(id) })
    }

    @Test fun malformedDownloadFailsInsteadOfReportingSuccess() = runBlocking {
        assertRejected("not SQLite or ZIP".toByteArray())
    }

    @Test fun unsupportedSqliteFailsInsteadOfRegisteringBook() = runBlocking {
        assertRejected(sqlite(supported = false))
    }

    private suspend fun assertMalformedTableRejected(table: String) {
        sqlite(supported = false)
        val file = File(temp, "fixture.SQLite3")
        openSqlite(file.path).use { it.exec("CREATE TABLE $table (bogus TEXT)") }
        assertRejected(file.readBytes())
    }

    @Test fun dictionaryMissingRequiredColumnsIsRejected() = runBlocking {
        assertMalformedTableRejected("dictionary")
    }

    @Test fun bibleMissingRequiredColumnsIsRejected() = runBlocking {
        assertMalformedTableRejected("verses")
    }

    @Test fun commentaryMissingRequiredColumnsIsRejected() = runBlocking {
        assertMalformedTableRejected("commentaries")
    }

    @Test fun zipWithoutSupportedModuleFails() = runBlocking {
        assertRejected(zip("readme.txt", "not a module".toByteArray()))
    }

    @Test fun cancelledDownloadInstallsNothing() = runBlocking {
        val (installer, book) = installer("$id.dictionary.SQLite3", sqlite())
        downloadCancelled = true
        try {
            installer.install(book)
            fail("Cancelled download must not succeed")
        } catch (expected: org.crosswire.jsword.book.install.DownloadCancelledException) {
            assertNull(Books.installed().getBook("MyBible-${id}_dictionary"))
            assertFalse(root.walkTopDown().any { it.isFile && it.name.contains(id) })
        }
    }

    @Test fun callerCancellationRemainsCancellationAndInstallsNothing() = runBlocking {
        val (installer, book) = installer("$id.dictionary.SQLite3", sqlite())
        val cancellation = CancellationException("test cancellation")
        cancelled = cancellation
        try {
            installer.install(book)
            fail("Cancellation must propagate")
        } catch (actual: CancellationException) {
            // Not the same instance: the scope that the user's cancel ends hands out a copy.
            assertEquals(cancellation.message, actual.message)
        }
        assertNull(Books.installed().getBook("MyBible-${id}_dictionary"))
        assertFalse(root.walkTopDown().any { it.isFile && it.name.contains(id) })
    }

    @Test fun malformedManifestUrlFailsAsBefore() = runBlocking {
        val downloader = GenericFileDownloader(settings = settings, notifier = get(UserNotifier::class.java), strings = get(CoreStrings::class.java), http = get(DownloadHttp::class.java), copyFile = net.bible.service.download.testCopyFile)
        val installer = MyBibleInstaller("not a url", downloader, get(AppEnvironment::class.java))
        // java.net.URL(...) threw MalformedURLException here; the common check throws IllegalArgumentException
        val reload = try { installer.reloadBookList(); null } catch (e: Exception) { e }
        assertTrue("reload: $reload", reload is IllegalArgumentException)
        val modified = try { installer.indexLastUpdated(); null } catch (e: Exception) { e }
        assertTrue("indexLastUpdated: $modified", modified is IllegalArgumentException)
        assertTrue(installer.getBooks().isEmpty())
    }

    /** The KUri call sites (toRemoteURI, getSize, downloadSearchIndex, install) with a module URL that is not a valid URI. */
    @Test fun malformedModuleUrlFailsAtTheKUriCallSites() = runBlocking {
        val badUrl = "https://exa mple.org/a b"
        val (installer, book) = installer("$id.dictionary.SQLite3", sqlite(), downloadUrl = badUrl)
        assertTrue(try { installer.toRemoteURI(book); false } catch (e: java.net.URISyntaxException) { true })
        assertTrue(try { installer.getSize(book); false } catch (e: java.net.URISyntaxException) { true })
        installer.downloadSearchIndex(book, org.crosswire.common.util.KUri("file:///tmp/none"))
        assertTrue(try { installer.install(book); false } catch (e: java.net.URISyntaxException) { true })
        assertNull(Books.installed().getBook("MyBible-${id}_dictionary"))
        assertFalse(root.walkTopDown().any { it.isFile && it.name.contains(id) })
    }

    @Test fun downloadShorterThanSqliteHeaderFailsAsBefore() = runBlocking {
        assertRejected("short".toByteArray())
    }
}
