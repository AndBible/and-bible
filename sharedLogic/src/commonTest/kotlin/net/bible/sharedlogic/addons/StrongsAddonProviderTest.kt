package net.bible.sharedlogic.addons

import androidx.sqlite.execSQL
import kotlinx.coroutines.CancellationException
import net.bible.service.db.openSqlite
import net.bible.sharedlogic.platform.StrongsAddonRef
import okio.FileSystem
import okio.Path
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.FeatureType
import org.crosswire.jsword.book.strongs.StoredTags
import org.crosswire.jsword.book.strongs.StrongsOverlays
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class StrongsAddonProviderTest {
    private val fs = FileSystem.SYSTEM
    private val root = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "strongs-addon-${Random.nextLong().toString(16)}"
    private val bible = bible("TargetBible")
    private val installed = mutableListOf(bible)
    private val addons = ArrayList<StrongsAddonRef>()
    private var catalogCalls = 0
    private val provider = StrongsAddonProvider({ catalogCalls++; addons.toList() }, { installed.toList() })

    @BeforeTest fun setUp() = fs.createDirectories(root)

    @AfterTest fun tearDown() = fs.deleteRecursively(root)

    private fun bible(initials: String, category: BookCategory = BookCategory.BIBLE): Book =
        FakeAddonBook(FakeAddonMetaData(initials, null, emptyMap(), emptyMap(), category))

    /** Writes a database with the format's schema; a null [format] leaves the key out. */
    private fun database(name: String, format: String? = "1", verses: Map<String, String> = mapOf("Gen.1.1" to "0=H1")): Path {
        val path = root / name
        openSqlite(path.toString()).use { db ->
            db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            db.execSQL("CREATE TABLE verse (osisId TEXT PRIMARY KEY, chk INTEGER NOT NULL, tags TEXT NOT NULL) WITHOUT ROWID")
            if (format != null) db.execSQL("INSERT INTO meta VALUES ('format', '$format')")
            db.execSQL("BEGIN")
            verses.forEach { (id, tags) -> db.execSQL("INSERT INTO verse VALUES ('$id', ${id.length + 4_000_000_000}, '$tags')") }
            db.execSQL("COMMIT")
        }
        return path
    }

    private fun install(initials: String, path: Path, target: String = "TargetBible", version: String = "1.0") {
        addons += StrongsAddonRef(initials, target, version, path)
    }

    /** Whether [path] as the only add-on gives the Bible numbers. */
    private fun isUsed(path: Path): Boolean {
        addons.clear()
        install("Addon", path)
        provider.clear()
        return provider.overlayFor(bible) != null
    }

    @Test fun theTargetIsMatchedIgnoringCase() {
        install("Addon", database("a.sqlite3"), target = "tARGETbIBLE", version = "1.2")
        val overlay = assertNotNull(provider.overlayFor(bible))
        assertEquals("Addon" to "1.2", overlay.id to overlay.version)
        assertEquals(StoredTags(4_000_000_007, "0=H1"), overlay.tags("Gen.1.1"))
        assertNull(overlay.tags("Gen.1.2"))
        assertNull(provider.overlayFor(bible("OtherBible").also { installed += it }))
        assertSame(overlay, provider.overlayFor(bible), "one object, so its chapters stay cached")
        assertEquals(1, catalogCalls)
    }

    @Test fun ofSeveralAddonsTheUsableOneThatSortsFirstIsUsed() {
        install("B", database("b.sqlite3"))
        install("C", database("c.sqlite3"))
        assertEquals("B", provider.overlayFor(bible)?.id)
        install("A", database("a.sqlite3", format = "2"))
        provider.clear()
        assertEquals("B", provider.overlayFor(bible)?.id, "an unusable file is as good as absent")
    }

    @Test fun aFileOfAnotherFormatIsIgnored() {
        val used = listOf("2", "0", "one", null).filter { isUsed(database("format-$it.sqlite3", it)) }
        assertEquals(emptyList(), used)
    }

    @Test fun anUnreadableFileIsIgnored() {
        val garbage = root / "garbage.sqlite3"
        fs.write(garbage) { writeUtf8("not a database ".repeat(1000)) }
        val empty = root / "empty.sqlite3"
        fs.write(empty) {}
        val withoutVerses = root / "no-verses.sqlite3"
        openSqlite(withoutVerses.toString()).use {
            it.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            it.execSQL("INSERT INTO meta VALUES ('format', '1')")
        }
        val used = listOf(garbage, empty, withoutVerses, root / "missing.sqlite3", root).filter(::isUsed)
        assertEquals(emptyList(), used)
        assertFalse(fs.exists(root / "missing.sqlite3"), "reading must not create a file")
    }

    @Test fun aTruncatedFileIsIgnored() {
        val whole = database("whole.sqlite3", verses = (1..2000).associate { "Gen.1.$it" to "0=H$it" })
        val bytes = fs.read(whole) { readByteArray() }
        val used = listOf(bytes.size / 2, bytes.size - 1).filter { size ->
            val cut = root / "cut-$size.sqlite3"
            fs.write(cut) { write(bytes, 0, size) }
            isUsed(cut)
        }
        assertEquals(emptyList(), used, "of ${bytes.size} bytes")
    }

    /** Damage that opening the file does not show. The number of the first failure is what a read of the Bible gets. */
    @Test fun aFileThatFailsWhileReadingIsAbsentFromThenOn() {
        val path = database("damaged.sqlite3", verses = (1..2000).associate { "Gen.1.$it" to "0=H$it" })
        install("Addon", path)
        val overlay = assertNotNull(provider.overlayFor(bible))
        fs.write(path) { writeUtf8("overwritten") }
        assertFails { overlay.tags("Gen.1.1") }
        assertNull(provider.overlayFor(bible))
    }

    @Test fun onlyTheInstalledBibleItselfHasTheAddon() {
        install("Addon", database("a.sqlite3"))
        install("ForCommentary", database("c.sqlite3"), target = "Commentary")
        installed += bible("Commentary", BookCategory.COMMENTARY)
        val books = listOf(
            "a catalogue entry with the same initials" to bible("TargetBible"), "not a Bible" to installed.last(), "installed" to bible)
        assertEquals(listOf("installed"), books.filter { (_, book) -> provider.overlayFor(book) != null }.map { it.first })
    }

    @Test fun theBibleHasTheFeatureOnlyWithAUsableAddon() {
        val saved = StrongsOverlays.provider
        StrongsOverlays.provider = provider
        try {
            assertFalse(bible.hasFeature(FeatureType.STRONGS_NUMBERS))
            install("Addon", database("a.sqlite3"))
            provider.clear()
            assertTrue(bible.hasFeature(FeatureType.STRONGS_NUMBERS))
            assertFalse(bible("TargetBible").hasFeature(FeatureType.STRONGS_NUMBERS))
            addons.clear()
            install("Addon", database("new.sqlite3", format = "2"))
            provider.clear()
            assertFalse(bible.hasFeature(FeatureType.STRONGS_NUMBERS))
        } finally {
            StrongsOverlays.provider = saved
        }
    }

    @Test fun afterClearARemovedAddonIsGoneAndItsFileWasNeverHeld() {
        val path = database("a.sqlite3")
        install("Addon", path)
        assertNotNull(assertNotNull(provider.overlayFor(bible)).tags("Gen.1.1"))
        assertEquals(listOf(path), fs.list(root), "no side files")
        // Windows refuses this while a connection is open.
        fs.atomicMove(path, root / "moved.sqlite3")
        fs.delete(root / "moved.sqlite3")
        addons.clear()
        provider.clear()
        assertNull(provider.overlayFor(bible))
    }

    @Test fun aChapterIsReadAloneAndKept() {
        val path = database("a.sqlite3", verses = mapOf(
            "Gen.1.1" to "0=H1", "Gen.10.1" to "0=H10", "Gen.11.1" to "0=H11", "Gen.2.1" to "0=H2", "1John.1.1" to "0=G1", "John.1.1" to "0=G2"))
        install("Addon", path)
        val overlay = assertNotNull(provider.overlayFor(bible))
        fun tags(id: String) = overlay.tags(id)?.tags
        assertEquals("0=H1", tags("Gen.1.1"))
        assertEquals("0=H10", tags("Gen.10.1"))
        assertEquals("0=G2", tags("John.1.1"))
        assertEquals("0=G1", tags("1John.1.1"))
        assertNull(tags("Gen.1.10"))
        assertNull(tags("Gen.1"))
        assertNull(tags("Gen"))
        fs.delete(path)
        assertEquals("0=H1", tags("Gen.1.1"), "from the cache")
        assertFails { tags("Gen.2.1") }
    }

    /** The installed books are listed outside the provider's lock, and the list can be older than a clear. */
    @Test fun anAnswerFoundWhileTheAddonsChangeIsNotKept() {
        var onCatalog = {}
        val provider = StrongsAddonProvider({ addons.toList().also { onCatalog() } }, { installed })
        onCatalog = {
            onCatalog = {}
            install("Addon", database("a.sqlite3"))
            provider.clear()
        }
        assertNull(provider.overlayFor(bible))
        assertNotNull(provider.overlayFor(bible))
    }

    @Test fun aFailingCatalogueMeansNoAddonsButCancellationPasses() {
        var failure: Exception = IllegalStateException("broken module list")
        var calls = 0
        val provider = StrongsAddonProvider({ calls++; throw failure }, { installed })
        repeat(2) { assertNull(provider.overlayFor(bible)) }
        assertEquals(1, calls, "asked again only after a change")
        failure = CancellationException("cancelled")
        provider.clear()
        assertFailsWith<CancellationException> { provider.overlayFor(bible) }
    }
}
