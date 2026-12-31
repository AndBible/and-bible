package net.bible.sharedui.app.download

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollTo
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.v2.runComposeUiTest
import net.bible.sharedui.startup.nav.welcomeNavGraph
import net.bible.sharedui.download.nav.downloadNavGraph
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import net.bible.sharedcore.navigation.DocCategory
import net.bible.sharedcore.navigation.DocInstallStatus
import net.bible.sharedcore.navigation.DocRow
import net.bible.sharedcore.navigation.DocTypeFilter
import net.bible.sharedcore.navigation.LangOption
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedlogic.platform.desktop.DesktopPlatformLocales
import net.bible.sharedui.app.HostShell
import net.bible.sharedui.strings.iosStrings
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import net.bible.sharedui.app.download.DownloadHostPlatform
import net.bible.android.control.download.DocumentStatus
import net.bible.android.control.download.DocumentStatus.DocumentInstallStatus
import net.bible.android.control.download.PendingRepoInstall
import net.bible.android.control.download.PendingRepoInstalls
import net.bible.android.control.download.repoIdentity
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.sword.NullBackend
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.book.sword.SwordBookMetaData
import kotlin.test.assertSame

class DownloadHostTest {
    private val shell = object : HostShell {
        override val hostScope: CoroutineScope = CoroutineScope(Job())
        override fun exitHost() = Unit
        override fun setWindowTitle(title: String) = Unit
        override fun recreateHost() = Unit
        override fun openReading() = Unit
        override fun setHistoryRoute(owner: Any, route: String) = Unit
        override fun clearHistoryRoute(owner: Any) = Unit
        override fun goBackInHistory(): Boolean = false
        override fun navigate(route: String) = Unit
    }

    private class IntSettings(private val values: Map<String, Int> = emptyMap()) : AppSettings {
        val strings = mutableMapOf<String, String>()
        val booleans = mutableMapOf<String, Boolean>()
        override fun getString(key: String, default: String?): String? = strings[key] ?: default
        override fun getLong(key: String, default: Long): Long = default
        override fun getInt(key: String, default: Int): Int = values[key] ?: default
        override fun getBoolean(key: String, default: Boolean): Boolean = booleans[key] ?: default
        override fun getDouble(key: String, default: Double): Double = default
        override fun getFloat(key: String, default: Float): Float = default
        override fun setString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override fun setLong(key: String, value: Long?) = Unit
        override fun setInt(key: String, value: Int?) = Unit
        override fun setBoolean(key: String, value: Boolean?) {
            if (value == null) booleans.remove(key) else booleans[key] = value
        }
        override fun setDouble(key: String, value: Double?) = Unit
        override fun setFloat(key: String, value: Float?) = Unit
    }

    private inline fun <reified T : Any> unused(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ ->
            error("unexpected ${m.name}")
        } as T

    private fun host(
        settings: AppSettings,
        language: String = "en",
        platform: DownloadHostPlatform = unused(),
        hostShell: HostShell = shell,
        uiLanguage: String = "en",
        backgroundPermission: net.bible.sharedcore.platform.NotificationPermission? = null,
        downloadControlProvider: () -> net.bible.android.control.download.DownloadControl = {
            net.bible.android.control.download.DownloadControl(unused(), unused(), unused())
        },
        environment: net.bible.sharedcore.platform.AppEnvironment = unused(),
    ) = DownloadHost(
        shell = hostShell,
        strings = iosStrings(uiLanguage),
        platform = platform,
        notificationPermission = unused(),
        backgroundNotificationPermission = backgroundPermission,
        clipboard = unused(),
        openInstallZip = { _, _, _ -> },
        appSettingsProvider = { settings },
        userNotifierProvider = { unused() },
        directoriesProvider = { error("unused") },
        environmentProvider = { environment },
        coreStringsProvider = { unused() },
        downloadHttpProvider = { unused() },
        bookInstallWatcherProvider = {
            BookInstallWatcher(
                OrderedLauncher(shell.hostScope), unused(), unused(),
                DocumentSyncSettings(
                    { error("unused") }, { error("unused") }, { error("unused") },
                    OrderedLauncher(shell.hostScope), unused(),
                ),
                unused(),
            )
        },
        downloadControlProvider = downloadControlProvider,
        documentControlProvider = { error("unused") },
        fakeBookFactoryProvider = { error("unused") },
        customRepositoryServiceProvider = { error("unused") },
        documentSyncSettingsProvider = { error("unused") },
        platformLocalesProvider = { DesktopPlatformLocales { language } },
    )

    private val english = LangOption("en", "English", "en")
    private val finnish = LangOption("fi", "Finnish", "fi")
    private fun row(id: String, language: LangOption) = DocRow(
        id, id, id, id, language, "test", DocCategory.BIBLE, DocInstallStatus.NOT_INSTALLED,
        0, false, false, false, false, false, null,
    )
    private val rows get() = listOf(row("KJV", english), row("Fin", finnish))

