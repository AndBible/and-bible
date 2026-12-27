package net.bible.sharedcore.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse

private class FakeAppSettingsService(initial: AppSettingsSnapshot) : AppSettingsService {
    val _snap = MutableStateFlow(initial)
    override val snapshot: StateFlow<AppSettingsSnapshot> get() = _snap
    val boolWrites = mutableListOf<Pair<String, Boolean>>()
    val setWrites = mutableListOf<Pair<String, Set<String>>>()
    var lastInt: Pair<String, Int>? = null
    override fun setBool(key: String, value: Boolean) { boolWrites += key to value }
    var lastStringWrite: Pair<String, String>? = null
    override fun setString(key: String, value: String) { lastStringWrite = key to value }
    override fun setInt(key: String, value: Int) { lastInt = key to value }
    override fun setStringSet(key: String, value: Set<String>) { setWrites += key to value }
    override fun refresh() {}
}

class AppSettingsControllerTest {
    private fun snap(
        hasAnyDictionary: Boolean = true,
        discreteTogglesVisible: Boolean = true,
        betaFeaturesVisible: Boolean = false,
        sdcardPermissionVisible: Boolean = false,
        openLinksVisible: Boolean = false,
        debugToolsVisible: Boolean = false,
        displayColorMode: String = "normal",
        legacyImportVisible: Boolean = false,
        showSystemNotifications: Boolean = false,
        systemNotificationsVisible: Boolean = false,
        useSystemColors: Boolean = false,
        exactWorkspaceColor: Boolean = false,
        systemColorsAvailable: Boolean = false,
        trustedLinkDomains: Set<String> = emptySet(),
        trustedLinkDomainsVisible: Boolean = true,
        strongsNumbering: StrongsNumbering = StrongsNumbering.AS_IN_BIBLE,
    ) = AppSettingsSnapshot(
        greekDicts = emptySet(), hebrewDicts = emptySet(), greekMorph = emptySet(),
        enabledWordLookupDicts = emptySet(),
        greekDictOptions = emptyList(), hebrewDictOptions = emptyList(),
        greekMorphOptions = emptyList(), wordLookupDictOptions = emptyList(),
        hasAnyDictionary = hasAnyDictionary,
        navigateToVerse = false, openLinksInSpecialWindow = true, screenKeepOn = false,
        doubleTapToFullscreen = true, autoFullscreen = false, toolbarButtonActions = "",
        bibleViewSwipeMode = "CHAPTER", disableTwoStepBookmarking = false, volumeKeysScroll = true,
        nightMode = "manual", locale = "", disableClickToEdit = false, notesContentType = "HTML",
        fontSizeMultiplier = 100, hideStatusBar = false, fullScreenHideButtons = true,
        hideWindowButtons = false, hideBibleReferenceOverlay = false, showActiveWindowIndicator = true,
        enabledBibleBookmarkModalButtons = emptySet(), enabledGenBookmarkModalButtons = emptySet(),
        bibleBookmarkModalOptions = emptyList(), genBookmarkModalOptions = emptyList(),
        displayColorMode = displayColorMode, einkMode = false, disableAnimations = false,
        discreteMode = false, showCalculator = false, calculatorPin = "1234",
        experimentalFeatures = emptySet(), experimentalFeatureOptions = emptyList(),
        enableBluetooth = true, requestSdcardPermission = false, showErrorbox = false,
        toolbarButtonActionChoices = emptyList(), bibleViewSwipeModeChoices = emptyList(),
        nightModeChoices = emptyList(), localeChoices = emptyList(), notesContentTypeChoices = emptyList(),
        displayColorModeChoices = emptyList(),
        discreteTogglesVisible = discreteTogglesVisible,
        betaFeaturesVisible = betaFeaturesVisible, sdcardPermissionVisible = sdcardPermissionVisible,
        openLinksVisible = openLinksVisible,
        debugToolsVisible = debugToolsVisible,
        legacyImportVisible = legacyImportVisible,
        showSystemNotifications = showSystemNotifications,
        systemNotificationsVisible = systemNotificationsVisible,
        useSystemColors = useSystemColors,
        exactWorkspaceColor = exactWorkspaceColor,
        systemColorsAvailable = systemColorsAvailable,
        trustedLinkDomains = trustedLinkDomains,
        trustedLinkDomainsVisible = trustedLinkDomainsVisible,
        strongsNumbering = strongsNumbering,
    )

