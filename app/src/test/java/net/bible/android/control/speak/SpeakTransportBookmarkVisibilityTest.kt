package net.bible.android.control.speak

import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.bible.service.device.speak.SpeakIntegrationTestBase
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.OrderedLauncher
import org.crosswire.jsword.passage.RangedPassage
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import net.bible.service.db.assertReleasesAdmissionWithoutTheCallersThread
import net.bible.service.db.assertWaitsForADatabaseReplacement
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class SpeakTransportBookmarkVisibilityTest : SpeakIntegrationTestBase() {
    private val transportScope = AppCoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private var transport: SpeakTransportServiceImpl? = null

    @After
    fun closeTransport() {
        transport?.close()
        transportScope.cancel()
        SpeakTransportServiceImpl.instance = null
        GlobalContext.get().get<AdvancedSpeakSettings>().reset()
    }

    /**
     * Waits for the transport's launched work. Must not block the Main thread in `runBlocking`: the work can hop to
     * `Dispatchers.Main` (speakFromBookmark), which is the Robolectric looper this thread owns. So pump the looper
     * between polls instead of joining.
     */
    private fun awaitTransport() {
        val deadline = System.nanoTime() + 5_000_000_000L
        val looper = shadowOf(Looper.getMainLooper())
        while (true) {
            looper.idle()
            if (transportScope.coroutineContext.job.children.none { it.isActive }) return
            check(System.nanoTime() < deadline) { "transport work did not finish within 5 s" }
            Thread.sleep(5)
        }
    }

    @Test
    fun bookmarkButtonUpdatesAfterChangingTextFollowsSpeechWithoutRestart() {
        val koin = GlobalContext.get()
        val advanced = koin.get<AdvancedSpeakSettings>()
        advanced.autoBookmark = true
        advanced.synchronize = true
        val transport = SpeakTransportServiceImpl(transportScope, fakePlatform, advanced, speakControl, bookmarkControl)
        this.transport = transport
        val launcher = koin.get<OrderedLauncher>()
        awaitTransport()
        assertFalse(transport.state.value.bookmarkButtonVisible)

        val verse = (book.getKey("Gen.1.1") as RangedPassage).getVerseAt(0)
        speakControl.speakBible(book, verse)
        runBlocking { launcher.join(SPEAK_KEY) }
        speakSettingsService.setSynchronize(false)
        assertFalse(speakSettingsService.advanced.value.synchronize)
        awaitTransport()
        assertFalse("Changing text following alone must not invent a speech bookmark", transport.state.value.bookmarkButtonVisible)
        // Pausing persists the first automatic speech bookmark after the setting was changed.
        transport.pause()
        runBlocking { launcher.join(SPEAK_KEY) }
        awaitTransport()

        val bookmark = runBlocking { bookmarkControl.speakBookmarkForVerse(verse) }
        assertNotNull("The speech bookmark must have been persisted", bookmark)
        assertTrue("The existing transport must show the newly saved bookmark", transport.state.value.bookmarkButtonVisible)

        runBlocking { bookmarkControl.deleteBookmark(bookmark!!) }
        awaitTransport()
        assertFalse("Removing the last speech bookmark must hide the button", transport.state.value.bookmarkButtonVisible)
    }

    /** A widget tap can be the first speech action of the process: the id must resolve without [speakBookmarks] having run. */
    @Test
    fun speakFromBookmarkResolvesAnIdTheCacheNeverSaw() {
        val koin = GlobalContext.get()
        val advanced = koin.get<AdvancedSpeakSettings>()
        advanced.autoBookmark = true
        val first = SpeakTransportServiceImpl(transportScope, fakePlatform, advanced, speakControl, bookmarkControl)
        val launcher = koin.get<OrderedLauncher>()
        awaitTransport()
        val verse = (book.getKey("Gen.1.1") as RangedPassage).getVerseAt(0)
        speakControl.speakBible(book, verse)
        runBlocking { launcher.join(SPEAK_KEY) }
        first.pause()
        runBlocking { launcher.join(SPEAK_KEY) }
        awaitTransport()
        val bookmark = runBlocking { bookmarkControl.speakBookmarkForVerse(verse) }
        assertNotNull(bookmark)
        speakControl.stop(true)
        runBlocking { launcher.join(SPEAK_KEY) }
        first.close()

        val fresh = SpeakTransportServiceImpl(transportScope, fakePlatform, advanced, speakControl, bookmarkControl)
        this.transport = fresh
        awaitTransport()
        assertFalse(speakControl.isSpeaking)
        fresh.speakFromBookmark(bookmark!!.id.toString())
        awaitTransport()
        runBlocking { launcher.join(SPEAK_KEY) }
        assertTrue("speakFromBookmark must read the bookmark from the database on a cache miss", speakControl.isSpeaking)
    }

    /** The bar's close "X" (#4199): one tap stops live speech AND hides the bar; a second Stop is not needed. */
    @Test
    fun dismissStopsPausedSpeechAndHidesTheBarInOnePress() {
        val koin = GlobalContext.get()
        val advanced = koin.get<AdvancedSpeakSettings>()
        val transport = SpeakTransportServiceImpl(transportScope, fakePlatform, advanced, speakControl, bookmarkControl)
        this.transport = transport
        val launcher = koin.get<OrderedLauncher>()
        awaitTransport()
        val verse = (book.getKey("Gen.1.1") as RangedPassage).getVerseAt(0)
        speakControl.speakBible(book, verse)
        runBlocking { launcher.join(SPEAK_KEY) }
        transport.pause()
        runBlocking { launcher.join(SPEAK_KEY) }
        awaitTransport()
        assertTrue("paused speech keeps the bar visible", transport.state.value.visible)
        assertFalse(speakControl.isStopped)

        transport.dismiss()
        runBlocking { launcher.join(SPEAK_KEY) }
        awaitTransport()

        assertTrue("dismiss must stop the speech", speakControl.isStopped)
        assertFalse("dismiss must hide the bar even though speech was live", transport.state.value.visible)
    }

    /**
     * #4388: speech plays, pauses (it saves its bookmark) and refreshes the bar inside a replace. The refreshes wait for
     * the replace, so the replace must not wait for them.
     */
    @Test
    fun aReplaceStartedDuringSpeechEnds() = aReplaceDuringSpeechEnds { change ->
        net.bible.service.db.DatabaseContainer.replacingDatabases {
            change()
            net.bible.service.db.DatabaseContainer.resetOwned(it)
        }
    }

    @Test
    fun aResetOfTheBookmarksStartedDuringSpeechEnds() = aReplaceDuringSpeechEnds { change ->
        net.bible.service.db.DatabaseContainer.onWorkspaceDrainEntered = { change() }
        val dialogs = GlobalContext.get().get<net.bible.sharedcore.ui.dialog.AppDialogController>()
        kotlinx.coroutines.coroutineScope {
            val answers = launch(Dispatchers.Default) {
                while (true) {
                    dialogs.pending.value?.let { dialogs.respond(it.id, net.bible.sharedcore.ui.dialog.AppDialogResult.Ok) }
                    kotlinx.coroutines.delay(10)
                }
            }
            GlobalContext.get().get<net.bible.android.control.backup.BackupControl>().resetDatabase(
                net.bible.android.database.BookmarkDatabase.dbFileName, net.bible.service.cloudsync.SyncableDatabaseDefinition.BOOKMARKS)
            answers.cancel()
        }
    }

    @Test
    fun aRestoreOfTheBookmarksStartedDuringSpeechEnds() = aReplaceDuringSpeechEnds { change ->
        net.bible.service.db.DatabaseContainer.onWorkspaceDrainEntered = { change() }
        val name = net.bible.android.database.BookmarkDatabase.dbFileName
        val folder = kotlin.io.path.createTempDirectory("restore-during-speech").toFile()
        java.io.File(net.bible.service.db.DatabaseContainer.host.databasePath(name)).copyTo(java.io.File(folder, "db/$name"))
        val all = object : net.bible.android.control.backup.BackupControl.RestorePrompts {
            override suspend fun restoreOrImport(category: net.bible.service.cloudsync.SyncableDatabaseDefinition, backupFile: okio.Path) = true
            override suspend fun confirmOverwrite(category: net.bible.service.cloudsync.SyncableDatabaseDefinition) = true
        }
        GlobalContext.get().get<net.bible.android.control.backup.BackupControl>().restoreSelectedFiles(listOf(name), okio.Path.Companion.run { folder.toOkioPath() }, all)
        folder.deleteRecursively()
    }

    @Test
    fun aCopyFromTheCloudStartedDuringSpeechEnds() = aReplaceDuringSpeechEnds { change ->
        net.bible.service.db.DatabaseContainer.onWorkspaceDrainEntered = { change() }
        val bookmarks = net.bible.service.db.DatabaseContainer.databaseAccessorsByCategory.getValue(net.bible.service.cloudsync.SyncableDatabaseDefinition.BOOKMARKS)
        val initial = java.io.File.createTempFile("initial", ".sqlite3")
        java.io.File(bookmarks.localDbPath).copyTo(initial, overwrite = true)
        GlobalContext.get().get<net.bible.service.cloudsync.CloudSync>().swapInInitialDb(bookmarks, okio.Path.Companion.run { initial.toOkioPath() }) {
            bookmarks.dao.setConfig("swapped", "during speech")
        }
    }

    /** [replaceDatabases] calls its argument inside the replace, before it closes anything; speech pauses there. */
    private fun aReplaceDuringSpeechEnds(replaceDatabases: suspend (change: () -> Unit) -> Unit) {
        val koin = GlobalContext.get()
        val advanced = koin.get<AdvancedSpeakSettings>()
        advanced.autoBookmark = true
        val transport = SpeakTransportServiceImpl(transportScope, fakePlatform, advanced, speakControl, bookmarkControl)
        this.transport = transport
        val launcher = koin.get<OrderedLauncher>()
        awaitTransport()
        speakControl.speakBible(book, (book.getKey("Gen.1.1") as RangedPassage).getVerseAt(0))
        runBlocking { launcher.join(SPEAK_KEY) }
        assertTrue(speakControl.isSpeaking)
        val inside = java.util.concurrent.CountDownLatch(1)
        val change = java.util.concurrent.CountDownLatch(1)
        var failure: Throwable? = null
        val replace = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            try { replaceDatabases { inside.countDown(); change.await() } }
            catch (e: Throwable) { failure = e }
        }
        val looper = shadowOf(Looper.getMainLooper())
        fun pumpUntil(what: String, done: () -> Boolean) {
            val deadline = System.nanoTime() + 20_000_000_000L
            while (!done()) { looper.idle(); check(System.nanoTime() < deadline) { "deadlock: $what" }; Thread.sleep(5) }
        }
        pumpUntil("the replace did not start") { inside.count == 0L }
        speakSettingsService.setSynchronize(false) // a visibility refresh, which waits for the replace
        transport.pause() // saves the speech bookmark
        looper.idle()
        change.countDown()
        pumpUntil("the replace did not end") { replace.isCompleted }
        pumpUntil("the bar's refresh did not end") { transportScope.coroutineContext.job.children.none { it.isActive } }
        runBlocking { launcher.join(SPEAK_KEY) }
        net.bible.service.db.DatabaseContainer.onWorkspaceDrainEntered = null
        failure?.let { throw AssertionError("the replace failed", it) }
    }

    /** As for the widgets: closing a database under the read, which runs on the app scope, crashes the process. */
    @Test
    fun theBookmarksAreNotReadWhileTheDatabasesAreReplaced() {
        val transport = SpeakTransportServiceImpl(transportScope, fakePlatform, GlobalContext.get().get<AdvancedSpeakSettings>(), speakControl, bookmarkControl)
        this.transport = transport
        awaitTransport()
        assertWaitsForADatabaseReplacement { transport.speakBookmarks() }
    }

    /** The Speak bar's bookmark button reads on Main. */
    @Test
    fun theBookmarkReadNeverHoldsTheDatabasesForABlockedCaller() {
        val transport = SpeakTransportServiceImpl(transportScope, fakePlatform, GlobalContext.get().get<AdvancedSpeakSettings>(), speakControl, bookmarkControl)
        this.transport = transport
        awaitTransport()
        assertReleasesAdmissionWithoutTheCallersThread { transport.speakBookmarks() }
    }

    @Test
    fun dismissOnAnAlreadyStoppedBarJustHidesIt() {
        val koin = GlobalContext.get()
        val transport = SpeakTransportServiceImpl(transportScope, fakePlatform, koin.get<AdvancedSpeakSettings>(), speakControl, bookmarkControl)
        this.transport = transport
        awaitTransport()
        transport.setTransportVisible(true)
        assertTrue(speakControl.isStopped)

        transport.dismiss()

        assertFalse(transport.state.value.visible)
    }
}
