package net.bible.android.control.event

import java.io.File
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Source-scan guard (the repo's `*GuardTest` idiom) pinning which stream and which variant
 * (`subscribe` vs `subscribeOnMain`) the phase 8 subscribers use. It does not prove handler bodies.
 */
class Phase8SubscriberWiringGuardTest {
    private fun src(path: String) =
        if (path.startsWith("../")) java.io.File(path).readText() // `:sharedUi` is not a ProductionSources root
        else net.bible.test.ProductionSources.resolve("net/bible/$path").readText()

    private fun assertContains(path: String, needle: String, why: String) =
        assertTrue(src(path).contains(needle), "$path must contain `$needle`: $why")

    @Test fun bibleViewListensToAddonsAndAiConfig() {
        val p = "android/view/activity/page/BibleView.kt"
        assertContains(p, "AndBibleAddons.reloaded.subscribe {", "reload_addons, synchronous like the old on{}")
        // #4285: SettingsEdited moved into the shared SessionEventRelay; a second subscription here would send set_config twice.
        assertTrue(!src(p).contains("WorkspaceChanges.changes.subscribe"), "SettingsEdited reaches updateConfig through the relay only")
        assertContains(p, "CommonUtils.llmConfiguredChanges.subscribe { updateConfig() }", "Review Focus 3: llmConfigured follows the refreshed value")
    }

    @Test fun sessionEventRelayKeepsEveryControllerSubscriptionOnTheEmitterThread() {
        // I2 Stream B Task 9 moved these five subscriptions out of BibleView.listenEvents; BibleView keeps five others.
        val p = "../sharedUi/src/commonMain/kotlin/net/bible/sharedui/reading/session/SessionEventRelay.kt"
        assertContains(p, "windowChanges().subscribe { change ->", "window/active-window changes")
        assertContains(p, "progressChanges.subscribe { change ->", "read status, active cycle, memorization")
        assertContains(p, "readingProgressSettingsChanged.subscribe { onReadingProgressSettingsChanged() }", "reading progress settings")
        assertContains(p, "bookmarkChangeEvents().subscribe { change ->", "bookmark changes: favourites apply on the emitter thread")
        assertContains(p, "documentLoader.favouriteLabels.apply(change)", "favourites change synchronously, before the ordered JS handling")
        assertContains(p, "bookmarkChanges.launch(\"bibleview-bookmarks-${'$'}{window.id}\") { onBookmarkChange(change) }", "ordered JS handling")
        assertContains(p, "aiDocChanges.subscribe {", "AI document pages")
        assertContains(p, "workspaceChanges().subscribe { if (it == WorkspaceChange.SettingsEdited) platform.updateConfig() }", "#4285: every platform re-sends the config")
        // The knowledge graph changes on a background thread and set_config reads view state: the one main-thread handler.
        assertContains(p, "knowledgeGraphChanges().subscribeOnMain { if (started) platform.updateConfig() }", "knowledge graph availability")
        assertEquals(7, Regex("""subscriptions\.add\(""").findAll(src(p)).count(), "five moved, SettingsEdited (#4285), knowledge graph")
        assertEquals(1, Regex("""subscribeOnMain""").findAll(src(p)).count(), "the old subscribers ran on the emitter thread")
        val view = src("android/view/activity/page/BibleView.kt")
        assertEquals(4, Regex("""subscriptions\.add\(""").findAll(view).count(), "BibleView keeps addons, llm, insets, full screen")
        assertContains("android/view/activity/page/BibleView.kt", "eventRelay.start()", "listenEvents starts the relay")
        assertContains("android/view/activity/page/BibleView.kt", "eventRelay.stop()", "listenEvents stops the relay")
    }

    @Test fun aiServicesRegisterConfigRefreshWithApplicationOwner() {
        listOf("AiSettingsServiceImpl", "LlmProviderServiceImpl", "LlmModelServiceImpl", "PromptServiceImpl").forEach {
            assertContains("android/view/activity/ai/$it.kt", "settings.configChanged.collectOwned(appScope) { refresh() }", "synchronous registration with application-owned suspend processing")
        }
    }

    @Test fun promptRepositoryDropsItsCacheOnReload() {
        // Task 14 moved the subscription behind the PromptPackSource port: the repository subscribes to the port...
        assertContains("service/llm/PromptRepository.kt", "promptPacks.reloaded.subscribe { addonPromptsCache = null }", "was on<ReloadAddonsEvent>")
        // ...and the Android port must forward the add-on reload stream.
        assertContains("android/platform/AndroidPromptPackSource.kt", "override val reloaded: Events<Unit> get() = AndBibleAddons.reloaded", "port forwards the add-on reload")
    }

    @Test fun androidMediaSessionSoundsOnForegroundSynchronously() =
        assertContains("android/platform/AndroidMediaSession.kt", "CurrentActivityHolder.appPositionChanges.subscribe {", "was on<AppToBackgroundEvent>, an edge (Review Focus 2)")

    @Test fun aTapCallsTheHostDirectly() =
        assertContains("android/view/activity/page/BibleGestureListener.kt", "mainBibleActivity.onBibleViewTouched()", "replaces the BibleViewTouched post")

    @Test fun everyWorkspaceSettingsWriterNotifies() {
        mapOf(
            // I2 Stream B Task 4 moved one writer (`setLimitAmbiguousModalSize`) into the shared bridge.
            "../sharedUi/src/commonMain/kotlin/net/bible/sharedui/reading/bridge/ReadingBridge.kt" to 1,
            // Task 5 moved the other one (`setStudyPadCursor`) into the bookmark family.
            "../sharedUi/src/commonMain/kotlin/net/bible/sharedui/reading/bridge/BookmarkBridgeFamily.kt" to 1,
            // Task 6 moved the last one (`toggleCompareDocument`) into the link family; the adapter has none left.
            "../sharedUi/src/commonMain/kotlin/net/bible/sharedui/reading/bridge/LinkBridgeFamily.kt" to 1,
            "android/view/activity/bookmark/ManageLabelsContract.kt" to 1,
            "android/control/page/window/WindowRepository.kt" to 1,
            "android/control/bookmark/BookmarkControl.kt" to 2,
        ).forEach { (path, n) ->
            assertEquals(n, Regex("""WorkspaceChanges\.notifySettingsEdited\(\)""").findAll(src(path)).count(), path)
        }
    }
}