    private fun controller(s: AppSettingsService, labels: AppSettingsLabels = AppSettingsLabels.forTest()) =
        AppSettingsController(s, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            labels, onNavigate = {})

    /** Material You: first row of Display (right after Night mode's Behavior block), hidden unless the platform offers it. */
    @Test fun useSystemColorsRowOpensDisplayAndIsHiddenWhereUnsupported() {
        val items = controller(FakeAppSettingsService(snap())).state.value.items
        assertEquals(items.indexOfFirst { it.key == "display_category" } + 1, items.indexOfFirst { it.key == "use_system_colors" })
        val hidden = items.single { it.key == "use_system_colors" } as SettingsItem.SwitchRow
        assertFalse(hidden.visible)
        assertFalse(hidden.checked)
    }

    @Test fun useSystemColorsRowIsVisibleMirrorsSnapshotAndWritesItsKey() {
        val svc = FakeAppSettingsService(snap(useSystemColors = true, systemColorsAvailable = true))
        val c = controller(svc)
        val row = c.state.value.items.single { it.key == "use_system_colors" } as SettingsItem.SwitchRow
        assertTrue(row.visible)
        assertTrue(row.checked)
        c.onSwitch(row.key, false)
        assertEquals(listOf("use_system_colors" to false), svc.boolWrites)
    }

    /** #4260: right after the system-colours row, visible on every platform. */
    @Test fun exactWorkspaceColorRowIsVisibleEverywhereMirrorsSnapshotAndWritesItsKey() {
        val items = controller(FakeAppSettingsService(snap())).state.value.items
        assertEquals(items.indexOfFirst { it.key == "use_system_colors" } + 1, items.indexOfFirst { it.key == "exact_workspace_color" })
        val off = items.single { it.key == "exact_workspace_color" } as SettingsItem.SwitchRow
        assertTrue(off.visible)
        assertFalse(off.checked)
        val svc = FakeAppSettingsService(snap(exactWorkspaceColor = true))
        val c = controller(svc)
        val row = c.state.value.items.single { it.key == "exact_workspace_color" } as SettingsItem.SwitchRow
        assertTrue(row.visible)
        assertTrue(row.checked)
        c.onSwitch(row.key, false)
        assertEquals(listOf("exact_workspace_color" to false), svc.boolWrites)
    }

    @Test fun systemNotificationsRowFollowsActivityMenuRowAndIsHiddenByDefault() {
        val items = controller(FakeAppSettingsService(snap())).state.value.items
        assertEquals(
            items.indexOfFirst { it.key == "show_activity_in_menu" } + 1,
            items.indexOfFirst { it.key == "system_notifications" },
        )
        assertFalse(items.single { it.key == "system_notifications" }.visible)
    }

    @Test fun systemNotificationsRowIsVisibleAndMirrorsSnapshotWhenAvailable() {
        val svc = FakeAppSettingsService(snap(showSystemNotifications = true, systemNotificationsVisible = true))
        val c = controller(svc)
        val row = c.state.value.visibleItems.single { it.key == "system_notifications" } as SettingsItem.SwitchRow
        assertTrue(row.checked)
        svc._snap.value = svc._snap.value.copy(showSystemNotifications = false)
        val off = c.state.value.visibleItems.single { it.key == "system_notifications" } as SettingsItem.SwitchRow
        assertFalse(off.checked)
    }

    @Test
    fun retainedControllerRelocalizesOpenResetWithoutChangingSelection() {
        val service = FakeAppSettingsService(snap())
        val c = controller(service)
        c.requestReset()
        c.updateLabels(AppSettingsLabels.forTest().copy(
            screenTitle = "Asetukset",
            resetConfirmMessage = "Palautetaanko asetukset?",
            resetConfirmDetail = "Ne palaavat oletusarvoihin.",
            nightModeTitle = "Teema",
        ))
        assertEquals("Asetukset", c.state.value.title)
        assertEquals("Teema", (c.state.value.items.single { it.key == "night_mode_pref3" } as SettingsItem.ListChoiceRow).title)
        assertEquals("manual", (c.state.value.items.single { it.key == "night_mode_pref3" } as SettingsItem.ListChoiceRow).selectedValue)
        assertEquals(AppSettingsDialog.ConfirmReset("Palautetaanko asetukset?", "Ne palaavat oletusarvoihin."), c.dialog.value)
    }