    /** Replaces only network/lifecycle ports; the Welcome and Download navigation and consent policy are production. */
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
    @Test
    fun advancedWelcomeReachesProductionDownloadConsentBeforeCatalogueWork() = welcomeDownloadJourney(1f)

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
    @Test
    fun downloadConsentAndCatalogueRemainReachableAtAx5WithoutFinnishLeftovers() = welcomeDownloadJourney(53f / 17f)

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
    private fun welcomeDownloadJourney(fontScale: Float) {
        // The Compose test body (composition, NavHost, lifecycle) runs on the test thread, and androidx.lifecycle's
        // main-thread check asks Dispatchers.Main.immediate whether a dispatch is needed. A separate Main thread
        // therefore always fails that check; an unconfined Main treats the calling (test) thread as main.
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            for (language in listOf("en", "fi")) {
                androidx.compose.ui.test.v2.runSkikoComposeUiTest(size = androidx.compose.ui.geometry.Size(390f, 844f)) {
                    val settings = IntSettings()
                    val strings = iosStrings(language)
                    val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
                    lateinit var nav: androidx.navigation.NavHostController
                    lateinit var activeDownload: DownloadHost
                    fun assertInside(label: String) {
                        val node = onNodeWithText(label)
                        node.assertIsDisplayed()
                        val bounds = node.fetchSemanticsNode().boundsInRoot
                        kotlin.test.assertTrue(bounds.left >= 0f && bounds.right <= 390f && bounds.top >= 0f && bounds.bottom <= 844f,
                            "$label must fit in the phone viewport: $bounds")
                    }
                    setContent {
                        val scope = androidx.compose.runtime.rememberCoroutineScope()
                        nav = androidx.navigation.compose.rememberNavController()
                        val shell = androidx.compose.runtime.remember {
                            object : HostShell by this@DownloadHostTest.shell {
                                override val hostScope = scope
                                override fun navigate(route: String) { nav.navigate(route) }
                            }
                        }
                        val core = androidx.compose.runtime.remember {
                            net.bible.sharedui.app.welcome.WelcomeFlowCore(
                                versionText = { "v" }, supportedFormatsText = { "formats" }, language = { "en" },
                                isDiscrete = { false }, knownInstalled = { emptyList() }, megabytesFree = { 1_000L },
                                refuseDownload = { error("ample space") }, initialise = { calls += "initialize" },
                                ensureSyncLoaded = { calls += "sync" }, navigate = shell::navigate, bookLabel = { it.name },
                            )
                        }
                        val platform = androidx.compose.runtime.remember {
                            object : net.bible.sharedui.app.welcome.WelcomeHostPlatform {
                                override val windowTitle = "App"
                                override val appName = "App"
                                override val logo: @androidx.compose.runtime.Composable () -> androidx.compose.ui.graphics.painter.Painter? = { null }
                                override val controller get() = core.controller
                                override fun onDownload() { scope.launch { core.onDownload() } }
                                override fun onImport() = Unit
                                override fun onRestore() = Unit
                                override fun onRedownload() = Unit
                                override fun onEasyStart() = Unit
                                override fun onOpenHomepage() = Unit
                                override fun onOpenGithub() = Unit
                                @androidx.compose.runtime.Composable override fun Dialogs() = Unit
                            }
                        }
                        val download = androidx.compose.runtime.remember {
                            activeDownload = host(settings, hostShell = shell, uiLanguage = language)
                            activeDownload.navDeps(
                                nav, net.bible.sharedui.nav.NavResultChannel { error("no repository result") },
                                net.bible.sharedui.download.nav.CloudDocumentsDeps(
                                    controllerFor = { error("cloud route not entered") }, title = "Cloud",
                                    topBarActions = {}, openOrGate = { false }, seedItems = { emptyList() }, liveRefresh = {},
                                    refreshFromNetwork = {}, transferRunningProvider = { kotlinx.coroutines.flow.MutableStateFlow(false) }, subscribeProgress = { {} },
                                    statusFilterLabels = { emptyList() }, categoryFilterLabels = { emptyList() },
                                    countLabel = { _, _ -> "" },
                                ),
                            )
                        }
                        val live = download.download
                        val isolatedDownload = androidx.compose.runtime.remember {
                            net.bible.sharedui.download.nav.DownloadNavDeps(
                                exitHost = { error("unexpected exit") }, setWindowTitle = {},
                                repositoryEditorResults = download.repositoryEditorResults,
                                customRepositories = download.customRepositories,
                                customRepositoryEditor = download.customRepositoryEditor,
                                cloudDocuments = download.cloudDocuments,
                                download = net.bible.sharedui.download.nav.DownloadDeps(
                                    controllerFor = live.controllerFor, sessionToken = live.sessionToken, title = live.title,
                                    topBarActions = {}, askIfWantToProceed = live.askIfWantToProceed,
                                    requestNotificationPermission = { calls += "permission" },
                                    refreshCatalogue = { calls += "catalogue" }, onAutoDownload = { _, _ -> },
                                    reloadCatalogueIfRequested = {}, onCancelDownload = {}, hasBible = live.hasBible,
                                    subscribeDownloadProgress = { {} }, subscribeMonitoring = { {} },
                                    persistTypeFilter = live.persistTypeFilter, initialTypeFilter = live.initialTypeFilter,
                                ),
                            )
                        }
                        androidx.compose.runtime.CompositionLocalProvider(
                            net.bible.sharedui.strings.LocalStrings provides strings,
                            androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, fontScale),
                            net.bible.sharedui.components.LocalBarFontScaleCap provides 1.35f,
                            *net.bible.sharedui.host.app.hostIconLocals(),
                        ) {
                            net.bible.sharedui.theme.AbTheme(darkTheme = false, disableAnimations = true) {
                                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.size(390.dp, 844.dp)) {
                                net.bible.sharedui.components.AbNavHost(nav, startDestination = net.bible.sharedcore.nav.NavRoutes.WELCOME) {
                                    welcomeNavGraph(
                                        net.bible.sharedui.app.welcome.WelcomeHost(shell, platform).navDeps(nav),
                                    )
                                    downloadNavGraph(nav, isolatedDownload)
                                }
                                }
                            }
                        }
                    }
                    onNodeWithTag("welcome-easy-start").assertExists()
                    onNodeWithText(strings.welcomeTabAdvanced).performScrollTo().performClick()
                    onNodeWithTag("welcome-easy-start").assertDoesNotExist()
                    onNodeWithText(strings.welcomeImportButton).assertExists()
                    onNodeWithText(strings.welcomeRestoreButton).assertExists()
                    onNodeWithText(strings.welcomeHomepageLabel).assertExists()
                    onNodeWithText(strings.welcomeGithubLabel).assertExists()
                    onNodeWithText(strings.welcomeDownloadButton).performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithText(strings.downloadDocumentsQuestion).fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithText(strings.downloadDocumentsQuestion).assertExists()
                    assertEquals(listOf("initialize", "sync"), calls, "network and permissions wait for consent")
                    assertInside(strings.cancel)
                    onNodeWithText(strings.downloadAction).performScrollTo()
                    assertInside(strings.downloadAction)
                    onNodeWithText(strings.downloadAction).performClick()
                    waitUntil(timeoutMillis = 10_000) { "catalogue" in calls }
                    waitForIdle()
                    onNodeWithText(strings.downloadDocumentsQuestion).assertDoesNotExist()
                    onNodeWithTag("welcome-screen").assertDoesNotExist()
                    onNodeWithContentDescription(strings.languageLabel).assertExists()
                    onNodeWithText(strings.downloadTitle).assertExists()
                    runOnIdle {
                        activeDownload.setDownloadDocuments(listOf(row("Fixture", english)))
                        activeDownload.downloadControllerFor(DocTypeFilter.ALL).setLanguage(null)
                    }
                    onNodeWithContentDescription(strings.languageLabel).assertIsDisplayed()
                    assertInside("Fixture Fixture")
                    if (language == "fi") {
                        with(net.bible.sharedui.strings.FinnishChromeAssertions) {
                            assertNoTranslatedEnglish("download catalogue")
                        }
                        onAllNodesWithText("Download Documents").fetchSemanticsNodes().let { assertEquals(0, it.size) }
                        onNodeWithContentDescription("Language").assertDoesNotExist()
                    }
                    assertEquals(listOf("initialize", "sync", "permission", "catalogue"), calls)
                    assertEquals(false, settings.getBoolean("download_do_not_ask", false), "ordinary Download is not permanent consent")
                }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    /** #4408: "Download errors" names what the line above the list names. */
    @Test
    fun downloadErrorsNameTheRepositoriesOfTheLine() {
        val host = host(IntSettings())
        val controller = host.downloadControllerFor(DocTypeFilter.ALL)
        controller.setFailedRepositories(listOf("CrossWire", "IBT"))
        host.showDownloadErrors()
        val dialog = controller.dialog.value as net.bible.sharedcore.navigation.DocumentSelectionDialog.Errors
        assertEquals(iosStrings("en").failedRepositoriesMessage("CrossWire,\nIBT"), dialog.message)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun userDownloadAsksPermission() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            var asks = 0
            val pending = kotlinx.coroutines.CompletableDeferred<Unit>()
            val downloadControl = net.bible.android.control.download.DownloadControl(unused(), unused(), unused())
            val host = host(IntSettings(),
                backgroundPermission = net.bible.sharedcore.platform.NotificationPermission { asks++; pending.await() },
                downloadControlProvider = { downloadControl },
            )
            assertEquals(0, asks, "constructing the host must not ask")
            val controller = host.downloadControllerFor(DocTypeFilter.ALL)
            val book = SwordBook(SwordBookMetaData("""
                [engKJV2006eb]
                Description=King James Version
                ModDrv=RawText
                Versification=KJV
                Lang=en
            """.trimIndent().encodeToByteArray(), "engKJV2006eb"), NullBackend())
            val session = DownloadHost::class.java.getDeclaredField("session").apply { isAccessible = true }.get(host)
            session.javaClass.getDeclaredField("booksById").apply { isAccessible = true }
                .set(session, mapOf(book.repoIdentity to book))
            assertEquals(0, asks, "constructing a host and opening its catalogue must not ask")
            controller.requestDownloadConfirm(book.repoIdentity, "confirm")
            controller.confirmDialog()
            assertEquals(1, asks)
            assertEquals(book.name, downloadControl.documentName(book.repoIdentity), "download starts while permission is pending")
            pending.complete(Unit)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun failedPermissionDoesNotCancelCurrentOrLaterDownloads() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            var requests = 0
            val pending = kotlinx.coroutines.CompletableDeferred<Unit>()
            val downloadControl = net.bible.android.control.download.DownloadControl(unused(), unused(), unused())
            val host = host(IntSettings(),
                backgroundPermission = net.bible.sharedcore.platform.NotificationPermission {
                    requests++
                    if (requests == 1) { pending.await(); error("permission failed") }
                },
                downloadControlProvider = { downloadControl },
            )
            val controller = host.downloadControllerFor(DocTypeFilter.ALL)
            fun book(id: String) = SwordBook(SwordBookMetaData("""
                [$id]
                Description=$id
                ModDrv=RawText
                Versification=KJV
                Lang=en
            """.trimIndent().encodeToByteArray(), id), NullBackend())
            val first = book("firstTest")
            val second = book("secondTest")
            val session = DownloadHost::class.java.getDeclaredField("session").apply { isAccessible = true }.get(host)
            session.javaClass.getDeclaredField("booksById").apply { isAccessible = true }
                .set(session, listOf(first, second).associateBy { it.repoIdentity })
            controller.requestDownloadConfirm(first.repoIdentity, "confirm")
            controller.confirmDialog()
            assertEquals(first.name, downloadControl.documentName(first.repoIdentity))
            pending.complete(Unit)
            controller.requestDownloadConfirm(second.repoIdentity, "confirm")
            controller.confirmDialog()
            assertEquals(2, requests)
            assertEquals(second.name, downloadControl.documentName(second.repoIdentity))
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun firstCatalogueUsesSystemLanguage() {
        val host = host(IntSettings(), "en")
        val controller = host.downloadControllerFor(DocTypeFilter.ALL)
        host.setDownloadDocuments(rows)
        assertEquals(english, controller.selectedLanguage.value)
        assertEquals(listOf("KJV"), controller.displayed.value.map { it.docId })
    }

    @Test
    fun seededSearchSkipsTheInitialLanguageUntilItEnds() {
        val settings = IntSettings().apply { strings["selected_language_code"] = "fi" }
        val host = host(settings, "en")
        val controller = host.downloadControllerFor(DocTypeFilter.ALL)
        controller.seedSearch("Fin")
        host.setDownloadDocuments(rows)
        assertNull(controller.selectedLanguage.value, "the saved Finnish/system English must not hide the seeded module")
        assertEquals(listOf("Fin"), controller.displayed.value.map { it.docId })
        // the seed ends: the next catalogue delivery applies the initial language as for a normal open
        controller.setQuery("")
        host.setDownloadDocuments(rows)
        assertEquals(finnish, controller.selectedLanguage.value)
        assertEquals("fi", settings.strings["selected_language_code"], "nothing was overwritten")
    }

    /** The first load can end while the user selects, here in a search that a link opened. */
    @Test
    fun theInitialLanguageKeepsTheSelectionMadeBeforeTheFirstLoadEnded() {
        val host = host(IntSettings().apply { strings["selected_language_code"] = "fi" })
        val controller = host.downloadControllerFor(DocTypeFilter.ALL)
        controller.seedSearch("Fin")
        host.setDownloadDocuments(rows)
        controller.setQuery("")
        controller.enterSelection()
        controller.toggle("Fin")
        host.setDownloadDocuments(rows)
        assertEquals(finnish, controller.selectedLanguage.value)
        assertEquals(setOf("Fin"), controller.selectedIds.value)
        kotlin.test.assertTrue(controller.selectionMode.value)
    }

    @Test
    fun automaticDefaultDoesNotBecomeARememberedUserPick() {
        val settings = IntSettings()
        val first = host(settings, "en")
        first.downloadControllerFor(DocTypeFilter.ALL)
        first.setDownloadDocuments(rows)
        val afterLocaleChange = host(settings, "fi")
        val controller = afterLocaleChange.downloadControllerFor(DocTypeFilter.ALL)
        afterLocaleChange.setDownloadDocuments(rows)
        assertEquals(finnish, controller.selectedLanguage.value)
    }

    @Test
    fun pickedLanguageSurvivesANewHost() {
        val settings = IntSettings()
        val first = host(settings)
        val controller = first.downloadControllerFor(DocTypeFilter.ALL)
        first.setDownloadDocuments(rows)
        controller.setLanguage(finnish)
        val reopened = host(settings)
        val restored = reopened.downloadControllerFor(DocTypeFilter.ALL)
        reopened.setDownloadDocuments(rows)
        assertEquals(finnish, restored.selectedLanguage.value)
        assertEquals(listOf("Fin"), restored.displayed.value.map { it.docId })
    }

    @Test
    fun unavailableRememberedLanguageFallsBackToSystemThenAll() {
        val settings = IntSettings().apply { strings["selected_language_code"] = "de" }
        val host = host(settings)
        val controller = host.downloadControllerFor(DocTypeFilter.ALL)
        host.setDownloadDocuments(rows)
        assertEquals(english, controller.selectedLanguage.value)
        assertEquals("de", settings.strings["selected_language_code"])
        val unsupported = host(IntSettings(), "de")
        val all = unsupported.downloadControllerFor(DocTypeFilter.ALL)
        unsupported.setDownloadDocuments(rows)
        assertNull(all.selectedLanguage.value)
        assertEquals(2, all.resultCount.value)
    }

    @Test
    fun catalogueRefreshAndReentryDoNotResetAllOrUserLanguage() {
        val host = host(IntSettings())
        val controller = host.downloadControllerFor(DocTypeFilter.ALL)
        host.setDownloadDocuments(rows)
        controller.setLanguage(null)
        host.setDownloadDocuments(rows)
        assertNull(controller.selectedLanguage.value)
        controller.setLanguage(finnish)
        host.setDownloadDocuments(rows)
        assertEquals(finnish, controller.selectedLanguage.value)
        assertSame(controller, host.downloadControllerFor(DocTypeFilter.BIBLE))
    }

    @Test
    fun languageMatchingUsesCatalogueGroupingForIso3AndRegionVariants() {
        val settings = IntSettings().apply { strings["selected_language_code"] = "fin" }
        val host = host(settings)
        val controller = host.downloadControllerFor(DocTypeFilter.ALL)
        host.setDownloadDocuments(rows)
        assertEquals(finnish, controller.selectedLanguage.value)
        val regional = host(IntSettings(), "fi-FI")
        val regionalController = regional.downloadControllerFor(DocTypeFilter.ALL)
        regional.setDownloadDocuments(rows)
        assertEquals(finnish, regionalController.selectedLanguage.value)
    }

    @Test
    fun emptyCatalogueDoesNotConsumeInitialLanguageSelection() {
        val host = host(IntSettings(), "fi")
        val controller = host.downloadControllerFor(DocTypeFilter.ALL)
        host.setDownloadDocuments(emptyList())
        host.setDownloadDocuments(rows)
        assertEquals(finnish, controller.selectedLanguage.value)
    }

    @Test
    fun initialTypeFilter() {
        val settings = IntSettings(mapOf("selected_document_filter_no" to 1))
        // The addons route argument wins over the stored filter.
        assertEquals(DocTypeFilter.ADDON, host(settings).initialTypeFilter(addons = true))
        // Otherwise the stored index picks the entry.
        assertEquals(DocTypeFilter.entries[1], host(settings).initialTypeFilter(addons = false))
        // An out-of-range stored index falls back to ALL.
        val outOfRange = IntSettings(mapOf("selected_document_filter_no" to 999))
        assertEquals(DocTypeFilter.ALL, host(outOfRange).initialTypeFilter(addons = false))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aboutActionShowsAboutForTheSelectedCatalogueBook() {
        // Pins what iOS FeatureUITests.testDownloadAboutDialog needed from the host: About on a selected row reaches showAbout(book).
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val shown = mutableListOf<Book>()
            val platform = Proxy.newProxyInstance(
                DownloadHostPlatform::class.java.classLoader, arrayOf(DownloadHostPlatform::class.java),
            ) { _, m, args ->
                if (m.name == "showAbout") { shown += args!![0] as Book; Unit } else error("unexpected ${m.name}")
            } as DownloadHostPlatform
            val book = SwordBook(
                SwordBookMetaData("""
                    [engKJV2006eb]
                    Description=King James Version
                    ModDrv=RawText
                    Versification=KJV
                    Lang=en
                """.trimIndent().encodeToByteArray(), "engKJV2006eb"),
                NullBackend(),
            )
            val host = host(IntSettings(), platform = platform)
            val controller = host.downloadControllerFor(DocTypeFilter.ALL)
            host.setDownloadDocuments(listOf(row(book.repoIdentity, english)))
            // The catalogue load needs the network and the install manager; seed the session's docId -> Book map directly.
            val sessionField = DownloadHost::class.java.getDeclaredField("session").apply { isAccessible = true }
            val session = sessionField.get(host)
            session.javaClass.getDeclaredField("booksById").apply { isAccessible = true }
                .set(session, mapOf(book.repoIdentity to book))
            controller.toggle(book.repoIdentity)
            controller.about()
            assertEquals(1, shown.size)
            assertSame(book, shown.single())
        } finally {
            Dispatchers.resetMain()
        }
    }

    /**
     * Issue #4335: "Download, don't ask again" must be saved while the tap is handled, before the question closes and
     * the asking coroutine resumes. On an iOS app running on a Mac the dialog's removal crashed in that gap, so the
     * choice was lost and the question came back after a restart.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun dontAskAgainIsSavedBeforeTheAskingCoroutineResumes() {
        val scheduler = kotlinx.coroutines.test.TestCoroutineScheduler()
        Dispatchers.setMain(kotlinx.coroutines.test.StandardTestDispatcher(scheduler))
        try {
            kotlinx.coroutines.test.runTest(scheduler) {
                val settings = IntSettings()
                val host = host(settings)
                val controller = host.downloadControllerFor(DocTypeFilter.ALL)
                val answer = async { host.askIfWantToProceedWithDownload() }
                runCurrent()
                assertEquals(net.bible.sharedcore.navigation.DocumentSelectionDialog.ProceedWithDownload, controller.dialog.value)

                controller.confirmProceed(net.bible.sharedcore.navigation.ProceedAnswer.DONT_ASK_AGAIN)

                // Nothing has run on Main since the tap: the asking coroutine has not resumed yet.
                assertEquals(true, settings.getBoolean("download_do_not_ask", false), "saved before the dialog is dismissed")
                assertEquals(true, answer.await())
                assertEquals(true, host.askIfWantToProceedWithDownload(), "not asked again")
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    // --- Strong's add-on rows (#3576) ---

    private fun confBook(initials: String, vararg conf: String, repo: String? = "R1") = SwordBook(
        SwordBookMetaData(
            (listOf("[$initials]", "Description=$initials", "ModDrv=RawGenBook", "Category=And Bible", "Lang=en") + conf)
                .joinToString("\n").encodeToByteArray(), initials,
        ).apply { if (repo != null) setProperty(net.bible.service.download.DownloadManager.REPOSITORY_KEY, repo) },
        NullBackend(),
    )

    private fun addonBook(repo: String, vararg conf: String, initials: String = "TestStrongs") =
        confBook(initials, "AndBibleStrongsFor=TestBible", *conf, repo = repo)

    @Test
    fun addonVersionsAreRankedNumericallyPerAddon() {
        val old = addonBook("R1", "Version=1.9")
        val new = addonBook("R2", "Version=1.10", initials = "TESTSTRONGS")
        val same = addonBook("R3", "Version=1.10")
        val other = addonBook("R1", "Version=0.1", initials = "OtherStrongs")
        val ranks = addonVersionRanks(listOf(new, old, same, other))
        kotlin.test.assertTrue(ranks.getValue(old.repoIdentity) < ranks.getValue(new.repoIdentity), "$ranks")
        assertEquals(ranks.getValue(new.repoIdentity), ranks.getValue(same.repoIdentity))
        kotlin.test.assertTrue(ranks.getValue(other.repoIdentity) >= 0)
    }

    @Test
    fun aMissingOrUnparsableAddonVersionRanksLowestWithoutAnException() {
        val good = addonBook("R1", "Version=0.1")
        val missing = addonBook("R2")
        val broken = addonBook("R3", "Version=beta")
        val huge = addonBook("R4", "Version=99999999999999")
        val ranks = addonVersionRanks(listOf(broken, missing, huge, good))
        assertEquals(0, ranks[good.repoIdentity])
        for (book in listOf(missing, broken, huge)) assertEquals(-1, ranks[book.repoIdentity] ?: -1, book.repoIdentity)
    }

    @Test
    fun onlyStrongsAddonsAreRanked() {
        val addon = addonBook("R1", "Version=1.0")
        assertEquals(setOf(addon.repoIdentity), addonVersionRanks(listOf(confBook("Font", "Version=1.0"), addon)).keys)
    }

    private fun mapped(book: Book, installed: Book? = null) =
        row(book.repoIdentity, english).withStrongsAddon(book, installed, addonVersionRanks(listOf(book))) { 1000L }

    @Test
    fun theConfKeysFillTheAddonFieldsOfTheRow() {
        val row = mapped(addonBook("R1", "Version=1.0"))
        assertEquals("TestStrongs", row.initials)
        assertEquals("TestBible", row.addonFor)
        assertEquals(0, row.addonVersionRank)
    }

    /** The module's About tells how the numbers were made, not the download page. */
    @Test
    fun howTheNumbersWereMadeDoesNotChangeTheRow() {
        assertEquals(mapped(addonBook("R1")), mapped(addonBook("R1", "AndBibleStrongsMethod=ai")))
    }

    @Test
    fun aDocumentThatIsNotAStrongsAddonOnlyGetsItsInitials() {
        val font = confBook("Font", "Version=1.0")
        assertEquals(row(font.repoIdentity, english).copy(initials = "Font"), mapped(font, installed = confBook("Font", repo = "R9")))
        assertNull(mapped(confBook("Font", "AndBibleStrongsFor=")).addonFor)
    }

    @Test
    fun anAddonInstalledFromAnotherRepositoryIsFlagged() {
        val copy = addonBook("R1")
        assertEquals(true, mapped(copy, installed = addonBook("R9")).installedFromOtherRepo)
        assertEquals(false, mapped(copy, installed = addonBook("R1")).installedFromOtherRepo)
        assertEquals(false, mapped(copy, installed = null).installedFromOtherRepo)
        // No repository on record (installed from a file): getDocumentStatus itself then reports it as installed.
        assertEquals(false, mapped(copy, installed = confBook("TestStrongs", repo = null)).installedFromOtherRepo)
    }

    /** The mapped row's `needsNewerApp` when the conf asks for [minimum] and the app is version 1000. */
    private fun needsNewerApp(minimum: String) = mapped(addonBook("R1", "AndBibleMinimumVersion=$minimum")).needsNewerApp

    /** The catalogue leaves such an add-on out unless it is installed. */
    @Test
    fun aCopyForANewerAppIsMarkedAndBelongsToItsBible() {
        val row = mapped(addonBook("R1", "AndBibleMinimumVersion=1001"))
        assertEquals("TestBible" to true, row.addonFor to row.needsNewerApp)
        assertEquals(false, mapped(addonBook("R1", "AndBibleMinimumVersion=1000")).needsNewerApp)
    }

    @Test
    fun anAddonForThisOrAnOlderAppOrWithoutAMinimumIsSupported() {
        assertEquals(false, needsNewerApp("1000"))
        assertEquals(false, needsNewerApp("999"))
        assertEquals(false, mapped(addonBook("R1")).needsNewerApp)
    }

    @Test
    fun aMalformedMinimumVersionDoesNotPassAndDoesNotThrow() {
        for (minimum in listOf("beta", "1.5", "99999999999999999999")) assertEquals(true, needsNewerApp(minimum), minimum)
    }

    /** The catalogue mapping reads the version from the app's environment, not a constant. */
    @Test
    fun theCatalogueRowComparesWithTheAppsOwnVersion() {
        val book = addonBook("R1", "AndBibleMinimumVersion=1000")
        assertEquals(emptyList(), catalogueRows(book, appVersion = 999))
        assertEquals("TestBible", catalogueRow(book, appVersion = 1000).addonFor)
    }

    private fun catalogueRow(book: Book, appVersion: Long): DocRow = catalogueRows(book, appVersion).single()

    /** The mapping the catalogue load runs. */
    private fun catalogueRows(book: Book, appVersion: Long): List<DocRow> {
        val environment = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(net.bible.sharedcore.platform.AppEnvironment::class.java),
        ) { _, m, _ -> if (m.name == "getVersionNumber") appVersion else error("unexpected ${m.name}") }
            as net.bible.sharedcore.platform.AppEnvironment
        val control = net.bible.android.control.download.DownloadControl(unused(), unused(), environment)
        val host = host(IntSettings(), downloadControlProvider = { control }, environment = environment)
        host.downloadControllerFor(DocTypeFilter.ALL)
        return host.catalogueRows(listOf(book), grouping(listOf(book)))
    }

