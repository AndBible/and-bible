package net.bible.sharedui.host.ports

import net.bible.service.installzip.InstallError
import net.bible.service.installzip.InstallPhase
import net.bible.sharedui.strings.keyed.StringTable
import kotlin.test.Test
import kotlin.test.assertEquals

/** The install screen's error dialog has no title, so the text of a full storage gives the reason too. */
class InstallErrorTextTest {
    private val table = StringTable("en", text = { it }, format = { key, _ -> key }, plural = { name, _ -> name }, array = { emptyList() })

    @Test fun aFullStorageSaysWhatIsFull() = assertEquals(
        "storage_full_title\nstorage_full_message",
        installErrorText(InstallPhase.Error(InstallError.STORAGE_FULL, null), table),
    )

    @Test fun otherErrorsAreTheirOwnText() =
        assertEquals("error_occurred", installErrorText(InstallPhase.Error(InstallError.GENERIC, null), table))
}
