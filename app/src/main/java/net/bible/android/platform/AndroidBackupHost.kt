package net.bible.android.platform

import net.bible.sharedcore.platform.files.isDiskFull
import net.bible.sharedcore.platform.files.PickedSource
import net.bible.sharedcore.platform.files.SaveOrShare
import net.bible.sharedcore.platform.files.DeliveryResult
import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.bible.android.BibleApplication
import net.bible.android.activity.BuildConfig
import net.bible.android.activity.R
import net.bible.android.control.backup.*
import net.bible.android.control.report.ErrorReportControl
import net.bible.android.view.activity.base.ActivityBase
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import org.koin.java.KoinJavaComponent
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import okio.Source
import okio.source

/** Android picker/share implementation owned by the current UI host. */
class AndroidBackupHost(private val activityProvider: () -> ActivityBase) : BackupHost {
    override suspend fun deliver(file: String, fileName: String, mode: SaveOrShare, shareMimeType: String, saveMimeType: String, subject: String?, message: String?, chooserTitle: String): DeliveryResult {
        val activity = activityProvider()
        val uri = FileProvider.getUriForFile(activity, BuildConfig.APPLICATION_ID + ".provider", File(file))
        val intent = when (mode) {
            SaveOrShare.SAVE -> Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_TITLE, fileName)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                type = saveMimeType
            }
            SaveOrShare.SHARE -> Intent(Intent.ACTION_SEND).apply {
                putExtra(Intent.EXTRA_STREAM, uri)
                if (subject != null) putExtra(Intent.EXTRA_SUBJECT, subject)
                if (message != null) putExtra(Intent.EXTRA_TEXT, message)
                type = shareMimeType
            }
        }
        val result = activity.awaitIntent(Intent.createChooser(intent, chooserTitle))
        val destinationUri = result.data?.data
        val outcome = androidDeliveryResult(mode, result.resultCode, destinationUri != null)
        if (mode == SaveOrShare.SHARE || destinationUri == null) return outcome
        return withContext(Dispatchers.IO) {
            val dialogs = KoinJavaComponent.get<AppDialogController>(AppDialogController::class.java)
            val progressId = dialogs.show(AppDialogRequest.Progress(title = null, message = BibleApplication.application.getString(R.string.please_wait)))
            try {
                copyToChosenDocument(BibleApplication.application.contentResolver, File(file), destinationUri)
            } finally {
                dialogs.dismiss(progressId)
            }
        }
    }

    override suspend fun pickBackupFile(mime: String): PickedSource? {
        val result = activityProvider().awaitIntent(Intent(Intent.ACTION_GET_CONTENT).apply { type = mime })
        return if (result.resultCode == Activity.RESULT_OK) fromUri(result.data?.data!!) else null
    }
    override suspend fun openInput(source: PickedSource): Source =
        (BibleApplication.application.contentResolver.openInputStream(Uri.parse(source.token)) ?: throw IOException("Failed to open input stream")).source()

    override suspend fun showErrorReport(message: String, cause: Throwable?) {
        ErrorReportControl.showErrorDialog(activityProvider(), message, exception = cause)
    }

    override suspend fun restoreModules() = withContext(Dispatchers.Main) {
        net.bible.android.view.activity.backup.BackupNavigation.restoreModulesViaIntent(activityProvider())
    }

    companion object {
        fun fromUri(uri: Uri): PickedSource = PickedSource(uri.toString(), null, null)
    }
}

/**
 * Copies the backup [file] into the document the user chose. A failure after the document was opened for writing
 * removes it if it was new, so that the incomplete file cannot be taken for a good backup. A document that had content,
 * or may have had, stays: a cloud provider may still have the old backup intact.
 */
internal fun copyToChosenDocument(resolver: ContentResolver, file: File, destination: Uri): DeliveryResult =
    FileInputStream(file).use { input ->
        val wasEmpty = resolver.isKnownEmpty(destination)
        val out = try {
            resolver.openForReplacing(destination, wasEmpty)
        } catch (ex: Exception) {
            return copyFailure(ex)
        }
        var complete = false
        try {
            out.use { input.copyTo(it) }
            complete = true
            DeliveryResult.DELIVERED
        } catch (ex: IOException) {
            copyFailure(ex)
        } finally {
            if (!complete && wasEmpty) removeIncompleteDocument(resolver, destination)
        }
    }

private fun copyFailure(ex: Exception): DeliveryResult {
    Log.e("BackupControl", "Error copying the backup to the chosen document", ex)
    return if (isDiskFull(ex)) DeliveryResult.DISK_FULL else DeliveryResult.FAILED
}

/** Best effort: the failure of the copy is what the user must hear about. */
private fun removeIncompleteDocument(resolver: ContentResolver, document: Uri) {
    try {
        if (!DocumentsContract.deleteDocument(resolver, document)) Log.w("BackupControl", "Incomplete backup not removed")
    } catch (e: Exception) {
        Log.w("BackupControl", "Incomplete backup not removed: ${e.message}")
    }
}

/** A save URI wins over the result code; share sheets commonly return CANCELED after sending. */
internal fun androidDeliveryResult(mode: SaveOrShare, resultCode: Int, hasUri: Boolean): DeliveryResult =
    if (mode == SaveOrShare.SAVE) {
        when {
            hasUri -> DeliveryResult.DELIVERED
            resultCode == Activity.RESULT_CANCELED -> DeliveryResult.CANCELLED
            else -> DeliveryResult.FAILED
        }
    } else if (resultCode == Activity.RESULT_OK || resultCode == Activity.RESULT_CANCELED) DeliveryResult.DELIVERED
    else DeliveryResult.FAILED
