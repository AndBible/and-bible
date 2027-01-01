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

@file:OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)

package net.bible.sharedui.reading.session

import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.serializer
import net.bible.android.database.IdType
import net.bible.android.database.WorkspaceEntities
import net.bible.android.database.json
import net.bible.sharedcore.bibleview.BibleViewEvents
import net.bible.sharedcore.bibleview.JsCall
import net.bible.sharedcore.bibleview.JsExpr
import net.bible.sharedcore.settings.StrongsNumbering
import net.bible.sharedcore.settings.StrongsTabKind
import net.bible.sharedlogic.knowledgegraph.KgAvailability

/**
 * Everything the `set_config` command reads, gathered by the platform (Android reads its
 * `CommonUtils.settings` and window state; iOS will read its own). [themeColors] is the already
 * rendered colour-roles JSON (or the literal `null`), produced by the platform's palette code.
 */
@kotlin.native.HiddenFromObjC
data class ConfigInputs(
    val displaySettings: WorkspaceEntities.TextDisplaySettings,
    val isActive: Boolean,
    val isBottomWindow: Boolean,
    val hasActiveIndicator: Boolean,
    val nightMode: Boolean,
    val showErrorBox: Boolean,
    val favouriteLabels: List<IdType>,
    val recentLabels: List<IdType>,
    val studyPadCursors: Map<IdType, Int>,
    val autoAssignLabels: List<IdType>,
    val hideCompareDocuments: Set<String>,
    val limitAmbiguousModalSize: Boolean,
    val windowDisplayId: String,
    val disableBibleModalButtons: Set<String>,
    val disableGenericModalButtons: Set<String>,
    val monochromeMode: Boolean,
    val einkMode: Boolean,
    val colorEinkMode: Boolean,
    val pureMonochromeMode: Boolean,
    val disableAnimations: Boolean,
    val fontSizeMultiplier: Float,
    val enabledExperimentalFeatures: List<String>,
    val themeColors: String,
    val disableClickToEdit: Boolean,
    val llmConfigured: Boolean,
    val notesContentType: String,
    val strongsNumbering: StrongsNumbering,
    /** Whether the platform can speak (TTS); gates BibleView's Listen in Loop independently of the user's modal-button choices. */
    val speakSupported: Boolean = true,
    /** Null preserves Android's separate URL/reload_addons source; host platforms supply their live font catalog. */
    val fontModuleNames: List<String>? = null,
    /** Stronger selection and bookmark highlights for tutorial video captures (Android `-PvideoLook=true`). */
    val strongHighlights: Boolean = false,
    /** What the installed Bible knowledge graph offers; [KgAvailability.Absent] when there is none. */
    val knowledgeGraph: KgAvailability = KgAvailability.Absent,
    val strongsLastTabKind: StrongsTabKind = StrongsTabKind.ENTITY,
)

/** Builds the `set_config` JS call; pure, so equal inputs give the identical script. */
@kotlin.native.HiddenFromObjC
object ConfigCommand {
    fun build(initial: Boolean, inputs: ConfigInputs): JsCall = inputs.run {
        val favouriteLabelsJson = json.encodeToString(serializer(), favouriteLabels)
        val recentLabelsJson = json.encodeToString(serializer(), recentLabels)
        val studyPadCursorsJson = json.encodeToString(serializer(), studyPadCursors)
        val autoAssignLabelsJson = json.encodeToString(serializer(), autoAssignLabels)
        val hideCompareDocumentsJson = json.encodeToString(serializer(), hideCompareDocuments)
        val limitAmbiguousModalSizeJson = json.encodeToString(serializer(), limitAmbiguousModalSize)
        val disableBibleModalButtonsJson = json.encodeToString(serializer(), disableBibleModalButtons)
        val disableGenericModalButtonsJson = json.encodeToString(serializer(), disableGenericModalButtons)
        val enabledExperimentalFeaturesJson = json.encodeToString(serializer(), enabledExperimentalFeatures)
        val knowledgeGraphJson = knowledgeGraphJson(knowledgeGraph)
        BibleViewEvents.setConfig(JsExpr("""
                {
                    config: ${displaySettings.toJson()},
                    appSettings: {
                        activeWindow: $isActive,
                        isBottomWindow: $isBottomWindow,
                        hasActiveIndicator: $hasActiveIndicator,
                        nightMode: $nightMode,
                        errorBox: $showErrorBox,
                        favouriteLabels: $favouriteLabelsJson,
                        recentLabels: $recentLabelsJson,
                        studyPadCursors: $studyPadCursorsJson,
                        autoAssignLabels: $autoAssignLabelsJson,
                        hideCompareDocuments: $hideCompareDocumentsJson,
                        limitAmbiguousModalSize: $limitAmbiguousModalSizeJson,
                        windowId: '$windowDisplayId',
                        disableBibleModalButtons: $disableBibleModalButtonsJson, 
                        disableGenericModalButtons: $disableGenericModalButtonsJson, 
                        monochromeMode: $monochromeMode,
                        einkMode: $einkMode,
                        colorEinkMode: $colorEinkMode,
                        pureMonochromeMode: $pureMonochromeMode,
                        disableAnimations: $disableAnimations,
                        fontSizeMultiplier: $fontSizeMultiplier,
                        enabledExperimentalFeatures: $enabledExperimentalFeaturesJson,
                        themeColors: $themeColors,
                        disableClickToEdit:  $disableClickToEdit,
                        llmConfigured: $llmConfigured,
                        notesContentType: "$notesContentType",
                        strongsNumbering: "${strongsNumbering.name}",
                        speakSupported: $speakSupported,
                        strongHighlights: $strongHighlights,
                        knowledgeGraph: $knowledgeGraphJson,
                        strongsLastTabKind: "${strongsLastTabKind.value}",
                        ${fontModuleNames?.let { "fontModuleNames: ${json.encodeToString(it)}," }.orEmpty()}
                    },
                    initial: $initial,
                    }
                """))
    }

    /** The type and feature names come from a third-party file, so they go through the JSON encoder. */
    private fun knowledgeGraphJson(availability: KgAvailability): String {
        val available = availability as? KgAvailability.Available
        return buildJsonObject {
            put("available", available != null)
            putJsonArray("types") { available?.types?.sorted()?.forEach { add(it) } }
            putJsonArray("features") { available?.features?.sorted()?.forEach { add(it) } }
        }.toString()
    }
}

/** The BibleView modal buttons to switch off: the user's [disabled] set, plus the "SPEAK" button where the platform cannot speak. */
@kotlin.native.HiddenFromObjC
fun withSpeakGate(disabled: Set<String>, speakSupported: Boolean): Set<String> =
    if (speakSupported) disabled else disabled + "SPEAK"
