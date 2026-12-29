package net.bible.android.control.download

import androidx.navigation.NavHostController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.service.db.DatabaseContainer
import net.bible.service.download.RepoServerFixture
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import com.nhaarman.mockitokotlin2.doReturn
import com.nhaarman.mockitokotlin2.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** #4408: a repository that cannot be updated is named on the page, until a retry loads it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class DownloadFailedRepositoriesTest {
    private val koin get() = GlobalContext.get()
    private val settings: AppSettings get() = koin.get()
    private lateinit var fixture: RepoServerFixture
    private var serverDown = true

    @Before fun setUp() = runBlocking {
        fixture = RepoServerFixture.create()
        val repositories = WebResource.transport!!
        // Only the fixture repository can answer: every other one fails, as without a network.
        WebResource.transport = object : HttpTransport {
            private fun check(uri: URI) {
                if (serverDown || !uri.path.startsWith("/cat/")) throw okio.IOException("offline")
            }
            override suspend fun head(uri: URI, timeoutMs: Int) = check(uri).let { repositories.head(uri, timeoutMs) }
            override suspend fun get(uri: URI, timeoutMs: Int) = check(uri).let { repositories.get(uri, timeoutMs) }
        }
        settings.setLong("repoRefreshDate", 0)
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
            fakeBookFactoryProvider = { koin.get() },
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

    @Test fun aFailedRepositoryIsNamedUntilARetryLoadsIt() = runBlocking(Dispatchers.Default) {
        val download = deps().download
        val controller = download.controllerFor(DocTypeFilter.ALL)

        withTimeout(60_000) { download.refreshCatalogue(false) }
        assertTrue(fixture.repoName in controller.failedRepositories.value)
        assertTrue("CrossWire" in controller.failedRepositories.value)
        assertEquals("no list on the device", 0, rowsOf(controller))
        assertFalse(controller.catalogueLoading.value)

        serverDown = false
        withTimeout(60_000) { controller.retryFailedRepositories { download.refreshCatalogue(true) } }
        assertFalse(fixture.repoName in controller.failedRepositories.value)
        assertTrue(controller.documents.value.any { it.repository == fixture.repoName })
    }

    private fun rowsOf(controller: DocumentSelectionController) =
        controller.documents.value.count { it.repository == fixture.repoName }

    /** The list on the device is shown meanwhile, and the page does not wait for the server at every opening. */
    @Test fun aFailedRepositoryKeepsItsRowsAndIsNamedUntilARefreshSucceeds() = runBlocking(Dispatchers.Default) {
        serverDown = false
        val first = deps().download
        val firstController = first.controllerFor(DocTypeFilter.ALL)
        withTimeout(60_000) { first.refreshCatalogue(true) }
        val rows = rowsOf(firstController)
        assertTrue(rows > 0)
        assertFalse(fixture.repoName in firstController.failedRepositories.value)

        // It worked until now and fails during "Try again", which reloads every repository.
        serverDown = true
        withTimeout(60_000) { firstController.retryFailedRepositories { first.refreshCatalogue(true) } }
        assertTrue(fixture.repoName in firstController.failedRepositories.value)
        assertEquals(rows, rowsOf(firstController))

        // The page is opened again: a new host with a new session.
        val second = deps().download
        val controller = second.controllerFor(DocTypeFilter.ALL)
        val requestsBefore = fixture.server.requests.size
        serverDown = false
        repeat(2) {
            withTimeout(60_000) { second.refreshCatalogue(false) }
            assertTrue(fixture.repoName in controller.failedRepositories.value)
            assertEquals(rows, rowsOf(controller))
        }
        assertEquals(requestsBefore, fixture.server.requests.size)

        serverDown = true
        withTimeout(60_000) { controller.retryFailedRepositories { second.refreshCatalogue(true) } }
        assertTrue(fixture.repoName in controller.failedRepositories.value)
        assertEquals(rows, rowsOf(controller))

        serverDown = false
        withTimeout(60_000) { controller.retryFailedRepositories { second.refreshCatalogue(true) } }
        assertFalse(fixture.repoName in controller.failedRepositories.value)
        assertEquals(rows, rowsOf(controller))
    }
}
