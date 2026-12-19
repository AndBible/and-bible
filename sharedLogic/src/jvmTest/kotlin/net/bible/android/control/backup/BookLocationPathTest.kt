package net.bible.android.control.backup

import org.crosswire.common.util.KUri
import org.crosswire.common.util.NetUtil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** #4226: a book with an unusable location is skipped by backup/restore loops instead of aborting them. */
class BookLocationPathTest {
    private val unusable = listOf(
        "http://example.org/modules/x",
        "file://server/share/x",
        "file:///modules/x?q=1",
        "file:///modules/x#frag",
    )

    @Test
    fun unusableLocationsAreSkippedNotThrown() {
        for (text in unusable) {
            val uri = java.net.URI(text)
            assertFailsWith<IllegalArgumentException>("$text should be rejected by NetUtil.toPath") { NetUtil.toPath(uri) }
            assertNull(bookLocationPathOrNull(uri), text)
        }
    }

    @Test
    fun otherBooksInTheSameLoopAreStillProcessed() {
        val locations = unusable.map { java.net.URI(it) } + java.net.URI("file:///data/modules/a/../b")
        val processed = locations.mapNotNull { bookLocationPathOrNull(it) }
        assertEquals(listOf("/data/modules/b"), processed.map { it.toString() })
    }
}
