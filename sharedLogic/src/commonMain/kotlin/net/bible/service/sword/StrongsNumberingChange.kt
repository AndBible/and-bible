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
package net.bible.service.sword

import net.bible.android.control.page.window.WindowControl
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.search.SearchResultsCache
import net.bible.sharedcore.settings.SettingsPlatformFlags
import net.bible.sharedcore.settings.strongsGreekNumbering
import org.koin.mp.KoinPlatform

/**
 * Runs [write], which may change the Greek Strong's numbering. Only when the value really changed, drops the texts and
 * search results made with the old one, sends every open window its new config, and has [platform] reload the windows.
 *
 * The config is sent apart from the reload because a commentary window whose text did not change skips the reload.
 */
internal fun AppSettings.applyStrongsNumberingChange(platform: SettingsPlatformFlags?, write: () -> Unit) {
    val before = strongsGreekNumbering()
    write()
    if (strongsGreekNumbering() == before) return
    SwordContentFacade.clearCaches()
    val koin = KoinPlatform.getKoinOrNull()
    koin?.getOrNull<SearchResultsCache>()?.clear()
    koin?.getOrNull<WindowControl>()?.currentWindowRepositoryOrNull?.updateAllWindowsTextDisplaySettings()
    platform?.reloadReadingWindows()
}
