package net.bible.android.platform

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.files.PartlyReplacedException
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val TAG = "ChosenDocument"

/** How long the storage may take to tell whether a document is empty. */
private val EMPTY_CHECK_LIMIT = 10.seconds

/**
 * Replaces the content of a document the user chose with what [write] writes, and returns only when the storage has it.
 * Every save to a chosen document goes through here.
 *
 * Android's stream drops the errors of its `close()`, so the document is synced before that: a storage that was pulled
 * out after the last write would otherwise look like a good save (#4463). [write] may close the stream it gets.
 *
 * "Has it" goes only as far as the system can tell. Behind a pipe there is nothing to sync, and a provider may upload
 * the content after the document was closed: a failure there cannot be seen, and the save counts as good.
 *
 * Only the check whether the document is empty has a time limit. Opening, writing, syncing and closing it can still block
 * on a provider that does not answer, and a save cancelled during the check can leave a new, empty document.
 *
 * A failure removes the document if it was empty before, so that an incomplete file cannot be taken for a good one. A
 * document that had content, or may have had, stays: a cloud provider may still have the old content intact. A storage
 * that does not tell within [emptyCheckLimit] whether the document is empty counts as "may have had".
 *
 * @throws IOException when the document cannot be opened (for whatever reason of the provider), written or synced
 * @throws PartlyReplacedException for such a failure after the opening, if the document was not known to be empty
 */
internal suspend fun ContentResolver.replaceDocument(
    document: Uri,
    emptyCheckLimit: Duration = EMPTY_CHECK_LIMIT,
    write: suspend (OutputStream) -> Unit,
) {
    val wasEmpty = isKnownEmpty(document, emptyCheckLimit)
    var opened = false
    var complete = false
    try {
        openForReplacing(document, wasEmpty).use { stream ->
            opened = true
            write(UnclosedStream(stream))
            stream.flush()
            sync(stream)
        }
        complete = true
    } catch (e: IOException) {
        if (opened && !wasEmpty) throw PartlyReplacedException(e)
        throw e
    } finally {
        if (!complete && wasEmpty) removeIncompleteDocument(document)
    }
}

/** Leaves closing to its owner, as a closed descriptor cannot be synced. */
private class UnclosedStream(stream: OutputStream) : FilterOutputStream(stream) {
    override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
    override fun close() = flush()
}

/**
 * The answers of a descriptor that has nothing to sync, such as the pipe of a cloud provider. `EBADF` is not one of
 * them: `FuseAppLoop`, behind `StorageManager.openProxyFileDescriptor`, answers it for any failure of the provider
 * that is not an `ErrnoException`, and for an `ENOSYS`. A proxy provider without `onFsync` answers `EINVAL`.
 */
private val SYNC_NOT_SUPPORTED = setOf(
    OsConstants.EINVAL, OsConstants.ENOTSUP, OsConstants.EOPNOTSUPP, OsConstants.ENOSYS,
)

private fun sync(stream: OutputStream) {
    if (stream !is FileOutputStream) return
    try {
        Os.fsync(stream.fd)
    } catch (e: ErrnoException) {
        if (e.errno in SYNC_NOT_SUPPORTED) return
        // `isDiskFull` knows a full disk by its text.
        throw IOException(if (e.errno == OsConstants.ENOSPC) "No space left on device" else e.message, e)
    }
}

/**
 * Opens the document so that only the new content is left in it. The default mode "w" does not truncate since
 * Android 10: the end of a longer old file would stay after the new content (#4462).
 *
 * A provider may refuse "wt". Then "w" is safe only for a document known to be empty; for any other the refusal is
 * thrown, as a failed save is better than a damaged file.
 */
private fun ContentResolver.openForReplacing(document: Uri, knownEmpty: Boolean): OutputStream = try {
    try {
        open(document, "wt")
    } catch (e: Exception) {
        if (!knownEmpty) throw e
        Log.w(TAG, "Document not opened with truncation", e)
        open(document, "w")
    }
} catch (e: IOException) {
    throw e
} catch (e: Exception) {
    throw IOException(e.message, e)
}

private fun ContentResolver.open(document: Uri, mode: String): OutputStream =
    openOutputStream(document, mode) ?: throw FileNotFoundException("Could not open output stream for URI: $document")

/**
 * [readsAsEmpty] with a time limit. A cloud provider may block in it for ever and cancelling a coroutine does not
 * interrupt that, so it runs on a thread of its own that the save only waits for. An answer after [limit] goes nowhere,
 * and no answer means "not known to be empty". Before it reads the document, the thread checks that the answer is still
 * awaited, as the document is being written after the wait.
 */
private suspend fun ContentResolver.isKnownEmpty(document: Uri, limit: Duration): Boolean {
    val answer = CompletableDeferred<Boolean>()
    thread(isDaemon = true, name = "$TAG-empty-check") {
        answer.complete(readsAsEmpty(document, stillAwaited = { answer.isActive }))
    }
    return try {
        // On a real dispatcher, as the limit is about a real thread: a test dispatcher would skip it.
        withContext(Dispatchers.IO) { withTimeoutOrNull(limit) { answer.await() } }
            ?: false.also { Log.w(TAG, "No answer in $limit whether the document is empty") }
    } finally {
        answer.cancel() // After the time limit or a cancellation; an answered one stays as it is.
    }
}

/**
 * Whether the document has no content: its size is told as 0 and reading it gives nothing. The size alone is not
 * enough, as a cloud provider may tell 0 for an upload that it has not finished. False when either is not known, or
 * when [stillAwaited] tells that nobody waits for the answer.
 *
 * Runs on a thread of its own, where anything thrown would reach the app's crash handler: everything is caught.
 */
private fun ContentResolver.readsAsEmpty(document: Uri, stillAwaited: () -> Boolean): Boolean = try {
    val sizeIsZero = query(document, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
        val column = it.getColumnIndex(OpenableColumns.SIZE)
        column >= 0 && it.moveToFirst() && !it.isNull(column) && it.getLong(column) == 0L
    } ?: false
    sizeIsZero && stillAwaited() && openInputStream(document)?.use { stillAwaited() && it.read() == -1 } ?: false
} catch (e: Throwable) {
    Log.w(TAG, "Not known whether the document is empty", e)
    false
}

/** Best effort: the failure of the save is what the user must hear about. */
private fun ContentResolver.removeIncompleteDocument(document: Uri) {
    try {
        if (!DocumentsContract.deleteDocument(this, document)) Log.w(TAG, "Incomplete document not removed")
    } catch (e: Exception) {
        Log.w(TAG, "Incomplete document not removed: ${e.message}")
    }
}
