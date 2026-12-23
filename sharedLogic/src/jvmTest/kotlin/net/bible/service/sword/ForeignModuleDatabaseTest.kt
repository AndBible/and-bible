package net.bible.service.sword

import net.bible.android.control.activity.ActivityTestStrings
import net.bible.android.control.event.UserMessage
import net.bible.service.db.exec
import net.bible.service.db.openSqlite
import net.bible.service.db.queryFirst
import net.bible.service.sword.esword.addESwordBook
import net.bible.service.sword.esword.addManuallyInstalledESwordBooks
import net.bible.service.sword.mybible.addManuallyInstalledMyBibleBooks
import net.bible.service.sword.mybible.addMyBibleBook
import net.bible.service.sword.mysword.addManuallyInstalledMySwordBooks
import net.bible.service.sword.mysword.addMySwordBook
import net.bible.sharedcore.platform.AppDirectories
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedlogic.platform.ReadOnlyModuleDbOpener
import net.bible.sharedlogic.platform.host.HostReadOnlyModuleDbOpener
import okio.Path
import okio.Path.Companion.toPath
import org.crosswire.jsword.book.Books
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** #4357: a database that is not a module (MySword's settings.mybible) is skipped; a damaged module is still reported. */
class ForeignModuleDatabaseTest {
    private class Format(
        val fileName: String,
        /** What the file would be registered as, were it loaded. */
        val initials: String,
        /** A table the loader reads before anything else. */
        val metadataTable: String,
        val contentTable: String,
        val scan: () -> Unit,
        val install: (Path) -> Boolean,
    )

    private val mySword = Format(
        "mysword/settings.mybible", "MySword-settings", "details", "bible",
        { addManuallyInstalledMySwordBooks(startupDiscovery = true) },
        { addMySwordBook(it, reportFailure = false, replaceRegistered = true) },
    )
    private val myBible = Format(
        "mybible/settings.SQLite3", "MyBible-settings", "info", "verses",
        { addManuallyInstalledMyBibleBooks(startupDiscovery = true) },
        { addMyBibleBook(it, reportFailure = false, replaceRegistered = true) },
    )
    private val eSword = Format(
        "esword/settings.bblx", "ESword-settings", "Details", "Bible",
        { addManuallyInstalledESwordBooks(startupDiscovery = true) },
        { addESwordBook(it, reportFailure = false, replaceRegistered = true) },
    )