    private fun grouping(books: List<Book>) =
        net.bible.android.control.download.LanguageGrouping(books.map { it.language }, DesktopPlatformLocales { "en" })

    /** Through the partial conf loading the catalogue uses. */
    @Test
    fun theCatalogueRowOfAPartiallyLoadedAddonCarriesItsAddonFields() {
        SwordBookMetaData.setPartialLoading(true)
        val book = try {
            addonBook("R1", "Version=1.2")
        } finally {
            SwordBookMetaData.setPartialLoading(false)
        }
        val row = catalogueRow(book, appVersion = 1000)
        assertEquals("R1--TestStrongs", row.docId)
        assertEquals("TestStrongs", row.initials)
        assertEquals("TestBible", row.addonFor)
        assertEquals(0, row.addonVersionRank)
        assertEquals(DocCategory.AND_BIBLE, row.category)
    }

    // --- Downloading a Bible together with its Strong's add-on (#3576) ---

    private fun bibleBook(repo: String, vararg conf: String, initials: String = "TestBible") = SwordBook(
        SwordBookMetaData(
            (listOf("[$initials]", "Description=Orchard <Bible>", "ModDrv=RawText", "Versification=KJV", "Lang=en") + conf)
                .joinToString("\n").encodeToByteArray(), initials,
        ).apply { setProperty(net.bible.service.download.DownloadManager.REPOSITORY_KEY, repo) },
        NullBackend(),
    )

