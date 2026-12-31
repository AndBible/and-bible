package net.bible.android.control.backup

import net.bible.service.db.reset
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import net.bible.android.BibleApplication
import net.bible.android.TEST_SDK
import net.bible.android.DurableTestBibleApplication
import net.bible.android.control.page.window.WindowRepository
import net.bible.android.database.BookmarkDatabase
import net.bible.service.common.CommonUtils
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.OLD_MONOLITHIC_DATABASE_NAME
import net.bible.test.DatabaseResetter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import okio.source
import java.io.File
import java.security.MessageDigest

/**
 * F120 (fix batch 7 §1.1): a failed old-format restore must leave the user's databases exactly as they
 * were, instead of the empty ones Room creates after the old delete-then-copy.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = DurableTestBibleApplication::class, sdk = [TEST_SDK])
class OldMonolithicRestoreRollbackTest {
    private val backup by lazy { net.bible.test.testBackupControl() }
    private lateinit var repo: WindowRepository
    private val app get() = BibleApplication.application
    private val dbDir: File get() = app.getDatabasePath(OLD_MONOLITHIC_DATABASE_NAME).parentFile!!
    private val rollbackParent: File get() = dbDir.parentFile!!
    private val rollbackDir: File get() = File(rollbackParent, "${dbDir.name}-restore-rollback")
    private val realCopy = backup.copyStagedDatabase
    private var wasReady = false

    @Before fun setUp() {
        DatabaseResetter.resetDatabase()
        wasReady = DatabaseContainer.ready
        DatabaseContainer.ready = true // the restore opens and migrates only when the DB is ready
        CommonUtils.settings.setBoolean("first-time", false)
        repo = net.bible.test.testWindowRepository()
        CommonUtils.windowControl.windowRepository = repo
        repo.initializeAtEdge()
        repo.name = "Before restore"
        repo.saveIntoDb(false)
        runBlocking { repo.persistence.awaitPersisted() } // the save is an ordered write-through since L1a.8
        DatabaseContainer.reset() // close + flush, so the files can be fingerprinted
    }

    @After fun tearDown() {
        backup.copyStagedDatabase = realCopy
        DatabaseResetter.resetDatabase()
        DatabaseContainer.ready = wasReady
        repo.clear()
        rollbackParent.listFiles()!!.filter { it.name.startsWith(rollbackDir.name) }.forEach { it.deleteRecursively() }
    }

    private fun fixture(version: Int = 69): File {
        val f = File(app.cacheDir, "monolithic-fixture.db").apply { delete() }
        SQLiteDatabase.openOrCreateDatabase(f, null).use {
            it.execSQL("CREATE TABLE Dummy(id INTEGER PRIMARY KEY)")
            it.version = version
        }
        return f
    }

    private fun fingerprint(): Map<String, String> = dbDir.listFiles()!!.filter { it.isFile }.associate { f ->
        f.name to MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
    }

    private fun restore(f: File = fixture()) = runBlocking { backup.restoreOldMonolithicDatabase(f.inputStream().source()) }
    private fun restoreBytes(bytes: ByteArray) = runBlocking { backup.restoreOldMonolithicDatabase(bytes.inputStream().source()) }

    @Test fun aFailedCopyLeavesThePreRestoreDatabasesAsTheyWere() {
        val before = fingerprint()
        assertTrue("the setup must have written databases", before.isNotEmpty())
        backup.copyStagedDatabase = { _, _ -> false }
        assertFalse(restore())
        assertEquals(before, fingerprint())
        assertFalse(rollbackDir.exists())
        assertEquals("Before restore", runBlocking { DatabaseContainer.instance.workspaceDb.workspaceDao().workspace(repo.id) }?.name)
    }

    @Test fun aFullDiskWhileCopyingIsTold() {
        val before = fingerprint()
        backup.copyStagedDatabase = { _, _ -> throw okio.IOException("No space left on device") }
        var told: Exception? = null
        val restored = runBlocking { backup.restoreOldMonolithicDatabase(fixture().inputStream().source(), onStorageFull = { told = it }) }
        assertFalse(restored)
        assertTrue("the full storage must be told", told != null)
        assertEquals(before, fingerprint())
    }

    /** #4421: the data is as before, so its synchronization is too. */
    @Test fun aFailedRestoreTurnsTheSynchronizationOnAgain() {
        val bookmarks = net.bible.service.cloudsync.SyncableDatabaseDefinition.BOOKMARKS
        bookmarks.setSyncEnabled(CommonUtils.settings, true)
        backup.copyStagedDatabase = { _, _ -> false }
        assertFalse(restore())
        assertTrue(bookmarks.isSyncEnabled(CommonUtils.settings))
        assertFalse(net.bible.service.cloudsync.SyncableDatabaseDefinition.WORKSPACES.isSyncEnabled(CommonUtils.settings))
    }

    @Test fun aMigrationThatThrowsRollsBackToo() {
        val before = fingerprint()
        val real = DatabaseContainer.containerFactory
        val ok = try {
            DatabaseContainer.containerFactory = { error("migration failed") }
            runCatching { restore() }.getOrElse { throw AssertionError("must return false, not throw", it) }
        } finally { DatabaseContainer.containerFactory = real }
        assertFalse(ok)
        assertEquals(before, fingerprint())
        assertFalse(rollbackDir.exists())
    }

    /**
     * The split databases are written at version 1 and Room migrates each one on its first access, which
     * is after the container opens. Here the container opens fine but one database cannot be opened at its
     * first access (stands in for a throwing Room migration): the restore must roll back, not lose the data.
     */
    @Test fun aMigrationThatFailsOnFirstAccessAfterTheContainerOpensRollsBackToo() {
        val before = fingerprint()
        val real = DatabaseContainer.containerFactory
        val ok = try {
            DatabaseContainer.containerFactory = {
                File(dbDir, OLD_MONOLITHIC_DATABASE_NAME).delete() // stands in for DatabaseSplitMigrations
                val container = real()
                container.bookmarkDb.close() // First access fails on this real closed Room database.
                File(dbDir, BookmarkDatabase.dbFileName).writeText("this is not a database")
                container
            }
            runCatching { restore() }.getOrElse { throw AssertionError("must return false, not throw", it) }
        } finally { DatabaseContainer.containerFactory = real }
        assertFalse(ok)
        assertEquals(before, fingerprint())
        assertFalse(rollbackDir.exists())
        assertEquals("Before restore", runBlocking { DatabaseContainer.instance.workspaceDb.workspaceDao().workspace(repo.id) }?.name)
    }

    /** C1: the containerFactory stands in for DatabaseSplitMigrations, which consumes the old file. */
    @Test fun aGoodRestoreSwapsTheFileInAndLeavesNoStagingOrRollback() {
        val f = fixture()
        var seenSize = -1L
        val real = DatabaseContainer.containerFactory
        try {
            DatabaseContainer.containerFactory = {
                val mono = File(dbDir, OLD_MONOLITHIC_DATABASE_NAME)
                if (mono.exists()) { seenSize = mono.length(); mono.delete() }
                real()
            }
            assertTrue(restore(f))
        } finally { DatabaseContainer.containerFactory = real }
        assertEquals(f.length(), seenSize)
        assertFalse(File(dbDir, "$OLD_MONOLITHIC_DATABASE_NAME.staging").exists())
        assertFalse(rollbackDir.exists())
    }

    private fun gzFixtureBytes() =
        javaClass.classLoader!!.getResourceAsStream("l1b-g2/old-monolithic.db.gz")!!.use { it.readBytes() }

    /** Task 1 fixture, written by `GZIPOutputStream`: 12288 bytes of SQLite, user_version 69. */
    @Test fun oldMonolithicGzFixtureIsAccepted() {
        var seenSize = -1L
        val real = DatabaseContainer.containerFactory
        try {
            DatabaseContainer.containerFactory = {
                val mono = File(dbDir, OLD_MONOLITHIC_DATABASE_NAME)
                if (mono.exists()) { seenSize = mono.length(); mono.delete() }
                real()
            }
            assertTrue(restoreBytes(gzFixtureBytes()))
        } finally { DatabaseContainer.containerFactory = real }
        assertEquals(12288L, seenSize)
        assertFalse(File(dbDir, "$OLD_MONOLITHIC_DATABASE_NAME.staging").exists())
        assertFalse(rollbackDir.exists())
    }

    @Test fun aFileThatIsNotSqliteIsRejectedAndLeavesTheDatabases() {
        val before = fingerprint()
        assertFalse(restoreBytes(ByteArray(300) { (it * 7).toByte() }))
        assertEquals(before, fingerprint())
        assertFalse(rollbackDir.exists())
        assertFalse(File(backup.internalDbBackupDir.toString(), OLD_MONOLITHIC_DATABASE_NAME).exists())
    }

    @Test fun aTruncatedGzipIsNotRestoredAndLeavesTheDatabases() {
        val before = fingerprint()
        val gz = gzFixtureBytes()
        val outcome = runCatching { restoreBytes(gz.copyOf(gz.size / 2)) }
        assertTrue("restored a truncated gzip", outcome.isFailure || outcome.getOrNull() == false)
        assertEquals(before, fingerprint())
        assertFalse(rollbackDir.exists())
        assertFalse(File(backup.internalDbBackupDir.toString(), OLD_MONOLITHIC_DATABASE_NAME).exists())
    }

    /** The seam answers false (what the default does on an `IOException`): the databases are untouched. */
    @Test fun copyStagedDatabaseFailureRollsBack() {
        val before = fingerprint()
        var calls = 0
        backup.copyStagedDatabase = { _, _ -> calls++; false }
        assertFalse(restore())
        assertEquals(1, calls)
        assertEquals(before, fingerprint())
        assertFalse(rollbackDir.exists())
        assertFalse(File(dbDir, "$OLD_MONOLITHIC_DATABASE_NAME.staging").exists())
        assertEquals("Before restore", runBlocking { DatabaseContainer.instance.workspaceDb.workspaceDao().workspace(repo.id) }?.name)
    }

    @Test fun theDefaultCopyCopiesAndReturnsFalseOnAnIoError() {
        val from = fixture()
        val to = File(app.cacheDir, "default-copy-target.db").apply { delete() }
        assertTrue(realCopy(from.toOkioPath(), to.toOkioPath()))
        assertEquals(from.length(), to.length())
        assertFalse("missing source", realCopy(File(app.cacheDir, "no-such-source.db").toOkioPath(), to.toOkioPath()))
        assertFalse("missing target directory", realCopy(from.toOkioPath(), File(app.cacheDir, "no-such-dir/x.db").toOkioPath()))
    }

    /**
     * F120 double failure: moving the databases aside fails after the first file, and putting that file back
     * fails too. The user's database must stay in the snapshot directory, not be deleted with it.
     */
    @Test fun aFailedMoveAsideWhosePutBackAlsoFailsKeepsTheUsersDatabase() {
        val before = fingerprint()
        assertTrue("needs at least two database files", before.size >= 2)
        val realMove = backup.atomicMove
        var movesIntoSnapshot = 0
        backup.atomicMove = { from, to ->
            if (to.parent == rollbackDir.toOkioPath()) {
                if (movesIntoSnapshot++ >= 1) throw okio.IOException("second move fails")
                realMove(from, to)
            } else if (from.parent == rollbackDir.toOkioPath()) {
                throw okio.IOException("put-back fails")
            } else realMove(from, to)
        }
        try {
            assertFalse(restore())
        } finally { backup.atomicMove = realMove }
        val kept = rollbackDir.listFiles().orEmpty().filter { it.isFile }
        assertEquals("exactly the first moved database is kept", 1, kept.size)
        assertEquals(before[kept.single().name], MessageDigest.getInstance("SHA-256").digest(kept.single().readBytes()).joinToString("") { "%02x".format(it) })
    }

    /** Review Focus 1. */
    @Test fun aLeftoverRollbackFromAnEarlierCrashIsKeptAside() {
        val before = fingerprint()
        rollbackDir.mkdirs(); File(rollbackDir, "workspaces.sqlite3").writeText("old")
        backup.copyStagedDatabase = { _, _ -> false }
        restore()
        val kept = rollbackParent.listFiles()!!.filter { it.name.startsWith("${rollbackDir.name}-") }
        assertEquals(1, kept.size)
        assertEquals("old", File(kept.single(), "workspaces.sqlite3").readText())
        assertEquals("the pre-restore databases are back", before, fingerprint())
        assertFalse(rollbackDir.exists())
    }

    @Test fun syncCanAcquireReplacementWhileLegacyRestoreWaitsForIt() = runBlocking {
        val cloud = org.koin.core.context.GlobalContext.get().get<net.bible.service.cloudsync.CloudSync>()
        val adapterField = cloud.javaClass.getDeclaredField("_adapter").apply { isAccessible = true }
        val startedField = cloud.javaClass.getDeclaredField("syncStarted").apply { isAccessible = true }
        val originalAdapter = adapterField.get(cloud)
        val originalStarted = startedField.get(cloud)
        val syncFinished = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val waiting = kotlinx.coroutines.CompletableDeferred<Unit>()
        val adapter = java.lang.reflect.Proxy.newProxyInstance(
            net.bible.service.cloudsync.CloudAdapter::class.java.classLoader,
            arrayOf(net.bible.service.cloudsync.CloudAdapter::class.java),
        ) { _, method, _ ->
            if (method.name == "getSignedIn") { waiting.complete(Unit); true }
            else error("Unexpected adapter operation: ${method.name}")
        }
        val source = fixture()
        backup.copyStagedDatabase = { _, _ -> false }
        var restore: kotlinx.coroutines.Deferred<Boolean>? = null
        try {
            adapterField.set(cloud, adapter)
            startedField.set(cloud, syncFinished)
            // The real beforeRestore suspends in CloudSync.waitUntilFinished.
            restore = async(kotlinx.coroutines.Dispatchers.IO) {
                backup.restoreOldMonolithicDatabase(source.inputStream().source())
            }
            // Both bounds only detect the circular wait (a hang); they are not a speed budget. The second phase is
            // real file and database I/O (replacement drains, failed restore rollback): 0.1 s on an idle disk,
            // 1.2-1.6 s with the host disk loaded, and a full gate on a loaded host overran a 2 s bound (#3947).
            kotlinx.coroutines.withTimeout(CIRCULAR_WAIT_GUARD_MS) { waiting.await() }
            kotlinx.coroutines.withTimeout(CIRCULAR_WAIT_GUARD_MS) {
                DatabaseContainer.replacingDatabases { syncFinished.complete(true) }
                assertFalse(restore.await())
            }
        } finally {
            syncFinished.complete(true)
            restore?.cancel()
            restore?.join()
            adapterField.set(cloud, originalAdapter)
            startedField.set(cloud, originalStarted)
        }
        Unit
    }

    /** Review Focus 2. */
    @Test fun aTooNewFileChangesNothing() {
        val before = fingerprint()
        assertFalse(restore(fixture(version = 70)))
        assertEquals(before, fingerprint())
    }

    @Test fun cancellationAfterStagedCopyStillFinishesLegacyRestore() = runBlocking {
        val source = fixture()
        val realFactory = DatabaseContainer.containerFactory
        var copied = false
        var openedRestored = false
        try {
            DatabaseContainer.containerFactory = {
                File(dbDir, OLD_MONOLITHIC_DATABASE_NAME).delete() // stands in for the legacy splitter
                realFactory().also { openedRestored = true }
            }
            val restore = launch(Dispatchers.IO) {
                val job = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]!!
                backup.copyStagedDatabase = { from, to ->
                    realCopy(from, to).also { copied = it; job.cancel() }
                }
                backup.restoreOldMonolithicDatabase(source.inputStream().source())
            }
            restore.join()
            assertTrue(restore.isCancelled)
        } finally {
            DatabaseContainer.containerFactory = realFactory
            backup.copyStagedDatabase = realCopy
        }
        assertTrue("cancellation must happen after the staged copy", copied)
        assertTrue("the restored databases must be opened and finalized", openedRestored)
        assertFalse("the completed restore must remove its rollback snapshot", rollbackDir.exists())
        assertFalse(File(dbDir, "$OLD_MONOLITHIC_DATABASE_NAME.staging").exists())
        assertEquals(null, DatabaseContainer.instance.workspaceDb.workspaceDao().workspace(repo.id))
    }

    /** Review Focus 3. */
    @Test fun aRestoreIntoAnEmptyDatabaseDirWorks() {
        dbDir.listFiles()!!.filter { it.isFile }.forEach { it.delete() }
        val real = DatabaseContainer.containerFactory
        try {
            DatabaseContainer.containerFactory = { File(dbDir, OLD_MONOLITHIC_DATABASE_NAME).delete(); real() }
            assertTrue(restore())
        } finally { DatabaseContainer.containerFactory = real }
        assertFalse(rollbackDir.exists())
    }

    private companion object {
        /** A circular wait never finishes; slow disk I/O does. Generous so load cannot fail the test. */
        const val CIRCULAR_WAIT_GUARD_MS = 60_000L
    }
}
