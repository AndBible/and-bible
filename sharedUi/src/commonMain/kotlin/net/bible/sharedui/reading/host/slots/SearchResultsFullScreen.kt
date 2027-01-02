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

package net.bible.sharedui.reading.host.slots

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.bible.sharedcore.platform.AppSettings

/**
 * The remembered choice to let the search results fill the screen (#4434); off by default. One choice for every
 * window and every kind of search, so the windows' sessions share one instance.
 */
@kotlin.native.HiddenFromObjC
class SearchResultsFullScreen(private val settings: AppSettings) {
    private val _on = MutableStateFlow(settings.getBoolean(SEARCH_RESULTS_FULL_SCREEN_KEY, false))
    val on: StateFlow<Boolean> = _on.asStateFlow()

    fun set(value: Boolean) {
        settings.setBoolean(SEARCH_RESULTS_FULL_SCREEN_KEY, value)
        _on.value = value
    }
}

internal const val SEARCH_RESULTS_FULL_SCREEN_KEY = "search_results_full_screen"
