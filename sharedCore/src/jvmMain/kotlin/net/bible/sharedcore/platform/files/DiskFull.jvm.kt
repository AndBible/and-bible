package net.bible.sharedcore.platform.files

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.win32.StdCallLibrary
import net.bible.sharedcore.log.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** `ERROR_DISK_FULL` and `ERROR_HANDLE_DISK_FULL`. */
private val WINDOWS_DISK_FULL_ERRORS = listOf(112, 39)
private const val FORMAT_MESSAGE_FROM_SYSTEM = 0x1000
private const val FORMAT_MESSAGE_IGNORE_INSERTS = 0x200

@Suppress("FunctionName")
private interface Kernel32Messages : StdCallLibrary {
    fun FormatMessageW(flags: Int, source: Pointer?, messageId: Int, languageId: Int, buffer: CharArray, size: Int, arguments: Pointer?): Int
}

/** The texts that the JVM puts in the exception of a write to a full disk, in the language of the system. */
internal actual fun systemDiskFullMessages(): List<String> = usableMessages {
    if (System.getProperty("os.name").startsWith("Windows")) windowsMessages() else listOfNotNull(devFullMessage())
}

/** The texts of [askSystem] that can be searched for. When there are none, only the English ones are recognised. */
internal fun usableMessages(askSystem: () -> List<String>): List<String> = try {
    // An empty text would be found in every message.
    askSystem().filter { it.isNotBlank() }
        .also { if (it.isEmpty()) Log.w("DiskFull", "The system gives no text for a full disk") }
} catch (e: Throwable) { // also a LinkageError of the native library: the English texts remain
    Log.w("DiskFull", "The system's texts for a full disk are not known", e)
    emptyList()
}

private fun windowsMessages(): List<String> {
    val kernel32 = Native.load("kernel32", Kernel32Messages::class.java)
    val buffer = CharArray(512)
    return WINDOWS_DISK_FULL_ERRORS.map { error ->
        val length = kernel32.FormatMessageW(FORMAT_MESSAGE_FROM_SYSTEM or FORMAT_MESSAGE_IGNORE_INSERTS, null, error, 0, buffer, buffer.size, null)
        // Without the line end and the full stop, which the JVM drops from some of its messages.
        String(buffer, 0, length).trimEnd('\r', '\n', ' ', '.', '\u3002')
    }
}

/** Linux: any write to `/dev/full` fails as one to a full disk does. A failure to open it says nothing. */
private fun devFullMessage(): String? {
    val device = File("/dev/full")
    if (!device.exists()) return null
    val output = FileOutputStream(device)
    return try {
        output.write(0)
        null
    } catch (e: IOException) {
        e.message
    } finally {
        output.close()
    }
}
