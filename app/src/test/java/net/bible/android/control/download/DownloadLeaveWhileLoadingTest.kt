package net.bible.android.control.download

import androidx.navigation.NavHostController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.database.CustomRepository
import net.bible.service.db.DatabaseContainer
import net.bible.service.download.RepoServerFixture
import net.bible.service.download.StallingTransport
import net.bible.sharedcore.http.DownloadHttp
import net.bible.sharedcore.navigation.DocTypeFilter
import net.bible.sharedcore.navigation.DocumentSelectionController
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedui.app.HostShell
import net.bible.sharedui.app.download.DownloadHost
import net.bible.sharedui.download.nav.CloudDocumentsDeps
import net.bible.sharedui.download.nav.DownloadNavDeps
import net.bible.sharedui.nav.NavResultChannel
import org.crosswire.common.util.HttpTransport
import org.crosswire.common.util.WebResource
import java.net.URI
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import com.nhaarman.mockitokotlin2.doReturn
import com.nhaarman.mockitokotlin2.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** #4387: the Download documents page left while its list loads, through the production [DownloadHost]. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class DownloadLeaveWhileLoadingTest {
    private val koin get() = GlobalContext.get()
    private val settings: AppSettings get() = koin.get()
    private lateinit var fixture: RepoServerFixture
    private lateinit var transport: StallingTransport
    private var fakeBooksFailure: Throwable? = null

    @Before fun setUp() = runBlocking {
        fixture = RepoServerFixture.create()
        val repositories = WebResource.transport!!
        // Only the fixture repository exists: nothing here may reach the network.
        val offline = object : HttpTransport {
            override suspend fun head(uri: URI, timeoutMs: Int) =
                if (uri.path.startsWith("/cat/")) repositories.head(uri, timeoutMs) else throw okio.IOException("offline")
            override suspend fun get(uri: URI, timeoutMs: Int) =
                if (uri.path.startsWith("/cat/")) repositories.get(uri, timeoutMs) else throw okio.IOException("offline")
        }
        transport = StallingTransport(offline) { it.path == "/cat/mods.d.tar.gz" }
        WebResource.transport = transport
        settings.setLong(REPO_REFRESH_DATE, 0)
    }

    @After fun tearDown() = runBlocking { fixture.close() }

    private fun deps(): DownloadNavDeps {
        val shell = mock<HostShell> { on { hostScope } doReturn CoroutineScope(Job()) }
        return DownloadHost(
            shell = shell,
            strings = net.bible.sharedui.strings.AndroidStrings(RuntimeEnvironment.getApplication()),
            platform = mock(),
            notificationPermission = mock(),
            clipboard = mock(),
            openInstallZip = { _, _, _ -> },
            appSettingsProvider = { settings },
            userNotifierProvider = { koin.get() },
            directoriesProvider = { koin.get() },
            environmentProvider = { koin.get() },
            coreStringsProvider = { koin.get() },
            downloadHttpProvider = { offlineDownloadHttp() },
            bookInstallWatcherProvider = { koin.get() },
            downloadControlProvider = { koin.get() },
            documentControlProvider = { koin.get() },
            fakeBookFactoryProvider = { fakeBooksFailure?.let { throw it }; koin.get() },
            customRepositoryServiceProvider = { koin.get() },
            documentSyncSettingsProvider = { koin.get() },
            platformLocalesProvider = { koin.get() },
        ).navDeps(mock<NavHostController>(), NavResultChannel { }, unusedCloudDocuments())
    }

    private fun offlineDownloadHttp() = java.lang.reflect.Proxy.newProxyInstance(
        DownloadHttp::class.java.classLoader, arrayOf(DownloadHttp::class.java),
    ) { _, _, _ -> throw okio.IOException("offline") } as DownloadHttp

    private fun unusedCloudDocuments() = CloudDocumentsDeps(
        controllerFor = { error("unused") }, title = "Cloud", topBarActions = {}, openOrGate = { false },
        seedItems = { emptyList() }, liveRefresh = {}, refreshFromNetwork = {},
        transferRunningProvider = { MutableStateFlow(false) }, subscribeProgress = { {} },
        statusFilterLabels = { emptyList() }, categoryFilterLabels = { emptyList() }, countLabel = { _, _ -> "" },
    )

    /** Starts [load], and cancels it, as leaving the page does, once the repository request hangs. */
    private fun leaveWhileLoading(load: suspend () -> Unit) = runBlocking {
        val job = launch(Dispatchers.Default) { load() }
        withTimeout(30_000) { transport.started.await() }
        job.cancelAndJoin()
    }

    private fun run(load: suspend () -> Unit) = runBlocking(Dispatchers.Default) { withTimeout(30_000) { load() } }

    private fun DocumentSelectionController.assertListLoaded() {
        assertFalse(loading.value)
        assertFalse(documents.value.isEmpty())
        assertNull(error.value)
    }

    @Test fun aCancelledLoadShowsNoErrorAndTheNextOpeningLoadsTheList() {
        val download = deps().download
        val controller = download.controllerFor(DocTypeFilter.ALL)

        leaveWhileLoading { download.refreshCatalogue(false) }

        assertNull("leaving the page is not an error", controller.error.value)
        assertEquals("a cancelled load is not a refresh of the list", 0L, settings.getLong(REPO_REFRESH_DATE, -1))

        transport.stalled = false
        run { download.refreshCatalogue(false) }
        controller.assertListLoaded()
    }

    @Test fun aCancelledReloadAfterARepositoryChangeIsDoneAtTheNextReturn() {
        val deps = deps()
        val download = deps.download
        val controller = download.controllerFor(DocTypeFilter.ALL)
        deps.customRepositories.controllerFor { }.onChanged()

        leaveWhileLoading { download.reloadCatalogueIfRequested() }
        assertNull(controller.error.value)

        transport.stalled = false
        run { download.reloadCatalogueIfRequested() }
        controller.assertListLoaded()
    }

    /** On the way back the page's setup and the pending reload both ask: two loads would write the same files. */
    @Test fun aPendingReloadIsPartOfALoadThatStartsFirst() {
        val deps = deps()
        val download = deps.download
        val controller = download.controllerFor(DocTypeFilter.ALL)
        deps.customRepositories.controllerFor { }.onChanged()

        runBlocking {
            val load = launch(Dispatchers.Default) { download.refreshCatalogue(false) }
            withTimeout(30_000) { transport.started.await() }
            // Nothing left to do: a second load would hang on the stalled request.
            withTimeout(5_000) { launch(Dispatchers.Default) { download.reloadCatalogueIfRequested() }.join() }
            load.cancelAndJoin()
        }

        transport.stalled = false
        run { download.reloadCatalogueIfRequested() }
        controller.assertListLoaded()
    }

    @Test fun aRealFailureStillShowsTheError() {
        runBlocking {
            DatabaseContainer.instance.repoDb.customRepositoryDao().insert(
                CustomRepository(name = "Broken", type = "no-such-type", host = "broken.test", catalogDirectory = "/c", packageDirectory = "/p"),
            )
        }
        val download = deps().download
        val controller = download.controllerFor(DocTypeFilter.ALL)

        run { download.refreshCatalogue(false) }

        assertNotNull(controller.error.value)
    }

    /** A timeout is a `CancellationException` too, but nobody left the page. */
    @Test fun aTimeoutStillShowsTheError() {
        transport.stalled = false
        fakeBooksFailure = runBlocking {
            try { withTimeout(1) { awaitCancellation() } } catch (e: TimeoutCancellationException) { e }
        }
        val download = deps().download
        val controller = download.controllerFor(DocTypeFilter.ALL)

        run { download.refreshCatalogue(false) }

        assertNotNull(controller.error.value)
    }

    private companion object {
        const val REPO_REFRESH_DATE = "repoRefreshDate"
    }
}