    private class DownloadPage(
        val controller: net.bible.sharedcore.navigation.DocumentSelectionController,
        val host: DownloadHost,
        private val control: net.bible.android.control.download.DownloadControl,
        private val books: List<Book>,
        private val grouping: net.bible.android.control.download.LanguageGrouping,
        val toasts: MutableList<String?>,
        /** The documents whose download was started, in the order of the requests. */
        val requested: MutableList<String>,
    ) {
        /** Runs once while the next [reload] maps the catalogue: when it reaches an add-on with a minimum app version. */
        var duringReload: () -> Unit = {}

        val applyProgress: (Map<String, net.bible.android.view.activity.download.RowDownloadStatus>) -> Unit =
            host::applyDownloadProgress

        /** The catalogue is loaded again, as after a deletion. */
        fun reload() = kotlinx.coroutines.runBlocking { host.showCatalogue(books, grouping) }

        /** The page is left for good: its subscriptions and its scope end. */
        var leave: () -> Unit = {}

        /** The page comes to the foreground; until [stop] it hears of the transfers. */
        fun start() { stop = host.subscribeDownloadMonitoring(firstDownload = false) }
        var stop: () -> Unit = {}
            private set

        /** What the activity list hears. */
        val progress get() = control.progress

        /** A progress event of a transfer, through the page's own subscriptions. */
        @Suppress("UNCHECKED_CAST")
        fun event(docId: String, status: DocumentInstallStatus, percent: Int = 0) =
            (control.progress as net.bible.sharedcore.event.EventSource<DocumentStatus>).emit(DocumentStatus(docId, status, percent))

        private val queue: Any
            get() = control.javaClass.getDeclaredField("downloadQueue").apply { isAccessible = true }.get(control)

        private val requestsField get() = queue.javaClass.getDeclaredField("requests").apply { isAccessible = true }

        /** The documents whose transfer is running, as the queue of [control] knows them. */
        val transfers = Transfers()

        @Suppress("UNCHECKED_CAST")
        inner class Transfers {
            private val requests get() = requestsField.get(queue) as MutableMap<String, Any>

            operator fun plusAssign(docId: String) {
                requests[docId] = Class.forName(queue.javaClass.name + "\$Request").declaredConstructors
                    .single { it.parameterCount == 2 }
                    .apply { isAccessible = true }.newInstance("server", kotlin.time.TimeSource.Monotonic.markNow() as Any)
            }

            operator fun minusAssign(docId: String) { requests.remove(docId) }
        }

        /** The documents whose last download failed, as the queue of [control] knows them. */
        @Suppress("UNCHECKED_CAST")
        val failedTransfers: MutableSet<String> get() {
            return queue.javaClass.getDeclaredField("downloadError").apply { isAccessible = true }.get(queue) as MutableSet<String>
        }

        /**
         * What happens during the transfer of a document, by docId: it runs once, between the request of the download and
         * its return. A document without one fails, for no repository is reachable.
         */
        val scriptedTransfers = mutableMapOf<String, () -> Unit>()

        /** Lets [scriptedTransfers] run: the queue finds a requested document in itself, once. */
        fun runScriptedTransfers() {
            requestsField.set(queue, object : HashMap<String, Any>() {
                override fun containsKey(key: String): Boolean {
                    val transfer = (if (key in requested) scriptedTransfers.remove(key) else null)
                        ?: return super.containsKey(key)
                    // On its own thread, like a real one: the page then hears of each event before the next.
                    kotlin.concurrent.thread { transfer() }.join()
                    return true
                }
            })
        }

        /** The transfer of [book] succeeds: it is installed. */
        fun installs(book: Book) {
            scriptedTransfers[book.repoIdentity] = {
                org.crosswire.jsword.book.Books.installed().addBook(book)
                event(book.repoIdentity, DocumentInstallStatus.INSTALLED, 100)
            }
        }

        /**
         * An automatic run (Easy start, "Download again", interrupted installs) for (initials, repository) pairs. Answers the
         * add-ons it skipped for want of their Bible.
         */
        fun request(vararg documents: Pair<String, String>): List<String> = host.downloadRequestedBooks(
            documents.map { (initials, repository) ->
                net.bible.android.database.SwordDocumentInfo(
                    initials = initials, repository = repository, language = "en", abbreviation = "", name = "",
                )
            },
        ).map { it.initials }

        /** The arm's own entry for an automatic run, with its bookkeeping. The test thread is Main. */
        fun autoDownload(initials: String, repository: String) {
            val documentIds = net.bible.sharedcore.platform.AppJson.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(net.bible.android.database.SwordDocumentInfo.serializer()),
                listOf(
                    net.bible.android.database.SwordDocumentInfo(
                        initials = initials, repository = repository, language = "en", abbreviation = "", name = "",
                    ),
                ),
            )
            val run = DownloadHost::class.java.declaredMethods.single { it.name == "handleAutoDownloadExtras" }
                .apply { isAccessible = true }
            kotlinx.coroutines.runBlocking {
                kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Unit> { run.invoke(host, documentIds, false, it) }
            }
        }

