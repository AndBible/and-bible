/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 * AndBible is free software under the GNU General Public License, version 3 or later.
 */
package net.bible.sharedui.host.reading

import androidx.compose.ui.unit.IntSize
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.page.window.WindowRepository
import net.bible.android.control.page.window.WorkspaceChanges
import net.bible.android.control.page.window.setStudyPadCursor
import net.bible.android.database.IdType
import net.bible.android.database.LogEntry
import net.bible.android.database.LogEntryTypes
import net.bible.android.database.WorkspaceEntities
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.DatabaseHost
import net.bible.service.startup.ReadingAppInit
import net.bible.sharedcore.platform.desktop.DesktopPaths
import net.bible.sharedlogic.fixtures.StartupFixture
import net.bible.sharedlogic.platform.NightModeState
import net.bible.sharedui.assembly.HostStartup
import net.bible.sharedui.assembly.StartupPhase
import net.bible.sharedui.desktop.assembly.DesktopAppStartup
import net.bible.sharedui.desktop.assembly.DesktopReadingHostPlatform
import net.bible.sharedui.desktop.assembly.DesktopWindowHandle
import net.bible.sharedui.desktop.webengine.FakePane
import net.bible.sharedui.desktop.webengine.FakeWebEngine
import net.bible.sharedui.desktop.webengine.kcef.SwingMainDispatcher
import net.bible.sharedui.desktop.webview.DesktopReadingPaneEngine
import net.bible.sharedui.host.app.HostNavShell
import net.bible.sharedui.host.app.HostNavigator
import net.bible.sharedui.host.app.HostReadingReady
import net.bible.sharedui.host.app.installRestoreReload
import org.crosswire.common.util.PropertyMap
import org.crosswire.jsword.passage.VerseRangeFactory
import org.crosswire.jsword.versification.system.Versifications
import org.koin.core.Koin
import org.koin.mp.KoinPlatform
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #4285: on iOS/desktop the StudyPad cursor line never moved on screen. The cursor changed in `workspaceSettings`
 * (a click, adding an item at the cursor, a sync from another device), but the open page was never sent a new
 * `set_config`, which is the only way `StudyPadDocument.vue` learns the cursor. Drives the real desktop startup and the
 * real [HostReadingWindows] assembly; only the web engine is a fake that records the evaluated JS.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class StudyPadCursorReachesOpenPaneTest {
    private object WindowHandle : DesktopWindowHandle {
        override val sizeDp = IntSize(1200, 800)
        override val density = 1f
        override fun toFront() = Unit
    }

    private object Navigator : HostNavigator {
        override fun navigate(route: String) = Unit
        override fun popBackStack() = false
        override fun popBackStackTo(route: String, inclusive: Boolean) = false
    }

    private object Day : NightModeState {
        override val nightMode = false
    }

    private val main = SwingMainDispatcher
    private lateinit var root: Path
    private var previousHost: DatabaseHost? = null

    @BeforeTest fun setUp() {
        assertNull(KoinPlatform.getKoinOrNull(), "a Koin context leaked into this test")
        Dispatchers.setMain(main)
        previousHost = runCatching { DatabaseContainer.host }.getOrNull()
        // Relays of earlier tests in this JVM must not hear this test's edits (and vice versa).
        WorkspaceChanges.resetSubscribersForTest()
        DatabaseContainer.resetPhase8StreamsForTest()
        root = net.bible.sharedui.guardedTestRoot("studypad-cursor-pane")
    }

    @AfterTest fun tearDown() {
        try {
            runBlocking { withContext(Dispatchers.Main) { HostReadingWindows.resetForTest() } }
            kotlinx.coroutines.runBlocking { HostReadingReady.resetForTest() }
            ReadingAppInit.resetForTest()
            DesktopAppStartup.resetForTest()
            net.bible.sharedui.requireNoSqliteViolations()
        } finally {
            WorkspaceChanges.resetSubscribersForTest()
            DatabaseContainer.resetPhase8StreamsForTest()
            previousHost?.let { DatabaseContainer.installHost(it) }
            root.toFile().deleteRecursively()
            Dispatchers.resetMain()
        }
    }

    private class Fixture(
        val koin: Koin,
        val scope: CoroutineScope,
        val repository: WindowRepository,
        val windowId: String,
        val pane: FakePane,
    )

    /** Real desktop startup, a host with the active window's pane attached and its page ready; [block] runs with it. */
    private fun withOpenPane(block: suspend Fixture.() -> Unit) = runBlocking {
        val paths = DesktopPaths(
            { name -> when (name) {
                "XDG_DATA_HOME" -> root.resolve("data").toString()
                "XDG_CONFIG_HOME" -> root.resolve("config").toString()
                "XDG_CACHE_HOME" -> root.resolve("cache").toString()
                else -> null
            } }, "Linux", root.resolve("home"),
        )
        StartupFixture.files.forEach { (name, bytes) ->
            val target = paths.sword.resolve(name)
            Files.createDirectories(target.parent)
            Files.write(target, bytes)
        }
        assertEquals(StartupPhase.Ready, DesktopAppStartup.ensureStarted(paths, WindowHandle, "en", repositories = { PropertyMap() }, notifierSource = net.bible.sharedui.desktop.assembly.DesktopNotifierSource(net.bible.sharedcore.platform.desktop.dbus.DesktopDbus().supportedOs) { net.bible.sharedcore.platform.desktop.dbus.NoOpNativeNotifier }))
        HostReadingReady.ensure(HostStartup.stringTable)
        val koin = KoinPlatform.getKoin()
        val scope = HostReadingReady.scope
        val control = koin.get<WindowControl>()
        val fake = FakeWebEngine()
        val engine = DesktopReadingPaneEngine(fake, {}, koin = { koin })
        val host = withContext(main) { HostReadingHost(scope, HostNavShell(scope, Navigator), koin, DesktopReadingHostPlatform(WindowHandle), Day) }
        try {
            val id = withContext(main) {
                HostReadingWindows.bind(host, scope, koin, Day, engine)
                val id = control.activeWindow.id.toString()
                val session = HostReadingWindows.sessionFor(id)
                engine.attach(id, false, HostReadingWindows.bridgeFor(id), {}, { session.jsChannel.flush() })
                session.jsChannel.markClientReady()
                id
            }
            val pane = fake.live(id)
            // Let the initial document load finish: its config is built late and would carry any cursor set before it.
            val deadline = System.currentTimeMillis() + 15_000
            while (pane.evaluated.none { "setup_content" in it } && System.currentTimeMillis() < deadline) {
                withContext(main) { }
                Thread.sleep(20)
            }
            assertTrue(pane.evaluated.any { "setup_content" in it }, "fixture: the initial document must load")
            withContext(main) { }
            Fixture(koin, scope, control.windowRepository, id, pane).block()
        } finally {
            withContext(main) { host.dispose() }
        }
    }

    private fun cursorJs(labelId: IdType, orderNumber: Int) = "\"$labelId\":$orderNumber"

    /** Waits (letting Main run) until the pane was sent a `set_config` carrying the cursor [labelId] = [orderNumber]. */
    private suspend fun Fixture.awaitConfigWithCursor(labelId: IdType, orderNumber: Int): Boolean {
        fun reached() = pane.evaluated.toList().any { "set_config" in it && cursorJs(labelId, orderNumber) in it.replace(" ", "") }
        val deadline = System.currentTimeMillis() + 10_000
        while (!reached() && System.currentTimeMillis() < deadline) {
            withContext(main) { }
            Thread.sleep(20)
        }
        return reached()
    }

    @Test fun clickingTheCursorLineMovesItOnThePage() = withOpenPane {
        val label = IdType()
        pane.evaluated.clear()
        withContext(main) { HostReadingWindows.bridgeFor(windowId).setStudyPadCursor(label.toString(), 3) }
        assertTrue(awaitConfigWithCursor(label, 3), "the clicked cursor must reach the page: ${pane.evaluated.filter { "set_config" in it }}")
    }

    @Test fun addingAnItemAtTheEndKeepsTheCursorAtTheEnd() = withOpenPane {
        val label = BookmarkEntities.Label(name = "Study pad")
        DatabaseContainer.instance.bookmarkDb.bookmarkDao().insert(label)
        // The cursor sits at the end of the (empty) StudyPad.
        repository.workspaceSettings.setStudyPadCursor(label.id, 0)
        pane.evaluated.clear()
        val bookmark = BookmarkEntities.BibleBookmarkWithNotes(
            VerseRangeFactory.fromString(Versifications.instance().getVersification("KJV"), "Ps.33.7"), null, true, null,
        )
        koin.get<BookmarkControl>().addOrUpdateBookmark(bookmark, setOf(label.id))
        assertEquals(1, repository.workspaceSettings.studyPadCursors[label.id], "sanity: the cursor moved past the new item")
        assertTrue(awaitConfigWithCursor(label.id, 1), "the moved cursor must reach the page: ${pane.evaluated.filter { "set_config" in it }}")
    }

    /** Writes [cursors] into the current workspace's row, as a merged patch from another device does. */
    private suspend fun Fixture.writeSyncedCursors(cursors: Map<IdType, Int>) {
        val dao = DatabaseContainer.instance.workspaceDb.workspaceDao()
        val current = checkNotNull(dao.workspace(repository.id))
        val settings = (current.workspaceSettings ?: WorkspaceEntities.WorkspaceSettings.default).copy(studyPadCursors = cursors)
        dao.updateWorkspace(current.copy(workspaceSettings = settings))
    }

    private fun Fixture.workspaceSynced() = DatabaseContainer.emitWorkspacesSyncedForTest(
        listOf(LogEntry("Workspace", repository.id, IdType.empty(), LogEntryTypes.UPSERT, 0L, "other-device")),
    )

    @Test fun aCursorSyncedFromAnotherDeviceMovesOnThePage() = withOpenPane {
        val label = IdType()
        withContext(main) { repository.saveIntoDb(false) }
        repository.persistence.awaitPersisted()
        val subscription = installRestoreReload(koin, scope)
        try {
            writeSyncedCursors(mapOf(label to 5))
            // An unsaved local cursor of the same StudyPad: the reload must not save it over the synced row first.
            withContext(main) { repository.workspaceSettings.setStudyPadCursor(label, 1) }
            pane.evaluated.clear()
            workspaceSynced()
            assertTrue(awaitConfigWithCursor(label, 5), "the synced cursor must reach the page: ${pane.evaluated.filter { "set_config" in it }}")
            assertEquals(5, withContext(main) { repository.workspaceSettings.studyPadCursors[label] })
            repository.persistence.awaitPersisted()
            val stored = checkNotNull(DatabaseContainer.instance.workspaceDb.workspaceDao().workspace(repository.id))
            assertEquals(mapOf(label to 5), stored.workspaceSettings?.studyPadCursors, "the synced row must stay")
        } finally {
            subscription.cancel()
        }
    }

    @Test fun aLaterLocalSaveKeepsTheSyncedCursor() = withOpenPane {
        val synced = IdType()
        val local = IdType()
        withContext(main) { repository.saveIntoDb(false) }
        repository.persistence.awaitPersisted()
        val subscription = installRestoreReload(koin, scope)
        try {
            writeSyncedCursors(mapOf(synced to 5))
            workspaceSynced()
            assertTrue(awaitConfigWithCursor(synced, 5), "the synced cursor must reach the page")
            // A later local edit of another StudyPad's cursor saves the whole workspace row.
            withContext(main) {
                HostReadingWindows.bridgeFor(windowId).setStudyPadCursor(local.toString(), 2)
                repository.saveIntoDb(false)
            }
            repository.persistence.awaitPersisted()
            val stored = checkNotNull(DatabaseContainer.instance.workspaceDb.workspaceDao().workspace(repository.id))
            assertEquals(mapOf(synced to 5, local to 2), stored.workspaceSettings?.studyPadCursors)
        } finally {
            subscription.cancel()
        }
    }

    /** A quick switch holding the switch mutex when a sync for the OLD workspace arrives must not load the old one again. */
    @Test fun aSyncArrivingDuringAQuickSwitchDoesNotUndoTheSwitch() = withOpenPane {
        val oldId = repository.id
        val dao = DatabaseContainer.instance.workspaceDb.workspaceDao()
        val other = WorkspaceEntities.Workspace(name = "Other")
        dao.insertWorkspace(other)
        val settings = koin.get<net.bible.sharedcore.platform.AppSettings>()
        val control = koin.get<WindowControl>()
        val entries = listOf(LogEntry("Workspace", oldId, IdType.empty(), LogEntryTypes.UPSERT, 0L, "other-device"))
        hostWorkspaceSwitchMutex.lock()
        val sync = scope.launch(Dispatchers.Main) { applyHostWorkspacesSynced(control, settings, entries) }
        try {
            // The sync is now queued behind the switch; let it run up to the mutex.
            repeat(5) { withContext(main) { }; Thread.sleep(20) }
            withContext(main) { loadHostWorkspaceLocked(control, settings, other.id) }
        } finally {
            hostWorkspaceSwitchMutex.unlock()
        }
        sync.join()
        assertEquals(other.id, control.windowRepository.id, "the sync reloaded the old workspace over the user's switch")
        assertEquals(other.id.toString(), settings.getString("current_workspace_id", ""))
    }
}
