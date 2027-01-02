package net.bible.android.view.activity.settings

import kotlinx.coroutines.flow.MutableStateFlow
import net.bible.sharedlogic.knowledgegraph.KgAvailability
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraphService
import java.lang.reflect.Proxy
import kotlin.test.*
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.settings.*

class AppSettingsServiceImplTest {
    private val db = MemorySettings()
    private val local = MemoryLocal()
    private val flags = Flags()
    private var scans = 0
    private val dictionaries = object : DictionaryOptionsProvider {
        override val greekDictOptions get() = options.also { scans++ }
        override val hebrewDictOptions get() = options.also { scans++ }
        override val greekMorphOptions get() = options.also { scans++ }
        override val wordLookupDictOptions get() = options.also { scans++ }
    }
    private val options = listOf(DictOption("A", "Alpha"), DictOption("B", "Beta"))
    private val strings = Proxy.newProxyInstance(CoreStrings::class.java.classLoader, arrayOf(CoreStrings::class.java)) { _, method, _ ->
        when {
            method.name.endsWith("Values") || method.name.endsWith("Ids") -> listOf("A", "B")
            method.returnType == List::class.java -> listOf("Alpha", "Beta")
            else -> error("Unexpected string: ${method.name}")
        }
    } as CoreStrings
    private fun service() = AppSettingsServiceImpl(dictionaries, db, local, strings, flags)

    @Test fun trustedDomainsVisibilityFollowsBuildAndRuntimeDiscreteMode() {
        db.setStringSet("trusted_link_domains", setOf("example.org"))
        for (discreteBuild in listOf(false, true)) {
            flags.isDiscreteBuild = discreteBuild
            local.setBoolean("discrete_mode", false)
            val s = service()
            assertEquals(!discreteBuild, s.snapshot.value.trustedLinkDomainsVisible)
            s.setBool("discrete_mode", true)
            assertFalse(s.snapshot.value.trustedLinkDomainsVisible)
            assertEquals(setOf("example.org"), s.snapshot.value.trustedLinkDomains)
            s.setBool("discrete_mode", false)
            assertEquals(!discreteBuild, s.snapshot.value.trustedLinkDomainsVisible)
        }
    }

    @Test fun restoredPaletteStyleDoesNotReturnToTheSettingsScreen() = kotlinx.coroutines.test.runTest {
        db.setString("theme_palette_style", "fidelity")
        val s = service()
        val controller = AppSettingsController(s, backgroundScope, AppSettingsLabels.forTest(), onNavigate = {})
        assertFalse(controller.state.value.items.any { it.key == "theme_palette_style" })
        s.setString("theme_palette_style", "monochrome")
        testScheduler.runCurrent()
        assertFalse(controller.state.value.items.any { it.key == "theme_palette_style" })
    }

    @Test fun doubleTapSettingsRowDefaultsOffOnDesktopButKeepsStoredChoices() = kotlinx.coroutines.test.runTest {
        val s = service()
        val controller = AppSettingsController(s, backgroundScope, AppSettingsLabels.forTest(), onNavigate = {})
        fun row() = controller.state.value.items.single { it.key == "double_tap_to_fullscreen" } as SettingsItem.SwitchRow
        assertFalse(s.snapshot.value.doubleTapToFullscreen)
        assertFalse(row().checked)
        for (stored in listOf(true, false)) {
            s.setBool("double_tap_to_fullscreen", stored)
            testScheduler.runCurrent()
            assertEquals(stored, s.snapshot.value.doubleTapToFullscreen)
            assertEquals(stored, row().checked)
        }
    }

    /** #4184: desktop (this JVM) defaults to text under the window buttons; a stored choice wins and notifies the host. */
    @Test fun textUnderWindowButtonsRowDefaultsOnOnDesktopButKeepsStoredChoices() = kotlinx.coroutines.test.runTest {
        val s = service()
        val controller = AppSettingsController(s, backgroundScope, AppSettingsLabels.forTest(), onNavigate = {})
        fun row() = controller.state.value.items.single { it.key == "text_under_window_buttons" } as SettingsItem.SwitchRow
        assertTrue(s.snapshot.value.textUnderWindowButtons)
        assertTrue(row().checked)
        for (stored in listOf(false, true)) {
            s.setBool("text_under_window_buttons", stored)
            testScheduler.runCurrent()
            assertEquals(stored, s.snapshot.value.textUnderWindowButtons)
            assertEquals(stored, row().checked)
            assertEquals(stored, db.getBoolean("text_under_window_buttons", !stored))
        }
    }

