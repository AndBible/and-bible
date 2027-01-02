/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */
package net.bible.android.view.compose

import net.bible.service.cloudsync.localDbFile
import okio.Path.Companion.toOkioPath
import androidx.room3.useWriterConnection
import net.bible.service.db.exec

import android.os.Looper
import androidx.lifecycle.lifecycleScope
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.event.UserMessage
import net.bible.android.control.event.UserMessages
import net.bible.android.control.page.window.WindowSync
import net.bible.android.database.IdType
import net.bible.android.database.LogEntry
import net.bible.android.database.LogEntryTypes
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.android.view.activity.base.AppPosition
import net.bible.android.view.activity.base.CurrentActivityHolder
import net.bible.android.view.activity.nav.SystemBarSettingChanges
import net.bible.service.device.ScreenSettings
import net.bible.android.view.activity.page.ReadingAppBootstrap
import net.bible.service.cloudsync.SyncableDatabaseDefinition
import net.bible.service.cloudsync.CloudSync
import net.bible.service.common.CommonUtils
import net.bible.service.db.DatabaseContainer
import net.bible.sharedcore.event.Subscription
import net.bible.sharedcore.nav.NavRoutes
import net.bible.sharedcore.reading.ReadingHostPresence
import net.bible.sharedcore.reading.ReadingViewVisibility
import net.bible.test.DatabaseResetter
import net.bible.test.resetComposeUiDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Slice 8 final review, Important 1: **the `MainBibleActivity` event subscriptions the reading host
 * lost when F4 deleted classic.**
 *
 * Classic `MainBibleActivity.eventSubscriptions` (at `7ac0b64fa`) handled five events the nav host's
 * `subscribeReadingHost` did not: `MainBibleAfterRestore` (now `DatabaseContainer.databaseRestored`, notified by `BackupControl` and
 * `SyncSettingsServiceImpl` after a database restore), `AppToBackgroundEvent` (now `CurrentActivityHolder.appPositionChanges`: the cloud-sync
 * background/foreground pair, and the night-mode refresh `onRestart` owes a return from background),
 * `WorkspacesUpdatedViaSyncEvent` (now `DatabaseContainer.workspacesSynced`), and `WorkspaceRefreshRequired` (now `CloudSync.workspaceRefreshRequired`). (The cloud-sync write of
 * `globalLastSynchronized`, which `ReadingAppBootstrap.synchronize` reads, moved to `SyncService`; see `SyncFinishedTest`.) With the only reading
 * host not listening, a restored backup was overwritten by the live workspace's next save and cloud
 * sync never ran on background/foreground.
 *
 * Each event is posted at a composed reading host and its classic effect asserted. The workspace
 * reloads are anchored on the `UserMessages` toast `ReadingCommands.currentWorkspaceId`'s setter posts, the
 * one loud synchronous effect of a workspace switch (as `ReadingHostResumeReconciliationTest` does).
 *
 * The second half is the gate: a host that has NOT run the reading bootstrap (here one started on
 * a light non-reading route) owns no window repository, so every handler would reach `hostWindowRepository` and
 * throw — an exception `EventSource` catches and prints. Those tests assert both that nothing
 * observable happened and that no handler threw.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class ReadingHostSyncAndRestoreEventsTest {

    private val controllers = mutableListOf<ActivityController<NavHostComposeActivity>>()
    private var toasts = 0
    private var toastSubscription: Subscription? = null

    /**
     * `firstTime` is a file-level var Robolectric does not reset. While it is true, the first host's
     * `fixNightMode` schedules `recreate()` 250 ms (virtual) later; the settle loops advance that clock
     * faster than a real-thread workspace read can post its apply, so the recreate cancels the switch
     * under test. Whichever class ran first in a JVM paid it, which made this class pass or fail by run order.
     */
    @Before
    fun pinFirstTimeFalse() { net.bible.android.view.activity.base.firstTime = false }

    @After
    fun tearDown() = closeFixture()

    private fun closeFixture(afterClose: () -> Unit = {}) {
        toastSubscription?.cancel()
        controllers.forEach { runCatching { it.get().readingAppBootstrap.syncTriggers.stop() } }
        net.bible.test.closeReadingHostsBeforeReset(controllers, afterClose = afterClose, restoreBeforeReset = {
            try {
                SyncableDatabaseDefinition.BOOKMARKS.setSyncEnabled(CommonUtils.settings, false)
            } finally {
                CommonUtils.realSharedPreferences.edit().remove("night_mode_pref").remove("night_mode_pref3").commit()
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
            }
        })
    }

    @Test
    fun cleanupFailureStillRestoresSyncAndNightSettings() {
        net.bible.android.view.activity.base.firstTime = false
        val activity = nonReadingHost().get()
        val database = DatabaseContainer.instance
        val failure = IllegalArgumentException("after-close failed")
        SyncableDatabaseDefinition.BOOKMARKS.setSyncEnabled(CommonUtils.settings, true)
        CommonUtils.realSharedPreferences.edit().putString("night_mode_pref", "dark").putString("night_mode_pref3", "dark").commit()
        try {
            val thrown = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                closeFixture(afterClose = {
                    AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
                    throw failure
                })
            }
            org.junit.Assert.assertSame(failure, thrown)
            assertFalse(SyncableDatabaseDefinition.BOOKMARKS.isSyncEnabled(CommonUtils.settings), "cleanup failure must restore sync setting")
            assertFalse(CommonUtils.realSharedPreferences.contains("night_mode_pref"))
            assertFalse(CommonUtils.realSharedPreferences.contains("night_mode_pref3"))
            assertEquals(AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.getDefaultNightMode())
            org.junit.Assert.assertSame("failed cleanup must not reset DB", database, DatabaseContainer.instance)
        } finally {
            val owner = activity.lifecycleScope
            DatabaseResetter.runResetBlocking { owner.coroutineContext[Job]?.let { it.cancel(); it.join() } }
            SyncableDatabaseDefinition.BOOKMARKS.setSyncEnabled(CommonUtils.settings, false)
            CommonUtils.realSharedPreferences.edit().remove("night_mode_pref").remove("night_mode_pref3").commit()
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
        }
    }

    private fun host(route: String): ActivityController<NavHostComposeActivity> {
        resetComposeUiDispatcher()
        return Robolectric.buildActivity(
            NavHostComposeActivity::class.java,
            NavHostComposeActivity.intentFor(ApplicationProvider.getApplicationContext(), route),
        ).also { controllers += it }.apply { create().start().resume().visible() }
    }

    private fun readingHost() = host(NavRoutes.READING)

    /**
     * A host with no reading bootstrap, never navigated to reading. A light destination on purpose: the
     * real Download destination starts a repository refresh that never finishes without a network.
     */
    private fun nonReadingHost() = host(NavRoutes.AI_TOOL_INFO)

    private fun countToasts() {
        toasts = 0
        toastSubscription = UserMessages.messages.subscribe { if (it is UserMessage.Toast) toasts++ }
    }

    /**
     * Bounded, never `idle()`: with the Compose dispatcher reset the composed reading host keeps
     * scheduling frames, and an unbounded idle spins on them forever.
     */
    private fun idleMain() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        net.bible.test.settleWorkspaceSwitches() // a switch reads off the main thread
    }

    private var lastSynchronized: Long
        get() = CommonUtils.settings.getLong("globalLastSynchronized", 0L)
        set(value) = CommonUtils.settings.setLong("globalLastSynchronized", value)

    /** Whether the host's sync triggers (#4025) are in the foreground with their interval timer running. */
    private fun syncTimerRunning(a: NavHostComposeActivity): Boolean = a.readingAppBootstrap.syncTriggers.timerRunning

    private val lastForceSyncAllField = WindowSync::class.java.getDeclaredField("lastForceSyncAll").apply { isAccessible = true }

    /** Runs [notify] and returns what `EventSource` printed for a handler that threw. */
    private fun notifyCapturingErrors(notify: () -> Unit): String {
        val captured = ByteArrayOutputStream()
        val original = System.err
        System.setErr(PrintStream(captured, true))
        try {
            notify()
            idleMain()
        } finally {
            System.setErr(original)
        }
        return captured.toString()
    }

    private fun logEntry(table: String, id: IdType, type: LogEntryTypes = LogEntryTypes.UPSERT) =
        LogEntry(table, id, IdType.empty(), type, 0L, "other-device")

    // ——— DatabaseContainer.databaseRestored ———————————————————————————————————————————————————————————————————

    /**
     * #4421: a restore that failed and could not be undone leaves databases that do not open. The reload then goes to
     * the startup's recovery question instead of crashing the app behind the error message.
     */
    @Test
    fun aRestoreThatLeftNothingToOpenGoesToTheRecoveryQuestion() {
        val activity = readingHost().get()
        awaitReadingComposed(activity)
        while (shadowOf(activity).nextStartedActivity != null) Unit
        activity.intent = NavHostComposeActivity.intentFor(activity, net.bible.sharedcore.nav.NavRoutes.installZip())
            .setAction(android.content.Intent.ACTION_VIEW).setData(android.net.Uri.parse("content://files/module.zip"))
        withDatabasesThatDoNotOpen {
            DatabaseContainer.notifyDatabaseRestored()
            idleMain()
        }
        assertHandedOverToRecovery(activity)
    }

    /**
     * #4476: the reading view reads settings while it composes. A frame between the failed restore and the recovery
     * question then met the databases that do not open, and the exception ended the composition: the app crashed.
     */
    @Test
    fun aFrameDrawnWhileTheDatabasesDoNotOpenDoesNotCrashTheHost() {
        val activity = readingHost().get()
        awaitReadingComposed(activity)
        while (shadowOf(activity).nextStartedActivity != null) Unit
        // Asks for a new composition; its frame comes only when the main looper runs again.
        assertNotNull(activity.readingCommands.composeReadingViewHost).refreshHostedState(rebuildComposition = true)
        withDatabasesThatDoNotOpen {
            idleMain() // the frame, before the restore is announced
            DatabaseContainer.notifyDatabaseRestored()
            idleMain()
        }
        assertHandedOverToRecovery(activity)
    }

    /** Waits for the first composition, which runs only after the start settings came from another thread. */
    private fun awaitReadingComposed(activity: NavHostComposeActivity) {
        net.bible.test.awaitHostCondition("the reading host did not compose") { activity.startStageForTest == "nav controller published" }
        idleMain()
    }

    /**
     * Runs [block] with databases that do not open, as after a restore that could not be undone; no exception may escape.
     *
     * The failing factory is in place before the open container goes, and is replaced before the damage is forgotten: the
     * host still loads documents on other threads, and a read between the two steps would open real databases (the
     * workspace is then reloaded, and there is nothing to hand over) or bring the damage back.
     */
    private fun withDatabasesThatDoNotOpen(block: () -> Unit) {
        val corrupt = net.bible.service.db.CorruptDatabasesException(
            listOf(net.bible.service.db.CorruptDatabase("workspaces.sqlite3", "workspaces.sqlite3")),
        )
        val uncaught = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val main = Thread.currentThread()
        val realHandler = main.uncaughtExceptionHandler
        val realFactory = DatabaseContainer.containerFactory
        DatabaseContainer.containerFactory = { throw corrupt }
        val open = DatabaseContainer.detachInstanceForTest()
        try {
            main.setUncaughtExceptionHandler { _, e -> uncaught += e }
            block()
            assertEquals(null, DatabaseContainer.detachInstanceForTest(), "fixture: something opened the databases")
        } finally {
            DatabaseContainer.containerFactory = if (open != null) ({ open }) else realFactory
            DatabaseContainer.forgetCorruption()
            if (open != null) DatabaseContainer.instance // open again
            DatabaseContainer.containerFactory = realFactory
            main.uncaughtExceptionHandler = realHandler
        }
        assertEquals(emptyList(), uncaught.toList(), "an uncaught exception crashes the app")
    }

    private fun assertHandedOverToRecovery(activity: NavHostComposeActivity) {
        assertTrue(activity.isFinishing, "the reading host must hand over")
        val recovery = shadowOf(activity).nextStartedActivity
        net.bible.test.assertOpensStartup(activity, recovery)
        assertEquals(
            null, recovery.getStringExtra(NavHostComposeActivity.EXTRA_ROUTE),
            "what opened this host was handled long ago: the recovery must not repeat it",
        )
        assertEquals(null, recovery.data, "nor take the file for a link")
    }

    /**
     * Classic: `bookmarkControl.reset(); bibleViewFactory.clear(); windowSync.setResyncRequired();
     * currentWorkspaceId = IdType.empty()`. The last step is the one that matters: it reloads the
     * workspace from the RESTORED database instead of letting the live repository's next save
     * overwrite it.
     */
    @Test
    fun aRestoreReloadsTheWorkspaceFromTheRestoredDatabase() {
        val activity = readingHost().get()
        val windowSync = CommonUtils.windowControl.windowSync
        lastForceSyncAllField.setLong(windowSync, 0L)
        countToasts()

        DatabaseContainer.notifyDatabaseRestored()
        idleMain()

        assertTrue(toasts > 0, "databaseRestored must reload the workspace (its setter posts a toast)")
        assertNotEquals(0L, lastForceSyncAllField.getLong(windowSync), "…and flag every window for a forced resync")
        assertNotNull(activity.hostWindowRepository.activeWindow, "sanity: the reloaded workspace has an active window")
    }

    // ——— CloudSync.workspaceRefreshRequired / DatabaseContainer.workspacesSynced ———————————————————————————————

    @Test
    fun anInitialAiDatabaseSwapReloadsTheHostExactlyOnce() {
        readingHost()
        val target = DatabaseContainer.databaseAccessorsByCategory.getValue(SyncableDatabaseDefinition.AI_SETTINGS)
        val downloaded = java.io.File.createTempFile("ai-host-swap", ".sqlite3")
        kotlinx.coroutines.runBlocking {
            target.localDb.useWriterConnection { it.exec("PRAGMA wal_checkpoint(TRUNCATE)") }
            target.localDbFile.copyTo(downloaded, overwrite = true)
        }
        countToasts()
        kotlinx.coroutines.runBlocking {
            org.koin.java.KoinJavaComponent.get<CloudSync>(CloudSync::class.java).swapInInitialDb(target, downloaded.toOkioPath()) { }
        }
        idleMain()
        assertEquals(1, toasts, "one initial swap must reload once, not once per replacement event")
    }

    @Test
    fun aWorkspaceRefreshRequiredReloadsTheWorkspace() {
        readingHost()
        countToasts()
        org.koin.java.KoinJavaComponent.get<CloudSync>(CloudSync::class.java).notifyWorkspaceRefreshRequired()
        idleMain()
        assertTrue(toasts > 0, "workspaceRefreshRequired must reload the workspace")
    }

    /** Inserts a second workspace after the first one, switches [activity] to it and returns its id. */
    private fun switchToSecondWorkspace(activity: NavHostComposeActivity): IdType {
        val dao = DatabaseContainer.instance.workspaceDb.workspaceDao()
        val second = net.bible.android.database.WorkspaceEntities.Workspace("Second", orderNumber = 1)
        kotlinx.coroutines.runBlocking { dao.insertWorkspace(second) }
        activity.lifecycleScope.launch { activity.readingCommands.switchToWorkspace(second.id.toString()) }
        idleMain()
        assertEquals(second.id, activity.hostWindowRepository.id, "sanity: the host switched to the second workspace")
        assertNotEquals(kotlinx.coroutines.runBlocking { dao.allWorkspaces() }.first().id, second.id, "sanity: not the first")
        return second.id
    }

    /** #4115: a sync join's database swap keeps the user in the workspace they were in. */
    @Test
    fun aWorkspaceRefreshRequiredReopensTheCurrentWorkspace() {
        val activity = readingHost().get()
        val second = switchToSecondWorkspace(activity)
        org.koin.java.KoinJavaComponent.get<CloudSync>(CloudSync::class.java).notifyWorkspaceRefreshRequired()
        idleMain()
        assertEquals(second, activity.hostWindowRepository.id, "the swap must reopen the current workspace, not the first")
        assertEquals(second.toString(), CommonUtils.settings.getString("current_workspace_id"))
    }

    /** #4115: a restore whose database still holds the current workspace reopens it. */
    @Test
    fun aRestoreReopensTheCurrentWorkspace() {
        val activity = readingHost().get()
        val second = switchToSecondWorkspace(activity)
        DatabaseContainer.notifyDatabaseRestored()
        idleMain()
        assertEquals(second, activity.hostWindowRepository.id, "the restore must reopen the current workspace, not the first")
    }

    /** #4115 fallback: the replacing database lacks the current workspace, so the first one opens. */
    @Test
    fun aWorkspaceRefreshWithoutTheCurrentWorkspaceOpensTheFirst() {
        val activity = readingHost().get()
        val second = switchToSecondWorkspace(activity)
        val dao = DatabaseContainer.instance.workspaceDb.workspaceDao()
        kotlinx.coroutines.runBlocking { dao.deleteWorkspace(second) }
        val first = kotlinx.coroutines.runBlocking { dao.allWorkspaces() }.first().id
        org.koin.java.KoinJavaComponent.get<CloudSync>(CloudSync::class.java).notifyWorkspaceRefreshRequired()
        idleMain()
        assertEquals(first, activity.hostWindowRepository.id, "a missing current workspace falls back to the first one")
    }

    @Test
    fun aSyncUpsertOfTheCurrentWorkspaceReloadsIt() {
        val activity = readingHost().get()
        countToasts()
        DatabaseContainer.emitWorkspacesSyncedForTest(listOf(logEntry("Workspace", activity.hostWindowRepository.id)))
        idleMain()
        assertEquals(1, toasts, "a synced change to the current workspace must reload it")
    }

    @Test
    fun aSyncChangeToAWindowOfTheCurrentWorkspaceReloadsIt() {
        val activity = readingHost().get()
        countToasts()
        val windowId = activity.hostWindowRepository.windowList.first().id
        DatabaseContainer.emitWorkspacesSyncedForTest(listOf(logEntry("Window", windowId)))
        idleMain()
        assertEquals(1, toasts, "a synced change to one of the current workspace's windows must reload it")
    }

    @Test
    fun aSyncDeleteOfTheCurrentWorkspaceSwitchesToTheFirstOne() {
        val activity = readingHost().get()
        countToasts()
        DatabaseContainer.emitWorkspacesSyncedForTest(listOf(logEntry("Workspace", activity.hostWindowRepository.id, LogEntryTypes.DELETE)))
        idleMain()
        assertEquals(1, toasts, "deleting the current workspace elsewhere must switch this host to the first workspace")
    }

    @Test
    fun anUnrelatedSyncChangeReloadsNothing() {
        readingHost()
        countToasts()
        DatabaseContainer.emitWorkspacesSyncedForTest(listOf(logEntry("Workspace", IdType()), logEntry("Window", IdType())))
        idleMain()
        assertEquals(0, toasts, "a synced change to some other workspace must not reload this one")
    }

    // ——— CurrentActivityHolder.appPositionChanges ————————————————————————————————————————————————————————————————————

    @Test
    fun theReadingBootstrapStartsTheSyncTriggers() {
        val activity = readingHost().get()
        assertTrue(syncTimerRunning(activity), "the host that owns the reading workspace opens: sync now, then every interval")
    }

    @Test
    fun goingToBackgroundStopsThePeriodicSync() {
        val activity = readingHost().get()
        assertTrue(syncTimerRunning(activity), "sanity: the bootstrap started the timer")

        CurrentActivityHolder.notifyAppPosition(AppPosition.BACKGROUND)

        assertFalse(syncTimerRunning(activity), "going to background must stop the interval timer")
        assertFalse(activity.readingAppBootstrap.syncTriggers.isForeground)
    }

    @Test
    fun returningToForegroundStartsSync() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val manager = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val shadow = shadowOf(manager)
        val original = manager.activeNetworkInfo
        val state = org.koin.mp.KoinPlatform.getKoin().get<net.bible.android.view.activity.page.SyncNetworkState>()
        val originalAvailable = state.available
        try {
            // Offline: the passes skip themselves, so no real sign-in runs in this lifecycle test.
            shadow.setActiveNetworkInfo(null)
            val activity = readingHost().get()
            assertFalse(activity.readingAppBootstrap.networkAvailable)
            SyncableDatabaseDefinition.BOOKMARKS.setSyncEnabled(CommonUtils.settings, true)
            CurrentActivityHolder.notifyAppPosition(AppPosition.BACKGROUND)
            assertFalse(syncTimerRunning(activity), "sanity: no timer in the background")

            CurrentActivityHolder.notifyAppPosition(AppPosition.FOREGROUND)

            assertTrue(syncTimerRunning(activity), "returning to foreground must restart the cloud-sync triggers")
        } finally {
            shadow.setActiveNetworkInfo(original)
            state.available = originalAvailable
        }
    }

    /**
     * Classic `onRestart`: a return from a whole-app background re-applies the theme
     * (`refreshIfNightModeChange` -> `applyTheme`). The night-mode preference is flipped while the host is
     * stopped WITHOUT firing `ScreenSettings.nightModeChanges`, so only the restart's refresh can carry it into
     * `AppCompatDelegate`'s default mode. (A sentinel written straight into `setDefaultNightMode` cannot
     * serve: AppCompat recreates live Activities on that call, and `onCreate` applies the theme itself.)
     *
     * No "ordinary restart does nothing" twin: with a single Activity, stopping it IS the whole app going
     * to background (`CurrentActivityHolder` fires the real `appPositionChanges` BACKGROUND), so Robolectric cannot
     * stage a restart that is not one. The test is instead proven by mutation (see the commit message).
     */
    @Test
    fun aRestartAfterTheAppWasInBackgroundRefreshesTheNightMode() {
        val controller = restartFixture()
        CurrentActivityHolder.notifyAppPosition(AppPosition.BACKGROUND)
        controller.pause().stop()
        CommonUtils.realSharedPreferences.edit().putBoolean("night_mode_pref", true).commit()
        controller.restart().start().resume()
        idleMain()
        assertEquals(
            AppCompatDelegate.MODE_NIGHT_YES, AppCompatDelegate.getDefaultNightMode(),
            "a restart after the whole app was in background must re-apply the theme (refreshIfNightModeChange)",
        )
    }

    private fun restartFixture(): ActivityController<NavHostComposeActivity> {
        CommonUtils.realSharedPreferences.edit().putString("night_mode_pref3", "manual").putBoolean("night_mode_pref", false).commit()
        val controller = readingHost()
        assertEquals(AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.getDefaultNightMode(), "sanity: onCreate applied day mode")
        return controller
    }

    // ——— The gate: a host without a reading bootstrap ignores all of them ——————————————————————

    @Test
    fun aHostWithoutAReadingBootstrapIgnoresTheReadingEvents() {
        val activity = nonReadingHost().get()
        SyncableDatabaseDefinition.BOOKMARKS.setSyncEnabled(CommonUtils.settings, true)
        lastSynchronized = 0L
        val windowSync = CommonUtils.windowControl.windowSync
        lastForceSyncAllField.setLong(windowSync, 0L)
        countToasts()

        val errors = listOf<() -> Unit>(
            { DatabaseContainer.notifyDatabaseRestored() },
            { org.koin.java.KoinJavaComponent.get<CloudSync>(CloudSync::class.java).notifyWorkspaceRefreshRequired() },
            { DatabaseContainer.emitWorkspacesSyncedForTest(listOf(logEntry("Workspace", IdType()))) },
            { CurrentActivityHolder.notifyAppPosition(AppPosition.BACKGROUND) },
            { CurrentActivityHolder.notifyAppPosition(AppPosition.FOREGROUND) },
        ).joinToString("") { notifyCapturingErrors(it) }
        Thread.sleep(200) // let anything the sync triggers were handed run
        idleMain()

        assertFalse(
            errors.contains("Exception"),
            "a host that owns no window repository must not run the reading handlers at all; one threw:\n$errors",
        )
        assertEquals(0, toasts, "no workspace switch on a host without a reading bootstrap")
        assertEquals(0L, lastSynchronized, "no globalLastSynchronized write on a host without a reading bootstrap")
        assertEquals(0L, lastForceSyncAllField.getLong(windowSync), "no forced resync on a host without a reading bootstrap")
        assertFalse(syncTimerRunning(activity), "no cloud-sync timer on a host without a reading bootstrap")
    }

    /** Review Focus 1: onDestroy must cancel every host subscription. */
    @Test
    fun aDestroyedHostReactsToNothing() {
        val controller = readingHost()
        val activity = controller.get()
        idleMain()
        SyncableDatabaseDefinition.BOOKMARKS.setSyncEnabled(CommonUtils.settings, true)
        controller.pause().stop().destroy()
        controllers.remove(controller)
        lastSynchronized = 0L
        countToasts()

        val errors = listOf<() -> Unit>(
            { DatabaseContainer.notifyDatabaseRestored() },
            { org.koin.java.KoinJavaComponent.get<CloudSync>(CloudSync::class.java).notifyWorkspaceRefreshRequired() },
            { DatabaseContainer.emitWorkspacesSyncedForTest(listOf(logEntry("Workspace", IdType()))) },
            { CurrentActivityHolder.notifyAppPosition(AppPosition.BACKGROUND) },
            { CurrentActivityHolder.notifyAppPosition(AppPosition.FOREGROUND) },
            { ScreenSettings.notifyNightModeChanged() },
            { SystemBarSettingChanges.notifyChanged() },
        ).joinToString("") { notifyCapturingErrors(it) }
        Thread.sleep(200)
        idleMain()

        assertFalse(errors.contains("Exception"), "a destroyed host must not run its handlers:\n$errors")
        assertEquals(0, toasts)
        assertEquals(0L, lastSynchronized)
        assertFalse(syncTimerRunning(activity), "a destroyed host's timer is stopped and its handlers do not restart it")
    }
}
