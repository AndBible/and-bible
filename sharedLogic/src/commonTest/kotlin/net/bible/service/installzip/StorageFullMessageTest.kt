package net.bible.service.installzip

import net.bible.android.control.activity.ActivityTestStrings
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StorageFullMessageTest {
    private val dialogs = AppDialogController()

    @Test fun aFullStorageShowsOneTitledMessage() {
        val full = InstallPhase.Error(InstallError.STORAGE_FULL, null)
        assertTrue(postStorageFullMessage(full, ActivityTestStrings()) { dialogs })
        val request = dialogs.pending.value?.request as AppDialogRequest.Message
        assertEquals("storageFullTitle", request.title)
        assertEquals("storageFullMessage", request.message)
        assertNull(request.neutralText)
    }

    /** The activity list has no title of its own, so its text gives the reason too. */
    @Test fun theTitlelessTextSaysWhatIsFull() {
        assertEquals(
            "storageFullTitle\nstorageFullMessage",
            terminalEventMessage(InstallPhase.Error(InstallError.STORAGE_FULL, null), ActivityTestStrings()),
        )
    }

    @Test fun otherEventsAreLeftToTheCaller() {
        assertFalse(postStorageFullMessage(InstallPhase.Error(InstallError.GENERIC, null), ActivityTestStrings()) { dialogs })
        assertFalse(postStorageFullMessage(InstallPhase.Done, ActivityTestStrings()) { dialogs })
        assertNull(dialogs.pending.value)
    }
}
