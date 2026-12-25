/*
 * Copyright (c) 2020-2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.service.sword.mydocument

import net.bible.android.control.event.UserMessages
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import org.koin.mp.KoinPlatform

private const val TAG = "PageSaveReport"

/**
 * Tells the user when the text given to [MyDocumentBookManager.savePageContent] went to another document than its own
 * ([result] has its name), or nowhere. Says nothing about a text stored in its page.
 */
fun reportPageSave(
    result: Result<String?>,
    strings: () -> CoreStrings = { KoinPlatform.getKoin().get() },
    dialogs: () -> AppDialogController = { KoinPlatform.getKoin().get() },
) {
    result.exceptionOrNull()?.let {
        Log.e(TAG, "Saving a page of a My Document failed", it)
        UserMessages.errorNotification(strings().errorOccurred, cause = it)
    }
    // A dialog, also when the window is gone: the user must know where the text went.
    result.getOrNull()?.let { dialogs().post(AppDialogRequest.Message(null, strings().myDocumentPageTextKept(it), strings().okay)) }
}
