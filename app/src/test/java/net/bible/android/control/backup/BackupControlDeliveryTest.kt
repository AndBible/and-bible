package net.bible.android.control.backup

import net.bible.sharedcore.platform.files.PickedSource
import net.bible.sharedcore.platform.files.SaveOrShare
import net.bible.sharedcore.platform.files.DeliveryResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.*
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.activity.R
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.koin.android.ext.koin.androidContext
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import okio.Source
import okio.Path.Companion.toPath

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class BackupControlDeliveryTest {
    private val dispatcher = StandardTestDispatcher()
    private val dialogs = AppDialogController()
    private lateinit var isolated: org.koin.core.KoinApplication
    private lateinit var backup: BackupControl

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        isolated = koinApplication {
            androidContext(RuntimeEnvironment.getApplication())
            modules(net.bible.android.control.buildCoreModule(), module { single { dialogs } })
        }
        backup = isolated.koin.get()
    }
    @After fun cleanup() {
        dialogs.cancelAll()
        isolated.close()
        Dispatchers.resetMain()
    }

    @Test fun sniffOpenFailureIsLoggedBeforeUnknownFallsBackToZipRestore() = kotlinx.coroutines.runBlocking {
        val failure = okio.IOException("provider unavailable")
        val stop = IllegalStateException("stop before zip restore")
        var opens = 0
        val logged = mutableListOf<Throwable?>()
        val originalSink = net.bible.sharedcore.log.Log.sinkOverride
        val host = object : BackupHost by Host(DeliveryResult.CANCELLED) {
            override suspend fun openInput(source: PickedSource): Source {
                opens++
                if (opens == 1) throw failure
                throw stop
            }
        }
        // Capture at the next dispatch, before the ZIP branch can log its separate open failure.
        val resultAtFallback = mutableListOf<Throwable?>()
        val observingHost = object : BackupHost by host {
            override suspend fun openInput(source: PickedSource): Source {
                if (opens == 1) resultAtFallback += logged
                return host.openInput(source)
            }
        }
        net.bible.sharedcore.log.Log.sinkOverride = { _, _, _, cause -> synchronized(logged) { logged += cause } }
        try {
            runCatching { backup.restoreAppDatabaseFromSourceWithUI(observingHost, PickedSource("test", null, null)) }
            assertEquals(2, opens)
            assertTrue(resultAtFallback.any { it === failure })
        } finally {
            net.bible.sharedcore.log.Log.sinkOverride = originalSink
        }
    }

    private class Host(val result: DeliveryResult) : BackupHost {
        val errors = mutableListOf<String>()
        val mimes = mutableListOf<Pair<String, String>>()
        override suspend fun deliver(file: String, fileName: String, mode: SaveOrShare, shareMimeType: String, saveMimeType: String, subject: String?, message: String?, chooserTitle: String): DeliveryResult {
            mimes += shareMimeType to saveMimeType
            return result
        }
        override suspend fun pickBackupFile(mime: String): PickedSource? = error("unused")
        override suspend fun openInput(source: PickedSource): Source = error("unused")
        override suspend fun restoreModules() = Unit
        override suspend fun showErrorReport(message: String, cause: Throwable?) { errors += message }
    }
    private suspend fun deliver(host: Host, mode: SaveOrShare = SaveOrShare.SAVE) = backup.saveOrShare(
        host = host, file = "backup.zip".toPath(), fileName = "backup.zip", chooserTitle = "Backup",
        successMsg = org.robolectric.RuntimeEnvironment.getApplication().getString(R.string.backup_success2), shareMimeType = "*/*", saveMimeType = "application/vnd.android.package-archive",
        chooseDestination = { mode },
    )

    @Test fun cancelledDeliveryIsSilent() = runTest(dispatcher) {
        val host = Host(DeliveryResult.CANCELLED)
        assertFalse(deliver(host))
        assertTrue(host.errors.isEmpty())
        assertNull(dialogs.pending.value)
    }
    @Test fun failedDeliveryReportsOnceWithoutSuccess() = runTest(dispatcher) {
        val host = Host(DeliveryResult.FAILED)
        assertFalse(deliver(host))
        assertEquals(listOf(RuntimeEnvironment.getApplication().getString(R.string.error_occurred)), host.errors)
        assertNull(dialogs.pending.value)
    }
    private val app get() = RuntimeEnvironment.getApplication()

    /** Answers the plain storage message and returns it. */
    private fun kotlinx.coroutines.test.TestScope.answerStorageMessage(): AppDialogRequest.Message {
        advanceUntilIdle()
        val pending = checkNotNull(dialogs.pending.value) { "no message" }
        dialogs.respond(pending.id, AppDialogResult.Ok)
        advanceUntilIdle()
        return pending.request as AppDialogRequest.Message
    }

    private fun assertStorageMessage(message: AppDialogRequest.Message, text: String = app.getString(R.string.storage_full_message)) {
        assertEquals(app.getString(R.string.storage_full_title), message.title)
        assertEquals(text, message.message)
        assertNull(message.neutralText)
        assertNull(message.dismissText)
    }

    @Test fun fullDiskDeliveryGivesThePlainMessageWithoutReport() = runTest(dispatcher) {
        val host = Host(DeliveryResult.DISK_FULL)
        val result = async { deliver(host) }
        assertStorageMessage(answerStorageMessage())
        assertFalse(result.await())
        assertTrue(host.errors.isEmpty())
    }

    @Test fun aFullDiskWhileOverwritingAlsoTellsThatTheFileMayBeIncomplete() = runTest(dispatcher) {
        val host = Host(DeliveryResult.DISK_FULL_INCOMPLETE)
        val result = async { deliver(host) }
        val text = app.getString(R.string.storage_full_message) + "\n\n" + app.getString(R.string.chosen_file_incomplete)
        assertStorageMessage(answerStorageMessage(), net.bible.sharedcore.ui.dialog.plainTextToHtml(text))
        assertFalse(result.await())
        assertTrue(host.errors.isEmpty())
    }

    @Test fun anotherFailureWhileOverwritingAlsoTellsThatTheFileMayBeIncomplete() = runTest(dispatcher) {
        val host = Host(DeliveryResult.FAILED_INCOMPLETE)
        assertFalse(deliver(host))
        val text = app.getString(R.string.error_occurred) + "\n\n" + app.getString(R.string.chosen_file_incomplete)
        assertEquals(listOf(text), host.errors)
        assertNull(dialogs.pending.value)
    }

    @Test fun aFullDiskDeepInTheCauseChainGivesThePlainMessage() = runTest(dispatcher) {
        val host = Host(DeliveryResult.CANCELLED)
        val cause = RuntimeException("outer", okio.IOException("middle", IllegalStateException("database or disk is full (code 13)")))
        val report = async { backup.reportFailure(host, "outer", cause) }
        assertStorageMessage(answerStorageMessage())
        report.await()
        assertTrue(host.errors.isEmpty())
    }

    @Test fun aFailedRestoreOfAFullDiskKeepsWhatItSaysAboutTheData() = runTest(dispatcher) {
        val host = Host(DeliveryResult.CANCELLED)
        val text = app.getString(R.string.restore_failed_unchanged) + "\n\n" + app.getString(R.string.storage_full_message)
        val failure = RestoreFailedException(text, okio.IOException("No space left on device"))
        val report = async { backup.reportFailure(host, text, failure) }
        assertStorageMessage(answerStorageMessage(), net.bible.sharedcore.ui.dialog.plainTextToHtml(text))
        report.await()
        assertTrue(host.errors.isEmpty())
    }

    @Test fun anotherFailureStillGivesTheReportDialog() = runTest(dispatcher) {
        val host = Host(DeliveryResult.CANCELLED)
        backup.reportFailure(host, "broken", okio.IOException("corrupt zip"))
        assertEquals(listOf("broken"), host.errors)
        assertNull(dialogs.pending.value)
    }

    @Test fun deliveredSaveShowsSuccessAndPreservesDistinctMimes() = runTest(dispatcher) {
        val host = Host(DeliveryResult.DELIVERED)
        val result = async { deliver(host) }
        advanceUntilIdle()
        val pending = dialogs.pending.value!!
        assertEquals(RuntimeEnvironment.getApplication().getString(R.string.backup_success2), (pending.request as AppDialogRequest.Message).message)
        dialogs.respond(pending.id, AppDialogResult.Ok)
        assertTrue(result.await())
        assertTrue(host.errors.isEmpty())
        assertEquals(listOf("*/*" to "application/vnd.android.package-archive"), host.mimes)
    }
}
