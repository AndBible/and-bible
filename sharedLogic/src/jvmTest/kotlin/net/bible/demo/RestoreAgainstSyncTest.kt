package net.bible.demo

import kotlinx.coroutines.coroutineScope
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.service.db.HeldSqliteQuery
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import net.bible.android.control.backup.BackupControl
import net.bible.android.database.BookmarkDatabase
import net.bible.android.database.SettingsDatabase
import net.bible.service.cloudsync.CloudAdapter
import net.bible.service.cloudsync.SYNC_DEVICE_FOLDER_FILE_ID_KEY
import net.bible.service.cloudsync.SYNC_FOLDER_FILE_ID_KEY
import net.bible.service.cloudsync.SyncableDatabaseDefinition
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.DatabaseFileReplacement
import net.bible.service.db.DatabaseHost
import net.bible.service.db.FakeDatabaseHost
import net.bible.service.db.newTestDir
import net.bible.android.database.RepoDatabase
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.ui.dialog.AppDialogResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import net.bible.sharedcore.platform.DateTimeFormats
import net.bible.sharedlogic.settings.DatabaseAppSettings
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** #4444: no cloud sync pass runs while a restore replaces the databases, whenever the sign-in ends. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RestoreAgainstSyncTest {
    private val fs = FileSystem.SYSTEM
    private val dbDir = newTestDir().toPath() / "databases"
    private val unzipped = dbDir.parent!! / "unzip"
    private val category = SyncableDatabaseDefinition.BOOKMARKS
    private var previousHost: DatabaseHost? = null
    private val previousFactory = DatabaseContainer.containerFactory

    private val signInStarted = CompletableDeferred<Unit>()
    private val signInMayEnd = CompletableDeferred<Unit>()
    @Volatile private var signedIn = false
    /** The first use of the cloud by a sync pass. */
    private val cloudUsed = CompletableDeferred<String>()
    /** Holds a pass at its first use of the cloud, when set. */
    @Volatile private var cloudGate: CompletableDeferred<Unit>? = null

    private val adapter = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CloudAdapter::class.java)) { _, method, _ ->
        when (method.name) {
            "getSignedIn" -> signedIn
            "signIn" -> { signInStarted.complete(Unit); runBlocking { signInMayEnd.await() }; signedIn = true; true }
            "toString" -> "test adapter"
            else -> { cloudUsed.complete(method.name); cloudGate?.let { runBlocking { it.await() } }; throw okio.IOException("no network") }
        }
    } as CloudAdapter

    /** Called where the restore turns the category off in the restored settings, before it clears the sync state. */
    private var whenRestored: () -> Unit = {}
    private val settings = DatabaseAppSettings({ DatabaseContainer.instance.settingsStore }, { true }).let { real ->
        object : AppSettings by real {
            override fun setBoolean(key: String, value: Boolean?) {
                if (DatabaseContainer.replacing) whenRestored.also { whenRestored = {} }()
                real.setBoolean(key, value)
            }
        }
    }
    private val rig = DemoBackupRig(dbDir.toString(), settings) { adapter }

    @BeforeTest fun setUp() {
        previousHost = try { DatabaseContainer.host } catch (_: IllegalStateException) { null }
        Dispatchers.setMain(Dispatchers.Default)
        startKoin { modules(module { single<DateTimeFormats> { FixedDateTimeFormats } }) }
        fs.createDirectories(dbDir)
        DatabaseContainer.installHost(FakeDatabaseHost(dbDir.toString()))
        DatabaseContainer.containerFactory = { runBlocking { DatabaseContainer.create() } }
        DatabaseContainer.ready = true
    }

    @AfterTest fun tearDown() {
        signInMayEnd.complete(Unit)
        cloudGate?.complete(Unit)
        runBlocking { DatabaseContainer.aiLifetime.replace { DatabaseContainer.dropInstanceWithoutOpeningOwned(it) } }
        DatabaseFileReplacement.forgetActiveForTest()
        stopKoin()
        Dispatchers.resetMain()
        DatabaseContainer.ready = false
        DatabaseContainer.forgetReplacesForTest()
        DatabaseContainer.containerFactory = previousFactory
        previousHost?.let { DatabaseContainer.installHost(it) }
    }

    private val restoreAll = object : BackupControl.RestorePrompts {
        override suspend fun restoreOrImport(category: SyncableDatabaseDefinition, backupFile: Path) = true
        override suspend fun confirmOverwrite(category: SyncableDatabaseDefinition) = true
    }

    /** A backup of a device that synchronized its bookmarks: the switch is on in its settings, the folders in its bookmarks. */
    private suspend fun makeBackup() {
        category.setSyncEnabled(settings, true)
        DatabaseContainer.instance.bookmarkDb.syncDao().apply {
            setConfig(SYNC_FOLDER_FILE_ID_KEY, "folder of the backup")
            setConfig(SYNC_DEVICE_FOLDER_FILE_ID_KEY, "device folder of the backup")
        }
        DatabaseContainer.instance.settingsStore.flush()
        DatabaseContainer.sync()
        fs.createDirectories(unzipped / "db")
        for (name in listOf(BookmarkDatabase.dbFileName, SettingsDatabase.dbFileName)) fs.copy(dbDir / name, unzipped / "db" / name)
    }

    private suspend fun restore() = rig.backup.restoreSelectedFiles(listOf(BookmarkDatabase.dbFileName, SettingsDatabase.dbFileName), unzipped, restoreAll)

    /**
     * Opens every gate when [block] ends, also by a failed assertion or the time limit. The gates block their thread, so
     * cancellation does not reach a pass held at one: the scope would wait for it for ever, and the test would hang
     * instead of failing.
     */
    private fun against(limit: Duration, block: suspend CoroutineScope.() -> Unit) = runBlocking {
        withTimeout(limit) {
            try { block() } finally {
                signInMayEnd.complete(Unit)
                cloudGate?.complete(Unit)
            }
        }
    }

    @Test fun aPassWhoseSignInEndsDuringTheRestoreDoesNotRun() = against(5.minutes) {
        makeBackup()
        val outer = this // not a child of the restore: a pass that waits for it must fail the test, not hang it
        val signIn = async(Dispatchers.IO) { rig.cloudSync.signIn(background = true) }
        signInStarted.await()
        var pass: Deferred<Boolean>? = null
        whenRestored = {
            runBlocking {
                signInMayEnd.complete(Unit)
                assertEquals(true, signIn.await())
                assertTrue(rig.cloudSync.signedIn, "precondition: the pass may run")
                val started = outer.async(Dispatchers.IO) { rig.cloudSync.synchronize(allowInteraction = false, includeDocuments = false) }
                pass = started
                // Time for the pass to reach the restored database; one that is refused ends at once.
                withTimeoutOrNull(10.seconds) { started.await() }
            }
        }
        restore()
        val ran = assertNotNull(pass, "precondition: a pass was started").await()
        assertFalse(cloudUsed.isCompleted, "the pass used the cloud with the sync state of the backup: $cloudUsed")
        assertFalse(ran, "it ran nothing, so it must not count as a finished sync")
        assertFalse(category.isSyncEnabled(settings))
    }

    /** Signed in, with a pass of the joined bookmarks held at its first use of the cloud. */
    private suspend fun CoroutineScope.runningPass(): Deferred<Boolean> {
        signInMayEnd.complete(Unit)
        assertEquals(true, rig.cloudSync.signIn(background = true))
        makeBackup()
        cloudGate = CompletableDeferred()
        return async(Dispatchers.IO) { rig.cloudSync.synchronize(allowInteraction = false, includeDocuments = false) }.also { cloudUsed.await() }
    }

    /** The lock itself: a restore starts only after the running pass, and no pass starts while it waits. */
    @Test fun aRestoreWaitsForTheRunningPassAndNoOtherStarts() = against(1.minutes) {
        val pass = runningPass()
        val waiting = CompletableDeferred<Unit>()
        var passHadEnded: Boolean? = null
        val restore = async(Dispatchers.IO) {
            rig.cloudSync.withoutSyncPasses(onWait = { waiting.complete(Unit) }) { passHadEnded = cloudGate!!.isCompleted }
        }
        withTimeoutOrNull(5.seconds) { waiting.await() }
        assertNull(passHadEnded, "the restore started beside the pass")
        assertTrue(waiting.isCompleted, "the user must hear that it waits")
        assertFalse(rig.cloudSync.synchronize(allowInteraction = false, includeDocuments = false), "a pass asked for meanwhile runs nothing")
        cloudGate!!.complete(Unit)
        restore.await()
        assertEquals(true, passHadEnded)
        assertTrue(pass.await())
    }

    /** A pass that looked just before the restore raised its flag finds the lock taken: it ran nothing either. */
    @Test fun aPassThatMeetsTheLockOfARestoreDoesNotCountAsFinished() = against(1.minutes) {
        signInMayEnd.complete(Unit)
        assertEquals(true, rig.cloudSync.signIn(background = true))
        val inside = CompletableDeferred<Unit>()
        val mayEnd = CompletableDeferred<Unit>()
        var restore: Deferred<Unit>? = null
        val outer = this
        rig.cloudSync.passAdmissionHookForTest = {
            restore = outer.async(Dispatchers.IO) { rig.cloudSync.withoutSyncPasses { inside.complete(Unit); mayEnd.await() } }
            inside.await()
        }
        assertFalse(rig.cloudSync.synchronize(allowInteraction = false, includeDocuments = false))
        mayEnd.complete(Unit)
        restore!!.await()
    }

    /** Nothing is replaced, so the running pass is not waited for. */
    @Test fun aRestoreWithEverySectionDeclinedDoesNotWait() = against(1.minutes) {
        val pass = runningPass()
        val declineAll = object : BackupControl.RestorePrompts {
            override suspend fun restoreOrImport(category: SyncableDatabaseDefinition, backupFile: Path) = true
            override suspend fun confirmOverwrite(category: SyncableDatabaseDefinition) = false
        }
        val restored = withTimeoutOrNull(10.seconds) {
            rig.backup.restoreSelectedFiles(listOf(BookmarkDatabase.dbFileName), unzipped, declineAll)
        }
        cloudGate!!.complete(Unit)
        assertEquals(false, restored)
        assertTrue(pass.await())
        assertTrue(category.isSyncEnabled(settings))
    }

    /** Data that is not synchronized waits for the pass too, and says so. */
    @Test fun aResetOfDataThatIsNotSynchronizedTellsThatItWaits() = against(1.minutes) {
        val pass = runningPass()
        val reset = async(Dispatchers.IO) { rig.backup.resetDatabase(RepoDatabase.dbFileName, null) }
        val answers = launch(Dispatchers.Default) {
            rig.dialogs.pending.filterNotNull().collect { rig.dialogs.respond(it.id, AppDialogResult.Ok) }
        }
        withTimeout(20.seconds) { while (rig.notices.infos.isEmpty()) delay(20) }
        assertEquals(listOf("syncWaitingForPass"), rig.notices.infos)
        assertFalse(reset.isCompleted)
        cloudGate!!.complete(Unit)
        reset.await()
        pass.await()
        answers.cancel()
    }

    /** The refusal ends with the restore, also with a failed one. */
    @Test fun passesRunAgainAfterTheRestore() = against(5.minutes) {
        signInMayEnd.complete(Unit)
        assertEquals(true, rig.cloudSync.signIn(background = true))
        makeBackup()
        fs.write(unzipped / "db" / BookmarkDatabase.dbFileName) { writeUtf8("not a database") }
        assertNotNull(runCatching { restore() }.exceptionOrNull(), "the restore must fail")
        assertTrue(category.isSyncEnabled(settings), "the data of before is back, and its synchronization")
        assertTrue(rig.cloudSync.synchronize(allowInteraction = false, includeDocuments = false))
        assertTrue(cloudUsed.isCompleted)
    }

    /** #4488: a backup made while a pass runs could hold only the cloud's data. */
    @Test fun aBackupWaitsForTheRunningPassAndTellsSo() = against(1.minutes) {
        val pass = runningPass()
        var passHadEnded: Boolean? = null
        val backup = async(Dispatchers.IO) { runCatching { rig.backup.makeDatabaseBackupFile() }.also { passHadEnded = cloudGate!!.isCompleted } }
        withTimeoutOrNull(5.seconds) { while (rig.notices.infos.isEmpty() && !backup.isCompleted) delay(20) }
        assertEquals(listOf("syncWaitingForPass"), rig.notices.infos)
        assertNull(passHadEnded, "the backup was made beside the pass")
        cloudGate!!.complete(Unit)
        backup.await()
        assertEquals(true, passHadEnded)
        pass.await()
    }

    /** The opening of the databases makes its own backup, and a pass may be what opens them: that one must not wait. */
    @Test fun theBackupBeforeAnUpdateDoesNotWaitForThePass() = against(1.minutes) {
        val pass = runningPass()
        val zip = withTimeoutOrNull(20.seconds) { async(Dispatchers.IO) { rig.backup.zipDatabaseFiles() }.await() }
        cloudGate!!.complete(Unit)
        pass.await()
        assertNotNull(zip)
        assertEquals(emptyList<String>(), rig.notices.infos.filter { it == "syncWaitingForPass" })
    }

    /**
     * #4388: [replace] closes the bookmarks database, and then waits for a queued settings write. A bookmark write that
     * waited for that close must not run there, on the closed database: it lands in the database that comes after.
     */
    private fun aHeldBackWriteIsKept(replace: suspend () -> Unit) = HeldSqliteQuery(Regex("INTO `?LongSetting", RegexOption.IGNORE_CASE)).use { heldSetting ->
        against(2.minutes) {
            makeBackup() // opens the databases
            val label = BookmarkEntities.Label(name = "written during the replace")
            val used = CompletableDeferred<Unit>()
            val endUse = CompletableDeferred<Unit>()
            val use = async(Dispatchers.IO) { DatabaseContainer.keepOpen { used.complete(Unit); endUse.await() } }
            used.await()
            heldSetting.arm()
            settings.setLong("queued", 1)
            assertTrue(heldSetting.awaitHeld(), "precondition: the settings writer is held")
            val outer = this
            val write = CompletableDeferred<Deferred<Result<Unit>>>()
            // The flush of the settings comes first in some of the replaces: let it go once the close waits for the use.
            val replacing = async(Dispatchers.IO) { runCatching { replace() } }
            while (!DatabaseContainer.closingForTest && !replacing.isCompleted) delay(5)
            write.complete(outer.async(Dispatchers.IO) {
                runCatching { DatabaseContainer.keepOpen { DatabaseContainer.instance.bookmarkDb.bookmarkDao().insert(label) } }.map { }
            })
            delay(200) // the write is at the closed gate
            endUse.complete(Unit)
            withTimeoutOrNull(2.seconds) { write.await().await() }
            heldSetting.release()
            replacing.await().getOrThrow()
            use.await()
            assertNull(write.await().await().exceptionOrNull(), "the write met a closed database")
            assertEquals(label.name, DatabaseContainer.instance.bookmarkDb.bookmarkDao().labelById(label.id)?.name, "the write is lost")
        }
    }

    @Test fun aWriteHeldBackByARestoreIsKept() = aHeldBackWriteIsKept { restore() }

    @Test fun aWriteHeldBackByAResetIsKept() = aHeldBackWriteIsKept {
        coroutineScope {
            val answers = launch(Dispatchers.Default) { rig.dialogs.pending.filterNotNull().collect { rig.dialogs.respond(it.id, AppDialogResult.Ok) } }
            rig.backup.resetDatabase(BookmarkDatabase.dbFileName, category)
            answers.cancel()
        }
    }
}
