package net.bible.demo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import net.bible.service.db.newTestDir
import net.bible.service.db.openSqlite
import net.bible.sharedcore.platform.DateTimeFormats
import net.bible.sharedcore.platform.files.PickedSource
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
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

    /** Restores the backup made of [entries] into an empty directory; answers Cancel to our question when [goOn] is false. */
    private suspend fun TestScope.restore(entries: Map<String, ByteArray>, goOn: Boolean = true): Outcome {
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        }.toByteArray()
        val dir = newTestDir()
        DatabaseContainer.installHost(FakeDatabaseHost(dir))
        val rig = DemoBackupRig(dir)
        val requests = mutableListOf<AppDialogRequest>()
        val job = async {
            rig.backup.restoreAppDatabaseFromSourceWithUI(rig.host.over(bytes), PickedSource("test://b.abdb.zip", "b.abdb.zip", null))
        }
        while (!job.isCompleted) {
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
        return Outcome(job.await(), requests, rig, dir)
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
}
