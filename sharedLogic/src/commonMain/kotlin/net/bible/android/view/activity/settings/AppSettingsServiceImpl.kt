/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */
package net.bible.android.view.activity.settings

import net.bible.sharedcore.settings.textUnderWindowButtons
import net.bible.android.control.activity.ActivityMenuPreference
import net.bible.android.control.activity.SystemNotificationsPreference
import net.bible.sharedcore.platform.EXACT_WORKSPACE_COLOR_KEY
import net.bible.sharedcore.platform.USE_SYSTEM_COLORS_KEY
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.links.TrustedLinkDomains
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.settings.DeviceLocalPrefs
import net.bible.service.sword.applyStrongsNumberingChange
import net.bible.sharedcore.settings.STRONGS_GREEK_NUMBERING_KEY
import net.bible.sharedcore.settings.SettingsPlatformFlags
import net.bible.sharedcore.settings.strongsGreekNumbering
import net.bible.sharedcore.settings.doubleTapToFullscreen
import net.bible.sharedlogic.knowledgegraph.KgAvailability
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import org.koin.mp.KoinPlatform
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.update
import net.bible.sharedcore.log.Log
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.settings.NotificationsDenied
import net.bible.sharedcore.settings.NotificationSettingsLink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.bible.service.common.DisplayColorMode
import net.bible.sharedcore.settings.AppSettingsService
import net.bible.sharedcore.settings.AppSettingsSnapshot
import net.bible.sharedcore.settings.Choice2
import net.bible.sharedcore.settings.DictOption
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.FeatureType

/**
 * Supplies the dictionary/morphology/word-lookup option lists offered by the four
 * dictionary-family multi-selects. The production default ([RealDictionaryOptionsProvider])
 * mirrors `SettingsFragment.setupDictionary`/`setupPlainDictionary` exactly (installed-book
 * lookup via JSword's [Books]). Exists as a seam so tests can inject a fake list without
 * touching JSword/Books under Robolectric.
 */
interface DictionaryOptionsProvider {
    val greekDictOptions: List<DictOption>
    val hebrewDictOptions: List<DictOption>
    val greekMorphOptions: List<DictOption>
    val wordLookupDictOptions: List<DictOption>
}

/** Mirrors `SettingsFragment.setupDictionary`/`setupPlainDictionary` (installed-book lookup). */
object RealDictionaryOptionsProvider : DictionaryOptionsProvider {
    private fun booksWithFeature(type: FeatureType): List<DictOption> =
        Books.installed().getBooks().filter { it.hasFeature(type) }.map { DictOption(it.initials, it.name) }

    override val greekDictOptions: List<DictOption> get() = booksWithFeature(FeatureType.GREEK_DEFINITIONS)
    override val hebrewDictOptions: List<DictOption> get() = booksWithFeature(FeatureType.HEBREW_DEFINITIONS)
    override val greekMorphOptions: List<DictOption> get() = booksWithFeature(FeatureType.GREEK_PARSE)

    // Get all dictionaries except Strong's and morphology (mirrors setupPlainDictionary).
    override val wordLookupDictOptions: List<DictOption>
        get() = Books.installed().getBooks().filter {
            it.bookCategory == BookCategory.DICTIONARY &&
                !it.hasFeature(FeatureType.GREEK_DEFINITIONS) &&
                !it.hasFeature(FeatureType.HEBREW_DEFINITIONS) &&
                !it.hasFeature(FeatureType.GREEK_PARSE) &&
                !it.hasFeature(FeatureType.HEBREW_PARSE)
        }.map { DictOption(it.initials, it.name) }
}

/** The id of the "Explore" button in `prefs_bible_bookmark_modal_action_ids`. */
private const val EXPLORE_BUTTON = "EXPLORE"