    @Test
    fun paletteStyleIsAbsentInEveryDisplayMode() {
        for (mode in listOf("normal", "bw", "color_eink", "monochrome")) {
            val c = controller(FakeAppSettingsService(snap().copy(displayColorMode = mode)))
            assertFalse(c.state.value.items.any { it.key == "theme_palette_style" })
        }
    }

    @Test fun dictionariesCategoryHiddenWhenNoBooks() {
        val c = controller(FakeAppSettingsService(snap(hasAnyDictionary = false)))
        val keys = c.state.value.visibleItems.map { it.key }
        assertFalse(keys.contains("dictionaries_category"))
        assertFalse(keys.contains("strongs_greek_dictionary"))
    }

    @Test fun strongsNumberingRowFollowsMorphologyAndOffersTheThreeChoices() {
        for (chosen in StrongsNumbering.entries) {
            val svc = FakeAppSettingsService(snap(strongsNumbering = chosen))
            val c = controller(svc)
            val items = c.state.value.items
            val index = items.indexOfFirst { it.key == "strongs_greek_numbering" }
            assertEquals(items.indexOfFirst { it.key == "robinson_greek_morphology" } + 1, index, "position of the row")
            val row = items[index] as SettingsItem.ListChoiceRow
            assertTrue(row.visible)
            assertEquals("Greek Strong's numbering", row.title)
            assertEquals(
                listOf("AS_IN_BIBLE" to "As in the Bible", "DICTIONARY_FORM" to "Dictionary form", "BOTH" to "Both"),
                row.entries.map { it.value to it.label },
            )
            assertEquals(chosen.name, row.selectedValue)
            val label = row.entries.single { it.value == chosen.name }.label
            assertEquals("Some Bibles number Greek words by inflected form, others by dictionary form. Numbers shown: $label", row.summary)
            assertEquals(label, row.summary!!.substring(row.selectedInSummary!!), "the bold part")
            assertTrue(row.summaryMaxLines > 1)
            assertEquals(listOf(row), filterSettingsItems(listOf(row), "inflected"))
            assertEquals(listOf(row), filterSettingsItems(listOf(row), "numbers shown: $label"))
            c.onListChoice(row.key, "BOTH")
            assertEquals("strongs_greek_numbering" to "BOTH", svc.lastStringWrite)
        }
        val hidden = controller(FakeAppSettingsService(snap(hasAnyDictionary = false))).state.value.items
        assertEquals(false, hidden.single { it.key == "strongs_greek_numbering" }.visible)
    }

    @Test fun aTranslationPlacesTheStrongsNumberingChoiceAnywhere() {
        for ((template, summary) in listOf(
            "Both or one: %1\$s, always" to "Both or one: Both, always", "%s is shown" to "Both is shown", "Nothing" to "Nothing",
        )) {
            val c = controller(
                FakeAppSettingsService(snap(strongsNumbering = StrongsNumbering.BOTH)),
                AppSettingsLabels.forTest().copy(strongsGreekNumberingSummary = template),
            )
            val row = c.state.value.items.single { it.key == "strongs_greek_numbering" } as SettingsItem.ListChoiceRow
            assertEquals(summary, row.summary)
            assertEquals(template.indexOf('%').takeIf { it >= 0 }, row.selectedInSummary?.first)
        }
    }

    @Test fun persecutionCategoryHelpAndPinAlwaysVisible_evenWhenDiscreteTogglesHidden() {
        // Classic parity: a discrete build hides ONLY discrete_mode + show_calculator; the category
        // header, discrete_help and calculator_pin (the PIN setter) stay reachable.
        val c = controller(FakeAppSettingsService(snap(discreteTogglesVisible = false)))
        val keys = c.state.value.visibleItems.map { it.key }
        assertTrue(keys.contains("prefs_persecution_cat"))
        assertTrue(keys.contains("discrete_help"))
        assertTrue(keys.contains("calculator_pin"))
        assertFalse(keys.contains("discrete_mode"))
        assertFalse(keys.contains("show_calculator"))
    }

