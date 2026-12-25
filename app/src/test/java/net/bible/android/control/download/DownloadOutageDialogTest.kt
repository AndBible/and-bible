package net.bible.android.control.download

import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.bible.android.AppDialogControllerResetRule
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.activity.R
import net.bible.android.platform.AndroidUserNotifier
import net.bible.android.view.activity.base.CurrentActivityHolder
import net.bible.android.view.activity.discrete.CalculatorComposeActivity
import net.bible.service.download.DownloadManager
import net.bible.service.download.GenericFileDownloader
import net.bible.service.download.RepoFactory
import net.bible.service.download.Repository
import net.bible.service.download.testCopyFile
import net.bible.service.download.testDownloadHttp
import net.bible.sharedcore.http.DownloadPermanentException
import net.bible.sharedcore.http.DownloadTransportException
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.install.DownloadCancelledException
import org.crosswire.jsword.book.install.InstallException
import org.crosswire.jsword.book.install.InstallManager
import org.crosswire.jsword.book.install.Installer
import org.crosswire.jsword.book.install.sword.HttpsSwordInstaller
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import com.nhaarman.mockitokotlin2.any
import com.nhaarman.mockitokotlin2.doReturn
import com.nhaarman.mockitokotlin2.mock
import com.nhaarman.mockitokotlin2.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Issue #4379 through [DownloadControl] and Android's real notifier, which has a dialog of its own for every error:
 * one lost connection gives one dialog, and a download that waits can be cancelled.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class DownloadOutageDialogTest {
    @get:Rule val dialogReset = AppDialogControllerResetRule()

    private lateinit var activity: ActivityController<CalculatorComposeActivity>
    private val koin get() = GlobalContext.get()
    private val dialogs: AppDialogController get() = koin.get()
    private val started = CopyOnWriteArrayList<String>()

    @Before fun setUp() {
        activity = Robolectric.buildActivity(CalculatorComposeActivity::class.java).setup()
        CurrentActivityHolder.activate(activity.get())
    }

    @After fun tearDown() {
        CurrentActivityHolder.deactivate(activity.get())
        runCatching { activity.pause().stop().destroy() }
    }

    private fun control() = DownloadControl(AndroidUserNotifier(), koin.get<CoreStrings>(), koin.get<AppEnvironment>(), retryDelaysMs = listOf(1L, 1L))

    private fun books(count: Int) = (1..count).map { n ->
        mock<Book> {
            on { initials } doReturn "B$n"
            on { name } doReturn "Book <$n> & more"
            on { getProperty(DownloadManager.REPOSITORY_KEY) } doReturn REPOSITORY
        }
    }

    /** The app's own repositories, with an installer for "AndBible" that only runs [transfer]. */
    private suspend fun factory(transfer: suspend () -> Unit): RepoFactory {
        val installer = mock<Installer>()
        whenever(installer.install(any(), any())).thenAnswer {
            started.add(it.getArgument<Book>(0).initials)
            // Each transfer blocks one of the IO threads that the queue runs them on.
            runBlocking { transfer() }
        }
        return RepoFactory(manager(mapOf(REPOSITORY to installer)), koin.get())
    }

    private fun manager(installers: Map<String, Installer>): DownloadManager {
        val downloader = GenericFileDownloader(
            settings = koin.get(), notifier = koin.get(), strings = koin.get(), http = testDownloadHttp(), copyFile = testCopyFile,
        )
        val manager = DownloadManager(koin.get(), koin.get(), downloader, koin.get())
        DownloadManager::class.java.getDeclaredField("installManager").apply {
            isAccessible = true
            set(manager, InstallManager().apply { installers.forEach { (name, installer) -> addInstaller(name, installer) } })
        }
        return manager
    }

    private fun CoroutineScope.request(control: DownloadControl, factory: RepoFactory, books: List<Book>): List<Job> =
        books.map { launch(Dispatchers.Default) { control.downloadDocument(factory, it) } }

    private suspend fun until(condition: () -> Boolean) = withTimeout(20_000) { while (!condition()) delay(5) }

    private fun DownloadControl.waits(book: Book) = getDocumentStatus(book).waiting

    /** Answers every dialog that is queued and returns their texts. */
    private fun answerDialogs(): List<String> {
        shadowOf(Looper.getMainLooper()).idle()
        return generateSequence { dialogs.pending.value }.map {
            dialogs.respond(it.id, AppDialogResult.Ok)
            (it.request as AppDialogRequest.Message).message
        }.toList()
    }

    @Test fun severalDocumentsThatLoseTheConnectionGiveOneDialog() = runBlocking {
        val control = control()
        val books = books(5)
        val lost = CompletableDeferred<Unit>()
        val factory = factory {
            lost.await()
            throw InstallException("x", DownloadTransportException("no route"))
        }
        val jobs = request(control, factory, books)
        until { books.count { control.waits(it) } == 2 }
        lost.complete(Unit)
        withTimeout(60_000) { jobs.joinAll() }

        val text = RuntimeEnvironment.getApplication().getString(R.string.error_downloading_connection)
        assertEquals(listOf(text), answerDialogs())
        assertTrue(books.all { control.getDocumentStatus(it).documentInstallStatus == DocumentStatus.DocumentInstallStatus.ERROR_DOWNLOADING })

        withTimeout(60_000) { control.downloadDocument(factory, books.first()) }
        assertEquals("a new attempt is told again", listOf(text), answerDialogs())
    }

    /** Each request is later than the last dialog, so its failure is a new one; the open dialog tells it already. */
    @Test fun aNewFailureIsNotStackedBehindTheUnansweredDialog() = runBlocking {
        val control = control()
        val factory = factory { throw InstallException("x", DownloadTransportException("no route")) }
        for (book in books(4)) withTimeout(60_000) { control.downloadDocument(factory, book) }
        assertEquals(listOf(RuntimeEnvironment.getApplication().getString(R.string.error_downloading_connection)), answerDialogs())
    }

    @Test fun manyCertificateFailuresGiveOneDialog() = runBlocking {
        val control = control()
        val books = books(5)
        val jobs = request(control, factory {
            until { books.all { control.getDocumentStatus(it).documentInstallStatus != DocumentStatus.DocumentInstallStatus.NOT_INSTALLED } }
            throw InstallException("x", DownloadPermanentException(Exception("PKIX")))
        }, books)
        withTimeout(60_000) { jobs.joinAll() }
        assertEquals(listOf(RuntimeEnvironment.getApplication().getString(R.string.error_downloading)), answerDialogs())
        assertTrue(books.all { control.getDocumentStatus(it).documentInstallStatus == DocumentStatus.DocumentInstallStatus.ERROR_DOWNLOADING })
    }

    @Test fun repositoriesOnOneHostHaveTheSameServer() {
        val installers = listOf("One", "Two").associateWith {
            HttpsSwordInstaller().apply { setHost("example.org"); setPackageDirectory("/$it/zip"); setCatalogDirectory("/$it") }
        }
        val manager = manager(installers + ("No host" to HttpsSwordInstaller().apply { setHost("") }))
        assertEquals(listOf("example.org", "example.org", "Three", "No host"), listOf("One", "Two", "Three", "No host").map { Repository(it, { true }, manager).server })
    }

    @Test fun aWaitingDocumentCanBeCancelled() = runBlocking {
        val control = control()
        val books = books(4)
        val gate = CompletableDeferred<Unit>()
        val jobs = request(control, factory { gate.await(); throw DownloadCancelledException(null) }, books)
        until { books.count { control.waits(it) } == 1 }
        val waiting = books.single { control.waits(it) }
        for (running in books - waiting) assertNull("this installer has no job that could be cancelled", control.cancelActionFor(running.repoIdentity))

        val cancel = control.cancelActionFor(waiting.repoIdentity)
        assertNotNull(cancel)
        cancel!!()
        until { !control.waits(waiting) }
        assertNull(control.cancelActionFor(waiting.repoIdentity))
        gate.complete(Unit)
        withTimeout(20_000) { jobs.joinAll() }
        assertFalse(waiting.initials in started)
        assertEquals(emptyList<String>(), answerDialogs())
    }

    private companion object { const val REPOSITORY = "AndBible" }
}
