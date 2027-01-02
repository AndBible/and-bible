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
package net.bible.android.view.activity.installzip

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import net.bible.android.activity.R
import net.bible.sharedcore.log.Log

// (Not named InstallZipFlow.kt: the :sharedUi file of that name would share its JVM facade class.)
// The InstallZip state machine (`InstallZipFlow`) moved to :sharedUi (I2 Stream A Task 12, same FQN); what stays
// here is the Android half it reaches through `AndroidInstallZipHostPlatform`.

/** The file's name as its provider tells it; null when it does not. */
internal fun installZipDisplayName(context: Context, uri: Uri): String? =
    installZipColumn(context, uri, OpenableColumns.DISPLAY_NAME)

/**
 * One value about the file at [uri]. Null also for a file that the app may not read: the provider then answers with no
 * row or refuses, and opening the file fails next, which the install reports.
 */
internal fun installZipColumn(context: Context, uri: Uri, column: String): String? = try {
    context.contentResolver.query(uri, null, null, null, null)?.use {
        val index = it.getColumnIndex(column)
        if (index < 0 || !it.moveToFirst()) null else it.getString(index)
    }
} catch (e: RuntimeException) {
    // The provider is another app's: not allowed (SecurityException), a document that is gone, and so on.
    Log.w("InstallZip", "Cannot query $uri", e)
    null
}

/**
 * [start]s [intent], which passes files on with their read grant. The system refuses the whole start when the app does not
 * hold one of the grants; the intent then goes without its flags, so that the install goes on and reports what it cannot
 * read. Grants that the app does hold stay with whatever holds them now. At an entry that finishes at once nothing holds
 * them after that, so there one refused grant makes the whole batch fail with an error.
 */
internal fun startPassingGrant(intent: Intent, start: (Intent) -> Unit) {
    try {
        start(intent)
    } catch (e: SecurityException) {
        Log.w("InstallZip", "Cannot pass on the read grant", e)
        start(intent.apply { flags = flags and URI_GRANT_FLAGS.inv() })
    }
}

/** Classic `InstallZip.getFileFromUserAndInstall`'s supported-formats blurb, moved verbatim from A49. */
internal fun installZipFormatsText(context: Context): String {
    val zip = context.getString(R.string.format_zip, context.getString(R.string.app_name_andbible))
    val myBible = context.getString(R.string.format_mybible)
    val mySword = context.getString(R.string.format_mysword)
    val eSword = context.getString(R.string.format_esword)
    val epub = context.getString(R.string.format_epub)
    val studyPads = context.getString(R.string.format_studypads)
    val ttf = context.getString(R.string.format_ttf)
    val csvPrompts = context.getString(R.string.format_csv_prompts)
    return context.getString(R.string.choose_file, context.getString(R.string.app_name_andbible)) + " \n\n" +
        context.getString(R.string.supported_formats, "$zip, $myBible, $mySword, $eSword, $epub, $ttf, $csvPrompts, $studyPads")
}