    /** #4155: the trusted link hosts are listed sorted and all checked; unchecking one writes the rest. */
    @Test fun trustedLinkDomainsRowListsHostsAndWritesTheRemainingSet() {
        val service = FakeAppSettingsService(snap(trustedLinkDomains = setOf("www.youtube.com", "andbible.org")))
        val c = controller(service)
        val row = c.state.value.visibleItems.single { it.key == TRUSTED_LINK_DOMAINS_KEY } as SettingsItem.MultiSelectRow
        assertEquals(listOf("andbible.org", "www.youtube.com"), row.options.map { it.value })
        assertEquals(setOf("andbible.org", "www.youtube.com"), row.selectedValues)
        assertTrue(row.enabled)
        assertEquals(AppSettingsLabels.forTest().trustedLinkDomainsSummary, row.summary)
        c.onMultiSelectChange(TRUSTED_LINK_DOMAINS_KEY, setOf("andbible.org"))
        assertEquals(listOf(TRUSTED_LINK_DOMAINS_KEY to setOf("andbible.org")), service.setWrites)
    }

    @Test fun trustedLinkDomainsRowIsDisabledWhenEmptyAndHiddenInDiscreteBuilds() {
        val empty = controller(FakeAppSettingsService(snap()))
        val row = empty.state.value.visibleItems.single { it.key == TRUSTED_LINK_DOMAINS_KEY } as SettingsItem.MultiSelectRow
        assertFalse(row.enabled)
        assertEquals(AppSettingsLabels.forTest().trustedLinkDomainsEmpty, row.summary)
        val discrete = controller(FakeAppSettingsService(snap(trustedLinkDomains = setOf("a.org"), trustedLinkDomainsVisible = false)))
        assertFalse(discrete.state.value.visibleItems.any { it.key == TRUSTED_LINK_DOMAINS_KEY })
    }

    @Test fun discreteTogglesShownWhenVisible() {
        val c = controller(FakeAppSettingsService(snap(discreteTogglesVisible = true)))
        val keys = c.state.value.visibleItems.map { it.key }
        assertTrue(keys.contains("discrete_mode"))
        assertTrue(keys.contains("show_calculator"))
        assertTrue(keys.contains("calculator_pin"))
    }

    @Test fun testErrorRowsAreVisibleOnlyInDebugBuilds() {
        val keys = listOf(AppSettingsNav.TEST_ERROR_DIALOG, AppSettingsNav.TEST_ERROR_DIALOG_QUEUE)
        val debug = controller(FakeAppSettingsService(snap(debugToolsVisible = true)))
        keys.forEach { k -> assertTrue(debug.state.value.visibleItems.any { it.key == k }, k) }
        // Beta alone must not expose them: they are gated on the debug flag, not on betaFeaturesVisible.
        val beta = controller(FakeAppSettingsService(snap(betaFeaturesVisible = true, debugToolsVisible = false)))
        keys.forEach { k ->
            val row = beta.state.value.items.single { it.key == k }
            assertFalse(row.visible, k)
            assertFalse(beta.state.value.visibleItems.any { it.key == k }, k)
        }
    }

    @Test fun importRowHiddenByDefault() {
        val c = controller(FakeAppSettingsService(snap()))
        assertFalse(c.state.value.visibleItems.any { it.key == AppSettingsNav.IMPORT_LEGACY_DATA })
    }

    @Test fun importRowVisibleWhenFlagged() {
        val c = controller(FakeAppSettingsService(snap(legacyImportVisible = true)))
        val row = c.state.value.visibleItems.single { it.key == AppSettingsNav.IMPORT_LEGACY_DATA }
        assertTrue(row is SettingsItem.NavigationRow)
        assertEquals("Import data from the previous app version", row.title)
    }

    @Test fun testErrorRowsSitBesideCrashApp() {
        val c = controller(FakeAppSettingsService(snap(betaFeaturesVisible = true, debugToolsVisible = true)))
        val keys = c.state.value.items.map { it.key }
        val i = keys.indexOf(AppSettingsNav.CRASH_APP)
        assertTrue(i >= 0)
        assertEquals(AppSettingsNav.TEST_ERROR_DIALOG, keys[i + 1])
        assertEquals(AppSettingsNav.TEST_ERROR_DIALOG_QUEUE, keys[i + 2])
    }

    @Test fun betaAndSdcardAndOpenLinksGating() {
        val c = controller(FakeAppSettingsService(snap()))  // all beta/sdcard/openlinks false
        val keys = c.state.value.visibleItems.map { it.key }
        assertFalse(keys.contains("crash_app"))
        assertFalse(keys.contains("show_errorbox"))
        assertFalse(keys.contains("request_sdcard_permission_pref"))
        assertFalse(keys.contains("open_links"))
    }

