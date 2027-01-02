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

import kotlinx.coroutines.flow.MutableStateFlow
import net.bible.sharedlogic.knowledgegraph.KgAvailability
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraphService
import net.bible.android.TestBibleApplication
import net.bible.android.view.activity.nav.SystemBarSettingChanges
import net.bible.service.common.CommonUtils
import net.bible.sharedcore.settings.DictOption
import net.bible.sharedcore.settings.doubleTapToFullscreen
import net.bible.test.DatabaseResetter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class FakeDictionaryOptionsProvider(
    override val wordLookupDictOptions: List<DictOption> = emptyList(),
    override val greekDictOptions: List<DictOption> = emptyList(),
    override val hebrewDictOptions: List<DictOption> = emptyList(),
    override val greekMorphOptions: List<DictOption> = emptyList(),
) : DictionaryOptionsProvider

@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class)
class AppSettingsServiceImplTest {
    @After fun tearDown() = DatabaseResetter.resetDatabase()

    @Test fun legacyPaletteStyleDoesNotAffectTheRealAndroidHost() {
        CommonUtils.settings.setString("theme_palette_style", "fidelity")
        val service = AppSettingsServiceImpl(FakeDictionaryOptionsProvider())
        val job = kotlinx.coroutines.Job()
        try {
            val controller = net.bible.sharedcore.settings.AppSettingsController(
                service, kotlinx.coroutines.CoroutineScope(job + kotlinx.coroutines.Dispatchers.Unconfined),
                net.bible.sharedcore.settings.AppSettingsLabels.forTest(), onNavigate = {},
            )
            assertFalse(controller.state.value.items.any { it.key == "theme_palette_style" })
        } finally {
            job.cancel()
            CommonUtils.settings.removeString("theme_palette_style")
        }
    }

    @Test fun doubleTapDefaultStaysOnForAndroidAndStoredChoicesWin() {
        CommonUtils.settings.removeBoolean("double_tap_to_fullscreen")
        val service = AppSettingsServiceImpl(FakeDictionaryOptionsProvider())
        val job = kotlinx.coroutines.Job()
        try {
            val controller = net.bible.sharedcore.settings.AppSettingsController(
                service, kotlinx.coroutines.CoroutineScope(job + kotlinx.coroutines.Dispatchers.Unconfined),
                net.bible.sharedcore.settings.AppSettingsLabels.forTest(), onNavigate = {},
            )
            fun row() = controller.state.value.items.single { it.key == "double_tap_to_fullscreen" }
                as net.bible.sharedcore.settings.SettingsItem.SwitchRow
            assertTrue(CommonUtils.settings.doubleTapToFullscreen())
            assertTrue(row().visible)
            assertTrue(row().checked)
            for (stored in listOf(false, true)) {
                service.setBool("double_tap_to_fullscreen", stored)
                assertEquals(stored, CommonUtils.settings.doubleTapToFullscreen())
                assertEquals(stored, row().checked)
            }
        } finally {
            job.cancel()
        }
    }

    @Test fun realReadersKeepOnyxDefaultAndPersistedChoices() {
        val originalBrand = android.os.Build.BRAND
        val originalChoice = CommonUtils.settings.getString("display_color_mode", null)
        try {
            for (brand in listOf("onyx", "google")) {
                org.robolectric.shadows.ShadowBuild.setBrand(brand)
                CommonUtils.settings.removeString("display_color_mode")
                val expected = if (brand == "onyx") "monochrome" else "normal"
                assertEquals(expected, CommonUtils.settings.displayColorMode.value)
                assertEquals(expected, AppSettingsServiceImpl().snapshot.value.displayColorMode)
                for (choice in listOf("bw", "monochrome")) {
                    AppSettingsServiceImpl().setString("display_color_mode", choice)
                    assertEquals(choice, CommonUtils.settings.displayColorMode.value)
                    assertEquals(choice, AppSettingsServiceImpl().snapshot.value.displayColorMode)
                }
            }
        } finally {
            org.robolectric.shadows.ShadowBuild.setBrand(originalBrand)
            CommonUtils.settings.setString("display_color_mode", originalChoice)
        }
    }

    private val abcOptions = listOf(DictOption("A", "A"), DictOption("B", "B"), DictOption("C", "C"))

    // --- (a) PreferenceStore routing: realShared keys must NOT land in CommonUtils.settings ---

    @Test fun realSharedKey_discreteMode_writesToRealSharedPreferences_notSettingsDb() {
        val service = AppSettingsServiceImpl()

        service.setBool("discrete_mode", true)

        assertTrue(CommonUtils.realSharedPreferences.getBoolean("discrete_mode", false))
        // The classic PreferenceStore never touches CommonUtils.settings for this key.
        assertFalse(CommonUtils.settings.getBoolean("discrete_mode", false))
        assertTrue(service.snapshot.value.discreteMode)
    }

