package net.bible.service.common

import androidx.room3.Room
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.bible.android.BibleApplication.Companion.application
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.database.GlobalTextDisplaySettings
import net.bible.android.database.WorkspaceDatabase
import net.bible.android.database.WorkspaceEntities
import net.bible.android.database.WorkspaceEntities.TextDisplaySettings
import net.bible.service.db.sqliteDriverFactory
import kotlinx.coroutines.flow.MutableSharedFlow
import net.bible.android.control.page.window.GateDispatcher
import net.bible.sharedcore.event.EventSource
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.OrderedLauncher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The global text display settings snapshot: synchronous reads and writes, ordered write-through to the DAO. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class GlobalTextDisplaySettingsStoreTest {
    private lateinit var db: WorkspaceDatabase
    private lateinit var launcher: OrderedLauncher
    private lateinit var store: GlobalTextDisplaySettingsStore
    private val gate = GateDispatcher()
    private val restored = EventSource<Unit>()
    private val synced = EventSource<Unit>()
    /** A NEW flow per call, like `invalidationTracker.createFlow` on whichever database is current. */
    private val flows = java.util.concurrent.CopyOnWriteArrayList<MutableSharedFlow<Unit>>()
    /** The observer creates its flow on its own coroutine after load(); wait for it to subscribe instead of racing it. */
    private suspend fun awaitInvalidations(): MutableSharedFlow<Unit> = withTimeout(10_000) {
        while (flows.isEmpty() || flows[0].subscriptionCount.value == 0) kotlinx.coroutines.delay(10)
        flows[0]
    }
    private val observerScope = AppCoroutineScope()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(application, WorkspaceDatabase::class.java).setDriver(sqliteDriverFactory()).build()
        launcher = OrderedLauncher(AppCoroutineScope(kotlinx.coroutines.SupervisorJob() + gate))
        store = GlobalTextDisplaySettingsStore(launcher, { db.globalTextDisplaySettingsDao() }, restored, synced, observerScope) { MutableSharedFlow<Unit>().also { flows.add(it) } }
    }

    @After fun tearDown() { gate.release(); observerScope.coroutineContext[kotlinx.coroutines.Job]!!.cancel(); db.close() }

    private fun settings(strongs: Int) = WorkspaceEntities.TextDisplaySettings(strongsMode = strongs)
    private fun stored() = runBlocking { db.globalTextDisplaySettingsDao().get()?.textDisplaySettings }

    @Test fun loadMakesCurrentEqualTheDatabaseRow() = runBlocking {
        db.globalTextDisplaySettingsDao().set(GlobalTextDisplaySettings(textDisplaySettings = settings(2)))
        store.load()
        assertEquals(settings(2), store.current)
    }

    @Test fun setIsVisibleImmediatelyAndPersistedAfterTheLauncherDrains() = runBlocking {
        store.load()
        store.set(settings(1))
        assertEquals(settings(1), store.current)
        withTimeout(10_000) { launcher.join(GlobalTextDisplaySettingsStore.KEY) }
        assertEquals(settings(1), stored())
    }

    @Test fun currentBeforeLoadIsTheDefault() {
        assertEquals(WorkspaceEntities.TextDisplaySettings(), store.current)
    }

    /** The first write is held until the second is queued, so an unordered launcher could end with `a`. */
    @Test fun lastOfTwoSetsWinsInTheDatabase() = runBlocking {
        store.load()
        gate.hold()
        store.set(settings(1))
        store.set(settings(2))
        gate.release()
        withTimeout(10_000) { launcher.join(GlobalTextDisplaySettingsStore.KEY) }
        assertEquals(settings(2), stored())
        assertEquals(settings(2), store.current)
    }

    private fun writeBehindTheStore(value: TextDisplaySettings) = runBlocking {
        db.globalTextDisplaySettingsDao().set(GlobalTextDisplaySettings(textDisplaySettings = value))
    }

    private suspend fun settle() = withTimeout(10_000) { launcher.join(GlobalTextDisplaySettingsStore.KEY) }

    @Test fun snapshotFollowsADatabaseRestore() = runBlocking {
        store.load()
        store.set(settings(1)); settle()
        writeBehindTheStore(settings(7))
        restored.emit(Unit)
        gate.release(); settle()
        assertEquals(settings(7), store.current)
    }

    @Test fun snapshotFollowsACloudSyncRefresh() = runBlocking {
        store.load()
        writeBehindTheStore(settings(8))
        synced.emit(Unit)
        settle()
        assertEquals(settings(8), store.current)
    }

    @Test fun snapshotFollowsTableInvalidations() = runBlocking {
        store.load()
        val invalidations = awaitInvalidations()
        writeBehindTheStore(settings(9))
        invalidations.emit(Unit)
        withTimeout(10_000) { while (store.current != settings(9)) kotlinx.coroutines.delay(10) }
        assertEquals(settings(9), store.current)
    }

    @Test fun afterARestoreTheFlowOfTheNewDatabaseIsFollowed() = runBlocking {
        store.load()
        withTimeout(10_000) { while (flows.isEmpty() || flows[0].subscriptionCount.value == 0) kotlinx.coroutines.delay(10) }
        restored.emit(Unit)
        settle()
        withTimeout(10_000) { while (flows.size < 2 || flows[1].subscriptionCount.value == 0) kotlinx.coroutines.delay(10) }
        writeBehindTheStore(settings(5))
        flows[1].emit(Unit)
        withTimeout(10_000) { while (store.current != settings(5)) kotlinx.coroutines.delay(10) }
        assertEquals(settings(5), store.current)
    }

    @Test fun aWriteQueuedBeforeARestoreDoesNotLandInTheRestoredDatabase() = runBlocking {
        store.load()
        gate.hold()
        store.set(settings(1))               // queued, not yet run
        writeBehindTheStore(settings(7))     // the restored database
        restored.emit(Unit)
        gate.release(); settle()
        assertEquals(settings(7), stored())
        assertEquals(settings(7), store.current)
    }

    @Test fun aReloadQueuedBeforeALocalSetDoesNotClobberIt() = runBlocking {
        store.load()
        gate.hold()
        synced.emit(Unit)                    // reload queued first
        store.set(settings(3))               // fresher local value
        gate.release(); settle()
        assertEquals(settings(3), store.current)
        assertEquals(settings(3), stored())
    }

    @Test fun loadWithNoRowKeepsTheDefault() = runBlocking {
        store.load()
        assertEquals(WorkspaceEntities.TextDisplaySettings(), store.current)
    }

    /** A partial update before load() must apply to the real row, not to the defaults. */
    @Test fun updateBeforeLoadKeepsTheOtherFieldsOfTheStoredRow() = runBlocking {
        writeBehindTheStore(TextDisplaySettings(strongsMode = 2, showXrefs = true))
        store.update { copy(showMyNotes = false) }
        store.load()
        settle()
        val expected = TextDisplaySettings(strongsMode = 2, showXrefs = true, showMyNotes = false)
        assertEquals(expected, store.current)
        assertEquals(expected, stored())
    }

    /** The write waited while a restore closed the databases, and runs before the restore is announced. */
    @Test fun aWriteHeldBackByARestoreDoesNotLandInTheRestoredDatabase() = runBlocking {
        store.load()
        gate.hold()
        store.set(settings(1))
        val old = db
        db = Room.inMemoryDatabaseBuilder(application, WorkspaceDatabase::class.java).setDriver(sqliteDriverFactory()).build()
        writeBehindTheStore(settings(7))     // the restored database
        gate.release(); settle()
        assertEquals(settings(7), stored())
        restored.emit(Unit)
        settle()
        assertEquals(settings(7), store.current)
        store.set(settings(3)); settle()
        assertEquals("a change after the restore is saved", settings(3), stored())
        old.close()
    }

    /**
     * #4476: the restore was announced while the databases did not open, and the recovery question opened them again
     * without another announcement. Later changes must be saved.
     */
    @Test fun changesAreSavedAfterTheDatabaseWasReopenedByTheRecoveryQuestion() = runBlocking {
        store.load()
        val old = db
        db = Room.inMemoryDatabaseBuilder(application, WorkspaceDatabase::class.java).setDriver(sqliteDriverFactory()).build()
        writeBehindTheStore(settings(7))
        store.load() // the start after the question
        settle()
        assertEquals(settings(7), store.current)
        store.set(settings(3)); settle()
        assertEquals(settings(3), stored())
        old.close()
    }
}