    @Test fun appSettingsShowsActivitySwitch() = kotlinx.coroutines.test.runTest {
        for (default in listOf(true, false)) {
            val pref = net.bible.android.control.activity.ActivityMenuPreference(db, net.bible.sharedcore.platform.ActivityMenuDefault { default })
            val s = AppSettingsServiceImpl(dictionaries, db, local, strings, flags, pref)
            try {
            val controller = AppSettingsController(s, backgroundScope, AppSettingsLabels.forTest(), onNavigate = {})
            fun row() = controller.state.value.items.single { it.key == "show_activity_in_menu" } as SettingsItem.SwitchRow
            assertEquals(default, row().checked)
            // The row toggles the store the preference reads, and the preference flow emits.
            controller.onSwitch("show_activity_in_menu", !default)
            testScheduler.runCurrent()
            assertEquals(!default, row().checked)
            assertEquals(!default, pref.enabled.value)
            assertEquals(!default, db.getBoolean("show_activity_in_menu", default))
            } finally { db.setBoolean("show_activity_in_menu", null) }
        }
    }

    @Test fun systemNotificationsDeniedRefreshAndAction() = kotlinx.coroutines.test.runTest {
        var denied = true
        var opened = 0
        val pref = net.bible.android.control.activity.SystemNotificationsPreference(db, true)
        val s = AppSettingsServiceImpl(dictionaries, db, local, strings, flags, null, pref,
            NotificationsDenied { denied }, NotificationSettingsLink { opened++ }, backgroundScope)
        val controller = AppSettingsController(s, backgroundScope, AppSettingsLabels.forTest(), onNavigate = {})
        fun switch() = controller.state.value.items.single { it.key == "system_notifications" } as SettingsItem.SwitchRow
        fun link() = controller.state.value.items.filter { it.key == "system_notifications_denied" && it.visible }
        s.refresh()
        testScheduler.runCurrent()
        assertEquals("Turned off in iOS Settings", switch().summary)
        assertEquals(1, link().size)
        assertEquals("Open settings", (link().single() as SettingsItem.NavigationRow).title)
        controller.onNavigate("system_notifications_denied")
        assertEquals(1, opened)
        assertTrue(pref.enabled.value)
        denied = false
        s.refresh()
        testScheduler.runCurrent()
        assertEquals(AppSettingsLabels.forTest().systemNotificationsSummary, switch().summary)
        assertTrue(link().isEmpty())
    }

    @Test fun systemNotificationsStaleNoncancellableResultCannotOverrideNewerRefresh() = kotlinx.coroutines.test.runTest {
        val pending = mutableListOf<kotlinx.coroutines.CompletableDeferred<Boolean>>()
        val pref = net.bible.android.control.activity.SystemNotificationsPreference(db, true)
        val s = AppSettingsServiceImpl(dictionaries, db, local, strings, flags, null, pref,
            NotificationsDenied {
                val answer = kotlinx.coroutines.CompletableDeferred<Boolean>()
                pending.add(answer)
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { answer.await() }
            }, null, backgroundScope)
        s.refresh()
        testScheduler.runCurrent()
        s.setBool("system_notifications", false)
        testScheduler.runCurrent()
        assertEquals(2, pending.size)
        pending[1].complete(true)
        testScheduler.runCurrent()
        assertTrue(s.snapshot.value.systemNotificationsDenied)
        assertFalse(s.snapshot.value.showSystemNotifications)
        pending[0].complete(false)
        testScheduler.runCurrent()
        assertTrue(s.snapshot.value.systemNotificationsDenied)
        assertFalse(s.snapshot.value.showSystemNotifications)
    }

    @Test fun systemNotificationsQueryFailureLeavesSettingsUsable() = kotlinx.coroutines.test.runTest {
        val pref = net.bible.android.control.activity.SystemNotificationsPreference(db, true)
        val s = AppSettingsServiceImpl(dictionaries, db, local, strings, flags, null, pref,
            NotificationsDenied { error("query failed") }, null, backgroundScope)
        s.refresh()
        testScheduler.runCurrent()
        assertFalse(s.snapshot.value.systemNotificationsDenied)
        s.setBool("system_notifications", false)
        testScheduler.runCurrent()
        assertFalse(s.snapshot.value.showSystemNotifications)
    }