    @Test fun switchWriteGoesThroughByKey() {
        val svc = FakeAppSettingsService(snap())
        controller(svc).onSwitch("eink_mode", true)
        assertEquals("eink_mode" to true, svc.boolWrites.single())
    }

    @Test fun multiSelectWriteForwardsSetByKey() {
        val svc = FakeAppSettingsService(snap())
        controller(svc).onMultiSelectChange("experimental_features", setOf("x"))
        assertEquals("experimental_features" to setOf("x"), svc.setWrites.single())
    }

    @Test fun fontSliderWritesInt() {
        val svc = FakeAppSettingsService(snap())
        controller(svc).onSliderChange("font_size_multiplier", 220)
        assertEquals("font_size_multiplier" to 220, svc.lastInt)
    }

    @Test fun fontSliderValueLabelUnescapesPercent() {
        val c = controller(FakeAppSettingsService(snap()))
        val row = c.state.value.visibleItems.single { it.key == "font_size_multiplier" } as SettingsItem.SliderRow
        assertEquals("100 %", row.valueLabel)
    }

    /**
     * Round 14b: the 41 rows classic gives an `android:icon` in `res/xml/settings.xml` take their own
     * key as `iconKey`; the one row classic leaves bare stays bare, as do all category headers. The
     * key→drawable half of the parity claim is pinned separately by `SettingsIconParityTest` in `:app`.
     */
    @Test fun iconKeysMatchClassicSettingsXml() {
        val iconless = setOf("request_sdcard_permission_pref", "import_legacy_data") // import_legacy_data: iOS-only, absent from classic settings.xml
        val items = controller(
            FakeAppSettingsService(
                snap(betaFeaturesVisible = true, sdcardPermissionVisible = true, openLinksVisible = true),
            ),
        ).state.value.items
        val wrong = items.mapNotNull { item ->
            val expected = when {
                item is SettingsItem.Category -> null
                item.key in iconless -> null
                else -> item.key
            }
            if (item.iconKeyOrNull() == expected) null else "${item.key}: expected $expected, got ${item.iconKeyOrNull()}"
        }
        assertEquals(emptyList(), wrong)
    }

    @Test fun fiftyRowsCarryAnIconKey() {
        val items = controller(
            FakeAppSettingsService(
                snap(betaFeaturesVisible = true, sdcardPermissionVisible = true, openLinksVisible = true),
            ),
        ).state.value.items
        // 45 classic icon rows + "use_system_colors" (Compose-only, Material You) + "trusted_link_domains" (#4155)
        // + "text_under_window_buttons" (#4184) + "exact_workspace_color" (#4260) + "strongs_greek_numbering" (#3576).
        assertEquals(50, items.count { it.iconKeyOrNull() != null })
    }

    /**
     * Round 14b fix wave: [iconKeysMatchClassicSettingsXml] only checks that `iconKey == item.key` —
     * it says nothing about what `key` itself should BE. Sync and Reading progress pin their full key
     * lists ([SyncSettingsControllerTest.theEighteenPortedSyncRowsAreAllPresent],
     * [ReadingProgressSettingsControllerTest.buildsSixRowsInOrder]), but this 41-row screen did not,
     * so a typo in a row's own `key` (e.g. `screen_keep_on_pref` misspelled) would propagate into its
     * `iconKey`, both the sharedCore test above and `:app`'s `SettingsIconParityTest` would stay
     * green, and the row would render with no icon on the device. Pinning the full ordered key list
     * (categories included) is what makes that mistake fail here instead of shipping silently.
     */
    @Test fun fullItemKeyOrderMatchesClassicSettingsScreen() {
        val expected = listOf(
            "dictionaries_category",
            "strongs_greek_dictionary",
            "strongs_hebrew_dictionary",
            "robinson_greek_morphology",
            "strongs_greek_numbering",
            "disabled_word_lookup_dictionaries",
            "behavior_category",
            "navigate_to_verse_pref",
            "open_links_in_special_window_pref",
            "trusted_link_domains",
            "screen_keep_on_pref",
            "double_tap_to_fullscreen",
            "auto_fullscreen_pref",
            "toolbar_button_actions",
            "bible_view_swipe_mode",
            "disable_two_step_bookmarking",
            "volume_keys_scroll",
            "night_mode_pref3",
            "display_category",
            "use_system_colors",
            "exact_workspace_color",
            "global_text_display_settings",
            "locale_pref",
            "disable_click_to_edit",
            "notes_content_type",
            "font_size_multiplier",
            "hide_status_bar",
            "full_screen_hide_buttons_pref",
            "hide_window_buttons",
            "text_under_window_buttons",
            "hide_bible_reference_overlay",
            "show_active_window_indicator",
            "disable_bible_bookmark_modal_buttons",
            "disable_gen_bookmark_modal_buttons",
            "show_activity_in_menu",
            "system_notifications",
            "prefs_eink_settings_cat",
            "display_color_mode",
            "eink_mode",
            "disable_animations",
            "prefs_persecution_cat",
            "discrete_help",
            "discrete_mode",
            "show_calculator",
            "calculator_pin",
            "prefs_features_cat",
            "sync_settings_shortcut",
            "ai_settings_shortcut",
            "reading_progress_settings_shortcut",
            "prefs_advanced_settings_cat",
            "experimental_features",
            "enable_bluetooth_pref",
            "request_sdcard_permission_pref",
            "show_errorbox",
            "open_links",
            "crash_app",
            "test_error_dialog",
            "test_error_dialog_queue",
            "import_legacy_data",
        )
        val c = controller(
            FakeAppSettingsService(
                snap(betaFeaturesVisible = true, sdcardPermissionVisible = true, openLinksVisible = true),
            ),
        )
        assertEquals(expected, c.state.value.items.map { it.key })
    }

