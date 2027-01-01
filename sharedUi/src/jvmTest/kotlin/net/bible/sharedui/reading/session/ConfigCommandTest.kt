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


package net.bible.sharedui.reading.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import net.bible.android.database.IdType
import net.bible.android.database.WorkspaceEntities
import net.bible.sharedcore.settings.StrongsNumbering
import net.bible.sharedcore.settings.StrongsTabKind
import net.bible.sharedlogic.knowledgegraph.KgAvailability

class ConfigCommandTest {
    private val labelA = IdType("00000000-0000-0000-0000-00000000000a")
    private val labelB = IdType("00000000-0000-0000-0000-00000000000b")

    private fun inputs() = ConfigInputs(
        displaySettings = WorkspaceEntities.TextDisplaySettings(),
        isActive = true,
        isBottomWindow = true,
        hasActiveIndicator = true,
        nightMode = true,
        showErrorBox = true,
        favouriteLabels = listOf(labelA),
        recentLabels = listOf(labelA, labelB),
        studyPadCursors = mapOf(labelB to 7),
        autoAssignLabels = listOf(labelB),
        hideCompareDocuments = setOf("KJV"),
        limitAmbiguousModalSize = true,
        windowDisplayId = "abcde",
        disableBibleModalButtons = setOf("share"),
        disableGenericModalButtons = setOf("copy"),
        monochromeMode = true,
        einkMode = true,
        colorEinkMode = true,
        pureMonochromeMode = true,
        disableAnimations = true,
        fontSizeMultiplier = 1.5f,
        enabledExperimentalFeatures = listOf("exp1"),
        themeColors = """{"primary":"#112233"}""",
        disableClickToEdit = true,
        llmConfigured = true,
        notesContentType = "MARKDOWN",
        strongsNumbering = StrongsNumbering.BOTH,
    )

    private fun noSpace(s: String) = s.replace(" ", "")

    @Test
    fun strongHighlightsIsOffByDefaultAndPassedWhenOn() {
        assertTrue(noSpace(ConfigCommand.build(false, inputs()).js).contains("strongHighlights:false"))
        val on = noSpace(ConfigCommand.build(false, inputs().copy(strongHighlights = true)).js)
        assertTrue(on.contains("strongHighlights:true"), on)
    }

    @Test
    fun initialConfigCarriesAllFlags() {
        val js = noSpace(ConfigCommand.build(true, inputs()).js)
        listOf(
            "monochromeMode:true", "einkMode:true", "colorEinkMode:true", "pureMonochromeMode:true",
            "disableAnimations:true", "disableClickToEdit:true", "llmConfigured:true",
            "activeWindow:true", "isBottomWindow:true", "hasActiveIndicator:true", "nightMode:true",
            "errorBox:true", "limitAmbiguousModalSize:true", "initial:true",
            "fontSizeMultiplier:1.5", "windowId:'abcde'", "notesContentType:\"MARKDOWN\"",
            "favouriteLabels:[\"${labelA}\"]", "recentLabels:[\"${labelA}\",\"${labelB}\"]",
            "autoAssignLabels:[\"${labelB}\"]", "studyPadCursors:{\"${labelB}\":7}",
            "hideCompareDocuments:[\"KJV\"]", "disableBibleModalButtons:[\"share\"]",
            "disableGenericModalButtons:[\"copy\"]", "enabledExperimentalFeatures:[\"exp1\"]",
            "themeColors:{\"primary\":\"#112233\"}",
        ).forEach { assertTrue(js.contains(it), "missing $it in $js") }
        assertTrue(js.startsWith("bibleView.emit(\"set_config\","), js)
    }

    @Test
    fun configCarriesTheSpeakCapabilityApartFromTheModalButtons() {
        assertTrue(noSpace(ConfigCommand.build(true, inputs()).js).contains("speakSupported:true"), "default is speech-capable (Android)")
        val off = noSpace(ConfigCommand.build(true, inputs().copy(
            speakSupported = false, disableBibleModalButtons = withSpeakGate(emptySet(), false),
        )).js)
        assertTrue(off.contains("speakSupported:false"), off)
    }

    /** The names are the values of `StrongsNumbering` in config.ts. */
    @Test
    fun configCarriesTheStrongsNumberingByName() {
        for ((numbering, name) in listOf(
            StrongsNumbering.AS_IN_BIBLE to "AS_IN_BIBLE",
            StrongsNumbering.DICTIONARY_FORM to "DICTIONARY_FORM",
            StrongsNumbering.BOTH to "BOTH",
        )) {
            val js = noSpace(ConfigCommand.build(false, inputs().copy(strongsNumbering = numbering)).js)
            assertTrue(js.contains("strongsNumbering:\"$name\","), js)
        }
    }

    @Test
    fun configCarriesTheKindOfTheLastChosenStrongsTab() {
        for (kind in StrongsTabKind.entries) {
            val js = noSpace(ConfigCommand.build(false, inputs().copy(strongsLastTabKind = kind)).js)
            assertTrue(js.contains("strongsLastTabKind:\"${kind.value}\","), js)
        }
    }

    @Test
    fun configSaysThatThereIsNoKnowledgeGraph() {
        val js = ConfigCommand.build(false, inputs()).js
        assertTrue(js.contains("knowledgeGraph: {\"available\":false,\"types\":[],\"features\":[]},"), js)
    }

    @Test
    fun configCarriesTheKnowledgeGraphWithSortedLists() {
        val graph = KgAvailability.Available(setOf("place", "person"), setOf("times", "locations"), "1")
        val js = ConfigCommand.build(false, inputs().copy(knowledgeGraph = graph)).js
        val expected = "knowledgeGraph: {\"available\":true,\"types\":[\"person\",\"place\"],\"features\":[\"locations\",\"times\"]},"
        assertTrue(js.contains(expected), js)
    }

    @Test
    fun initialFlagFollowsTheArgument() {
        assertTrue(noSpace(ConfigCommand.build(false, inputs()).js).contains("initial:false"))
    }

    @Test
    fun configIsStableForEqualInputs() {
        assertEquals(ConfigCommand.build(true, inputs()), ConfigCommand.build(true, inputs()))
    }

    @Test
    fun hostConfigCarriesTheInstalledFontModules() {
        val js = ConfigCommand.build(true, inputs().copy(fontModuleNames = listOf("TTF_Study Font"))).js
        assertTrue(js.contains("fontModuleNames: [\"TTF_Study Font\"]"), js)
        val android = ConfigCommand.build(true, inputs()).js
        assertTrue(!android.contains("fontModuleNames:"), "Android retains its URL/reload_addons font source")
    }

    @Test
    fun speakButtonIsDisabledOnlyWhereSpeechIsUnsupported() {
        assertEquals(setOf("SHARE"), withSpeakGate(setOf("SHARE"), speakSupported = true))
        assertEquals(setOf("SHARE", "SPEAK"), withSpeakGate(setOf("SHARE"), speakSupported = false))
        assertEquals(setOf("SPEAK"), withSpeakGate(setOf("SPEAK"), speakSupported = false))
    }
}