/**
 * Platform-neutral impl of [AppSettingsService]. Reproduces the classic `PreferenceStore` routing
 * (`SettingsActivity.kt`) key-for-key: `locale_pref`/`calculator_pin`/`show_calculator`/
 * `discrete_mode` and any `night_mode*` key persist to [devicePrefs];
 * everything else persists to [settings] (the Room-backed `SettingsDatabase`).
 * Inverse multi-selects (`disabled_word_lookup_dictionaries`, `disable_bible_bookmark_modal_buttons`,
 * `disable_gen_bookmark_modal_buttons`) store the DISABLED set but present/accept the POSITIVE
 * (enabled) set, per `InverseMultiSelectListPreference` semantics.
 *
 * Defaults reproduce `settings.xml` / `SettingsFragment.onCreatePreferences` runtime overrides
 * exactly, including two non-obvious ones:
 *  - `night_mode_pref3` defaults to `"system"`, matching the XML `defaultValue="system"` and the
 *    `onCreatePreferences` override `nightModePref.setDefaultValue("system")` in
 *    BOTH the `autoModeAvailable` and non-`autoModeAvailable` branches.
 *  - `full_screen_hide_buttons_pref` defaults to `false` (NOT `true`, despite the visible intent
 *    in `settings.xml`): the `<SwitchPreferenceCompat .../>` tag self-closes one line early
 *    (`.../>` on the `icon` line) and the following `android:defaultValue="true"` line is inert
 *    stray text, not an XML attribute (verified: `ElementTree`/expat parses the file successfully
 *    and the inflated preference carries no `defaultValue`). This is a pre-existing bug in the
 *    classic XML; reproduced here for byte-for-byte parity, not fixed.
 *  - `strongs_greek_dictionary`/`strongs_hebrew_dictionary`/`robinson_greek_morphology` default to
 *    ALL installed matching books selected (`setupDictionary` calls `pref.setDefaultValue(initials)`
 *    with every installed book's initials) — NOT an empty set.
 *  - `display_color_mode` defaults to `"monochrome"` on Onyx devices, `"normal"` otherwise (fragment
 *    override of the XML `defaultValue="normal"`).
 *  - `toolbar_button_actions` has no XML default; `onCreatePreferences` sets it to `"default"`
 *    when blank, so that is the effective default read here too.
 */