    private lateinit var root: File
    private val emitted = mutableListOf<UserMessage.ErrorNotification>()
    private val oldEmit = ModuleLoadFailures.emit

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("foreign-module-db").toFile()
        val dirs = object : AppDirectories {
            override val internalFilesDir = root.resolve("internal").path.toPath()
            override val modulesDir = root.resolve("modules").path.toPath()
            override val manualInstallDir = root.resolve("manual").path.toPath()
            override val manualInstallDir2 = root.resolve("manual2").path.toPath()
            override val manualReadingPlanDir = root.resolve("plans").path.toPath()
        }
        stopKoin()
        startKoin { modules(module {
            single<AppDirectories> { dirs }
            single<ReadOnlyModuleDbOpener> { HostReadOnlyModuleDbOpener() }
            single<CoreStrings> { ActivityTestStrings() }
        }) }
        flushModuleLoadFailures() // drop anything a previous test left pending
        ModuleLoadFailures.emit = { emitted += it }
    }

    @AfterTest
    fun tearDown() {
        ModuleLoadFailures.emit = oldEmit
        stopKoin()
        root.deleteRecursively()
    }

    private fun Format.file() = root.resolve("modules/$fileName").apply { parentFile.mkdirs() }

    private fun File.database(vararg statements: String) =
        openSqlite(path).use { db -> statements.forEach { db.exec(it) } }

    private fun Format.assertSkipped() {
        file().database("CREATE TABLE settings (name TEXT, value TEXT)", "INSERT INTO settings VALUES ('a', 'b')")
        scan()
        flushModuleLoadFailures()
        assertEquals(emptyList(), emitted.map { it.text })
        assertNull(Books.installed().getBook(initials))
    }

    private fun Format.assertReported() {
        scan()
        flushModuleLoadFailures()
        assertEquals(listOf("moduleOpenFailed ${file().name}"), emitted.map { it.text })
    }

    private fun Format.assertCorruptReported() {
        file().writeBytes("SQLite format 3\u0000".encodeToByteArray() + ByteArray(4080) { 0x5a })
        assertReported()
    }

    /** The schema still lists the module's tables, but the metadata table's page is garbage. */
    private fun Format.assertBrokenTableReported() {
        file().database(
            "PRAGMA page_size = 4096",
            "CREATE TABLE $metadataTable (name TEXT, value TEXT)",
            "CREATE TABLE $contentTable (a TEXT)",
        )
        val page = openSqlite(file().path).use { db ->
            db.queryFirst("SELECT rootpage FROM sqlite_master WHERE name = ?", metadataTable) { it.getInt(0) }!!
        }
        RandomAccessFile(file(), "rw").use { it.seek((page - 1) * 4096L); it.write(ByteArray(4096) { 0x5a }) }
        assertReported()
    }

    private fun Format.assertMissingMetadataTableReported() {
        file().database("CREATE TABLE $contentTable (a TEXT)")
        assertReported()
    }

    /** A module cut down to nothing is damaged, not somebody else's database. */
    private fun Format.assertEmptyReported() {
        file().writeBytes(ByteArray(0))
        assertReported()
    }

    /** A WAL module copied without its -wal can hold nothing but the tables Android and SQLite add themselves. */
    private fun Format.assertOnlyInternalTablesReported() {
        file().database(
            "CREATE TABLE android_metadata (locale TEXT)",
            "CREATE TABLE gone (id INTEGER PRIMARY KEY AUTOINCREMENT)", // leaves sqlite_sequence behind
            "DROP TABLE gone",
        )
        assertReported()
    }

    /** A module under another format's file name is a module that does not open, not somebody else's database. */
    private fun Format.assertOtherFormatsModuleReported(other: Format) {
        file().database(
            "CREATE TABLE ${other.metadataTable} (name TEXT, value TEXT)",
            "CREATE TABLE ${other.contentTable} (a TEXT)",
        )
        assertReported()
    }

    private fun Format.assertHandInstallFails() {
        file().database("CREATE TABLE settings (name TEXT)")
        assertFalse(install(file().path.toPath()))
    }

    @Test fun mySwordScanSkipsForeignDatabase() = mySword.assertSkipped()
    @Test fun myBibleScanSkipsForeignDatabase() = myBible.assertSkipped()
    @Test fun eSwordScanSkipsForeignDatabase() = eSword.assertSkipped()

    @Test fun mySwordCorruptFileIsReported() = mySword.assertCorruptReported()
    @Test fun myBibleCorruptFileIsReported() = myBible.assertCorruptReported()
    @Test fun eSwordCorruptFileIsReported() = eSword.assertCorruptReported()

    @Test fun mySwordBrokenTableIsReported() = mySword.assertBrokenTableReported()
    @Test fun myBibleBrokenTableIsReported() = myBible.assertBrokenTableReported()
    @Test fun eSwordBrokenTableIsReported() = eSword.assertBrokenTableReported()

    @Test fun mySwordMissingMetadataTableIsReported() = mySword.assertMissingMetadataTableReported()
    @Test fun myBibleMissingMetadataTableIsReported() = myBible.assertMissingMetadataTableReported()
    @Test fun eSwordMissingMetadataTableIsReported() = eSword.assertMissingMetadataTableReported()

    @Test fun mySwordEmptyFileIsReported() = mySword.assertEmptyReported()
    @Test fun myBibleEmptyFileIsReported() = myBible.assertEmptyReported()
    @Test fun eSwordEmptyFileIsReported() = eSword.assertEmptyReported()

    @Test fun mySwordInternalTablesOnlyIsReported() = mySword.assertOnlyInternalTablesReported()
    @Test fun myBibleInternalTablesOnlyIsReported() = myBible.assertOnlyInternalTablesReported()
    @Test fun eSwordInternalTablesOnlyIsReported() = eSword.assertOnlyInternalTablesReported()

    @Test fun myBibleModuleNamedAsMySwordIsReported() = mySword.assertOtherFormatsModuleReported(myBible)
    @Test fun mySwordModuleNamedAsMyBibleIsReported() = myBible.assertOtherFormatsModuleReported(mySword)
    @Test fun myBibleModuleNamedAsESwordIsReported() = eSword.assertOtherFormatsModuleReported(myBible)

    @Test fun mySwordHandInstallOfForeignDatabaseFails() = mySword.assertHandInstallFails()
    @Test fun myBibleHandInstallOfForeignDatabaseFails() = myBible.assertHandInstallFails()
    @Test fun eSwordHandInstallOfForeignDatabaseFails() = eSword.assertHandInstallFails()
}