    @Test fun systemNotificationsSwitchWritesThroughPreference() = kotlinx.coroutines.test.runTest {
        val pref = net.bible.android.control.activity.SystemNotificationsPreference(db, defaultEnabled = true)
        val s = AppSettingsServiceImpl(dictionaries, db, local, strings, flags, null, pref)
        try {
            val controller = AppSettingsController(s, backgroundScope, AppSettingsLabels.forTest(), onNavigate = {})
            fun row() = controller.state.value.items.single { it.key == "system_notifications" } as SettingsItem.SwitchRow
            assertTrue(row().visible)
            assertTrue(row().checked)
            assertEquals(AppSettingsLabels.forTest().systemNotificationsSummary, row().summary)
            assertTrue(controller.state.value.items.none { it.key == "system_notifications_denied" })
            controller.onSwitch("system_notifications", false)
            testScheduler.runCurrent()
            assertFalse(row().checked)
            assertFalse(pref.enabled.value)
        } finally { db.setBoolean("system_notifications", null) }
    }

    @Test fun systemNotificationsRowHiddenWithoutPreference() = kotlinx.coroutines.test.runTest {
        val s = AppSettingsServiceImpl(dictionaries, db, local, strings, flags, null, null)
        val controller = AppSettingsController(s, backgroundScope, AppSettingsLabels.forTest(), onNavigate = {})
        assertFalse(controller.state.value.items.single { it.key == "system_notifications" }.visible)
    }

    @Test fun activityRowHiddenWithoutPreference() = kotlinx.coroutines.test.runTest {
        val s = AppSettingsServiceImpl(dictionaries, db, local, strings, flags, null)
        val controller = AppSettingsController(s, backgroundScope, AppSettingsLabels.forTest(), onNavigate = {})
        assertFalse(controller.state.value.items.single { it.key == "show_activity_in_menu" }.visible)
    }

    @Test fun bluetoothSwitchPersistsAcrossServiceRecreation() = kotlinx.coroutines.test.runTest {
        val initialService = service()
        val controller = AppSettingsController(initialService, backgroundScope, AppSettingsLabels.forTest(), onNavigate = {})
        fun checked() = (controller.state.value.items.single { it.key == "enable_bluetooth_pref" } as SettingsItem.SwitchRow).checked

        assertTrue(checked())
        controller.onSwitch("enable_bluetooth_pref", false)
        testScheduler.runCurrent()
        assertFalse(checked())
        assertFalse(db.getBoolean("enable_bluetooth_pref", true))
        assertFalse(service().snapshot.value.enableBluetooth)

        controller.onSwitch("enable_bluetooth_pref", true)
        testScheduler.runCurrent()
        assertTrue(checked())
        assertTrue(service().snapshot.value.enableBluetooth)
    }

    @Test fun everySettingsWriteNotifiesTheHostAfterPersisting() {
        val s = service()
        flags.onWrite = { key ->
            when (key) {
                "font_size_multiplier" -> assertEquals(150, db.getInt(key, 100))
                "eink_mode" -> assertTrue(db.getBoolean(key, false))
                "notes_content_type" -> assertEquals("MARKDOWN", db.getString(key))
                "disable_bible_bookmark_modal_buttons" -> assertEquals(setOf("B"), db.getStringSet(key))
                "night_mode_pref3" -> assertEquals("manual", local.getString(key, null))
                else -> fail("unexpected setting: $key")
            }
        }
        s.setInt("font_size_multiplier", 150)
        s.setBool("eink_mode", true)
        s.setString("notes_content_type", "MARKDOWN")
        s.setStringSet("disable_bible_bookmark_modal_buttons", setOf("A"))
        s.setString("night_mode_pref3", "manual")
        assertEquals(listOf("font_size_multiplier", "eink_mode", "notes_content_type",
            "disable_bible_bookmark_modal_buttons", "night_mode_pref3"), flags.writes)
    }