    @Test fun trustedDomainsRowTracksRuntimeDiscreteModeWithoutLosingDomains() {
        val prefs = CommonUtils.realSharedPreferences
        val original = prefs.getBoolean("discrete_mode", false)
        val key = net.bible.sharedcore.links.TrustedLinkDomains.KEY
        val domains = CommonUtils.settings.getStringSet(key)
        val job = kotlinx.coroutines.Job()
        try {
            prefs.edit().putBoolean("discrete_mode", false).commit()
            CommonUtils.settings.setStringSet(key, setOf("example.org"))
            val service = AppSettingsServiceImpl(FakeDictionaryOptionsProvider())
            val controller = net.bible.sharedcore.settings.AppSettingsController(
                service, kotlinx.coroutines.CoroutineScope(job + kotlinx.coroutines.Dispatchers.Unconfined),
                net.bible.sharedcore.settings.AppSettingsLabels.forTest(), onNavigate = {},
            )
            fun visible() = controller.state.value.items.single { it.key == key }.visible
            // The discrete flavour is discrete whatever the preference says, so there the row never shows.
            val flavourDiscrete = net.bible.service.common.BuildVariant.Appearance.isDiscrete
            assertEquals(!flavourDiscrete, visible())
            service.setBool("discrete_mode", true)
            assertTrue(CommonUtils.isDiscrete)
            assertFalse(visible())
            assertEquals(setOf("example.org"), service.snapshot.value.trustedLinkDomains)
            service.setBool("discrete_mode", false)
            assertEquals(!flavourDiscrete, visible())
            assertEquals(setOf("example.org"), service.snapshot.value.trustedLinkDomains)
        } finally {
            job.cancel()
            prefs.edit().putBoolean("discrete_mode", original).commit()
            CommonUtils.settings.setStringSet(key, domains)
        }
    }

    @Test fun normalKey_einkMode_writesToSettingsDb_notRealShared() {
        val service = AppSettingsServiceImpl()

        service.setBool("eink_mode", true)

        assertTrue(CommonUtils.settings.getBoolean("eink_mode", false))
        assertFalse(CommonUtils.realSharedPreferences.getBoolean("eink_mode", false))
        assertTrue(service.snapshot.value.einkMode)
    }

    @Test fun writingHideStatusBarAnnouncesIt() {
        var seen = 0
        val subscription = SystemBarSettingChanges.changes.subscribe { seen++ }
        try {
            AppSettingsServiceImpl().setBool("hide_status_bar", true)
            assertEquals(1, seen)
            AppSettingsServiceImpl().setBool("volume_keys_scroll", true)
            assertEquals("other keys do not announce it", 1, seen)
        } finally {
            subscription.cancel()
            CommonUtils.settings.setBoolean("hide_status_bar", false)
        }
    }

    // --- (b) Inverse multi-select round trip ---

    @Test fun inverseSet_presentsEnabledAsAllOptionsMinusStoredDisabled() {
        CommonUtils.settings.setStringSet("disabled_word_lookup_dictionaries", setOf("B"))
        val service = AppSettingsServiceImpl(FakeDictionaryOptionsProvider(wordLookupDictOptions = abcOptions))

        assertEquals(setOf("A", "C"), service.snapshot.value.enabledWordLookupDicts)
    }

    @Test fun inverseSet_writeConvertsPositiveSelectionBackToDisabledSet() {
        CommonUtils.settings.setStringSet("disabled_word_lookup_dictionaries", setOf("B"))
        val service = AppSettingsServiceImpl(FakeDictionaryOptionsProvider(wordLookupDictOptions = abcOptions))

        // User now selects only "A" as enabled -> B and C become disabled.
        service.setStringSet("disabled_word_lookup_dictionaries", setOf("A"))

        assertEquals(setOf("B", "C"), CommonUtils.settings.getStringSet("disabled_word_lookup_dictionaries", emptySet()))
        assertEquals(setOf("A"), service.snapshot.value.enabledWordLookupDicts)
    }

    @Test fun inverseSet_defaultDisabledIsEmpty_soAllOptionsStartEnabled() {
        val service = AppSettingsServiceImpl(FakeDictionaryOptionsProvider(wordLookupDictOptions = abcOptions))

        assertEquals(setOf("A", "B", "C"), service.snapshot.value.enabledWordLookupDicts)
    }

    // --- (b2) Positive dictionary selections (#4253): the dialog snapshot restricts the stored set to installed options ---

