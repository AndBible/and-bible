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

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import net.bible.sharedui.reading.host.ReadingHostState

/**
 * Platform-free pieces of a reading window's session assembly that the iOS host (and any later host) shares:
 * the document offsets, the active-languages list, the verse chooser and the asker guard of the chooser results.
 */

/**
 * The WebView's document offsets in CSS px (= dp on iOS), the counterpart of Android's `ReadingInsets` ledger
 * (`BibleView.topOffset` / `bottomOffset`).
 *
 * [top] is 0 while the toolbar is up: it is an in-flow row above the panes and pads the status bar itself, so no pane extends
 * under it (Android's `topOffset2` is a constant 0 for the same reason). In full screen on iOS the toolbar is gone but the
 * notch / Dynamic Island safe area stays, so [setSystemTopInset] makes it the top offset then. [bottom] is what overlays the panes' lower edge: the
 * system bottom inset (home indicator) unless the speak bar or agent panel is visible (both reserve space below
 * the panes, and the bottom-most bar pads that inset itself) or the column ends at the on-screen keyboard
 * ([imeBottomPaddingPx]), the minimised-window restore row (40dp, Android's theme
 * `windowButtonHeight`, when the workspace setting [restoreButtonsVisible] is on and [textUnderWindowButtons] is off; read live).
 * Sheets overlay the panes without reserving document space. The agent panel's collapsed height is already
 * reserved in-flow by `ReadingViewScreen`.
 *
 * Every setter fires [onChanged] only when its value really changed, so a benign recomposition does not spam `set_offsets`.
 */
@kotlin.native.HiddenFromObjC
class ReadingOffsets(
    private val restoreButtonsVisible: () -> Boolean = { false },
    /** #4184 `text_under_window_buttons` (read live): text runs under the rail, so no pane reserves its strip. */
    private val textUnderWindowButtons: () -> Boolean = { false },
    private val onChanged: () -> Unit = {},
) {
    private var systemBottomInset = 0f
    private var agentLogVisible = false
    private var speakBarVisible = false
    private var containerSize: Pair<Int, Int>? = null

    private var systemTopInset = 0f
    private val imeBottomPadding = mutableIntStateOf(0)
    private val imePaddingApplied: Boolean get() = imeBottomPadding.intValue > 0

    val top: Float get() = systemTopInset

    /** The top safe-area inset in dp, to be reported only while nothing else pads it (full screen); 0 otherwise. */
    fun setSystemTopInset(dp: Float) = change { if (systemTopInset != dp) { systemTopInset = dp; true } else false }

    /** Aggregate ledger value; document hosts use [bottomForWindow] for the expanded rail's bottom panes. */
    val bottom: Float get() = systemBottom + railHeight

    private val systemBottom: Float get() = if (speakBarVisible || agentLogVisible || imePaddingApplied) 0f else systemBottomInset
    private val railHeight: Float get() =
        if (restoreButtonsVisible() && !textUnderWindowButtons()) WINDOW_BUTTON_HEIGHT_DP else 0f
    private val railCoverage = net.bible.sharedui.reading.ReadingRailCoverage(onChanged)

    fun setRailCoveredWindows(windowIds: Set<String>) = railCoverage.update(windowIds)

    /** One layout pass: the rail-covered windows and the bottom-row windows (null = unknown, the host's rule applies). */
    fun setRailLayout(covered: Set<String>, bottom: Set<String>?) = railCoverage.update(covered, bottom)

    fun bottomForWindow(windowId: String, isBottomWindow: Boolean): Float =
        railCoverage.bottomOffset(windowId, isBottomWindow, systemBottom, railHeight)

    fun setSystemBottomInset(dp: Float) = change { if (systemBottomInset != dp) { systemBottomInset = dp; true } else false }

    /**
     * The bottom padding (px) that ends the reading column at the top of the on-screen keyboard (#4436); 0 without one.
     * It is the whole keyboard inset, so it also clears the system bottom inset, which [bottom] then leaves out.
     */
    val imeBottomPaddingPx: State<Int> get() = imeBottomPadding

    /**
     * The keyboard inset and the system bottom inset it covers, both in px from the bottom edge. As on Android
     * (`ReadingInsets.imePaddingApplied`) the keyboard of the toolbar's search field shrinks nothing: that field is
     * above everything the keyboard covers. Keyed on its focus, not on Find being open: a note can be edited then too.
     * [onChanged] fires when the padding comes or goes, not for each frame of the keyboard's animation.
     */
    fun setKeyboard(imeBottomPx: Int, systemBottomPx: Int, searchFieldFocused: Boolean) = change {
        val wasApplied = imePaddingApplied
        imeBottomPadding.intValue = if (imeBottomPx > systemBottomPx && !searchFieldFocused) imeBottomPx else 0
        wasApplied != imePaddingApplied
    }

    fun setAgentLog(visible: Boolean) = change { if (agentLogVisible != visible) { agentLogVisible = visible; true } else false }

    fun setSpeakBarVisible(visible: Boolean) = change { if (speakBarVisible != visible) { speakBarVisible = visible; true } else false }

    /**
     * The container's size in px. A change after the first report (rotation, an iPad split-view resize) re-sends the offsets
     * even when no term changed: which window sits at the bottom, and so which one pads the bottom inset, depends on the
     * layout the size decides, while the inset itself can stay the same (an iPad has the same home-indicator inset in both
     * orientations). The first report only records the size.
     */
    fun setContainerSize(widthPx: Int, heightPx: Int) {
        val previous = containerSize
        containerSize = widthPx to heightPx
        if (previous != null && previous != containerSize) onChanged()
    }

    /** Re-sends the offsets without a value change (a live [restoreButtonsVisible] / [textUnderWindowButtons] answer may have changed). */
    fun refresh() = onChanged()

    private inline fun change(apply: () -> Boolean) {
        if (apply()) onChanged()
    }
}

private const val WINDOW_BUTTON_HEIGHT_DP = 40f

/** Android's `BibleJavascriptInterface.getActiveLanguages`: the distinct language [codes] as a JSON list. */
@kotlin.native.HiddenFromObjC
fun activeLanguagesJson(codes: List<String>): String =
    codes.distinct().joinToString(",", "[", "]") { "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" }

/**
 * [BibleWindowSession.verseChooser] over the hosted Grid sheet (Android: `openVerseChooserSheetForResult().await()`): the
 * chosen verse's OSIS id, or null when the sheet was dismissed or superseded.
 */
@kotlin.native.HiddenFromObjC
fun readingVerseChooser(hostState: ReadingHostState): suspend () -> String? = { hostState.openVerseChooserSheetForResult().await() }

/**
 * Guards a chooser's asker -> target mapping: an asker whose window is no longer [isOpen] (closed while the chooser was
 * up) yields null, so the answer is dropped instead of being applied to a dead page manager.
 */
@kotlin.native.HiddenFromObjC
fun <T : Any> guardedChooserTarget(isOpen: (asker: Any?) -> Boolean, build: (asker: Any?) -> T?): (asker: Any?) -> T? =
    { asker -> if (asker != null && isOpen(asker)) build(asker) else null }
