/*
 * Copyright (c) 2020-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.android.control.backup

import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.ui.dialog.AppDialogRequest

/**
 * Tells which sections of a database backup cannot be restored and why (#4414): the [newer] ones need an app update, the
 * [damaged] ones are unreadable in the file. Both are section titles. With [canContinue] it asks whether to restore the
 * other sections; without it nothing is left to restore and it is only a message.
 */
fun leftOutSectionsRequest(
    strings: CoreStrings, canContinue: Boolean, newer: List<String>, damaged: List<String>,
): AppDialogRequest {
    fun bullets(titles: List<String>) = titles.joinToString("\n") { "• $it" }
    val reasons = listOfNotNull(
        newer.takeIf { it.isNotEmpty() }?.let { strings.restoreNewerSections(bullets(it)) },
        damaged.takeIf { it.isNotEmpty() }?.let { strings.restoreDamagedSections(bullets(it)) },
    ).joinToString("\n\n")
    return when {
        canContinue -> AppDialogRequest.Confirm(
            title = null, message = strings.restoreSomeLeftOutLead, detail = reasons,
            confirmText = strings.restoreTheRest, dismissText = strings.cancel,
        )
        damaged.isEmpty() -> AppDialogRequest.Message(
            title = null, message = strings.restoreAllNewerLead, detail = strings.restoreAllNewerDetail(bullets(newer)),
            confirmText = strings.okay, cancellable = true,
        )
        else -> AppDialogRequest.Message(
            title = null, message = strings.restoreNothingUsableLead, detail = reasons,
            confirmText = strings.okay, cancellable = true,
        )
    }
}