        /** A transfer that another request started is running; [endTransfer] ends it. */
        fun startTransfer(docId: String) {
            transfers += docId
            event(docId, DocumentInstallStatus.BEING_INSTALLED, 10)
        }

        /** A transfer in [transfers], started elsewhere, is over; [installed] is what it installed. */
        @Suppress("UNCHECKED_CAST")
        fun endTransfer(docId: String, installed: Book? = null) {
            installed?.let { org.crosswire.jsword.book.Books.installed().addBook(it) }
            transfers -= docId
            val queue = control.javaClass.getDeclaredField("downloadQueue").apply { isAccessible = true }.get(control)
            val finished = queue.javaClass.getDeclaredField("finished").apply { isAccessible = true }.get(queue)
            (finished as kotlinx.coroutines.flow.MutableStateFlow<Int>).value++
        }

        val question get() = controller.dialog.value as net.bible.sharedcore.navigation.DocumentSelectionDialog.ConfirmDownload
    }

    /**
     * The host with the catalogue [books], run on the test thread. No repository is reachable, so a download fails
     * right after it was requested, unless [DownloadPage.scriptedTransfers] has it.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun downloadPage(
        vararg books: Book,
        pendingInstalls: PendingRepoInstalls? = null,
        test: DownloadPage.() -> Unit,
    ) {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val toasts = java.util.concurrent.CopyOnWriteArrayList<String?>()
        val subscription = net.bible.android.control.event.UserMessages.messages.subscribe {
            if (it is net.bible.android.control.event.UserMessage.Toast) toasts += it.text
        }
        try {
            val requested = mutableListOf<String>()
            val installedBefore = org.crosswire.jsword.book.Books.installed().getBooks().toSet()
            lateinit var page: DownloadPage
            val environment = Proxy.newProxyInstance(
                javaClass.classLoader, arrayOf(net.bible.sharedcore.platform.AppEnvironment::class.java),
            ) { _, m, _ ->
                when (m.name) {
                    "getVersionNumber" -> {
                        val action = page.duringReload
                        page.duringReload = {}
                        action()
                        1000L
                    }
                    else -> error("no repository in this test (${m.name})")
                }
            } as net.bible.sharedcore.platform.AppEnvironment
            val control = net.bible.android.control.download.DownloadControl(unused(), unused(), environment, pendingInstalls)
            // The host has no seam that sees a request; DownloadControl itself records the name of each one.
            control.javaClass.getDeclaredField("documentNames").apply { isAccessible = true }
                .set(control, object : HashMap<String, String>() {
                    override fun put(key: String, value: String): String? { requested += key; return super.put(key, value) }
                })
            val testShell = object : HostShell by shell {
                override val hostScope = CoroutineScope(Job() + Dispatchers.Unconfined)
            }
            val host = host(IntSettings(), hostShell = testShell, downloadControlProvider = { control }, environment = environment)
            val controller = host.downloadControllerFor(DocTypeFilter.ALL)
            val catalogue = books.toList()
            page = DownloadPage(controller, host, control, catalogue, grouping(catalogue), toasts, requested)
            page.runScriptedTransfers()
            page.reload()
            val stopProgress = host.subscribeDownloadProgress()
            page.start()
            page.leave = { page.stop(); stopProgress(); testShell.hostScope.coroutineContext[Job]?.cancel() }
            try { page.test() } finally {
                page.stop(); stopProgress()
                // What the scripted transfers installed.
                val installed = org.crosswire.jsword.book.Books.installed()
                installed.getBooks().filter { it !in installedBefore }.forEach { installed.removeBook(it) }
            }
        } finally {
            subscription.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun confirmingABibleDownloadsItsStrongsAddonToo() = downloadPage(bibleBook("R1"), addonBook("R1")) {
        controller.select("R1--TestBible")
        assertEquals("Download “Orchard &lt;Bible&gt;”?", question.message)
        assertEquals(
            net.bible.sharedcore.navigation.DownloadExtra("R1--TestStrongs", "Also download Strong's numbers", checked = true),
            question.extra,
        )
        installs(bibleBook("R1"))
        installs(addonBook("R1"))
        controller.confirmDialog()
        assertEquals(listOf("R1--TestBible", "R1--TestStrongs"), requested)
        assertEquals(DocInstallStatus.INSTALLED, rowOf("R1--TestStrongs").installStatus)
    }

    /** The Bible is installed, and then no repository is reachable. */
    @Test
    fun anAddonWhoseOwnDownloadCannotStartDoesNotStayWaiting() = downloadPage(bibleBook("R1"), addonBook("R1")) {
        controller.select("R1--TestBible")
        installs(bibleBook("R1"))
        val heard = mutableListOf<DocumentInstallStatus>()
        val subscription = progress.subscribe { if (it.id == "R1--TestStrongs") heard += it.documentInstallStatus }
        controller.confirmDialog()
        subscription.cancel()
        assertEquals(listOf("R1--TestBible", "R1--TestStrongs"), requested)
        assertEquals(
            listOf(DocumentInstallStatus.BEING_INSTALLED, DocumentInstallStatus.INSTALL_CANCELLED, DocumentInstallStatus.NOT_INSTALLED),
            heard, "the activity list drops its row at the cancel",
        )
        assertEquals(DocInstallStatus.NOT_INSTALLED, rowOf("R1--TestStrongs").installStatus)
        assertEquals(listOf<String?>(iosStrings("en").errorDownloading), toasts)
        controller.select("R1--TestStrongs", "R1--TestBible")
        assertEquals("Download “TestStrongs”?", question.message, "it can be tried again")
    }

    /** No repository is reachable, so the Bible fails. */
    @Test
    fun whenTheBiblesDownloadFailsTheAddonIsNotDownloaded() = downloadPage(bibleBook("R1"), addonBook("R1")) {
        for (ask in listOf({ controller.select("R1--TestBible") }, { controller.select("R1--TestStrongs", "R1--TestBible") })) {
            requested.clear()
            toasts.clear()
            ask()
            controller.confirmDialog()
            assertEquals(listOf("R1--TestBible"), requested)
            assertEquals(listOf<String?>(iosStrings("en").errorDownloading), toasts, "one error")
            assertEquals(DocInstallStatus.NOT_INSTALLED, rowOf("R1--TestStrongs").installStatus)
        }
    }

    @Test
    fun aCancelledBibleTakesItsAddonWithIt() = downloadPage(bibleBook("R1"), addonBook("R1"), bibleBook("R1", initials = "Other")) {
        startTransfer("R1--TestBible")
        controller.select("R1--TestStrongs", "R1--TestBible")
        controller.confirmDialog()
        assertEquals(DocInstallStatus.BEING_INSTALLED, rowOf("R1--TestStrongs").installStatus)
        event("R1--TestBible", DocumentInstallStatus.INSTALL_CANCELLED)
        endTransfer("R1--TestBible")
        assertEquals(emptyList(), requested)
        event("R1--Other", DocumentInstallStatus.BEING_INSTALLED, 5)
        assertEquals(DocInstallStatus.NOT_INSTALLED, rowOf("R1--TestStrongs").installStatus)
    }

    @Test
    fun anAddonTappedWhileItsBibleIsBeingDownloadedWaitsForIt() =
        downloadPage(bibleBook("R1"), bibleBook("R2"), addonBook("R1")) {
            startTransfer("R2--TestBible")
            controller.select("R1--TestStrongs", "R1--TestBible")
            assertEquals("Download “TestStrongs”?", question.message, "the Bible is on its way: nothing to ask about it")
            controller.confirmDialog()
            assertEquals(emptyList(), requested)
            assertEquals(DocInstallStatus.BEING_INSTALLED, rowOf("R1--TestStrongs").installStatus)
            installs(addonBook("R1"))
            endTransfer("R2--TestBible", installed = bibleBook("R2"))
            assertEquals(listOf("R1--TestStrongs"), requested)
            assertEquals(DocInstallStatus.INSTALLED, rowOf("R1--TestStrongs").installStatus)
        }

    /** The Bible's transfer fails while the question about the add-on alone is open. */
    @Test
    fun anAddonWhoseBibleFailedDuringTheQuestionAsksForBoth() = downloadPage(bibleBook("R1"), addonBook("R1")) {
        startTransfer("R1--TestBible")
        controller.select("R1--TestStrongs", "R1--TestBible")
        event("R1--TestBible", DocumentInstallStatus.INSTALL_CANCELLED)
        endTransfer("R1--TestBible")
        controller.confirmDialog()
        assertEquals("Download “Orchard &lt;Bible&gt;” as well?", question.message)
        assertEquals(emptyList(), requested)
    }

    @Test
    fun leavingThePageDoesNotBreakTheChain() = downloadPage(bibleBook("R1"), addonBook("R1")) {
        startTransfer("R1--TestBible")
        controller.select("R1--TestStrongs", "R1--TestBible")
        controller.confirmDialog()
        leave()
        endTransfer("R1--TestBible", installed = bibleBook("R1"))
        assertEquals(listOf("R1--TestStrongs"), requested)
    }

    /** The add-on's row under its Bible: what the list draws, unlike [rowOf]. */
    private fun DownloadPage.subRow() = controller.displayed.value.single { it.parentDocId != null }

    @Test
    fun theSubRowIsMarkedAsWaitingUntilItsOwnTransferStarts() = downloadPage(bibleBook("R1"), addonBook("R1")) {
        startTransfer("R1--TestBible")
        controller.select("R1--TestStrongs", "R1--TestBible")
        controller.confirmDialog()
        assertEquals(DocInstallStatus.BEING_INSTALLED to true, subRow().let { it.installStatus to it.waiting })
        reload()
        assertEquals(DocInstallStatus.BEING_INSTALLED to true, subRow().let { it.installStatus to it.waiting }, "read from the catalogue")
        var transferring: Pair<DocInstallStatus, Boolean>? = null
        scriptedTransfers["R1--TestStrongs"] = {
            event("R1--TestStrongs", DocumentInstallStatus.BEING_INSTALLED)
            transferring = subRow().let { it.installStatus to it.waiting }
        }
        endTransfer("R1--TestBible", installed = bibleBook("R1"))
        assertEquals(DocInstallStatus.BEING_INSTALLED to false, transferring)
    }

    @Test
    fun theWaitingAddonIsCancelledFromItsRow() = downloadPage(bibleBook("R1"), addonBook("R1")) {
        startTransfer("R1--TestBible")
        controller.select("R1--TestStrongs", "R1--TestBible")
        controller.confirmDialog()
        host.cancelDownload("R1--TestStrongs")
        assertEquals(DocInstallStatus.NOT_INSTALLED, rowOf("R1--TestStrongs").installStatus)
        assertEquals(false, subRow().waiting)
        endTransfer("R1--TestBible", installed = bibleBook("R1"))
        assertEquals(emptyList(), requested)
    }

    @Test
    fun anAutomaticRunDownloadsTheAddonAfterItsBibleWhateverTheOrder() =
        downloadPage(bibleBook("R1"), addonBook("R1"), bibleBook("R1", initials = "Other")) {
            installs(bibleBook("R1"))
            request("TestStrongs" to "R1", "Other" to "", "TestBible" to "R1")
            assertEquals(listOf("R1--Other", "R1--TestBible", "R1--TestStrongs"), requested)
        }

    @Test
    fun anAutomaticRunSkipsTheAddonWhenItsBibleFails() = downloadPage(bibleBook("R1"), addonBook("R1")) {
        request("TestStrongs" to "R1", "TestBible" to "R1")
        assertEquals(listOf("R1--TestBible"), requested)
    }

    @Test
    fun anAutomaticRunSkipsAnAddonWithoutItsBibleAndTakesItWhenTheBibleIsInstalled() =
        downloadPage(bibleBook("R1"), addonBook("R1")) {
            assertEquals(listOf("TestStrongs"), request("TestStrongs" to "R1"))
            assertEquals(emptyList(), requested)
            withInstalled(bibleBook("R1")) {
                assertEquals(emptyList(), request("TestStrongs" to "R1"))
                assertEquals(listOf("R1--TestStrongs"), requested)
            }
        }

    /** Remembered requests, and the threads that touched them. */
    private class PendingPrefs : net.bible.sharedcore.settings.DeviceLocalPrefs {
        private val values = java.util.concurrent.ConcurrentHashMap<String, String>()
        val threads = java.util.concurrent.CopyOnWriteArrayList<Thread>()
        override fun getString(key: String, default: String?): String? { threads += Thread.currentThread(); return values[key] ?: default }
        override fun setString(key: String, value: String) { threads += Thread.currentThread(); values[key] = value }
        override fun setStringDurably(key: String, value: String) = setString(key, value)
        override fun remove(key: String) { threads += Thread.currentThread(); values.remove(key) }
        override fun getBoolean(key: String, default: Boolean) = default
        override fun setBoolean(key: String, value: Boolean) = Unit
    }

    /**
     * On iOS a thread that writes there waits for Main while it holds the store's lock, so Main must not enter the store
     * (#3973). The two ways to forget a request are run one by one: after the first the coroutine is on another thread anyway.
     */
    @Test
    fun anAutomaticRunForgetsRequestsOffTheMainThread() {
        val touchedByMain = mutableListOf<String>()
        for ((why, initials) in listOf("its Bible is not requested" to "TestStrongs", "no repository offers it" to "Gone")) {
            val prefs = PendingPrefs()
            val pending = PendingRepoInstalls(prefs)
            downloadPage(addonBook("R1"), bibleBook("R1", initials = "Other"), pendingInstalls = pending) {
                pending.add(PendingRepoInstall("R1", initials))
                prefs.threads.clear()
                leave() // the notice about it needs the database
                autoDownload(initials, "R1")
                if (Thread.currentThread() in prefs.threads) touchedByMain += why
                assertEquals(emptyList(), pending.interrupted { false }, why)
            }
        }
        assertEquals(emptyList(), touchedByMain)
    }

    /** The database knows only what has been installed once. */
    @Test
    fun aDocumentThatWasNotDownloadedIsAlwaysNamed() {
        val catalogue = listOf(addonBook("R1", "Description=Numbers"))
        val names = listOf("Known", "TestStrongs", "Gone").map { initials ->
            notDownloadedName(initials, installedName = "Known Bible".takeIf { initials == "Known" }, catalogue)
        }
        assertEquals(listOf("Known Bible", catalogue.single().name, "Gone"), names)
    }

    @Test
    fun uncheckingDownloadsOnlyTheBible() = downloadPage(bibleBook("R1"), addonBook("R1")) {
        controller.select("R1--TestBible")
        controller.setDownloadExtra(false)
        controller.confirmDialog()
        assertEquals(listOf("R1--TestBible"), requested)
    }

    @Test
    fun aDocumentWithoutAnAddonAsksAsBefore() = downloadPage(bibleBook("R1"), addonBook("R1", "AndBibleMinimumVersion=1001")) {
        controller.select("R1--TestBible")
        assertNull(question.extra, "the add-on needs a newer app")
        controller.confirmDialog()
        assertEquals(listOf("R1--TestBible"), requested)
    }

    @Test
    fun anAddonWithoutItsBibleAsksToDownloadBoth() =
        downloadPage(bibleBook("R1", "Version=2.0"), bibleBook("R2", "Version=1.0"), addonBook("R1")) {
            controller.select("R1--TestStrongs", parentDocId = "R2--TestBible")
            assertEquals("Download “Orchard &lt;Bible&gt;” as well?", question.message)
            assertEquals("The Strong's numbers need this Bible.", question.detail)
            assertNull(question.extra)
            controller.dismissDialog()
            assertEquals(emptyList(), requested, "Cancel downloads nothing")
            controller.select("R1--TestStrongs", parentDocId = "R2--TestBible")
            installs(bibleBook("R2", "Version=1.0"))
            controller.confirmDialog()
            assertEquals(listOf("R2--TestBible", "R1--TestStrongs"), requested)
        }

    @Test
    fun withoutATappedBibleTheNewestIsTakenWhenTheAddonsRepositoryHasNone() =
        downloadPage(bibleBook("R1", "Version=1.9"), bibleBook("R2", "Version=1.10"), addonBook("R3")) {
            controller.select("R3--TestStrongs")
            installs(bibleBook("R2", "Version=1.10"))
            controller.confirmDialog()
            assertEquals(listOf("R2--TestBible", "R3--TestStrongs"), requested)
        }

    @Test
    fun anAddonWhoseBibleIsInNoRepositoryIsNotListed() =
        // A pseudo book is only a notice that the translation is not available.
        downloadPage(bibleBook("Not Available", "AndBiblePseudoBook=1"), bibleBook("R1", initials = "Other"), addonBook("R1")) {
            for (type in listOf(DocTypeFilter.ALL, DocTypeFilter.BIBLE, DocTypeFilter.ADDON)) {
                controller.setTypeFilter(type)
                assertEquals(emptyList(), controller.displayed.value.filter { it.initials == "TestStrongs" }, "$type")
            }
        }

    @Test
    fun aBibleRowCarriesWhatItsAddonNeedsToKnow() {
        val bible = bibleBook("R1", "Version=1.0")
        val newer = bibleBook("R2", "Version=1.1")
        val ranks = addonVersionRanks(listOf(newer, bible, addonBook("R1"), bibleBook("R1", "Version=1.0", initials = "Other")))
        assertEquals(setOf("R1--TestBible", "R2--TestBible", "R1--TestStrongs"), ranks.keys)
        fun rowOf(book: Book, installed: Book? = null) =
            row(book.repoIdentity, english).withStrongsAddon(book, installed, ranks) { 1000L }
        assertEquals(listOf(0, 1), listOf(rowOf(bible), rowOf(newer)).map { it.addonVersionRank })
        assertEquals(true, rowOf(bible, installed = newer).installedFromOtherRepo)
        assertEquals(false, rowOf(bible, installed = bible).installedFromOtherRepo)
        assertEquals(false, rowOf(bible).placeholder)
        assertEquals(true, rowOf(bibleBook("Not Available", "AndBiblePseudoBook=1")).placeholder)
    }

    private fun withInstalled(book: Book, test: () -> Unit) {
        val books = org.crosswire.jsword.book.Books.installed()
        books.addBook(book)
        try { test() } finally { books.removeBook(book) }
    }

    private fun DownloadPage.rowOf(docId: String) = controller.documents.value.single { it.docId == docId }

    @Test
    fun aRowTellsWhetherTheModuleIsInstalled() = withInstalled(bibleBook("R1", "Version=1.0")) {
        downloadPage(bibleBook("R1", "Version=1.0"), bibleBook("R2", "Version=1.0"), addonBook("R1")) {
            assertEquals(listOf(true, true, false), controller.documents.value.map { it.installed })
        }
    }

    /** The installed Bible has no module files here, so like the only installed Bible it cannot be deleted. */
    @Test
    fun aBibleWhoseUpdateFailedOnThisPageIsStillInstalled() =
        downloadPage(bibleBook("R1", "Version=1.0"), addonBook("R1")) {
            fun progress(status: DocInstallStatus) = applyProgress(
                mapOf("R1--TestBible" to net.bible.android.view.activity.download.RowDownloadStatus(status, 0)),
            )
            progress(DocInstallStatus.ERROR_DOWNLOADING)
            assertEquals(false, rowOf("R1--TestBible").installed, "a failed first download")
            withInstalled(bibleBook("R1", "Version=1.0")) {
                progress(DocInstallStatus.INSTALLED)
                progress(DocInstallStatus.ERROR_DOWNLOADING)
                val bible = rowOf("R1--TestBible")
                assertEquals(DocInstallStatus.ERROR_DOWNLOADING to false, bible.installStatus to bible.canDelete)
                assertEquals(true, bible.installed)
                controller.select("R1--TestStrongs", parentDocId = "R1--TestBible")
                assertEquals("Download “TestStrongs”?", question.message)
            }
        }

    /** Every progress event delivers all the statuses the page knows, so they must not outlive the catalogue they belong to. */
    @Test
    fun aDeletedAddonStaysDeletedWhenAnotherDocumentIsDownloaded() = withInstalled(bibleBook("R1", "Version=1.0")) {
        downloadPage(bibleBook("R1", "Version=1.0"), addonBook("R1", "Version=1.0"), bibleBook("R1", initials = "Other")) {
            withInstalled(addonBook("R1", "Version=1.0")) {
                event("R1--TestStrongs", DocumentInstallStatus.INSTALLED, 100)
                assertEquals(DocInstallStatus.INSTALLED, rowOf("R1--TestStrongs").installStatus)
            }
            reload()
            assertEquals(DocInstallStatus.NOT_INSTALLED, rowOf("R1--TestStrongs").installStatus)

            event("R1--Other", DocumentInstallStatus.BEING_INSTALLED, 5)

            assertEquals(DocInstallStatus.BEING_INSTALLED to 5, rowOf("R1--Other").let { it.installStatus to it.percentDone })
            assertEquals(DocInstallStatus.NOT_INSTALLED, rowOf("R1--TestStrongs").installStatus)
            controller.select("R1--TestBible")
            assertEquals("R1--TestStrongs", question.extra?.docId, "the numbers are offered again")
        }
    }

    @Test
    fun anInstallThatFinishesWhileTheCatalogueReloadsIsShown() =
        downloadPage(bibleBook("R1", "Version=1.0"), addonBook("R1", "AndBibleMinimumVersion=1")) {
            withInstalled(bibleBook("R1", "Version=1.0")) {
                // The Bible's row is mapped before the add-on's, so it does not know of the install yet.
                org.crosswire.jsword.book.Books.installed().removeBook(bibleBook("R1", "Version=1.0"))
                duringReload = {
                    org.crosswire.jsword.book.Books.installed().addBook(bibleBook("R1", "Version=1.0"))
                    event("R1--TestBible", DocumentInstallStatus.INSTALLED, 100)
                }
                reload()
                val bible = rowOf("R1--TestBible")
                assertEquals(DocInstallStatus.INSTALLED to true, bible.installStatus to bible.installed)
            }
        }

    /** The last event of a transfer comes just before it leaves the queue, so a reload can start between the two. */
    @Test
    fun aTransferWhoseLastEventCameBeforeTheReloadIsNotShownAsRunning() =
        downloadPage(bibleBook("R1", "Version=1.0"), addonBook("R1", "AndBibleMinimumVersion=1")) {
            transfers += "R1--TestBible"
            withInstalled(bibleBook("R1", "Version=1.0")) {
                event("R1--TestBible", DocumentInstallStatus.INSTALLED, 100)
                duringReload = { transfers -= "R1--TestBible" }
                reload()
                assertEquals(DocInstallStatus.INSTALLED, rowOf("R1--TestBible").installStatus)
            }
        }

    /** The page does not hear of the transfers while the app is in the background or another page is on top of it. */
    @Test
    fun aTransferThatFinishedWhileThePageWasAwayIsNotShownAsRunningAgain() =
        downloadPage(bibleBook("R1", "Version=1.0"), bibleBook("R1", initials = "Other")) {
            transfers += "R1--TestBible"
            event("R1--TestBible", DocumentInstallStatus.BEING_INSTALLED, 42)
            stop()
            transfers -= "R1--TestBible"
            withInstalled(bibleBook("R1", "Version=1.0")) {
                start()
                assertEquals(DocInstallStatus.INSTALLED, rowOf("R1--TestBible").installStatus)
                event("R1--Other", DocumentInstallStatus.BEING_INSTALLED, 5)
                assertEquals(DocInstallStatus.BEING_INSTALLED, rowOf("R1--Other").installStatus)
                assertEquals(DocInstallStatus.INSTALLED, rowOf("R1--TestBible").installStatus)
            }
        }

    /** Every progress event delivers all the statuses the page knows, also those of the transfers that are over. */
    @Test
    fun aCancelledUpdateStaysAvailableWhenAnotherDocumentIsDownloaded() = withInstalled(bibleBook("R1", "Version=1.0")) {
        downloadPage(bibleBook("R1", "Version=2.0"), bibleBook("R1", initials = "Other")) {
            var lastShown: DocInstallStatus? = null
            scriptedTransfers["R1--TestBible"] = {
                event("R1--TestBible", DocumentInstallStatus.BEING_INSTALLED, 10)
                event("R1--TestBible", DocumentInstallStatus.INSTALL_CANCELLED)
                lastShown = rowOf("R1--TestBible").installStatus
            }
            controller.select("R1--TestBible")
            controller.confirmDialog()
            assertEquals(DocInstallStatus.INSTALL_CANCELLED, lastShown, "the transfer ran")
            assertEquals(DocInstallStatus.UPGRADE_AVAILABLE, rowOf("R1--TestBible").installStatus)

            event("R1--Other", DocumentInstallStatus.BEING_INSTALLED, 5)

            assertEquals(DocInstallStatus.BEING_INSTALLED, rowOf("R1--Other").installStatus)
            assertEquals(DocInstallStatus.UPGRADE_AVAILABLE, rowOf("R1--TestBible").installStatus)
        }
    }

    /** The last event of a transfer comes just before it leaves the queue; a second request returns at once meanwhile. */
    @Test
    fun aSecondRequestDoesNotLoseTheEndOfTheRunningTransfer() =
        downloadPage(bibleBook("R1", "Version=1.0"), bibleBook("R1", initials = "Other")) {
            transfers += "R1--TestBible"
            withInstalled(bibleBook("R1", "Version=1.0")) {
                event("R1--TestBible", DocumentInstallStatus.INSTALLED, 100)
                controller.requestDownloadConfirm("R1--TestBible", "confirm")
                controller.confirmDialog()
                transfers -= "R1--TestBible"
                event("R1--Other", DocumentInstallStatus.BEING_INSTALLED, 5)
                assertEquals(DocInstallStatus.INSTALLED, rowOf("R1--TestBible").installStatus)
            }
        }

    /** Two deletions, one right after the other: the catalogue is loaded again after each. */
    @Test
    fun anOlderReloadThatFinishesLastDoesNotBringADeletedBibleBack() {
        val bible = bibleBook("R1", "Version=1.0")
        downloadPage(bible, addonBook("R1", "AndBibleMinimumVersion=1")) {
            val installed = org.crosswire.jsword.book.Books.installed()
            installed.addBook(bible)
            try {
                lateinit var newer: Thread
                // The older reload has mapped the Bible's row, as installed, when the Bible is deleted.
                duringReload = {
                    installed.removeBook(bible)
                    newer = kotlin.concurrent.thread { reload() }
                    // It must not get past the older one; give it the time to do so.
                    newer.join(1000)
                }
                reload()
                newer.join()
                assertEquals(DocInstallStatus.NOT_INSTALLED to false, rowOf("R1--TestBible").let { it.installStatus to it.installed })
            } finally {
                if (installed.getBook("TestBible") != null) installed.removeBook(bible)
            }
        }
    }

    @Test
    fun aDownloadThatStartsAndFinishesWhileTheCatalogueReloadsIsShown() {
        val bible = bibleBook("R1", "Version=1.0")
        val installed = org.crosswire.jsword.book.Books.installed()
        downloadPage(bible, addonBook("R1", "AndBibleMinimumVersion=1")) {
            scriptedTransfers["R1--TestBible"] = {
                installed.addBook(bible)
                event("R1--TestBible", DocumentInstallStatus.INSTALLED, 100)
            }
            // The Bible's row is mapped before the add-on's, so it does not know of the install yet.
            duringReload = {
                controller.requestDownloadConfirm("R1--TestBible", "confirm")
                controller.confirmDialog()
            }
            try {
                reload()
                assertEquals(emptyMap(), scriptedTransfers, "the transfer ran")
                assertEquals(DocInstallStatus.INSTALLED to true, rowOf("R1--TestBible").let { it.installStatus to it.installed })
            } finally {
                if (installed.getBook("TestBible") != null) installed.removeBook(bible)
            }
        }
    }

    @Test
    fun anInstalledAddonWithoutItsBibleAsksTheOrdinaryQuestion() = withInstalled(addonBook("R1", "Version=1.0")) {
        downloadPage(bibleBook("R1"), addonBook("R1", "Version=1.1")) {
            controller.select("R1--TestStrongs", parentDocId = "R1--TestBible")
            assertEquals("Download “TestStrongs”?", question.message)
            controller.confirmDialog()
            assertEquals(listOf("R1--TestStrongs"), requested)
        }
    }

    // --- Add-ons that need a newer app than this one, 1000 (#3576) ---

    private fun fontBook(minimum: String?, repo: String = "R1", version: String = "1.0") = confBook(
        "TestFont", "Version=$version",
        *listOfNotNull(minimum?.let { "AndBibleMinimumVersion=$it" }).toTypedArray(), repo = repo,
    )

    /** The whole catalogue, whatever the filters. */
    private val DownloadPage.catalogueIds get() = controller.documents.value.map { it.docId }

    /** The supported add-on shows that the filter or search would have found the other ones too. */
    @Test
    fun anAddonForANewerAppIsNotListedWhateverTheFilter() = downloadPage(
        fontBook("1001"), addonBook("R1", "AndBibleMinimumVersion=1001"), bibleBook("R1"),
        confBook("TestSupported", "AndBibleMinimumVersion=1000"),
    ) {
        val listed = { controller.displayed.value.map { it.docId }.toSet() }
        for (filter in DocTypeFilter.entries) {
            controller.setTypeFilter(filter)
            assertEquals(emptySet(), listed() - setOf("R1--TestBible", "R1--TestSupported"), "$filter")
        }
        controller.setTypeFilter(DocTypeFilter.ADDON)
        assertEquals(setOf("R1--TestSupported"), listed())
        controller.setQuery("Test")
        assertEquals(setOf("R1--TestBible", "R1--TestSupported"), listed())
        controller.setQuery("")
        controller.setLanguage(english)
        assertEquals(setOf("R1--TestSupported"), listed())
    }

    @Test
    fun anInstalledStrongsAddonForANewerAppIsUnderItsBibleAndGetsNoUpdate() =
        withInstalled(addonBook("R1", "Version=1.0")) {
            downloadPage(bibleBook("R1"), addonBook("R1", "Version=2.0", "AndBibleMinimumVersion=1001")) {
                assertEquals(listOf("R1--TestBible", "R1--TestStrongs"), controller.displayed.value.map { it.docId })
                val sub = controller.displayed.value.last()
                assertEquals("R1--TestBible" to DocInstallStatus.INSTALLED, sub.parentDocId to sub.installStatus)
                controller.select(sub.docId, sub.parentDocId)
                assertEquals(listOf<String?>(iosStrings("en").addonNeedsNewerApp), toasts)
                assertEquals(emptyList(), requested)
            }
        }

    @Test
    fun anAddonForThisOrAnOlderAppOrWithoutAMinimumIsListed() {
        for (minimum in listOf("1000", "999", null)) downloadPage(fontBook(minimum)) {
            assertEquals(listOf("R1--TestFont"), catalogueIds, "$minimum")
        }
    }

    @Test
    fun anAddonWithAMalformedMinimumIsNotListed() {
        for (minimum in listOf("beta", "1.5", "99999999999999999999")) downloadPage(bibleBook("R1"), fontBook(minimum)) {
            assertEquals(listOf("R1--TestBible"), catalogueIds, minimum)
        }
    }

    /** The key means nothing in a document that is not an add-on. */
    @Test
    fun aBibleWithAMinimumIsListed() = downloadPage(bibleBook("R1", "AndBibleMinimumVersion=1001")) {
        assertEquals(listOf("R1--TestBible"), catalogueIds)
    }

    @Test
    fun anInstalledAddonKeepsItsRowButIsOfferedNoVersionForANewerApp() {
        for (minimum in listOf("1001", "beta")) withInstalled(fontBook("999")) {
            downloadPage(fontBook(minimum, version = "2.0")) {
                assertEquals(DocInstallStatus.INSTALLED to true, rowOf("R1--TestFont").let { it.installStatus to it.installed })
                controller.select("R1--TestFont")
                assertEquals(net.bible.sharedcore.navigation.DocumentSelectionDialog.None, controller.dialog.value)
                assertEquals(emptyList(), requested)
                assertEquals(listOf<String?>(iosStrings("en").addonNeedsNewerApp), toasts)
            }
        }
    }

    @Test
    fun anotherRepositorysCopyForANewerAppIsNotOfferedOverTheInstalledOne() = withInstalled(fontBook("999")) {
        downloadPage(fontBook("1001", repo = "R2", version = "2.0")) {
            assertEquals(DocInstallStatus.INSTALLED, rowOf("R2--TestFont").installStatus)
        }
    }

    @Test
    fun anInstalledAddonIsOfferedAnUpdateThisAppSupports() = withInstalled(fontBook("999")) {
        downloadPage(fontBook("1000", version = "2.0")) {
            assertEquals(DocInstallStatus.UPGRADE_AVAILABLE, rowOf("R1--TestFont").installStatus)
        }
    }

    @Test
    fun theRowOfADeletedAddonForANewerAppGoesAway() = downloadPage(bibleBook("R1"), fontBook("1001")) {
        withInstalled(fontBook("1001")) {
            reload()
            assertEquals(setOf("R1--TestBible", "R1--TestFont"), catalogueIds.toSet())
        }
        reload()
        assertEquals(listOf("R1--TestBible"), catalogueIds)
    }

    /** Easy start, downloading earlier documents again and continuing interrupted installs ask by initials. */
    @Test
    fun anAutomaticDownloadDoesNotFindAnAddonForANewerApp() = withInstalled(fontBook("999")) {
        downloadPage(fontBook("1001", version = "2.0"), fontBook("1000", repo = "R2")) {
            assertNull(host.findBookByInitials("TestFont", "R1"))
            assertEquals("R2--TestFont", host.findBookByInitials("TestFont", null)?.repoIdentity)
        }
    }
}
