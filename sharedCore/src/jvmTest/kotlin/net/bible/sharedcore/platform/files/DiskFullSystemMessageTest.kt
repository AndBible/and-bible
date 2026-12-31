package net.bible.sharedcore.platform.files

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

    /** The English texts would hide it if the system's own were not used, so it answers in a language that no system has. */
    @Test fun aFullDiskIsRecognisedByTheTextOfTheSystem() {
        val failure = IOException("/media/usb/backup.zip: Xyzzy plugh")
        assertEquals(systemDiskFullMessages(), diskFullMessagesOfSystem())
        assertFalse(isDiskFull(failure))
        val original = diskFullMessagesOfSystem
        diskFullMessagesOfSystem = { listOf("Xyzzy plugh") }
        try {
            assertTrue(isDiskFull(failure))
        } finally {
            diskFullMessagesOfSystem = original
        }
    }

    /** Otherwise nobody can tell why a full disk was reported as an unknown error (#4463). */
    @Test fun aSystemThatGivesNoTextIsLogged() {
        val logged = mutableListOf<String>()
        val original = Log.sinkOverride
        Log.sinkOverride = { _, tag, message, _ -> if (tag == "DiskFull") logged += message }
        try {
            assertEquals(listOf("full"), usableMessages { listOf("full", " ") })
            assertEquals(emptyList(), logged)
            assertEquals(emptyList(), usableMessages { listOf(" ") })
            assertEquals(1, logged.size)
        } finally {
            Log.sinkOverride = original
        }
    }
}
