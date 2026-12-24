package net.bible.android.control.bookmark

import net.bible.android.database.bookmarks.KJVA
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRangeFactory
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The sample file in `docs/csv-import-export.md`: the import reads the ordinals before the reference, so a wrong ordinal there
 * puts the bookmark on another verse than the row says.
 */
class BookmarkCsvDocTest {
    private val doc: String = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "docs/csv-import-export.md") }.first { it.isFile }.readText()

    private fun ordinals(osisRef: String): Pair<Int, Int> =
        VerseRangeFactory.fromString(KJVA, osisRef).let { it.start.ordinal to it.end.ordinal }

    @Test
    fun theOrdinalsOfTheSampleFileAreThoseOfItsReferences() {
        val lines = doc.substringAfter("## Sample CSV File").substringAfter("```csv\n").substringBefore("```").trim().lines()
        val header = lines.first().split(';')
        val rows = lines.drop(1).map { header.zip(it.split(';')).toMap() }
        assertEquals(listOf("Gen.1.1", "John.3.16"), rows.map { it["osisRef"] })
        for (row in rows) {
            val expected = ordinals(row.getValue("osisRef"))
            assertEquals(expected, row.getValue("ordinalStart").toInt() to row.getValue("ordinalEnd").toInt(), row["osisRef"])
            assertEquals(row["osisRef"], Verse(KJVA, expected.first).getOsisID())
        }
    }

    @Test
    fun theOrdinalExampleIsTheSamePassageAsTheReferenceExample() {
        val example = doc.substringAfter("ordinalStart;ordinalEnd\n").substringBefore("\n").split(';').map { it.toInt() }
        assertEquals(ordinals("Gen.1.1-Gen.1.3").toList(), example)
    }
}
