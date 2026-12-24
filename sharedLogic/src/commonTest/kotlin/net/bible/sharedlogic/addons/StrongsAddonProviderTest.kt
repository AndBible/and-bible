package net.bible.sharedlogic.addons

import androidx.sqlite.execSQL
import kotlinx.coroutines.CancellationException
import net.bible.service.db.openSqlite
import net.bible.service.db.openSqliteImmutable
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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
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

    /**
     * Damage that opening the file does not show. The search index is made for the add-on by its name and version; if
     * those went away with the first failure, the index would be outdated after every start of the app.
     */
    @Test fun anAddonThatFailsWhileReadingStaysButHasNoTags() {
        val path = database("damaged.sqlite3", verses = (1..2000).associate { "Gen.1.$it" to "0=H$it" })
        install("Addon", path)
        val overlay = assertNotNull(provider.overlayFor(bible))
        fs.write(path) { writeUtf8("overwritten") }
        assertFalse(overlay.readFailed)
        assertNull(overlay.tags("Gen.1.1"))
        assertNull(overlay.tags("Gen.2.1"))
        assertSame(overlay, provider.overlayFor(bible))
        assertTrue(overlay.readFailed)

        provider.clear()
        database("whole.sqlite3", verses = mapOf("Gen.1.1" to "0=H1", "Gen.1.2" to "0=H2")).let { fs.atomicMove(it, path) }
        assertNotEquals(overlay.fileStamp, provider.overlayFor(bible)?.fileStamp, "installed again")
    }

    /** The next [failures] connections fail, as when the system is briefly out of file handles or memory. */
    private var failures = 0
    private var connections = 0

    private fun flakyOverlay(path: Path) = assertNotNull(SqliteStrongsOverlay.open(StrongsAddonRef("Addon", "TargetBible", "1.0", path)) {
        connections++
        if (failures > 0) { failures--; throw IllegalStateException("passing error") }
        openSqliteImmutable(it)
    })

    /** An index build would otherwise call a whole file damaged, for as long as it is installed. */
    @Test fun aReadThatFailsOnceIsTriedAgainWithANewConnection() {
        val overlay = flakyOverlay(database("a.sqlite3"))
        failures = 1
        connections = 0
        assertEquals("0=H1", overlay.tags("Gen.1.1")?.tags)
        assertEquals(2, connections)
        assertFalse(overlay.readFailed)
    }

    @Test fun aChapterThatCouldNotBeReadIsNotKept() {
        val overlay = flakyOverlay(database("a.sqlite3"))
        failures = 2
        assertNull(overlay.tags("Gen.1.1"))
        assertTrue(overlay.readFailed)
        assertEquals("0=H1", overlay.tags("Gen.1.1")?.tags, "readable again")
        assertTrue(overlay.readFailed, "an index being built lacks the verse")
    }

    /** One bad page spoils only the chapters on it. */
    @Test fun aDamagedPageLeavesTheOtherChapters() {
        val path = database("page.sqlite3", verses = (1..40).flatMap { c -> (1..50).map { "Gen.${c + 100}.$it" to "0=H$c" } }.toMap())
        val bytes = fs.read(path) { readByteArray() }
        // The page with the verses of a chapter in the middle; the pages of the other chapters stay whole.
        val at = bytes.indexOf("Gen.120.25".encodeToByteArray())
        bytes.fill(0x7F, at / 4096 * 4096, (at / 4096 + 1) * 4096)
        fs.write(path) { write(bytes) }
        install("Addon", path)
        val overlay = assertNotNull(provider.overlayFor(bible))
        assertNull(overlay.tags("Gen.120.25"))
        assertEquals("0=H1", overlay.tags("Gen.101.1")?.tags)
        assertEquals("0=H40", overlay.tags("Gen.140.50")?.tags)
    }

    private fun ByteArray.indexOf(part: ByteArray): Int =
        (0..size - part.size).first { start -> part.indices.all { this[start + it] == part[it] } }

    /** A database with these statements instead of the two tables of the format. */
    private fun databaseOf(name: String, vararg sql: String): Path = (root / name).also { path ->
        openSqlite(path.toString()).use { db -> sql.forEach(db::execSQL) }
    }

    private val meta = "CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)"
    private val format = "INSERT INTO meta VALUES ('format', '1')"

    /** A view or a generated column runs the SQL of its author, which can take for ever or fill the memory. */
    @Test fun aFileWithoutPlainTablesIsIgnored() {
        val verse = "CREATE TABLE verse (osisId TEXT PRIMARY KEY, chk INTEGER NOT NULL, tags TEXT NOT NULL) WITHOUT ROWID"
        val used = listOf(
            databaseOf("meta-view.sqlite3", "CREATE VIEW meta AS SELECT 'format' AS key, '1' AS value", verse),
            databaseOf("verse-view.sqlite3", meta, format, "CREATE VIEW verse AS SELECT 'Gen.1.1' AS osisId, 1 AS chk, '0=H1' AS tags"),
            databaseOf("generated.sqlite3", meta, format,
                "CREATE TABLE verse (osisId TEXT PRIMARY KEY, chk INTEGER NOT NULL, tags TEXT AS (hex(zeroblob(10)))) WITHOUT ROWID"),
            // A table of the file that looks like the list SQLite itself has of tables.
            databaseOf("posing.sqlite3", meta, format, "CREATE VIEW verse AS SELECT 'Gen.1.1' AS osisId, 1 AS chk, '0=H1' AS tags",
                "CREATE TABLE pragma_table_list (schema, type, name)",
                "INSERT INTO pragma_table_list VALUES ('main', 'table', 'meta'), ('main', 'table', 'verse')"),
        ).filter(::isUsed)
        assertEquals(emptyList(), used.map { it.name })
        assertTrue(isUsed(databaseOf("plain.sqlite3", meta, format, verse)))
    }

    @Test fun aTooBigFileIsIgnored() {
        val path = database("big.sqlite3")
        openSqlite(path.toString()).use { db ->
            db.execSQL("CREATE TABLE other (x BLOB)")
            db.execSQL("INSERT INTO other VALUES (zeroblob(17 * 1024 * 1024))")
        }
        assertFalse(isUsed(path))
    }

    @Test fun aBadRowMeansOnlyThatItsVerseHasNoTags() {
        val path = databaseOf("rows.sqlite3", meta, format, "CREATE TABLE verse (osisId TEXT PRIMARY KEY, chk, tags) WITHOUT ROWID",
            "INSERT INTO verse VALUES ('Gen.1.1', 1, '0=H1')", "INSERT INTO verse VALUES ('Gen.1.2', 1, NULL)",
            "INSERT INTO verse VALUES ('Gen.1.3', NULL, '0=H1')", "INSERT INTO verse VALUES ('Gen.1.4', 'one', '0=H1')",
            "INSERT INTO verse VALUES ('Gen.1.5', 1, x'00FF00')", "INSERT INTO verse VALUES ('Gen.1.6', 1, hex(zeroblob(1000000)))",
            "INSERT INTO verse VALUES ('Gen.1.7', 1, '0=H7')",
            // SQLite's length() of a text ends at a NUL.
            "INSERT INTO verse VALUES ('Gen.1.8', 1, '0=H8' || char(0) || hex(zeroblob(1000000)))",
            "INSERT INTO verse VALUES ('Gen.1.9' || hex(zeroblob(1000000)), 1, '0=H9')")
        install("Addon", path)
        val overlay = assertNotNull(provider.overlayFor(bible))
        assertEquals(listOf(1, 7), (1..8).filter { overlay.tags("Gen.1.$it") != null })
        assertNull(overlay.tags("Gen.1.9" + "0".repeat(2_000_000)))
        assertFalse(overlay.readFailed, "nothing was unreadable")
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
        assertNull(tags("Gen.2.1"))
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
