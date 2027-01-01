package net.bible.android.platform

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch

/**
 * A documents provider with one document. With a [file] it is opened through a real file descriptor in the mode that
 * the caller asked for, so a missing truncation shows as it does on a device.
 */
class TestDocumentProvider : ContentProvider() {
    val deleted = mutableListOf<Uri>()
    var refuses = false
    /** The size it tells for its document; null: not known. */
    var size: Long? = 0
    var queryFails = false
    var refusesTruncation = false
    /** Opens nothing and gives no error either. */
    var givesNoStream = false
    /** How many of the next documents or folders the provider cannot create. */
    var failingCreations = 0
    /** Opens its document through a pipe, as a cloud provider does. */
    var pipe: ParcelFileDescriptor? = null
    var refusesReading = false
    /** The size query waits for this, as that of a cloud provider may. */
    var queryWaitsFor: CountDownLatch? = null
    /** Counted down when a size query starts to wait; [queryThread] is then set. */
    val queryStarted = CountDownLatch(1)
    @Volatile var queryThread: Thread? = null
    /** Runs when a document or folder is asked for; [created] counts them. */
    var onCreation: () -> Unit = {}
    var created = 0
    private var file: File? = null

    fun holds(file: File, content: String): File {
        file.writeText(content)
        this.file = file
        size = file.length()
        return file
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode == "r" && refusesReading) throw FileNotFoundException("not downloaded")
        if (mode != "r" && givesNoStream) return null
        if (mode != "r") pipe?.let { return it }
        if (refusesTruncation && 't' in mode) throw IllegalArgumentException("Unsupported mode: $mode")
        return ParcelFileDescriptor.open(file ?: throw FileNotFoundException("$uri"), ParcelFileDescriptor.parseMode(mode))
    }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): MatrixCursor {
        queryWaitsFor?.let {
            queryThread = Thread.currentThread()
            queryStarted.countDown()
            it.await()
        }
        if (queryFails) throw UnsupportedOperationException("query")
        return MatrixCursor(arrayOf(OpenableColumns.SIZE)).apply { addRow(arrayOf(size)) }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (method == "android:createDocument") return Bundle().apply {
            created++
            onCreation()
            if (failingCreations-- <= 0) putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(TREE, "created"))
        }
        @Suppress("DEPRECATION")
        deleted += extras!!.getParcelable<Uri>("uri")!!
        if (refuses) throw FileNotFoundException("cannot delete")
        return Bundle()
    }

    override fun onCreate() = true
    override fun getType(uri: Uri): String = DocumentsContract.Document.MIME_TYPE_DIR
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0

    companion object {
        const val TREE_AUTHORITY = "net.bible.test.tree"
        val TREE: Uri = DocumentsContract.buildTreeDocumentUri(TREE_AUTHORITY, "folder")
    }
}
