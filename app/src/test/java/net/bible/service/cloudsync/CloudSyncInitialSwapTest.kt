package net.bible.service.cloudsync

import okio.Path.Companion.toOkioPath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import androidx.room3.useWriterConnection
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.coroutineContext
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.page.window.WindowRepository
import net.bible.service.common.CommonUtils
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.exec
import net.bible.test.DatabaseResetter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * F113 (batch 6 §1.2): CloudSync's initial-download swap is a database replace, like a backup restore. A
 * save between the close and the live repository's reload must not write the pre-download windows over
 * the downloaded file.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class CloudSyncInitialSwapTest {
    private lateinit var repo: WindowRepository
    private val dao get() = DatabaseContainer.instance.workspaceDb.workspaceDao()
    private val workspaces get() = DatabaseContainer.databaseAccessorsByCategory[SyncableDatabaseDefinition.WORKSPACES]!!

    @Before fun setUp() {
        // The suite is one JVM and DatabaseContainer is static: a prior class that never resets (e.g.
        // CloudSyncAskJoinPlanTest) leaves an instance open in a dead Robolectric data dir, whose
        // db handle works but whose file is not at this test's getDatabasePath. Start from no instance.
        DatabaseResetter.resetDatabase()
        CommonUtils.settings.setBoolean("first-time", false)
        repo = net.bible.test.testWindowRepository()
        CommonUtils.windowControl.windowRepository = repo
        repo.initializeAtEdge()
        repo.name = "A"
        repo.saveIntoDb(false)
        kotlinx.coroutines.runBlocking { repo.persistence.awaitPersisted() } // ordered write-through since L1a.8
    }

    @After fun tearDown() {
        DatabaseResetter.resetDatabase()
        repo.clear()
    }

    /** The "download": the current workspaces DB with the workspace renamed [name], checkpointed and copied out. */
    private fun downloadNamed(name: String): File {
        runBlocking { dao.updateWorkspace(dao.workspace(repo.id)!!.copy(name = name)) }
        runBlocking { workspaces.localDb.useWriterConnection { it.exec("PRAGMA wal_checkpoint(FULL)") } }
        val f = File.createTempFile("initial", ".sqlite3")
        workspaces.localDbFile.copyTo(f, overwrite = true)
        runBlocking { dao.updateWorkspace(dao.workspace(repo.id)!!.copy(name = "A")) }
        return f
    }

    @Test fun aSaveAfterTheSwapDoesNotOverwriteTheDownload() {
        val downloaded = downloadNamed("C")
        runBlocking { org.koin.java.KoinJavaComponent.get<CloudSync>(CloudSync::class.java).swapInInitialDb(workspaces, downloaded.toOkioPath()) { } }
        repo.name = "B" // pre-download in-memory state, not yet reloaded
        repo.saveIntoDb(false)
        kotlinx.coroutines.runBlocking { repo.persistence.awaitPersisted() } // ordered write-through since L1a.8
        assertEquals("C", runBlocking { dao.workspace(repo.id) }!!.name)
    }

    @Test fun saveWorksAgainAfterTheReload() {
        runBlocking { org.koin.java.KoinJavaComponent.get<CloudSync>(CloudSync::class.java).swapInInitialDb(workspaces, downloadNamed("C").toOkioPath()) { } }
        kotlinx.coroutines.runBlocking { repo.loadFromDb(repo.id) }
        repo.name = "D"
        repo.saveIntoDb(false)
        kotlinx.coroutines.runBlocking { repo.persistence.awaitPersisted() } // ordered write-through since L1a.8
        assertEquals("D", runBlocking { dao.workspace(repo.id) }!!.name)
    }

    /** Review Focus 2: one release when the last overlapping swap ends, not one per category. */
    @Test fun theRefreshIsPostedOnlyWhenTheLastSwapEnds() {
        val streamed = mutableListOf<Unit>()
        val streamSub = org.koin.java.KoinJavaComponent.get<CloudSync>(CloudSync::class.java).workspaceRefreshRequired.subscribe { streamed += it }
        try {
            runBlocking {
                DatabaseContainer.replacingDatabases { token ->
                    kotlinx.coroutines.withTimeout(2_000) {
                        org.koin.java.KoinJavaComponent.get<CloudSync>(CloudSync::class.java).swapInInitialDb(workspaces, downloadNamed("C").toOkioPath(), token) { }
                    }
                    assertEquals("still inside an outer replace (stream)", 0, streamed.size)
                }
            }
            assertEquals("the outer replace owns the release: the swap itself emitted nothing", 0, streamed.size)
        } finally { streamSub.cancel() }
    }

    @Test fun cancellationAfterCopyStillInitializesRestoredSyncState() = runBlocking {
        val downloaded = downloadNamed("C")
        var cancelledAfterCopy = false
        val restore = launch {
            val job = coroutineContext[Job]!!
            val accessor = SyncableDatabaseAccessor(
                localDb = workspaces.localDb,
                dbFactory = workspaces.dbFactory,
                _resetLocalDb = {
                    workspaces.resetLocalDb()
                    cancelledAfterCopy = true
                    job.cancel()
                    workspaces.localDb
                },
                localDbPath = workspaces.localDbPath,
                category = workspaces.category,
                deviceId = workspaces.deviceId,
            )
            org.koin.java.KoinJavaComponent.get<CloudSync>(CloudSync::class.java).swapInInitialDb(accessor, downloaded.toOkioPath()) {
                accessor.dao.setConfig("new-device", "initialized")
            }
        }
        try {
            restore.join()
            org.junit.Assert.assertTrue(restore.isCancelled)
            org.junit.Assert.assertTrue(cancelledAfterCopy)
            assertEquals("C", dao.workspace(repo.id)!!.name)
            assertEquals("initialized", workspaces.dao.getString("new-device"))
        } finally {
            downloaded.delete()
        }
    }

    /**
     * #4112 review: a damaged download (here: a valid database with a garbage table page) is refused before the local
     * database is closed or overwritten, so the local data stays and the app keeps working (no crash loop on the next
     * start, no silently emptied data).
     */
    @Test fun aDamagedDownloadIsRefusedAndTheLocalDatabaseIsKept() {
        val downloaded = downloadNamed("C")
        val bytes = downloaded.readBytes()
        val pageSize = 4096
        // Every page after the first (the schema stays readable, the tables do not).
        for (i in pageSize until bytes.size) bytes[i] = 0x5A
        downloaded.writeBytes(bytes)
        val localBefore = workspaces.localDbFile.readBytes().size

        val failure = runCatching {
            runBlocking { org.koin.java.KoinJavaComponent.get<CloudSync>(CloudSync::class.java).swapInInitialDb(workspaces, downloaded.toOkioPath()) { error("must not run") } }
        }.exceptionOrNull()

        org.junit.Assert.assertTrue("refused: $failure", failure is net.bible.service.db.DamagedDatabaseFileException)
        assertEquals("A", runBlocking { dao.workspace(repo.id) }!!.name)
        assertEquals(localBefore, workspaces.localDbFile.readBytes().size)
        repo.name = "E"
        repo.saveIntoDb(false)
        kotlinx.coroutines.runBlocking { repo.persistence.awaitPersisted() }
        assertEquals("saving was never frozen", "E", runBlocking { dao.workspace(repo.id) }!!.name)
        downloaded.delete()
    }

    /** #4421: the local file is replaced only by a whole copy; here the checked download is gone before it is copied. */
    @Test fun aDownloadThatCannotBeCopiedLeavesTheLocalData() {
        val downloaded = downloadNamed("C")
        DatabaseContainer.onWorkspaceDrainEntered = { downloaded.delete() }
        val failure = try {
            runCatching {
                runBlocking { org.koin.java.KoinJavaComponent.get<CloudSync>(CloudSync::class.java).swapInInitialDb(workspaces, downloaded.toOkioPath()) { error("must not run") } }
            }.exceptionOrNull()
        } finally { DatabaseContainer.onWorkspaceDrainEntered = null }
        org.junit.Assert.assertTrue("$failure", failure is okio.IOException)
        val name = runBlocking { DatabaseContainer.instance.workspaceDb.workspaceDao().workspace(repo.id) }?.name
        assertEquals("the local data must be kept", "A", name)
        assertEquals(emptyList<String>(), workspaces.localDbFile.parentFile!!.list()!!.filter { it.endsWith(".incoming") })
    }

    /** The post is what triggers `loadFromDb` and ends the save freeze: a lone swap must release exactly once. */
    @Test fun aLoneSwapPostsTheRefreshExactlyOnce() {
        val streamed = mutableListOf<Unit>()
        val streamSub = org.koin.java.KoinJavaComponent.get<CloudSync>(CloudSync::class.java).workspaceRefreshRequired.subscribe { streamed += it }
        try {
            runBlocking { org.koin.java.KoinJavaComponent.get<CloudSync>(CloudSync::class.java).swapInInitialDb(workspaces, downloadNamed("C").toOkioPath()) { } }
            assertEquals(1, streamed.size)
        } finally { streamSub.cancel() }
    }
}