    @Test fun deviceLocalRoutingAndDefaults() {
        val s = service()
        assertEquals("system", s.snapshot.value.nightMode)
        assertEquals("1234", s.snapshot.value.calculatorPin)
        assertFalse(s.snapshot.value.fullScreenHideButtons)
        assertEquals(100, s.snapshot.value.fontSizeMultiplier)
        s.setBool("discrete_mode", true)
        s.setString("night_mode_pref3", "manual")
        s.setBool("screen_keep_on_pref", true)
        s.setString("locale_pref", "fi")
        assertTrue(service().snapshot.value.screenKeepOn)
        assertEquals("fi", local.getString("locale_pref", null))
        s.setBool("eink_mode", true)
        assertTrue(local.getBoolean("discrete_mode", false))
        assertEquals("manual", local.getString("night_mode_pref3", null))
        assertEquals("fi", local.getString("locale_pref", null))
        assertFalse(db.getBoolean("discrete_mode", false))
        assertTrue(db.getBoolean("eink_mode", false))
        s.setInt("night_mode_any", 5)
        assertEquals(5, db.getInt("night_mode_any", 0))
    }

    @Test fun inverseSelectionsAndDictionaryCacheSurviveRefresh() {
        db.setStringSet("disabled_word_lookup_dictionaries", setOf("B"))
        val s = service()
        assertEquals(setOf("A"), s.snapshot.value.enabledWordLookupDicts)
        assertEquals(setOf("A", "B"), s.snapshot.value.greekDicts)
        s.setStringSet("disabled_word_lookup_dictionaries", setOf("B"))
        assertEquals(setOf("A"), db.getStringSet("disabled_word_lookup_dictionaries"))
        for (key in listOf("disable_bible_bookmark_modal_buttons", "disable_gen_bookmark_modal_buttons")) {
            s.setStringSet(key, setOf("A"))
            assertEquals(setOf("B"), db.getStringSet(key))
        }
        s.refresh()
        assertEquals(4, scans)
    }

    private val exploreStrings = Proxy.newProxyInstance(CoreStrings::class.java.classLoader, arrayOf(CoreStrings::class.java)) { _, method, args ->
        when (method.name) {
            "getPrefsBibleBookmarkModalActionIds" -> listOf("A", "EXPLORE")
            "getPrefsBibleBookmarkModalActionNames" -> listOf("Alpha", "Explore")
            else -> method.invoke(strings, *args.orEmpty())
        }
    } as CoreStrings

    private val graphState = MutableStateFlow<KgAvailability>(KgAvailability.Absent)
    private val graph = object : KnowledgeGraph by KnowledgeGraphService(addons = { emptyList() }) {
        override val availability = graphState
    }

    private fun exploreService() =
        AppSettingsServiceImpl(dictionaries, db, local, exploreStrings, flags, knowledgeGraph = graph)

    private val installed = KgAvailability.Available(emptySet(), emptySet(), "1")
    private val bibleButtons = "disable_bible_bookmark_modal_buttons"

    @Test fun exploreButtonIsOfferedOnlyWithAKnowledgeGraph() {
        val s = exploreService()
        fun offered() = s.snapshot.value.bibleBookmarkModalOptions.map { it.initials }
        assertEquals(listOf("A"), offered())
        assertEquals(setOf("A"), s.snapshot.value.enabledBibleBookmarkModalButtons)
        graphState.value = installed
        s.refresh()
        assertEquals(listOf("A", "EXPLORE"), offered())
        assertEquals(setOf("A", "EXPLORE"), s.snapshot.value.enabledBibleBookmarkModalButtons)
    }

    @Test fun hiddenExploreButtonStaysHiddenWhenButtonsAreChosenWithoutAGraph() {
        db.setStringSet(bibleButtons, setOf("EXPLORE"))
        val s = exploreService()
        s.setStringSet(bibleButtons, emptySet())
        assertEquals(setOf("A", "EXPLORE"), db.getStringSet(bibleButtons))
        s.setStringSet(bibleButtons, setOf("A"))
        assertEquals(setOf("EXPLORE"), db.getStringSet(bibleButtons))
        graphState.value = installed
        s.refresh()
        assertEquals(setOf("A"), s.snapshot.value.enabledBibleBookmarkModalButtons)
        s.setStringSet(bibleButtons, setOf("A", "EXPLORE"))
        assertEquals(emptySet<String>(), db.getStringSet(bibleButtons))
    }

    @Test fun choosingButtonsWithoutAGraphDoesNotHideExplore() {
        exploreService().setStringSet(bibleButtons, emptySet())
        assertEquals(setOf("A"), db.getStringSet(bibleButtons))
    }

