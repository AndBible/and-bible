package net.bible.service.common

import androidx.room3.Room
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.bible.android.BibleApplication.Companion.application
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.database.progress.GlobalReadingProgressSettings
import net.bible.android.database.progress.GlobalReadingProgressSettingsDao
import net.bible.android.database.progress.ProgressDatabase
import net.bible.service.db.sqliteDriverFactory
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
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

/** The reading progress settings snapshot: synchronous reads and writes, ordered write-through to the DAO. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class ReadingProgressSettingsStoreTest {
    private lateinit var db: ProgressDatabase
    private lateinit var launcher: OrderedLauncher
    private lateinit var store: ReadingProgressSettingsStore
    private val gate = GateDispatcher()
    private val restored = EventSource<Unit>()
    private val synced = EventSource<Unit>()
    /** A NEW flow per call, like `invalidationTracker.createFlow` on whichever database is current. */
    private val flows = java.util.concurrent.CopyOnWriteArrayList<MutableSharedFlow<Unit>>()
    /** The store creates its flow when the observer coroutine starts, which can lag a loaded machine; wait for it. */
    private val invalidations get() = runBlocking { withTimeout(10_000) { while (flows.isEmpty()) kotlinx.coroutines.delay(10) }; flows.first() }
    private val observerScope = AppCoroutineScope()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(application, ProgressDatabase::class.java).setDriver(sqliteDriverFactory()).build()
        launcher = OrderedLauncher(AppCoroutineScope(kotlinx.coroutines.SupervisorJob() + gate))
        store = ReadingProgressSettingsStore(launcher, { db.globalReadingProgressSettingsDao() }, restored, synced, observerScope) { MutableSharedFlow<Unit>().also { flows.add(it) } }
    }

    @After fun tearDown() { gate.release(); observerScope.coroutineContext[kotlinx.coroutines.Job]!!.cancel(); db.close() }

    private fun settings(cycle: Int) = GlobalReadingProgressSettings(activeCycle = cycle)
    private fun stored() = runBlocking { db.globalReadingProgressSettingsDao().get() }

    @Test fun loadMakesCurrentEqualTheDatabaseRow() = runBlocking {
        db.globalReadingProgressSettingsDao().set(settings(2))
        store.load()
        assertEquals(settings(2), store.current)
    }

    @Test fun setIsVisibleImmediatelyAndPersistedAfterTheLauncherDrains() = runBlocking {
        store.load()
        store.set(settings(1))
        assertEquals(settings(1), store.current)
        withTimeout(10_000) { launcher.join(ReadingProgressSettingsStore.KEY) }
        assertEquals(settings(1), stored())
    }

    @Test fun currentBeforeLoadIsTheDefault() {
        assertEquals(GlobalReadingProgressSettings(), store.current)
    }

    /** The first write is held until the second is queued, so an unordered launcher could end with `a`. */
    @Test fun lastOfTwoSetsWinsInTheDatabase() = runBlocking {
        store.load()
        gate.hold()
        store.set(settings(1))
        store.set(settings(2))
        gate.release()
        withTimeout(10_000) { launcher.join(ReadingProgressSettingsStore.KEY) }
        assertEquals(settings(2), stored())
        assertEquals(settings(2), store.current)
    }

    private fun writeBehindTheStore(value: GlobalReadingProgressSettings) = runBlocking {
        db.globalReadingProgressSettingsDao().set(value)
    }

    private suspend fun settle() = withTimeout(10_000) { launcher.join(ReadingProgressSettingsStore.KEY) }

    @Test fun snapshotFollowsADatabaseRestore() = runBlocking {
        store.load()
        store.set(settings(1)); settle()
        writeBehindTheStore(settings(7))
        gate.hold()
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
        withTimeout(10_000) { invalidations.subscriptionCount.first { it > 0 } }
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
        assertEquals(GlobalReadingProgressSettings(), store.current)
    }

    @Test fun updatesComposeOnTheSnapshotAndPersistInOrder() = runBlocking {
        store.load()
        gate.hold()
        store.update { copy(activeCycle = 4) }
        store.update { copy(memorizeTypeFullWords = true) }
        assertEquals(GlobalReadingProgressSettings(activeCycle = 4, memorizeTypeFullWords = true), store.current)
        gate.release(); settle()
        assertEquals(GlobalReadingProgressSettings(activeCycle = 4, memorizeTypeFullWords = true), stored())
    }

    /** A one-field setter before load() must apply to the real row, not to the defaults. */
    @Test fun updateBeforeLoadKeepsTheOtherFieldsOfTheStoredRow() = runBlocking {
        db.globalReadingProgressSettingsDao().set(GlobalReadingProgressSettings(activeCycle = 6, memorizeWordVisibility = "dim"))
        store.update { copy(memorizeTypeFullWords = true) }
        store.load()
        settle()
        val expected = GlobalReadingProgressSettings(activeCycle = 6, memorizeWordVisibility = "dim", memorizeTypeFullWords = true)
        assertEquals(expected, store.current)
        assertEquals(expected, stored())
    }

    @Test fun updatesBeforeLoadComposeInOrderOnTheStoredRow() = runBlocking {
        db.globalReadingProgressSettingsDao().set(GlobalReadingProgressSettings(activeCycle = 6))
        store.update { copy(activeCycle = 7) }
        store.update { copy(activeCycle = activeCycle + 1, memorizeIncludeReference = false) }
        store.load()
        settle()
        val expected = GlobalReadingProgressSettings(activeCycle = 8, memorizeIncludeReference = false)
        assertEquals(expected, store.current)
        assertEquals(expected, stored())
    }

    /** #4356: a view that echoes synced settings must not write: the row's trigger would log it as this device's edit. */
    @Test fun anUpdateThatChangesNothingWritesNothing() = runBlocking {
        val writes = java.util.concurrent.CopyOnWriteArrayList<GlobalReadingProgressSettings>()
        val counting = countingStore(writes)
        db.globalReadingProgressSettingsDao().set(settings(2))
        counting.load()
        counting.update { copy(activeCycle = 2) }
        counting.set(settings(2))
        settle()
        assertEquals(emptyList<GlobalReadingProgressSettings>(), writes.toList())
        counting.update { copy(memorizeTypeFullWords = true) }
        counting.update { copy(memorizeTypeFullWords = true) }
        settle()
        assertEquals(listOf(GlobalReadingProgressSettings(activeCycle = 2, memorizeTypeFullWords = true)), writes.toList())
    }

    /** The snapshot can lag behind a sync: an echo of it must leave the newer row alone. */
    @Test fun anEchoOfAnOldSnapshotDoesNotRevertTheSyncedRow() = runBlocking {
        db.globalReadingProgressSettingsDao().set(settings(2))
        store.load()
        writeBehindTheStore(settings(3))     // synced, not yet reloaded
        store.set(settings(2))
        settle()
        assertEquals(settings(3), stored())
    }

    @Test fun anUpdateBeforeLoadThatMatchesTheStoredRowWritesNothing() = runBlocking {
        val writes = java.util.concurrent.CopyOnWriteArrayList<GlobalReadingProgressSettings>()
        val counting = countingStore(writes)
        db.globalReadingProgressSettingsDao().set(settings(2))
        counting.update { copy(activeCycle = 2) }
        counting.load()
        settle()
        assertEquals(emptyList<GlobalReadingProgressSettings>(), writes.toList())
        assertEquals(settings(2), counting.current)
    }

    /** Changing a value and changing it back while the first write is pending must end with the last value. */
    @Test fun changingBackWhileAWriteIsPendingIsWritten() = runBlocking {
        store.load()
        store.set(settings(1)); settle()
        gate.hold()
        store.set(settings(2))
        store.set(settings(1))
        gate.release(); settle()
        assertEquals(settings(1), stored())
    }

    /** #4359: sync stored a newer cycle that is not reloaded yet; an option changed now must not bring the old one back. */
    @Test fun anOptionChangeKeepsTheCycleStoredBehindTheSnapshot() = runBlocking {
        db.globalReadingProgressSettingsDao().set(settings(2))
        store.load()
        writeBehindTheStore(settings(3))     // synced, not yet reloaded
        store.update { copy(memorizeTypeFullWords = true) }
        settle()
        val expected = GlobalReadingProgressSettings(activeCycle = 3, memorizeTypeFullWords = true)
        assertEquals(expected, stored())
        assertEquals(expected, store.current)
    }

    /** #4359: the cycle the user moved to wins, because they chose it; the options that sync stored stay. */
    @Test fun aCycleMoveKeepsTheOptionsStoredBehindTheSnapshot() = runBlocking {
        db.globalReadingProgressSettingsDao().set(settings(2))
        store.load()
        writeBehindTheStore(GlobalReadingProgressSettings(activeCycle = 3, memorizeWordVisibility = "hidden"))
        store.update { copy(activeCycle = 1) }
        settle()
        val expected = GlobalReadingProgressSettings(activeCycle = 1, memorizeWordVisibility = "hidden")
        assertEquals(expected, stored())
        assertEquals(expected, store.current)
    }

    /** #4359: a sync that lands after [ReadingProgressSettingsStore.load] read the row, before the held edit is written. */
    @Test fun anUpdateBeforeLoadKeepsARowStoredWhileItsWriteWaits() = runBlocking {
        db.globalReadingProgressSettingsDao().set(settings(2))
        store.update { copy(memorizeTypeFullWords = true) }
        gate.hold()
        store.load()
        writeBehindTheStore(settings(3))
        gate.release(); settle()
        val expected = GlobalReadingProgressSettings(activeCycle = 3, memorizeTypeFullWords = true)
        assertEquals(expected, stored())
        assertEquals(expected, store.current)
    }

    /** The sync listener reads the snapshot right after its reload: it must see the synced cycle and the pending edit. */
    @Test fun aReloadDuringAPendingWriteShowsTheStoredRowWithTheEdit() = runBlocking {
        val writeMayRun = CompletableDeferred<Unit>()
        val real = db.globalReadingProgressSettingsDao()
        val slow = ReadingProgressSettingsStore(launcher, {
            object : GlobalReadingProgressSettingsDao {
                override suspend fun get() = real.get()
                override suspend fun set(settings: GlobalReadingProgressSettings) { writeMayRun.await(); real.set(settings) }
            }
        })
        real.set(settings(2))
        slow.load()
        writeBehindTheStore(settings(3))
        gate.hold()
        val reload = launch(start = CoroutineStart.UNDISPATCHED) { slow.reloadAndAwait() }
        slow.update { copy(memorizeTypeFullWords = true) }
        gate.release()
        withTimeout(10_000) { reload.join() }
        val expected = GlobalReadingProgressSettings(activeCycle = 3, memorizeTypeFullWords = true)
        assertEquals(expected, slow.current)
        writeMayRun.complete(Unit); settle()
        assertEquals(expected, stored())
        assertEquals(expected, slow.current)
    }

    @Test fun theFirstChangeCreatesTheRow() = runBlocking {
        store.load()
        store.update { copy(activeCycle = activeCycle) }
        settle()
        assertEquals(null, stored())
        store.update { copy(activeCycle = 2) }
        settle()
        assertEquals(settings(2), stored())
        assertEquals(settings(2), store.current)
    }

    @Test fun anUpdateOnAStoreThatIsNotLoadedWritesNothing() = runBlocking {
        db.globalReadingProgressSettingsDao().set(settings(4))
        store.update { copy(memorizeTypeFullWords = true) }
        settle()
        assertEquals(settings(4), stored())
    }

    /** The snapshot must not keep a change that the row does not have: making it again would then write nothing. */
    @Test fun aFailedWriteShowsTheStoredRowAndCanBeRepeated() = runBlocking {
        val real = db.globalReadingProgressSettingsDao()
        var fail = true
        val failing = ReadingProgressSettingsStore(launcher, {
            object : GlobalReadingProgressSettingsDao {
                override suspend fun get() = real.get()
                override suspend fun set(settings: GlobalReadingProgressSettings) {
                    if (fail) throw IllegalStateException("database is locked")
                    real.set(settings)
                }
            }
        })
        real.set(settings(2))
        failing.load()
        failing.update { copy(activeCycle = 1) }
        settle(); settle()                   // the write, then the reload it queued
        assertEquals(settings(2), failing.current)
        fail = false
        failing.update { copy(activeCycle = 1) }
        settle()
        assertEquals(settings(1), stored())
        assertEquals(settings(1), failing.current)
    }

    private fun countingStore(writes: MutableList<GlobalReadingProgressSettings>): ReadingProgressSettingsStore {
        val real = db.globalReadingProgressSettingsDao()
        val dao = object : GlobalReadingProgressSettingsDao {
            override suspend fun get() = real.get()
            override suspend fun set(settings: GlobalReadingProgressSettings) { writes += settings; real.set(settings) }
        }
        return ReadingProgressSettingsStore(launcher, { dao })
    }
}