    private fun greekSnapshot(stored: Set<String>?): Set<String> {
        if (stored != null) CommonUtils.settings.setStringSet("strongs_greek_dictionary", stored)
        return AppSettingsServiceImpl(FakeDictionaryOptionsProvider(greekDictOptions = abcOptions)).snapshot.value.greekDicts
    }

    @Test fun dictionarySelection_storedSetNamingOnlyUninstalledIdsShowsAllOptionsChecked() {
        assertEquals(setOf("A", "B", "C"), greekSnapshot(setOf("Deleted1", "Deleted2")))
    }

    @Test fun dictionarySelection_mixedStoredSetShowsTheIntersection() {
        assertEquals(setOf("B"), greekSnapshot(setOf("B", "Deleted")))
    }

    @Test fun dictionarySelection_emptyStoredSetShowsAllOptions() {
        assertEquals(setOf("A", "B", "C"), greekSnapshot(emptySet()))
    }

    @Test fun dictionarySelection_hebrewAndRobinsonUseTheSameRule() {
        CommonUtils.settings.setStringSet("strongs_hebrew_dictionary", setOf("Deleted"))
        CommonUtils.settings.setStringSet("robinson_greek_morphology", setOf("C", "Deleted"))
        val snapshot = AppSettingsServiceImpl(
            FakeDictionaryOptionsProvider(hebrewDictOptions = abcOptions, greekMorphOptions = abcOptions)
        ).snapshot.value
        assertEquals(setOf("A", "B", "C"), snapshot.hebrewDicts)
        assertEquals(setOf("C"), snapshot.greekMorph)
    }

    // --- static-array-backed inverse prefs (bookmark modal buttons) exercise the same conversion
    // without needing the dictionary-options seam. ---

    @Test fun bibleBookmarkModalButtons_inverseRoundTrip() {
        val service = AppSettingsServiceImpl()
        val all = service.snapshot.value.bibleBookmarkModalOptions.map { it.initials }.toSet()
        assertTrue(all.contains("BOOKMARK"))

        // User deselects only "BOOKMARK" -> the enabled (positive) set sent is all-minus-BOOKMARK,
        // which the impl must convert to a stored DISABLED set of exactly {"BOOKMARK"}.
        service.setStringSet("disable_bible_bookmark_modal_buttons", all - "BOOKMARK")

        assertEquals(all - "BOOKMARK", service.snapshot.value.enabledBibleBookmarkModalButtons)
        assertEquals(setOf("BOOKMARK"), CommonUtils.settings.getStringSet("disable_bible_bookmark_modal_buttons", emptySet()))
    }

    @Test fun exploreIsOfferedAmongTheBibleButtonsOnlyWithAKnowledgeGraph() {
        fun options(state: KgAvailability) = AppSettingsServiceImpl(
            FakeDictionaryOptionsProvider(),
            knowledgeGraph = object : KnowledgeGraph by KnowledgeGraphService(addons = { emptyList() }) {
                override val availability = MutableStateFlow(state)
            },
        ).snapshot.value.bibleBookmarkModalOptions

        assertFalse(options(KgAvailability.Absent).any { it.initials == "EXPLORE" })
        val offered = options(KgAvailability.Available(emptySet(), emptySet(), "1"))
        assertEquals(DictOption("EXPLORE", "Explore"), offered.last())
        assertEquals(options(KgAvailability.Absent), offered.dropLast(1))
    }

    // --- defaults / visibility flags sanity (documents the quirks noted in the impl kdoc) ---

    @Test fun defaults_matchClassicScreenBehavior() {
        val service = AppSettingsServiceImpl()
        val s = service.snapshot.value

        assertEquals("system", s.nightMode) // fragment override, not the XML "manual" default
        assertFalse(s.fullScreenHideButtons) // XML defaultValue="true" is inert stray text - see impl kdoc
        assertEquals("1234", s.calculatorPin)
        assertEquals(100, s.fontSizeMultiplier)
        assertTrue(s.toolbarButtonActionChoices.isNotEmpty())
        assertTrue(s.nightModeChoices.isNotEmpty())
    }

    @Test fun snapshotBuildsWithRealDictionaryProvider_noModulesNeeded() {
        // Smoke-tests the production wiring (RealDictionaryOptionsProvider -> Books.installed())
        // does not throw, and hasAnyDictionary is consistent with the returned option lists -
        // whether any dictionaries are "installed" depends on the test's Sword module fixtures,
        // which this test intentionally does not depend on.
        val service = AppSettingsServiceImpl()
        val s = service.snapshot.value
        val anyOptionsPresent = s.greekDictOptions.isNotEmpty() || s.hebrewDictOptions.isNotEmpty() ||
            s.greekMorphOptions.isNotEmpty() || s.wordLookupDictOptions.isNotEmpty()
        assertEquals(anyOptionsPresent, s.hasAnyDictionary)
    }
}
