package net.bible.android.view.compose

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextReplacement
import androidx.navigation.NavHostController
import androidx.test.core.app.ApplicationProvider
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.view.activity.base.firstTime
import net.bible.android.view.activity.comingFromStartupActivity
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.android.activity.R
import net.bible.service.common.CommonUtils
import net.bible.sharedcore.download.CustomRepositoryData
import net.bible.sharedcore.download.CustomRepositoryService
import net.bible.sharedcore.download.ManifestResult
import net.bible.sharedcore.navigation.DocCategory
import net.bible.sharedcore.navigation.DocInstallStatus
import net.bible.sharedcore.navigation.DocRow
import net.bible.sharedcore.navigation.DocumentSelectionController
import net.bible.sharedcore.navigation.LangOption
import net.bible.android.control.event.UserMessage
import net.bible.android.control.event.UserMessages
import net.bible.sharedcore.nav.NavRoutes
import net.bible.test.KoinFactorySnapshot
import net.bible.test.ReadingFixtureOwners
import net.bible.test.awaitHostCondition
import net.bible.test.awaitHostRoute
import net.bible.test.closeReadingHostsBeforeReset
import net.bible.test.resetComposeUiDispatcher
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * BM-13 for the Download screen: the live search query and an unsaved new custom-repository draft must
 * survive a real Activity recreation, while a fresh launch's own search argument still seeds.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DownloadRecreationStateTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val hosts = mutableListOf<ActivityController<NavHostComposeActivity>>()
    private var originalFirstTime = false
    private var originalStartup = false
    private var originalDoNotAsk = false
    private var serviceSnapshot: KoinFactorySnapshot? = null

    /** Validates every URL as a usable manifest, without touching the network. */
    private class ValidService : CustomRepositoryService {
        val upserts = mutableListOf<CustomRepositoryData>()
        override suspend fun list(): List<CustomRepositoryData> = emptyList()
        override suspend fun upsert(repo: CustomRepositoryData): Boolean { upserts += repo; return true }
        override suspend fun delete(repo: CustomRepositoryData) {}
        override suspend fun validateManifest(url: String, existingId: Long): ManifestResult =
            ManifestResult.Valid(CustomRepositoryData(name = "G3 repo", manifestUrl = url, packageDirectory = "pkg"))
    }

    @Before fun prepare() {
        originalFirstTime = firstTime
        originalStartup = comingFromStartupActivity
        firstTime = false
        comingFromStartupActivity = false
        originalDoNotAsk = CommonUtils.settings.getBoolean("download_do_not_ask", false)
        CommonUtils.settings.setBoolean("download_do_not_ask", true)
        resetComposeUiDispatcher()
    }

    @After fun cleanup() {
        closeReadingHostsBeforeReset(hosts, restoreBeforeReset = {
            firstTime = originalFirstTime
            comingFromStartupActivity = originalStartup
            CommonUtils.settings.setBoolean("download_do_not_ask", originalDoNotAsk)
            serviceSnapshot?.restore()
        })
    }

    private fun advance() { compose.mainClock.advanceTimeBy(32) }

    private fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(owner)

    private fun launch(route: String): NavHostComposeActivity = Robolectric.buildActivity(
        NavHostComposeActivity::class.java,
        NavHostComposeActivity.intentFor(ApplicationProvider.getApplicationContext(), route),
    ).also { hosts += it }.create().start().resume().visible().get().also {
        awaitHostRoute(it, NavRoutes.DOWNLOAD_PATTERN, ::advance)
    }

    private fun controller(host: NavHostComposeActivity): DocumentSelectionController? =
        host.appHosts.download.currentController

    private fun awaitController(host: NavHostComposeActivity): DocumentSelectionController {
        awaitHostCondition("download controller built and seeded", ::advance) { controller(host) != null }
        // The seed effect runs in the first frame after the controller exists.
        compose.waitForIdle()
        return requireNotNull(controller(host))
    }

    /** Lets the arm's recording effect observe a controller edit, as the next frame would for a user. */
    private fun settleFrames() {
        repeat(5) {
            ShadowLooper.idleMainLooper()
            advance()
            compose.waitForIdle()
        }
    }

    private fun recreate(activity: NavHostComposeActivity, route: String): NavHostComposeActivity {
        ReadingFixtureOwners.retain(activity)
        resetComposeUiDispatcher()
        return hosts.last().recreate().get().also {
            assertNotSame("must cross the actual Activity recreation boundary", activity, it)
            awaitHostRoute(it, route, ::advance)
        }
    }

    @Test fun liveDownloadQuerySurvivesRecreation() {
        val activity = launch(NavRoutes.download())
        val old = awaitController(activity)
        old.openSearch()
        old.setQuery("KJV")
        assertEquals("KJV", old.query.value)
        settleFrames()

        val recreated = recreate(activity, NavRoutes.DOWNLOAD_PATTERN)
        val restored = awaitController(recreated)
        assertNotSame(old, restored)
        awaitHostCondition("live query restored into the fresh controller", ::advance) { restored.query.value == "KJV" }
        assertTrue(restored.searchModeActive.value)
        // Not asserted: a filtered catalogue. The test host has no repository data (no network), so the
        // catalogue is empty and a filter over it would prove nothing; the query is what the filter reads.
    }

    @Test fun freshIntentSearchArgumentStillSeeds() {
        val activity = launch(NavRoutes.download(search = "Genesis"))
        val old = awaitController(activity)
        assertEquals("Genesis", old.query.value)
        // The user edits the query after the route seeded it.
        old.setQuery("KJV")
        settleFrames()

        // Recreation (same arguments): the live query wins over the route's argument.
        val recreated = recreate(activity, NavRoutes.DOWNLOAD_PATTERN)
        val restored = awaitController(recreated)
        awaitHostCondition("recreation keeps the live query", ::advance) { restored.query.value == "KJV" }

        // A fresh intent delivered to the RECREATED host (live query "KJV" restored, saved state present)
        // with a different search argument must show that argument: the restore may not beat it.
        hosts.last().newIntent(
            NavHostComposeActivity.intentFor(ApplicationProvider.getApplicationContext(), NavRoutes.download(search = "Psalms")),
        )
        awaitHostCondition("fresh intent argument seeds over the restored query", ::advance) {
            restored.query.value == "Psalms"
        }
        assertTrue(restored.searchModeActive.value)
    }

    @Test fun seededSearchKeepsItsFiltersDroppedAndToastsOnceAcrossRecreation() {
        val toasts = mutableListOf<String>()
        val sub = UserMessages.messages.subscribe { (it as? UserMessage.Toast)?.text?.let(toasts::add) }
        try {
            val activity = launch(NavRoutes.download(search = "NoSuchModule"))
            val old = awaitController(activity)
            assertTrue(old.searchSeeded)
            // the user's stored repository filter, which the seed drops without persisting
            old.setRepositoryFilter("repo")
            old.seedSearch("NoSuchModule")
            // a catalogue that loaded but does not hold the module: the arm says why, once
            val other = DocRow("KJV", "osis-KJV", "KJV", "name KJV", LangOption("en", "English", "en"), "repo",
                DocCategory.BIBLE, DocInstallStatus.NOT_INSTALLED, 0, false, false, false, false, false, null)
            old.setDocuments(listOf(other))
            settleFrames()
            assertEquals(1, toasts.count { "NoSuchModule" in it })

            val recreated = recreate(activity, NavRoutes.DOWNLOAD_PATTERN)
            val restored = awaitController(recreated)
            awaitHostCondition("seeded search restored as a seeded search", ::advance) { restored.query.value == "NoSuchModule" }
            assertTrue("restore uses seedSearch, so the host still skips its initial language", restored.searchSeeded)
            restored.setDocuments(listOf(other))
            settleFrames()
            assertEquals("no second toast after recreation", 1, toasts.count { "NoSuchModule" in it })
            assertNull("the seed dropped the stored repository filter", restored.arrangement.value.repository)
            restored.setQuery("")
            assertFalse(restored.searchSeeded)
            assertEquals("ending the seed restores the stored repository filter", "repo", restored.arrangement.value.repository)
        } finally { sub.cancel() }
    }

    @Test fun newCustomRepositoryDraftSurvivesRecreationAndStaysDirty() {
        val snapshot = KoinFactorySnapshot.of<CustomRepositoryService>()
        serviceSnapshot = snapshot
        val service = ValidService()
        loadKoinModules(module { single<CustomRepositoryService> { service } })
        val activity = launch(NavRoutes.download())
        awaitController(activity)
        (field(activity, "navController") as NavHostController).navigate(NavRoutes.customRepositoryEditor(null))
        awaitHostRoute(activity, NavRoutes.CUSTOM_REPOSITORY_EDITOR_PATTERN, ::advance)
        compose.onNode(hasSetTextAction() and hasText("Repository URL")).performTextReplacement("https://g3.invalid/repo")
        awaitHostCondition("manifest validated, Save enabled", ::advance) {
            compose.onAllNodes(isEnabled() and hasContentDescription("OK"))
                .fetchSemanticsNodes().isNotEmpty()
        }

        val recreated = recreate(activity, NavRoutes.CUSTOM_REPOSITORY_EDITOR_PATTERN)
        awaitHostCondition("URL kept and Save enabled after recreation", ::advance) {
            compose.onAllNodes(hasText("https://g3.invalid/repo")).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodes(isEnabled() and hasContentDescription("OK"))
                    .fetchSemanticsNodes().isNotEmpty()
        }
        // Back while dirty asks to discard; confirming leaves the editor and writes no repository.
        recreated.onBackPressedDispatcher.onBackPressed()
        awaitHostCondition("dirty draft asks to discard", ::advance) {
            compose.onAllNodes(hasText(recreated.getString(R.string.dialog_discard_changes_lead), substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Discard").performClick()
        awaitHostRoute(recreated, NavRoutes.DOWNLOAD_PATTERN, ::advance)
        assertTrue("nothing was saved", service.upserts.isEmpty())
    }

    /**
     * The host keeps one Download session for many openings (compare #4362, #4364). Each opening still loads the
     * catalogue again and drops the last one's search and selection, so nothing of the old visit is left to see.
     */
    @Test fun aNewOpeningLoadsTheCatalogueAgainWithoutTheLastSearchAndSelection() {
        val activity = Robolectric.buildActivity(
            NavHostComposeActivity::class.java,
            NavHostComposeActivity.intentFor(ApplicationProvider.getApplicationContext(), NavRoutes.READING),
        ).also { hosts += it }.create().start().resume().visible().get()
        net.bible.test.awaitReadingGraph(activity, ::advance)
        val nav = field(activity, "navController") as androidx.navigation.NavHostController
        fun open() {
            activity.runOnUiThread { nav.navigate(NavRoutes.download()) }
            awaitHostRoute(activity, NavRoutes.DOWNLOAD_PATTERN, ::advance)
        }
        open()
        val list = awaitController(activity)
        awaitHostCondition("the first catalogue load ends", ::advance) { !list.loading.value || list.error.value != null }
        // A row the catalogue does not have stands in for one that has gone stale.
        val stale = DocRow("Stale", "osis-Stale", "Stale", "Stale", LangOption("en", "English", "en"), "repo",
            DocCategory.BIBLE, DocInstallStatus.NOT_INSTALLED, 0, false, false, false, false, false, null)
        list.setDocuments(listOf(stale))
        list.openSearch()
        list.setQuery("Stale")
        list.enterSelection()
        list.toggle("Stale")
        settleFrames()
        activity.runOnUiThread { nav.popBackStack() }
        net.bible.test.awaitReadingGraph(activity, ::advance)

        open()

        awaitHostCondition("the new opening loads the catalogue again", ::advance, timeoutMs = 20_000) {
            controller(activity)!!.documents.value.none { it.docId == "Stale" }
        }
        val shown = controller(activity)!!
        assertEquals("", shown.query.value)
        assertEquals(false, shown.searchModeActive.value)
        assertEquals(false, shown.selectionMode.value)
        assertEquals(emptySet<String>(), shown.selectedIds.value)
    }
}