    @Test fun aGraphThatAppearedSinceTheListWasShownDoesNotHideExplore() {
        val s = exploreService()
        graphState.value = installed
        s.setStringSet(bibleButtons, emptySet())
        assertEquals(setOf("A"), db.getStringSet(bibleButtons))
    }

    @Test fun legacyImportVisibleIsMappedIntoTheSnapshot() {
        assertFalse(service().snapshot.value.legacyImportVisible)
        flags.legacyImportVisible = true
        assertTrue(service().snapshot.value.legacyImportVisible)
    }

    @Test fun useSystemColorsDefaultsOffAndMapsAvailabilityAndWrites() {
        val s = service()
        assertFalse(s.snapshot.value.useSystemColors)
        assertFalse(s.snapshot.value.systemColorsAvailable)
        s.setBool("use_system_colors", true)
        assertTrue(s.snapshot.value.useSystemColors)
        assertTrue(db.getBoolean("use_system_colors", false))
        flags.systemColorsAvailable = true
        assertTrue(service().snapshot.value.systemColorsAvailable)
    }

    @Test fun exactWorkspaceColorDefaultsOffAndWrites() {
        val s = service()
        assertFalse(s.snapshot.value.exactWorkspaceColor)
        s.setBool("exact_workspace_color", true)
        assertTrue(s.snapshot.value.exactWorkspaceColor)
        assertTrue(db.getBoolean("exact_workspace_color", false))
    }

    @Test fun strongsNumberingRoundTripAndReset() {
        val s = service()
        assertEquals(StrongsNumbering.AS_IN_BIBLE, s.snapshot.value.strongsNumbering)
        for (choice in listOf(StrongsNumbering.BOTH, StrongsNumbering.DICTIONARY_FORM)) {
            s.setString("strongs_greek_numbering", choice.name)
            assertEquals(choice, s.snapshot.value.strongsNumbering)
            assertEquals(choice, service().snapshot.value.strongsNumbering)
            assertEquals(choice.name, db.getString("strongs_greek_numbering"))
        }
        SettingsReset.performReset(db, local, flags)
        s.refresh()
        assertEquals(StrongsNumbering.AS_IN_BIBLE, s.snapshot.value.strongsNumbering)
    }

    /** The windows are reloaded after the write, once for a real change; no other setting reloads them. */
    @Test fun onlyAChangeOfTheNumberingReloadsTheWindows() {
        val s = service()
        val seen = mutableListOf<String?>()
        flags.onReload = { seen += db.getString("strongs_greek_numbering") }
        s.setString("strongs_greek_numbering", "AS_IN_BIBLE") // unset before: the same choice
        SettingsReset.performReset(db, local, flags)
        s.setString("notes_content_type", "MARKDOWN")
        assertEquals(emptyList(), seen)
        s.setString("strongs_greek_numbering", "BOTH")
        assertEquals(listOf<String?>("BOTH"), seen)
        s.setString("strongs_greek_numbering", "BOTH")
        assertEquals(1, seen.size)
        s.setString("strongs_greek_numbering", "DICTIONARY_FORM")
        assertEquals(listOf<String?>("BOTH", "DICTIONARY_FORM"), seen)
        SettingsReset.performReset(db, local, flags)
        assertEquals(listOf("BOTH", "DICTIONARY_FORM", null), seen)
    }

    @Test fun flagsDefaultsChoicesAndSystemBarNotification() {
        flags.isOnyx = true
        val s = service()
        assertEquals("monochrome", s.snapshot.value.displayColorMode)
        assertFalse(s.snapshot.value.sdcardPermissionVisible)
        assertFalse(s.snapshot.value.openLinksVisible)
        assertEquals(listOf(Choice2("A", "Alpha"), Choice2("B", "Beta")), s.snapshot.value.toolbarButtonActionChoices)
        s.setBool("hide_status_bar", true)
        s.setBool("volume_keys_scroll", false)
        assertEquals(1, flags.notifications)
        s.setString("display_color_mode", "bw")
        assertEquals("bw", s.snapshot.value.displayColorMode)
    }

