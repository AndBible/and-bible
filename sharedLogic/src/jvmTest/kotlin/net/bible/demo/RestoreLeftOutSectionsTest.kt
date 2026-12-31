package net.bible.demo

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import net.bible.android.database.BookmarkDatabase
import net.bible.android.database.SettingsDatabase
import net.bible.android.database.WorkspaceDatabase
import net.bible.service.db.ALL_DB_FILENAMES
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.DatabaseHost
import net.bible.service.db.FakeDatabaseHost
import net.bible.service.db.confirmedCorruption
import net.bible.service.db.newTestDir
import net.bible.service.db.openSqlite
import net.bible.service.db.queryLong
import net.bible.service.db.sqliteConnectionDecoratorForTest
import net.bible.sharedcore.platform.DateTimeFormats
import net.bible.sharedcore.platform.files.PickedSource
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
import okio.Path.Companion.toPath
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/**
 * #4414: a database backup whose sections (some or all) this app cannot restore must say which ones and why, newer
 * version and damaged file apart. The stub strings answer their own name plus arguments, and a database its file name.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RestoreLeftOutSectionsTest {
    private val mainDispatcher = StandardTestDispatcher()
    private var previousHost: DatabaseHost? = null
    private val bookmarks = BookmarkDatabase.dbFileName
    private val workspaces = WorkspaceDatabase.dbFileName

    @BeforeTest
    fun setUp() {
        previousHost = try { DatabaseContainer.host } catch (_: IllegalStateException) { null }
        Dispatchers.setMain(mainDispatcher)
        startKoin { modules(module { single<DateTimeFormats> { FixedDateTimeFormats } }) }
    }

    @AfterTest
    fun tearDown() {
        stopKoin()
        Dispatchers.resetMain()
        DatabaseContainer.ready = false
        DatabaseContainer.forgetReplacesForTest()
        DatabaseContainer.detachInstanceForTest()
        previousHost?.let { DatabaseContainer.installHost(it) }
    }

    private class Outcome(val restored: Boolean, val requests: List<AppDialogRequest>, val rig: DemoBackupRig, val dir: String) {
        val questions get() = requests.filterIsInstance<AppDialogRequest.Confirm>().filter { "backupReplaceLead" !in it.message.orEmpty() }
        val messages get() = requests.filterIsInstance<AppDialogRequest.Message>()
        val offered get() = requests.filterIsInstance<AppDialogRequest.MultiChoice>().flatMap { r -> r.options.map { it.label } }
        fun has(db: String) = Files.exists(java.nio.file.Path.of(dir, db))
    }

    private suspend fun backupZip(): Map<String, ByteArray> {
        val zip = Files.createTempDirectory("left-out-").resolve("backup.abdb.zip")
        DemoBackupGenerator.generate(
            DemoContent.parse(checkNotNull(javaClass.getResource("/demo/fixture-content.yaml")).readText()), zip,
        )
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(Files.readAllBytes(zip))).use { z ->
            while (true) { val e = z.nextEntry ?: break; entries[e.name] = z.readBytes() }
        }
        return entries
    }

    private fun ByteArray.withUserVersion(version: Int): ByteArray {
        val file = Files.createTempFile("left-out-", ".sqlite3")
        Files.write(file, this)
        openSqlite(file.toString()).use { c -> c.prepare("PRAGMA user_version = $version").use { it.step() } }
        return Files.readAllBytes(file)
    }

    private fun zipOf(entries: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }.toByteArray()

    /** A rig over a new empty database directory, and that directory. */
    private fun newRig(): Pair<DemoBackupRig, String> {
        val dir = newTestDir()
        DatabaseContainer.installHost(FakeDatabaseHost(dir))
        return DemoBackupRig(dir) to dir
    }

    private val DemoBackupRig.unzipFolder get() = java.nio.file.Path.of(backup.internalDbBackupDir.toString(), "unzip")
    private val DemoBackupRig.zipCopy get() = java.nio.file.Path.of(backup.internalDbBackupDir.toString(), "database.zip")
    private val picked = PickedSource("test://b.abdb.zip", "b.abdb.zip", null)

    /** Answers every question until [jobs] are done (Cancel to a Confirm when [goOn] is false) and returns the questions. */
    private suspend fun TestScope.answerAll(rig: DemoBackupRig, vararg jobs: Job, goOn: Boolean = true): List<AppDialogRequest> {
        val requests = mutableListOf<AppDialogRequest>()
        while (jobs.any { !it.isCompleted }) {
            advanceUntilIdle()
            rig.dialogs.pending.value?.takeIf { it.request !is AppDialogRequest.Progress }?.let { shown ->
                val request = shown.request
                requests += request
                rig.dialogs.respond(shown.id, when (request) {
                    is AppDialogRequest.MultiChoice -> AppDialogResult.SelectedMany(request.options.map { it.value })
                    is AppDialogRequest.Options -> AppDialogResult.Selected("restore")
                    is AppDialogRequest.Confirm -> if (goOn) AppDialogResult.Ok else AppDialogResult.Cancel
                    else -> AppDialogResult.Ok
                })
            }
            withContext(Dispatchers.Default) { delay(20) }
        }
        return requests
    }

    /** Restores the backup made of [entries] into an empty directory; answers Cancel to our question when [goOn] is false. */
    private suspend fun TestScope.restore(
        entries: Map<String, ByteArray>, goOn: Boolean = true, prepare: (DemoBackupRig) -> Unit = {},
    ): Outcome {
        val (rig, dir) = newRig()
        prepare(rig)
        val job = async { rig.backup.restoreAppDatabaseFromSourceWithUI(rig.host.over(zipOf(entries)), picked) }
        val requests = answerAll(rig, job, goOn = goOn)
        return Outcome(job.await(), requests, rig, dir)
    }

    /** Restores [bytes], which must fail; returns the error and whatever was asked before it. */
    private suspend fun TestScope.failingRestore(rig: DemoBackupRig, bytes: ByteArray): Pair<Throwable, List<AppDialogRequest>> {
        val job = async { runCatching { rig.backup.restoreAppDatabaseFromSourceWithUI(rig.host.over(bytes), picked) } }
        val requests = answerAll(rig, job)
        return assertNotNull(job.await().exceptionOrNull(), "the restore must fail; asked: $requests") to requests
    }

    /** Overwrites the root page of the table [table] with garbage; the schema stays readable. */
    private fun ByteArray.withDamagedTable(table: String): ByteArray {
        val file = Files.createTempFile("left-out-", ".sqlite3")
        Files.write(file, this)
        val (pageSize, root) = openSqlite(file.toString()).use {
            it.queryLong("PRAGMA page_size")!!.toInt() to it.queryLong("SELECT rootpage FROM sqlite_master WHERE name = ?", table)!!.toInt()
        }
        assertTrue(root > 1, "precondition: not the schema page")
        return copyOf().also { it.fill(0x5A, (root - 1) * pageSize, root * pageSize) }
    }

    /** Runs [body] while every statement containing [failing] on an unpacked section [db] fails with a full disk. */
    private inline fun withFullDisk(db: String, failing: String, body: () -> Unit) {
        val previous = sqliteConnectionDecoratorForTest
        sqliteConnectionDecoratorForTest = { path, connection ->
            if (!path.replace('\\', '/').endsWith("unzip/db/$db")) connection
            else object : SQLiteConnection by connection {
                override fun prepare(sql: String): SQLiteStatement =
                    if (failing in sql) throw SQLiteException("Error code: 13, message: database or disk is full") else connection.prepare(sql)
            }
        }
        try { body() } finally { sqliteConnectionDecoratorForTest = previous }
    }

    private fun Map<String, ByteArray>.change(db: String, change: (ByteArray) -> ByteArray) = this + ("db/$db" to change(getValue("db/$db")))

    @Test
    fun someSectionsFromANewerVersionAreNamedAndTheRestIsRestored() = runTest(mainDispatcher, timeout = 10.minutes) {
        val out = restore(backupZip().change(bookmarks) { it.withUserVersion(9999) })
        assertTrue(out.restored)
        val question = out.questions.single()
        assertEquals("restoreSomeLeftOutLead", question.message)
        assertEquals("restoreNewerSections • $bookmarks", question.detail)
        assertEquals((ALL_DB_FILENAMES.toList() - bookmarks).toSet(), out.offered.toSet())
        assertFalse(out.has(bookmarks), "the newer section must not be copied")
        assertTrue(out.has(workspaces))
    }

    @Test
    fun cancellingTheQuestionRestoresNothing() = runTest(mainDispatcher, timeout = 10.minutes) {
        val out = restore(backupZip().change(bookmarks) { it.withUserVersion(9999) }, goOn = false)
        assertFalse(out.restored)
        assertEquals(1, out.requests.size, "no further question after Cancel: ${out.requests}")
        assertFalse(out.has(workspaces))
    }

    @Test
    fun everySectionFromANewerVersionIsSaidInsteadOfAGeneralFailure() = runTest(mainDispatcher, timeout = 10.minutes) {
        val out = restore(backupZip().mapValues { (n, b) -> if (n.startsWith("db/")) b.withUserVersion(9999) else b })
        assertFalse(out.restored)
        val message = out.messages.single()
        assertEquals("restoreAllNewerLead", message.message)
        for (db in ALL_DB_FILENAMES) assertTrue("• $db" in message.detail!!, "$db missing in ${message.detail}")
        assertTrue(message.detail!!.startsWith("restoreAllNewerDetail"))
        assertEquals(emptyList(), out.rig.notices.errors)
    }

    @Test
    fun damagedSectionsAreCalledDamagedNotNewer() = runTest(mainDispatcher, timeout = 10.minutes) {
        val out = restore(
            backupZip()
                .change(bookmarks) { ByteArray(300) { i -> (i * 7).toByte() } } // not SQLite at all
                .change(workspaces) { it.copyOf(it.size / 2) }, // a cut-off file with a good header
        )
        assertTrue(out.restored)
        val question = out.questions.single()
        assertEquals("restoreSomeLeftOutLead", question.message)
        assertEquals("restoreDamagedSections • $bookmarks\n• $workspaces", question.detail)
        assertFalse(out.has(workspaces))
        assertTrue(out.has(SettingsDatabase.dbFileName))
    }

    /** #4421: SQLite answers "unsupported file format" (SQLITE_ERROR, not a corruption code) for such a header. */
    @Test
    fun aSectionWithAnUnsupportedSchemaFormatIsCalledDamaged() = runTest(mainDispatcher, timeout = 10.minutes) {
        val out = restore(backupZip().change(bookmarks) { it.copyOf().also { b -> b[47] = 9 } }) // the last byte of the schema format number
        assertTrue(out.restored)
        assertEquals("restoreDamagedSections • $bookmarks", out.questions.single().detail)
        assertFalse(out.has(bookmarks), "the damaged section must not be copied")
        assertTrue(out.has(workspaces))
    }

    @Test
    fun aNewerAndADamagedSectionGetTheirOwnReasons() = runTest(mainDispatcher, timeout = 10.minutes) {
        val out = restore(
            backupZip().filterKeys { it == "db/$bookmarks" || it == "db/$workspaces" }
                .change(bookmarks) { it.withUserVersion(9999) }
                .change(workspaces) { ByteArray(10) },
        )
        assertFalse(out.restored)
        val message = out.messages.single()
        assertEquals("restoreNothingUsableLead", message.message)
        assertEquals("restoreNewerSections • $bookmarks\n\nrestoreDamagedSections • $workspaces", message.detail)
    }

    @Test
    fun aDatabaseThisVersionDoesNotKnowIsMentioned() = runTest(mainDispatcher, timeout = 10.minutes) {
        val zip = backupZip()
        val out = restore(zip + ("db/future.sqlite3" to zip.getValue("db/$bookmarks")))
        assertTrue(out.restored)
        assertEquals("restoreNewerSections • restoreUnknownSection", out.questions.single().detail)
    }

    @Test
    fun aBackupOfThisVersionAsksNothingExtra() = runTest(mainDispatcher, timeout = 10.minutes) {
        val out = restore(backupZip())
        assertTrue(out.restored)
        assertEquals(emptyList(), out.questions)
        assertEquals(emptyList(), out.messages)
        assertEquals(ALL_DB_FILENAMES.toSet(), out.offered.toSet())
    }

    @Test
    fun aZipWithoutAnySectionKeepsTheGeneralMessage() = runTest(mainDispatcher, timeout = 10.minutes) {
        val out = restore(mapOf("something.txt" to "x".encodeToByteArray()))
        assertFalse(out.restored)
        assertEquals(listOf("restoreUnsuccessfull"), out.rig.notices.errors)
    }

    @Test
    fun damageInTheMiddleOfADatabaseIsFoundBeforeItReplacesTheLiveOne() = runTest(mainDispatcher, timeout = 10.minutes) {
        val damaged = backupZip().change(bookmarks) { it.withDamagedTable("Label") }
        val file = Files.createTempDirectory("left-out-").resolve(bookmarks).also { Files.write(it, damaged.getValue("db/$bookmarks")) }
        assertNull(confirmedCorruption(file.toString()), "precondition: the schema read does not see this damage")

        val out = restore(damaged)

        assertTrue(out.restored)
        assertEquals("restoreDamagedSections • $bookmarks", out.questions.single().detail)
        assertFalse(bookmarks in out.offered)
        assertFalse(out.has(bookmarks), "the damaged database must not be copied")
    }

    @Test
    fun aSectionLeftFromAnEarlierRestoreIsNotOffered() = runTest(mainDispatcher, timeout = 10.minutes) {
        val zip = backupZip()
        val settings = SettingsDatabase.dbFileName
        val out = restore(zip.filterKeys { it == "db/$bookmarks" || it == "db/$settings" }) { rig ->
            Files.createDirectories(rig.unzipFolder.resolve("db"))
            Files.write(rig.unzipFolder.resolve("db/$workspaces"), zip.getValue("db/$workspaces"))
        }
        assertTrue(out.restored)
        assertEquals(setOf(bookmarks, settings), out.offered.toSet())
        assertFalse(out.has(workspaces), "a section of another backup must not be restored")
    }

    @Test
    fun aTruncatedZipFailsAndLeavesNothingUnpacked() = runTest(mainDispatcher, timeout = 10.minutes) {
        val (rig, dir) = newRig()
        val bytes = zipOf(backupZip())
        val (error, requests) = failingRestore(rig, bytes.copyOf(bytes.size * 3 / 4))
        assertTrue(error.message.orEmpty().startsWith("Failed to process backup file"), "$error")
        assertEquals(emptyList(), requests)
        assertFalse(Files.exists(rig.unzipFolder), "the unpacked part must be deleted")
        assertFalse(Files.exists(rig.zipCopy), "the copy of the ZIP must be deleted")
        assertFalse(Files.exists(java.nio.file.Path.of(dir, bookmarks)))
    }

    /** A full disk while a section is checked is not damage in the backup: it goes to the caller's error report. */
    @Test
    fun anotherErrorThanDamageIsNotCalledDamage() = runTest(mainDispatcher, timeout = 10.minutes) {
        val bytes = zipOf(backupZip())
        for (sql in listOf("user_version", "quick_check")) {
            val (rig, _) = newRig()
            withFullDisk(bookmarks, sql) {
                val (error, requests) = failingRestore(rig, bytes)
                assertTrue("disk is full" in error.message.orEmpty(), "$sql: $error")
                assertEquals(emptyList(), requests, sql)
            }
            assertFalse(Files.exists(rig.unzipFolder), sql)
        }
    }

    /** Auto-Backups has no error handling of its own, so an escaping error would crash the app. */
    @Test
    fun aFullDiskInAnAutoBackupRestoreGivesThePlainMessage() = runTest(mainDispatcher, timeout = 10.minutes) {
        val (rig, _) = newRig()
        rig.host.over(zipOf(backupZip()))
        withFullDisk(bookmarks, "quick_check") {
            val job = async { runCatching { rig.backup.restoreFromLocalBackupFile(rig.host, "/backups/b.abdb.zip".toPath()) } }
            val requests = answerAll(rig, job)
            assertNull(job.await().exceptionOrNull(), "the error must not escape")
            // A full disk: the plain storage message instead of the host's error report.
            assertEquals("storageFullTitle", requests.single().title)
        }
        assertEquals(emptyList(), rig.host.errors)
    }

    @Test
    fun anotherErrorInAnAutoBackupRestoreGoesToTheErrorReport() = runTest(mainDispatcher, timeout = 10.minutes) {
        val (rig, _) = newRig()
        val bytes = zipOf(backupZip())
        rig.host.over(bytes.copyOf(bytes.size * 3 / 4))
        val job = async { runCatching { rig.backup.restoreFromLocalBackupFile(rig.host, "/backups/b.abdb.zip".toPath()) } }
        val requests = answerAll(rig, job)
        assertNull(job.await().exceptionOrNull(), "the error must not escape")
        assertEquals(emptyList(), requests)
        assertEquals(1, rig.host.errors.size, "${rig.host.errors}")
    }

    /** #4421: cancelled at each kind of question; nothing is replaced, nothing is left, and the next restore can run. */
    @Test
    fun cancellingWhileAQuestionIsOpenChangesNothing() = runTest(mainDispatcher, timeout = 10.minutes) {
        val zip = zipOf(backupZip())
        for (kind in listOf(AppDialogRequest.MultiChoice::class, AppDialogRequest.Options::class, AppDialogRequest.Confirm::class)) {
            val (rig, dir) = newRig()
            val live = java.nio.file.Path.of(dir, bookmarks)
            Files.write(live, "the live data".encodeToByteArray())
            val job = async { rig.backup.restoreAppDatabaseFromSourceWithUI(rig.host.over(zip), picked) }
            while (true) {
                assertFalse(job.isCompleted, "precondition: $kind is asked")
                advanceUntilIdle()
                val shown = rig.dialogs.pending.value
                if (shown != null && kind.isInstance(shown.request)) break
                when (val request = shown?.request) {
                    is AppDialogRequest.MultiChoice -> rig.dialogs.respond(shown.id, AppDialogResult.SelectedMany(request.options.map { it.value }))
                    is AppDialogRequest.Options -> rig.dialogs.respond(shown.id, AppDialogResult.Selected("restore"))
                    else -> {}
                }
                withContext(Dispatchers.Default) { delay(20) }
            }
            job.cancel()
            while (!job.isCompleted) { advanceUntilIdle(); withContext(Dispatchers.Default) { delay(20) } }
            assertTrue(job.isCancelled, "$kind")
            assertNull(rig.dialogs.pending.value, "$kind: no dialog may stay open")
            assertEquals("the live data", Files.readAllBytes(live).decodeToString(), "$kind")
            assertEquals(listOf(bookmarks), Files.list(java.nio.file.Path.of(dir)).use { l -> l.map { it.fileName.toString() }.toList() }, "$kind")
            assertFalse(Files.exists(rig.unzipFolder), "$kind")

            val again = async { rig.backup.restoreAppDatabaseFromSourceWithUI(rig.host.over(zip), picked) }
            answerAll(rig, again)
            assertTrue(again.await(), "$kind: the next restore must run")
        }
    }

    /** Both restores unpack into the same folder, so the second must wait until the first has finished with it. */
    @Test
    fun aSecondRestoreWaitsForTheFirst() = runTest(mainDispatcher, timeout = 10.minutes) {
        val zip = backupZip()
        val (rig, dir) = newRig()
        val first = async { rig.backup.restoreAppDatabaseFromSourceWithUI(rig.host.over(zipOf(zip)), picked) }
        while (rig.dialogs.pending.value?.request !is AppDialogRequest.MultiChoice) {
            assertFalse(first.isCompleted, "precondition: the first restore asks for its sections")
            advanceUntilIdle()
            withContext(Dispatchers.Default) { delay(20) }
        }
        val secondHost = ByteBackupHost().over(zipOf(zip.filterKeys { it == "db/$bookmarks" }))
        val second = async { rig.backup.restoreAppDatabaseFromSourceWithUI(secondHost, picked) }
        repeat(25) { advanceUntilIdle(); withContext(Dispatchers.Default) { delay(20) } }
        assertEquals(0, secondHost.opened, "the second restore must not start")
        assertTrue(Files.exists(rig.unzipFolder.resolve("db/$workspaces")), "the first restore's files must stay")

        answerAll(rig, first, second)

        assertTrue(first.await())
        assertTrue(second.await())
        assertTrue(Files.exists(java.nio.file.Path.of(dir, workspaces)))
    }
}