    // --- Task 15: reset confirm + discrete-mode help moved off the host into this controller's own
    // --- dialog state ------------------------------------------------------------------------------

    private fun controllerWithReset(onConfirmReset: () -> Unit) = AppSettingsController(
        FakeAppSettingsService(snap()),
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
        AppSettingsLabels.forTest(), onNavigate = {}, onConfirmReset = onConfirmReset,
    )

    @Test fun dialog_startsNone() {
        val c = controller(FakeAppSettingsService(snap()))
        assertEquals(AppSettingsDialog.None, c.dialog.value)
    }

    @Test fun requestReset_showsConfirmWithTheLabelsMessage() {
        val c = controller(FakeAppSettingsService(snap()))
        c.requestReset()
        assertEquals(AppSettingsDialog.ConfirmReset(AppSettingsLabels.forTest().resetConfirmMessage), c.dialog.value)
    }

    @Test fun requestReset_carriesTheLabelsDetail() {
        val labels = AppSettingsLabels.forTest().copy(resetConfirmDetail = "They return to defaults.")
        val c = AppSettingsController(
            FakeAppSettingsService(snap()), kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            labels, onNavigate = {},
        )
        c.requestReset()
        assertEquals("They return to defaults.", (c.dialog.value as AppSettingsDialog.ConfirmReset).detail)
    }

    @Test fun showDiscreteHelp_showsHelpWithThePersecutionCatTitle() {
        val c = controller(FakeAppSettingsService(snap()))
        c.showDiscreteHelp("<p>help</p>")
        assertEquals(AppSettingsDialog.DiscreteHelp(AppSettingsLabels.forTest().persecutionCat, "<p>help</p>"), c.dialog.value)
    }

    @Test fun confirmDialog_runsResetExactlyOnceAndClears() {
        var resetCount = 0
        val c = controllerWithReset { resetCount++ }
        c.requestReset()
        c.confirmDialog()
        assertEquals(1, resetCount)
        assertEquals(AppSettingsDialog.None, c.dialog.value)

        // Task 13 fix round 1's guard: a stray second call (e.g. a double-tap after the dialog
        // closed) must not run the reset again.
        c.confirmDialog()
        assertEquals(1, resetCount)
    }

    @Test fun confirmDialog_whenShowingDiscreteHelp_doesNotRunReset() {
        var resetCount = 0
        val c = controllerWithReset { resetCount++ }
        c.showDiscreteHelp("<p>help</p>")
        c.confirmDialog()
        assertEquals(0, resetCount)
        assertEquals(AppSettingsDialog.None, c.dialog.value)
    }

    @Test fun confirmDialog_whenNotShowing_isANoOp() {
        var resetCount = 0
        val c = controllerWithReset { resetCount++ }
        c.confirmDialog()
        assertEquals(0, resetCount)
    }

    @Test fun dismissDialog_runsNothingAndClears() {
        var resetCount = 0
        val c = controllerWithReset { resetCount++ }
        c.requestReset()
        c.dismissDialog()
        assertEquals(0, resetCount)
        assertEquals(AppSettingsDialog.None, c.dialog.value)
    }
}
