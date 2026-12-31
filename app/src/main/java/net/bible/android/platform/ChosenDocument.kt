package net.bible.android.platform

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import net.bible.sharedcore.log.Log
import java.io.FileNotFoundException
import java.io.OutputStream

/**
 * Opens a document the user chose so that only the new content is left in it. The default mode "w" does not truncate
 * since Android 10: the end of a longer old file would stay after the new content (#4462).
 *
 * A provider may refuse "wt". Then "w" is safe only for a document known to be empty; for any other the refusal is
 * thrown, as a failed save is better than a damaged file.
 */
internal fun ContentResolver.openForReplacing(document: Uri, knownEmpty: Boolean = isKnownEmpty(document)): OutputStream =
    try {
        open(document, "wt")
    } catch (e: Exception) {
        if (!knownEmpty) throw e
        Log.w("ChosenDocument", "Document not opened with truncation", e)
        open(document, "w")
    }

private fun ContentResolver.open(document: Uri, mode: String): OutputStream =
    openOutputStream(document, mode) ?: throw FileNotFoundException("Could not open output stream for URI: $document")

/** Whether the provider tells that the document has no content; false when it does not know the size. */
internal fun ContentResolver.isKnownEmpty(document: Uri): Boolean = try {
    query(document, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
        val column = it.getColumnIndex(OpenableColumns.SIZE)
        column >= 0 && it.moveToFirst() && !it.isNull(column) && it.getLong(column) == 0L
    } ?: false
} catch (e: Exception) {
    Log.w("ChosenDocument", "Size of the document not known", e)
    false
}
