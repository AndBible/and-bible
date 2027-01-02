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
package net.bible.sharedui.assembly

import androidx.compose.ui.unit.LayoutDirection
import net.bible.sharedcore.settings.DeviceLocalPrefs
import net.bible.sharedcore.util.languageTagFallbacks
import net.bible.sharedcore.util.modernLanguageTag
import net.bible.sharedui.strings.layoutDirectionForLanguage
import net.bible.sharedui.strings.StringsData

/** Picks the UI language on iOS (spec C4). Pure logic so it is testable without a device. */
object HostUiLanguage {
    private const val FALLBACK = "en"

    /**
     * The `locale_pref` setting if set (blank counts as unset) and supported, else the first of the iOS
     * [preferred] languages that [supported] has, else English. A tag may match through a shorter form: `pt-BR`
     * matches `pt`, `sr-Latn-RS` matches `sr-Latn` and then `sr`; underscores are read as dashes and case
     * is ignored. The answer is the supported tag that matched, so it is always one `iosStrings` can serve.
     */
    fun resolve(localePref: String?, preferred: List<String>, supported: Set<String>): String {
        val byLowercase = supported.associateBy { it.lowercase() }
        return languageTagFallbacks(resolveTag(localePref, preferred, supported)).firstNotNullOfOrNull { byLowercase[it.lowercase()] }
            ?: FALLBACK
    }

    /** The whole tag by which [resolve] found its answer: `zh-Hant-TW` also when [supported] has only `zh`. */
    fun resolveTag(localePref: String?, preferred: List<String>, supported: Set<String>): String {
        val lowercase = supported.mapTo(HashSet()) { it.lowercase() }
        // The settings have the old codes of Hebrew and Indonesian, and the string tables the new ones.
        return (listOfNotNull(localePref?.takeIf { it.isNotBlank() }) + preferred).map { modernLanguageTag(it) }
            .firstOrNull { candidate -> languageTagFallbacks(candidate).any { it.lowercase() in lowercase } } ?: FALLBACK
    }

    /**
     * Whether the resolved UI [language] is written right to left. The app resolves its own UI language
     * (`locale_pref` first), so the layout direction must follow it, not the iOS system language.
     */
    fun isRtl(language: String): Boolean = layoutDirectionForLanguage(language) == LayoutDirection.Rtl
}

/** As [resolveDeviceUiLanguage], with the script and region that the user's choice has ([HostUiLanguage.resolveTag]). */
internal fun resolveDeviceLanguageTag(settings: DeviceLocalPrefs, preferredLanguages: () -> List<String>): String =
    HostUiLanguage.resolveTag(settings.getString("locale_pref", null), preferredLanguages(), StringsData.data.keys)

/**
 * The one place the UI language is read from the device: `locale_pref`, the device languages, the string table.
 * [preferredLanguages] is the host's ordered device-language list (iOS: `NSLocale.preferredLanguages`).
 */
internal fun resolveDeviceUiLanguage(settings: DeviceLocalPrefs, preferredLanguages: () -> List<String>): String =
    HostUiLanguage.resolve(
        settings.getString("locale_pref", null),
        preferredLanguages(),
        StringsData.data.keys,
    )