class AppSettingsServiceImpl(
    private val dictionaryOptionsProvider: DictionaryOptionsProvider = RealDictionaryOptionsProvider,
    private val settings: AppSettings = KoinPlatform.getKoin().get(),
    private val devicePrefs: DeviceLocalPrefs = KoinPlatform.getKoin().get(),
    private val strings: CoreStrings = KoinPlatform.getKoin().get(),
    private val platform: SettingsPlatformFlags = KoinPlatform.getKoin().get(),
    // The shared activity-menu preference (#4007); the "show_activity_in_menu" row writes through it so its flow emits.
    // Null (Koin not started, e.g. a bare unit test) hides the row: there is no platform default to show.
    private val activityMenu: ActivityMenuPreference? = try {
        KoinPlatform.getKoin().getOrNull<ActivityMenuPreference>()
    } catch (e: IllegalStateException) { // Koin not started
        null
    },
    // The shared system-notifications preference (#4012); bound only where a native notifier exists (Linux desktop
    // for now), so Android, other desktops and a bare unit test leave it null and the row hidden.
    private val systemNotifications: SystemNotificationsPreference? = try {
        KoinPlatform.getKoin().getOrNull<SystemNotificationsPreference>()
    } catch (e: IllegalStateException) { // Koin not started
        null
    },
    private val notificationsDenied: NotificationsDenied? = try { KoinPlatform.getKoin().getOrNull() } catch (e: IllegalStateException) { null },
    private val notificationSettingsLink: NotificationSettingsLink? = try { KoinPlatform.getKoin().getOrNull() } catch (e: IllegalStateException) { null },
    private val scope: CoroutineScope = try { KoinPlatform.getKoin().get<AppCoroutineScope>() } catch (e: IllegalStateException) { AppCoroutineScope() },
    private val knowledgeGraph: KnowledgeGraph? = try { KoinPlatform.getKoin().getOrNull() } catch (e: IllegalStateException) { null },
) : AppSettingsService {

    // The four dictionary/morphology option lists each do a live Books.installed() scan; a routine
    // build() on a setting change would otherwise re-scan JSword four times. Cache them for the
    // service's lifetime (the classic screen does not live-update when a book is installed while
    // open either, so a per-screen cache is correct). Production still uses the real Books lookup;
    // it just isn't repeated on every build()/setStringSet.
    private val greekDictOptions: List<DictOption> by lazy { dictionaryOptionsProvider.greekDictOptions }
    private val hebrewDictOptions: List<DictOption> by lazy { dictionaryOptionsProvider.hebrewDictOptions }
    private val greekMorphOptions: List<DictOption> by lazy { dictionaryOptionsProvider.greekMorphOptions }
    private val wordLookupDictOptions: List<DictOption> by lazy { dictionaryOptionsProvider.wordLookupDictOptions }

    private val refreshLock = SynchronizedObject()
    private var denied = false
    private var refreshGeneration = 0L
    private var denialRefresh: Job? = null
    private val _snapshot = MutableStateFlow(build())
    override val snapshot: StateFlow<AppSettingsSnapshot> = _snapshot.asStateFlow()

    // ---- PreferenceStore routing (mirrors SettingsActivity.kt's PreferenceStore.useRealShared) ----

    private fun useRealShared(key: String): Boolean =
        key == "locale_pref" || key == "calculator_pin" || key == "show_calculator" ||
            key == "discrete_mode" || key.startsWith("night_mode")

    private fun readBool(key: String, default: Boolean): Boolean =
        if (useRealShared(key)) devicePrefs.getBoolean(key, default)
        else settings.getBoolean(key, default)

    private fun readString(key: String, default: String): String =
        if (useRealShared(key)) (devicePrefs.getString(key, default) ?: default)
        else (settings.getString(key, default) ?: default)

    private fun readStringSet(key: String, default: Set<String>): Set<String> =
        // classic's preference datastore (deleted S12) never routed StringSet through realShared
        settings.getStringSet(key, default)

    /**
     * The stored selection restricted to installed [options]. A selection naming only deleted dictionaries (#4253)
     * shows all options checked, which is what the reading side falls back to (`SwordDocumentFacade.getDictionaries`).
     */
    private fun readDictionarySelection(key: String, options: List<DictOption>): Set<String> {
        val all = options.map { it.initials }.toSet()
        val selected = readStringSet(key, all).intersect(all)
        return selected.ifEmpty { all }
    }

    // ---- Inverse multi-select helpers ----

    /** Positive (enabled) set = allOptions - storedDisabledSet. Stored disabled set defaults to empty (all enabled). */
    private fun readInverseSet(key: String, allInitials: Set<String>): Set<String> {
        val disabled = readStringSet(key, emptySet())
        return allInitials - disabled
    }

    private fun writeInverseSet(key: String, positive: Set<String>, allInitials: Set<String>) {
        settings.setStringSet(key, allInitials - positive)
    }

    // ---- Choice/array helpers ----

    private fun choicesFrom(labels: List<String>, values: List<String>): List<Choice2> {
        return values.indices.map { Choice2(values[it], labels.getOrElse(it) { values[it] }) }
    }

    private fun dictOptionsFrom(names: List<String>, ids: List<String>): List<DictOption> {
        return ids.indices.map { DictOption(ids[it], names.getOrElse(it) { ids[it] }) }
    }

    private fun nightModeChoices(): List<Choice2> =
        if (platform.autoNightModeAvailable)
            choicesFrom(strings.prefsNightModeDescriptionsSystemAutoManual, strings.prefsNightModeValuesSystemAutoManual)
        else
            choicesFrom(strings.prefsNightModeDescriptionsSystemManual, strings.prefsNightModeValuesSystemManual)

    /** "Explore" is listed only with a knowledge graph. */
    private fun bibleBookmarkModalOptions(): List<DictOption> {
        val all = dictOptionsFrom(strings.prefsBibleBookmarkModalActionNames, strings.prefsBibleBookmarkModalActionIds)
        return if (knowledgeGraph?.availability?.value is KgAvailability.Available) all
        else all.filterNot { it.initials == EXPLORE_BUTTON }
    }

    /** As [writeInverseSet] for the options that were shown, but a hidden "Explore" that was not shown stays hidden. */
    private fun writeBibleBookmarkModalButtons(key: String, positive: Set<String>) {
        val offered = _snapshot.value.bibleBookmarkModalOptions.map { it.initials }.toSet()
        val unlisted = if (EXPLORE_BUTTON in offered) emptySet()
            else readStringSet(key, emptySet()).filter { it == EXPLORE_BUTTON }.toSet()
        settings.setStringSet(key, offered - positive + unlisted)
    }

    private fun genBookmarkModalOptions(): List<DictOption> =
        dictOptionsFrom(strings.prefsGenBookmarkModalActionNames, strings.prefsGenBookmarkModalActionIds)

    private fun experimentalFeatureOptions(): List<DictOption> =
        dictOptionsFrom(strings.experimentalFeaturesNames, strings.experimentalFeaturesValues)

    // ---- Snapshot construction ----

    private fun build(): AppSettingsSnapshot {
        val bibleBookmarkModalOptions = bibleBookmarkModalOptions()
        val genBookmarkModalOptions = genBookmarkModalOptions()
        val experimentalFeatureOptions = experimentalFeatureOptions()

        return AppSettingsSnapshot(
            // Dictionaries
            greekDicts = readDictionarySelection("strongs_greek_dictionary", greekDictOptions),
            hebrewDicts = readDictionarySelection("strongs_hebrew_dictionary", hebrewDictOptions),
            greekMorph = readDictionarySelection("robinson_greek_morphology", greekMorphOptions),
            strongsNumbering = settings.strongsGreekNumbering(),
            enabledWordLookupDicts = readInverseSet(
                "disabled_word_lookup_dictionaries", wordLookupDictOptions.map { it.initials }.toSet()
            ),
            greekDictOptions = greekDictOptions,
            hebrewDictOptions = hebrewDictOptions,
            greekMorphOptions = greekMorphOptions,
            wordLookupDictOptions = wordLookupDictOptions,
            hasAnyDictionary = greekDictOptions.isNotEmpty() || hebrewDictOptions.isNotEmpty() ||
                greekMorphOptions.isNotEmpty() || wordLookupDictOptions.isNotEmpty(),
            // Behavior
            navigateToVerse = readBool("navigate_to_verse_pref", false),
            openLinksInSpecialWindow = readBool("open_links_in_special_window_pref", true),
            trustedLinkDomains = TrustedLinkDomains(settings).domains(),
            trustedLinkDomainsVisible = !platform.isDiscreteBuild && !readBool("discrete_mode", false),
            screenKeepOn = readBool("screen_keep_on_pref", false),
            doubleTapToFullscreen = settings.doubleTapToFullscreen(),
            doubleTapFullscreenAvailable = platform.doubleTapFullscreenAvailable,
            autoFullscreen = readBool("auto_fullscreen_pref", false),
            toolbarButtonActions = readString("toolbar_button_actions", "default").ifBlank { "default" },
            bibleViewSwipeMode = readString("bible_view_swipe_mode", "CHAPTER"),
            disableTwoStepBookmarking = readBool("disable_two_step_bookmarking", false),
            volumeKeysScroll = readBool("volume_keys_scroll", true),
            nightMode = readString("night_mode_pref3", "system"),
            // Display
            locale = readString("locale_pref", ""),
            disableClickToEdit = readBool("disable_click_to_edit", false),
            notesContentType = readString("notes_content_type", "HTML"),
            fontSizeMultiplier = settings.getInt("font_size_multiplier", 100),
            hideStatusBar = readBool("hide_status_bar", false),
            // See kdoc: settings.xml's defaultValue="true" for this key is inert stray text.
            fullScreenHideButtons = readBool("full_screen_hide_buttons_pref", false),
            hideWindowButtons = readBool("hide_window_buttons", false),
            textUnderWindowButtons = settings.textUnderWindowButtons(),
            hideBibleReferenceOverlay = readBool("hide_bible_reference_overlay", false),
            showActiveWindowIndicator = readBool("show_active_window_indicator", true),
            enabledBibleBookmarkModalButtons = readInverseSet(
                "disable_bible_bookmark_modal_buttons", bibleBookmarkModalOptions.map { it.initials }.toSet()
            ),
            enabledGenBookmarkModalButtons = readInverseSet(
                "disable_gen_bookmark_modal_buttons", genBookmarkModalOptions.map { it.initials }.toSet()
            ),
            bibleBookmarkModalOptions = bibleBookmarkModalOptions,
            genBookmarkModalOptions = genBookmarkModalOptions,
            useSystemColors = readBool(USE_SYSTEM_COLORS_KEY, false),
            systemColorsAvailable = platform.systemColorsAvailable,
            exactWorkspaceColor = readBool(EXACT_WORKSPACE_COLOR_KEY, false),
            // E-ink
            displayColorMode = readString("display_color_mode", DisplayColorMode.defaultFor(platform.isOnyx).value),
            einkMode = readBool("eink_mode", false),
            disableAnimations = readBool("disable_animations", false),
            showActivityInMenu = activityMenu?.enabled?.value ?: false,
            activityMenuVisible = activityMenu != null,
            showSystemNotifications = systemNotifications?.enabled?.value ?: false,
            systemNotificationsVisible = systemNotifications != null,
            systemNotificationsDenied = denied,
            notificationSettingsLinkAvailable = notificationSettingsLink != null,
            // Persecution
            discreteMode = readBool("discrete_mode", false),
            showCalculator = readBool("show_calculator", false),
            calculatorPin = readString("calculator_pin", "1234"),
            // Features / advanced / developer
            experimentalFeatures = readStringSet("experimental_features", emptySet()),
            experimentalFeatureOptions = experimentalFeatureOptions,
            enableBluetooth = readBool("enable_bluetooth_pref", true),
            requestSdcardPermission = readBool("request_sdcard_permission_pref", false),
            showErrorbox = readBool("show_errorbox", false),
            // Choice entries
            toolbarButtonActionChoices = choicesFrom(
                strings.prefsToolbarButtonActionDescriptions, strings.prefsToolbarButtonActionValues
            ),
            bibleViewSwipeModeChoices = choicesFrom(
                strings.prefsBibleViewSwipeModeDescriptions, strings.prefsBibleViewSwipeModeValues
            ),
            nightModeChoices = nightModeChoices(),
            localeChoices = choicesFrom(strings.prefsInterfaceLocaleDescriptions, strings.prefsInterfaceLocaleValues),
            notesContentTypeChoices = choicesFrom(strings.prefsNotesContentTypeEntries, strings.prefsNotesContentTypeValues),
            displayColorModeChoices = choicesFrom(strings.prefsDisplayColorModeNames, strings.prefsDisplayColorModeValues),
            // Visibility flags (mirror SettingsFragment.onCreatePreferences gating exactly).
            // Classic only hides discrete_mode + show_calculator when isDiscrete
            // (SettingsActivity.kt: `if (BuildVariant.Appearance.isDiscrete) isVisible = false`);
            // the category header, discrete_help and calculator_pin are never gated.
            discreteTogglesVisible = !platform.isDiscreteBuild,
            betaFeaturesVisible = platform.isBeta,
            sdcardPermissionVisible = platform.sdcardPermissionVisible,
            openLinksVisible = platform.openLinksVisible,
            debugToolsVisible = platform.debugToolsVisible,
            legacyImportVisible = platform.legacyImportVisible,
        )
    }

    // ---- Writes ----

    override fun setBool(key: String, value: Boolean) {
        if (key == ActivityMenuPreference.KEY && activityMenu != null) activityMenu.set(value)
        else if (key == SystemNotificationsPreference.KEY && systemNotifications != null) systemNotifications.set(value)
        else if (useRealShared(key)) devicePrefs.setBoolean(key, value)
        else settings.setBoolean(key, value)
        refresh()
        if (key == "hide_status_bar") platform.onSystemBarSettingChanged()
        platform.onSettingChanged(key)
    }

    override fun setString(key: String, value: String) {
        if (useRealShared(key)) devicePrefs.setString(key, value)
        else if (key == STRONGS_GREEK_NUMBERING_KEY) settings.applyStrongsNumberingChange(platform) { settings.setString(key, value) }
        else settings.setString(key, value)
        refresh()
        platform.onSettingChanged(key)
    }

    override fun setInt(key: String, value: Int) {
        // PreferenceStore.putInt never checks useRealShared - always settings.
        settings.setInt(key, value)
        refresh()
        platform.onSettingChanged(key)
    }

    override fun setStringSet(key: String, value: Set<String>) {
        when (key) {
            "disabled_word_lookup_dictionaries" ->
                writeInverseSet(key, value, wordLookupDictOptions.map { it.initials }.toSet())
            "disable_bible_bookmark_modal_buttons" -> writeBibleBookmarkModalButtons(key, value)
            "disable_gen_bookmark_modal_buttons" ->
                writeInverseSet(key, value, genBookmarkModalOptions().map { it.initials }.toSet())
            else -> settings.setStringSet(key, value)
        }
        refresh()
        platform.onSettingChanged(key)
    }

    override fun refresh() {
        val job = synchronized(refreshLock) {
            val generation = ++refreshGeneration
            _snapshot.value = build()
            denialRefresh?.cancel()
            notificationsDenied?.let { port ->
                scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        val result = port.isDenied()
                        synchronized(refreshLock) {
                            if (generation == refreshGeneration) {
                                denied = result
                                _snapshot.update { it.copy(systemNotificationsDenied = result) }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e("AppSettingsService", "Could not read notification authorization", e)
                    }
                }.also { denialRefresh = it }
            }
        }
        job?.start()
    }

    override fun openNotificationSettings() { notificationSettingsLink?.open() }
}
