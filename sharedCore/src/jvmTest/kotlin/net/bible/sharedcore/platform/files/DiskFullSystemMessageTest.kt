package net.bible.sharedcore.platform.files

import com.sun.jna.Platform
import net.bible.sharedcore.log.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AccessDeniedException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A desktop system reports a full disk in the user's language, so its own text is asked from it (#4421). */
class DiskFullSystemMessageTest {
    private val translated = listOf("Laitteella ei ole vapaata tilaa")

    @Test fun theTranslatedTextOfTheSystemIsAFullDisk() {
        val failure = RuntimeException("copy", IOException("/media/usb/backup.zip: Laitteella ei ole vapaata tilaa"))
        assertTrue(isDiskFull(failure, translated))
    }

    @Test fun otherTranslatedErrorsAreNot() {
        assertFalse(isDiskFull(AccessDeniedException("/media/usb/backup.zip", null, "Lupa evätty"), translated))
        assertFalse(isDiskFull(IOException("Tiedostoa tai hakemistoa ei ole"), translated))
        assertFalse(isDiskFull(IOException(), translated))
    }

    /** `/dev/full` fails every write as a full disk does. Linux only; Windows asks `FormatMessage`. */
    @Test fun linuxGivesTheTextThatItsWritesFailWith() {
        if (!File("/dev/full").exists()) return
        val thrown = try {
            FileOutputStream("/dev/full").use { it.write(1) }
            null
        } catch (e: IOException) { e.message }
        assertEquals(listOf(thrown), systemDiskFullMessages())
    }

    /** The English texts would hide it here if the system's own were not used, so it answers in another language. */
    @Test fun aFullDiskIsRecognisedByTheTextOfTheSystem() {
        val failure = IOException("/media/usb/backup.zip: Laitteella ei ole vapaata tilaa")
        assertEquals(systemDiskFullMessages(), diskFullMessagesOfSystem())
        assertFalse(isDiskFull(failure))
        val original = diskFullMessagesOfSystem
        diskFullMessagesOfSystem = { translated }
        try {
            assertTrue(isDiskFull(failure))
        } finally {
            diskFullMessagesOfSystem = original
        }
    }

    /** Asking Windows fails on any other system, as it would on a Windows without the native library. */
    @Test fun aFailureToAskTheSystemIsLogged() {
        if (Platform.isWindows()) return // also makes JNA read the real os.name first
        val logged = mutableListOf<Throwable?>()
        val originalSink = Log.sinkOverride
        val originalOs = System.getProperty("os.name")
        Log.sinkOverride = { _, _, _, cause -> logged += cause }
        System.setProperty("os.name", "Windows 11")
        try {
            assertEquals(emptyList(), systemDiskFullMessages())
        } finally {
            System.setProperty("os.name", originalOs)
            Log.sinkOverride = originalSink
        }
        assertTrue(logged.single() is LinkageError, "$logged")
    }
}