    @Test fun resetClearsTheSameKeysOnBothPlatforms() {
        val preserved = listOf("eink_mode", "enable_bluetooth_pref", "volume_keys_scroll", "hide_status_bar")
        val cleared = listOf(
            "strongs_greek_dictionary", "strongs_hebrew_dictionary", "robinson_greek_morphology", "strongs_greek_numbering",
            "disabled_word_lookup_dictionaries", "navigate_to_verse_pref", "open_links_in_special_window_pref",
            "screen_keep_on_pref", "auto_fullscreen_pref", "full_screen_hide_buttons_pref", "hide_window_buttons",
            "text_under_window_buttons", "hide_bible_reference_overlay", "show_active_window_indicator", "toolbar_button_actions",
            "disable_two_step_bookmarking", "double_tap_to_fullscreen", "night_mode_pref3",
            "request_sdcard_permission_pref", "show_errorbox", "show_calculator", "calculator_pin",
            "google_drive_sync", "disable_bible_bookmark_modal_buttons", "disable_gen_bookmark_modal_buttons",
            "display_color_mode", "use_system_colors", "exact_workspace_color", "theme_palette_style", "disable_animations", "disable_click_to_edit",
            "font_size_multiplier", "bible_view_swipe_mode", "experimental_features", "notes_content_type",
            "trusted_link_domains",
        )
        for (key in cleared + preserved) {
            db.setString(key, "stored")
            db.setBoolean(key, true)
            db.setLong(key, 2L)
            db.setDouble(key, 3.0)
        }
        for (key in listOf("locale_pref", "calculator_pin", "show_calculator", "discrete_mode", "night_mode_pref3", "night_mode_pref")) local.setString(key, "stored")
        SettingsReset.performReset(db, local)
        assertEquals(cleared, SettingsReset.RESET_KEYS)
        for (key in cleared) {
            assertNull(db.getString(key), key)
            assertFalse(db.getBoolean(key, false), key)
            assertEquals(0L, db.getLong(key, 0L), key)
            assertEquals(0.0, db.getDouble(key, 0.0), key)
        }
        for (key in listOf("locale_pref", "calculator_pin", "show_calculator", "discrete_mode", "night_mode_pref3")) assertNull(local.getString(key, null), key)
        // The manual night boolean is only consulted in Manual mode, so it is left alone.
        assertEquals("stored", local.getString("night_mode_pref", null))
        for (key in preserved) assertEquals("stored", db.getString(key), key)
    }

    private class Flags : SettingsPlatformFlags {
        override var isDiscreteBuild = false
        override val sdcardPermissionVisible = false
        override val openLinksVisible = false
        override val debugToolsVisible = false
        override val autoNightModeAvailable = false
        override var isOnyx = false
        override var legacyImportVisible = false
        override var systemColorsAvailable = false
        var notifications = 0
        val writes = mutableListOf<String>()
        var onWrite: (String) -> Unit = {}
        override fun onSettingChanged(key: String) { writes += key; onWrite(key) }
        override fun onSystemBarSettingChanged() { notifications++ }
        var onReload: () -> Unit = {}
        override fun reloadReadingWindows() = onReload()
    }
    private class MemoryLocal : DeviceLocalPrefs {
        private val values = mutableMapOf<String, Any>()
        override fun getString(key: String, default: String?) = values[key] as? String ?: default
        override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
        override fun setString(key: String, value: String) { values[key] = value }
        override fun setBoolean(key: String, value: Boolean) { values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    }
    private class MemorySettings : AppSettings {
        private val values = mutableMapOf<String, Any?>()
        override fun getString(key: String, default: String?) = values["String:$key"] as? String ?: default
        override fun getLong(key: String, default: Long) = values["Long:$key"] as? Long ?: default
        override fun getInt(key: String, default: Int) = values["Int:$key"] as? Int ?: default
        override fun getBoolean(key: String, default: Boolean) = values["Boolean:$key"] as? Boolean ?: default
        override fun getDouble(key: String, default: Double) = values["Double:$key"] as? Double ?: default
        override fun getFloat(key: String, default: Float) = values["Float:$key"] as? Float ?: default
        override fun setString(key: String, value: String?) { values["String:$key"] = value }
        override fun setLong(key: String, value: Long?) { values["Long:$key"] = value }
        override fun setInt(key: String, value: Int?) { values["Int:$key"] = value }
        override fun setBoolean(key: String, value: Boolean?) { values["Boolean:$key"] = value }
        override fun setDouble(key: String, value: Double?) { values["Double:$key"] = value }
        override fun setFloat(key: String, value: Float?) { values["Float:$key"] = value }
    }
}
