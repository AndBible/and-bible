package net.bible.sharedlogic.startup

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import net.bible.android.control.activity.ActivityTestStrings
import net.bible.android.control.speak.SpeakSettingsStore
import net.bible.android.platform.SuspendHttpTransport
import net.bible.sharedcore.http.DownloadHttp
import net.bible.sharedcore.http.DownloadResponse
import net.bible.sharedcore.http.HttpHeaders
import net.bible.sharedcore.http.HttpTextResult
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.service.cloudsync.DocumentSyncProvider
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import net.bible.sharedcore.cloud.DocumentSyncStarter
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedlogic.platform.AddonCatalog
import net.bible.sharedlogic.platform.AddonReadingPlan
import org.crosswire.common.progress.ProgressTexts
import org.crosswire.common.util.PropertyMap
import org.crosswire.common.util.Reporter
import org.crosswire.common.util.ReporterEvent
import org.crosswire.common.util.WebResource
import org.crosswire.jsword.book.sword.BookType
import org.crosswire.jsword.book.strongs.StrongsOverlays
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.dsl.onClose
import org.koin.mp.KoinPlatform
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SharedAppStartupTest {
    private val calls = mutableListOf<String>()
    private val reported = mutableListOf<ReporterEvent>()

    private class FakeHttp : DownloadHttp {
        override suspend fun head(url: String): HttpHeaders = error("unused")
        override suspend fun headers(url: String): HttpHeaders = error("unused")
        override suspend fun <T> open(url: String, idleTimeoutMs: Int?, block: suspend (DownloadResponse) -> T): T = error("unused")
        override suspend fun text(url: String): HttpTextResult = error("unused")
    }

    private val testModule = module {
        single<DownloadHttp> { FakeHttp() }
        single<SpeakSettingsStore> {
            object : SpeakSettingsStore {
                override fun load(): String? = null
                override fun save(json: String) {}
            }
        }
        single { OrderedLauncher(CoroutineScope(SupervisorJob() + Dispatchers.Default)) }
    }

    /**
     * "watcher" is recorded by the isSwordLoaded probe, which [SharedAppStartup.start] consults immediately before
     * resolving the book-install watcher; it answers false so the (heavy, Koin-resolved) watcher is not built.
     */
    private fun hooks() = StartupHooks(
        initialiseJSwordFolders = { calls += "folders" },
        koinModules = { calls += "koin"; listOf(testModule) },
        reportJSwordError = { reported += it },
        isSwordLoaded = { calls += "watcher"; false },
    )

    /** Started watchers stay on JSword's process-wide listener list, and their add-ons with [StrongsOverlays]. */
    private val watchers = mutableListOf<BookInstallWatcher>()
    private val savedStrongs = StrongsOverlays.provider

    @BeforeTest
    fun setUp() {
        // MyDocumentBookManager's initialiser touches Dispatchers.Main
        Dispatchers.setMain(UnconfinedTestDispatcher())
        stopKoin()
        SharedAppStartup.resetForTest()
    }

    @AfterTest
    fun tearDown() {
        org.crosswire.common.progress.ProgressTexts.reset()
        SharedAppStartup.resetForTest()
        watchers.forEach { org.crosswire.jsword.book.Books.installed().removeBooksListener(it.listener) }
        StrongsOverlays.provider = savedStrongs
        stopKoin()
        Dispatchers.resetMain()
    }

    @Test fun isolatedDeclarationFailureDoesNotPublishPartialKoin() {
        val failure = IllegalStateException("declaration failed")
        val actual = kotlin.test.assertFailsWith<IllegalStateException> {
            SharedAppStartup.start(StartupHooks({}, { listOf(testModule) },
                koinAppDeclaration = { throw failure }, reportJSwordError = {}, isSwordLoaded = { false }, isolateKoinPublication = true))
        }
        assertSame(failure, actual)
        kotlin.test.assertNull(KoinPlatform.getKoinOrNull())
        SharedAppStartup.start(hooks())
        assertNotNull(KoinPlatform.getKoin().get<DownloadHttp>())
    }

    @Test fun isolatedModuleConflictDoesNotPublishPartialDefinitions() {
        kotlin.test.assertFails {
            SharedAppStartup.start(StartupHooks({}, {
                listOf(module { single<String> { "first" } }, module { single<String> { "duplicate" } })
            }, koinAppDeclaration = { allowOverride(false) }, reportJSwordError = {}, isSwordLoaded = { false }, isolateKoinPublication = true))
        }
        kotlin.test.assertNull(KoinPlatform.getKoinOrNull())
        SharedAppStartup.start(hooks())
        assertNotNull(KoinPlatform.getKoin().get<DownloadHttp>())
    }

    @Test fun isolatedEagerFailureClosesOnlyItsCandidate() {
        var closed = 0
        val failure = IllegalStateException("eager failed")
        kotlin.test.assertFails {
            SharedAppStartup.start(StartupHooks({}, { listOf(module {
                single<String> { "owned resource" } onClose { closed++ }
                single<Int>(createdAtStart = true) { get<String>(); throw failure }
            }) }, reportJSwordError = {}, isSwordLoaded = { false }, isolateKoinPublication = true))
        }
        assertEquals(1, closed)
        kotlin.test.assertNull(KoinPlatform.getKoinOrNull())
    }

    @Test fun isolatedCleanupFailurePreservesOriginalEagerFailure() {
        val eagerFailure = IllegalStateException("original eager failure")
        val cleanupFailure = IllegalArgumentException("cleanup failure")
        var closes = 0
        val actual = kotlin.test.assertFails {
            SharedAppStartup.start(StartupHooks({}, { listOf(module {
                single<String> { "owned" } onClose { closes++; throw cleanupFailure }
                single<Int>(createdAtStart = true) { get<String>(); throw eagerFailure }
            }) }, reportJSwordError = {}, isSwordLoaded = { false }, isolateKoinPublication = true))
        }
        assertEquals(1, closes)
        assertTrue(generateSequence(actual) { it.cause }.any { it === eagerFailure })
        assertTrue(actual.suppressedExceptions.any { it === cleanupFailure })
        kotlin.test.assertNull(KoinPlatform.getKoinOrNull())
    }

    @Test fun isolatedPublicationConflictDoesNotCloseForeignGraph() {
        val foreign = org.koin.dsl.koinApplication { modules(module { single<String> { "foreign" } }) }
        var candidateCloses = 0
        var foreignCloses = 0
        foreign.modules(module { single<Long> { 1L } onClose { foreignCloses++ } })
        foreign.koin.get<Long>()
        try {
            kotlin.test.assertFails {
                SharedAppStartup.start(StartupHooks({}, { listOf(module {
                    single<String> { "candidate" } onClose { candidateCloses++ }
                    single<Int>(createdAtStart = true) {
                        get<String>()
                        org.koin.core.context.startKoin(foreign)
                        1
                    }
                }) }, reportJSwordError = {}, isSwordLoaded = { false }, isolateKoinPublication = true))
            }
            assertSame(foreign.koin, KoinPlatform.getKoin())
            assertEquals("foreign", foreign.koin.get<String>())
            assertEquals(1, candidateCloses)
            assertEquals(0, foreignCloses)
        } finally { stopKoin(); foreign.close() }
    }

    @Test fun isolatedFailedEagerRetryBuildsFreshModuleAndInstance() {
        var modules = 0
        var eager = 0
        var closes = 0
        val startupHooks = StartupHooks({}, {
            val attempt = ++modules
            listOf(testModule, module {
                single<String> { "resource-$attempt" } onClose { closes++ }
                single<Int>(createdAtStart = true) {
                    get<String>()
                    eager++
                    if (attempt == 1) error("first eager failed")
                    attempt
                }
            })
        }, reportJSwordError = {}, isSwordLoaded = { false }, isolateKoinPublication = true)
        kotlin.test.assertFails { SharedAppStartup.start(startupHooks) }
        kotlin.test.assertNull(KoinPlatform.getKoinOrNull())
        assertEquals(1, closes)
        SharedAppStartup.start(startupHooks)
        assertEquals(2, modules)
        assertEquals(2, eager)
        assertEquals(2, KoinPlatform.getKoin().get<Int>())
        assertEquals("resource-2", KoinPlatform.getKoin().get<String>())
        assertEquals(1, closes)
    }

    @Test fun isolatedEagerResolvesLocallyAndIsConstructedOnlyOnce() {
        var eager = 0
        SharedAppStartup.start(StartupHooks({}, { listOf(testModule, module {
            single<String> { "dependency" }
            single<Int>(createdAtStart = true) {
                kotlin.test.assertNull(KoinPlatform.getKoinOrNull(), "eager must finish before global publication")
                assertEquals("dependency", get<String>()); ++eager
            }
        }) }, reportJSwordError = {}, isSwordLoaded = { false }, isolateKoinPublication = true))
        assertEquals(1, eager)
        assertEquals(1, KoinPlatform.getKoin().get<Int>())
    }

    @Test fun isolatedPostPublicationFailureRetriesHooksWithoutReloadingGraph() {
        var modules = 0
        val startupHooks = StartupHooks({}, { modules++; listOf(module {
            single<DownloadHttp> { FakeHttp() }
            single { OrderedLauncher(CoroutineScope(SupervisorJob() + Dispatchers.Default)) }
        }) }, reportJSwordError = {}, isSwordLoaded = { false }, isolateKoinPublication = true)
        kotlin.test.assertFails { SharedAppStartup.start(startupHooks) } // SpeakSettingsStore missing after publication.
        val published = KoinPlatform.getKoin()
        org.koin.core.context.loadKoinModules(module { single<SpeakSettingsStore> {
            object : SpeakSettingsStore { override fun load(): String? = null; override fun save(json: String) {} }
        } })
        SharedAppStartup.start(startupHooks)
        assertSame(published, KoinPlatform.getKoin())
        assertEquals(1, modules)
    }

    /** Android writes these into the crash guard's breadcrumb (#4403): each must be named before its work begins. */
    @Test
    fun start_names_each_step_before_it_runs() {
        val events = mutableListOf<String>()
        SharedAppStartup.start(StartupHooks(
            initialiseJSwordFolders = { events += "(folders)" },
            koinModules = { events += "(koin)"; listOf(testModule) },
            reportJSwordError = {},
            isSwordLoaded = { events += "(watcher)"; false },
            onStep = { events += it },
        ))
        assertEquals(
            listOf("folders", "(folders)", "koin", "(koin)", "koin-services", "install-watcher", "(watcher)", "activity-center"),
            events,
        )
    }

    @Test
    fun start_runs_hooks_in_order_and_starts_koin_once() {
        SharedAppStartup.start(hooks())
        assertEquals(listOf("folders", "koin", "watcher"), calls)
        val koin = KoinPlatform.getKoin()
        assertTrue(WebResource.transport is SuspendHttpTransport)

        calls.clear()
        SharedAppStartup.start(hooks())
        assertSame(koin, KoinPlatform.getKoin())
        assertEquals(listOf("folders", "watcher"), calls) // Koin modules not requested again
    }

    /**
     * `start` must wire JSword's progress texts to the app strings (fails if that line is removed) and resolve Koin on
     * every use: after Koin is stopped and started again the texts come from the NEW instance, not a closed one.
     */
    @Test
    fun start_wires_jsword_progress_texts_to_the_live_koin() {
        org.crosswire.common.progress.ProgressTexts.reset()
        fun hooksWith(label: String) = StartupHooks({}, {
            listOf(testModule, module {
                single<net.bible.sharedcore.platform.CoreStrings> {
                    object : net.bible.sharedcore.platform.CoreStrings by net.bible.android.control.activity.ActivityTestStrings() {
                        override fun installingBook(name: String) = "$label $name"
                    }
                }
            })
        }, reportJSwordError = {}, isSwordLoaded = { false })
        try {
            SharedAppStartup.start(hooksWith("first"))
            assertEquals("first KJV", org.crosswire.common.progress.ProgressTexts.installingBookText("KJV"))

            stopKoin()
            SharedAppStartup.resetForTest()
            SharedAppStartup.start(hooksWith("second"))
            assertEquals("second KJV", org.crosswire.common.progress.ProgressTexts.installingBookText("KJV"))
        } finally {
            org.crosswire.common.progress.ProgressTexts.reset()
        }
    }

    /**
     * Unlike the test above, `start` runs only ONCE here: the wiring made then must itself look Koin up per call, so a
     * Koin that is stopped and started again WITHOUT another `start` still supplies the text.
     */
    @Test
    fun jsword_progress_texts_resolve_koin_per_call_without_rewiring() {
        ProgressTexts.reset()
        fun stringsModule(label: String) = module {
            single<CoreStrings> {
                object : CoreStrings by ActivityTestStrings() {
                    override fun installingBook(name: String) = "$label $name"
                }
            }
        }
        try {
            SharedAppStartup.start(StartupHooks({}, { listOf(testModule, stringsModule("first")) },
                reportJSwordError = {}, isSwordLoaded = { false }))
            assertEquals("first KJV", ProgressTexts.installingBookText("KJV"))

            stopKoin()
            startKoin { modules(testModule, stringsModule("second")) } // no SharedAppStartup.start here
            assertEquals("second KJV", ProgressTexts.installingBookText("KJV"))
        } finally {
            ProgressTexts.reset()
        }
    }

    private class UnusedEnv : AppEnvironment {
        override val isInitialized get() = error("unused")
        override val deviceIdentifier get() = error("unused")
        override val isDiscrete get() = error("unused")
        override val isBeta get() = error("unused")
        override val isDebugMode get() = error("unused")
        override val applicationNameMedium get() = error("unused")
        override val packageName get() = error("unused")
        override val versionNumber get() = error("unused")
        override val isMeteredNetwork get() = error("unused")
        override val megabytesFree get() = error("unused")
        override val tmpDir get() = error("unused")
        override val cacheDir get() = error("unused")
        override val dbBackupPath get() = error("unused")
        override fun databasePath(name: String) = error("unused")
        override fun deleteDatabase(name: String) = error("unused")
        override val lastCrashTime get() = error("unused")
        override val apkPath get() = error("unused")
    }

    /** A real watcher whose collaborators are never touched by startListening. */
    private fun realWatcher(launcher: OrderedLauncher) = BookInstallWatcher(
        launcher,
        object : DocumentSyncStarter {
            override fun pushDocuments(initials: List<String>) {}
            override fun start(push: List<String>, download: List<String>, remove: List<String>, purge: List<String>, uninstall: List<String>) {}
            override fun stop() {}
        },
        DocumentSyncProvider { error("unused") },
        DocumentSyncSettings({ error("unused") }, { error("unused") }, { error("unused") }, launcher, UnusedEnv()),
        object : AddonCatalog {
            override fun clearCaches() {}
            override val readingPlans: Map<String, AddonReadingPlan> = emptyMap()
            override val strongsAddons = emptyList<net.bible.sharedlogic.platform.StrongsAddonRef>()
            override val knowledgeGraphLanguages = emptyList<net.bible.sharedlogic.platform.KnowledgeGraphLanguageAddon>()
        },
    ).also { watchers += it }

    private fun watcherHooks(watcherFactory: () -> BookInstallWatcher) = StartupHooks(
        initialiseJSwordFolders = {},
        koinModules = { listOf(testModule, module { single { watcherFactory() } }) },
        reportJSwordError = {},
        isSwordLoaded = { true },
    )

    @Test
    fun watcher_is_resolved_and_started_when_sword_is_loaded() {
        var resolved = 0
        SharedAppStartup.start(watcherHooks { resolved++; realWatcher(KoinPlatform.getKoin().get()) })
        assertEquals(1, resolved)
    }

    /** The add-ons are cached until the watcher hears of a change, so the provider in use must be the running watcher's. */
    @Test
    fun strongs_addons_are_registered_with_the_watcher_and_replaced_on_a_restart() {
        StrongsOverlays.provider = null
        SharedAppStartup.start(watcherHooks { realWatcher(KoinPlatform.getKoin().get()) })
        val first = assertNotNull(StrongsOverlays.provider)
        stopKoin()
        SharedAppStartup.start(watcherHooks { realWatcher(KoinPlatform.getKoin().get()) })
        assertNotSame(first, assertNotNull(StrongsOverlays.provider))
    }

    @Test
    fun watcher_failure_is_logged_not_rethrown() {
        var attempts = 0
        SharedAppStartup.start(watcherHooks { attempts++; error("boom") }) // must return normally
        assertEquals(1, attempts)
    }

    @Test
    fun error_listener_is_registered_once() {
        SharedAppStartup.start(hooks())
        SharedAppStartup.start(hooks())
        Reporter.informUser(this, "boom")
        assertEquals(1, reported.size)
    }

    @Test
    fun installEnvironment_registers_the_eight_book_types_once() {
        SharedAppStartup.installEnvironment(PropertyMap(), org.crosswire.jsword.internationalisation.LocaleProviderManager.getLocaleProvider())
        SharedAppStartup.installEnvironment(PropertyMap(), org.crosswire.jsword.internationalisation.LocaleProviderManager.getLocaleProvider())
        val types = listOf(
            net.bible.service.sword.mybible.myBibleBible, net.bible.service.sword.mybible.myBibleCommentary,
            net.bible.service.sword.mybible.myBibleDictionary, net.bible.service.sword.mysword.mySwordBible,
            net.bible.service.sword.mysword.mySwordCommentary, net.bible.service.sword.mysword.mySwordDictionary,
            net.bible.service.sword.epub.epubBookType, net.bible.service.sword.esword.eSwordBible,
        )
        types.forEach { assertSame(it, assertNotNull(BookType.fromString(it.toString()))) }
        assertEquals(8, types.map { it.toString() }.toSet().size)
    }
}
