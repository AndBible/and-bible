package net.bible.android.control.backup

import kotlinx.coroutines.runBlocking
import net.bible.android.control.page.window.WindowControl
import net.bible.service.cloudsync.CloudSync
import net.bible.service.cloudsync.ios.StubCoreStrings
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.FakeDatabaseHost
import net.bible.service.db.exec
import net.bible.service.db.openSqlite
import net.bible.service.sword.epub.addManuallyInstalledEpubBooks
import net.bible.service.sword.epub.epubBackend
import net.bible.service.sword.epub.epubInitials
import net.bible.service.sword.epub.readFragment
import net.bible.service.sword.epub.writeFragment
import net.bible.service.sword.mybible.addManuallyInstalledMyBibleBooks
import net.bible.service.sword.mybible.addMyBibleBook
import net.bible.sharedcore.platform.AppDirectories
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.DateTimeFormats
import net.bible.sharedcore.platform.UserNotifier
import net.bible.sharedcore.platform.desktop.DesktopDateTimeFormats
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedlogic.platform.EpubStoreEdge
import net.bible.sharedlogic.platform.ReadOnlyModuleDbOpener
import net.bible.sharedlogic.platform.host.HostEpubStoreEdge
import net.bible.sharedlogic.platform.host.HostReadOnlyModuleDbOpener
import okio.Path
import okio.Path.Companion.toPath
import okio.source
import org.crosswire.common.activate.Activator
import org.crosswire.common.util.CWProject
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.book.sword.SwordBookDriver
import org.crosswire.jsword.book.sword.SwordBookPathJvm
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Module backup, restore and replacement over real files, without assuming a `/` file system: the same class runs on
 * Linux and on a Windows JVM (docs/windows-vm.md), where okio paths contain `\` (#4319, #4468, #4469).
 */
class ModulePathPortabilityTest {
    private lateinit var work: File
    private lateinit var dest: File
    private lateinit var savedDownloadDir: File
    private lateinit var savedInstance: Any
    private var savedHome: String? = null
    private var savedHost: net.bible.service.db.DatabaseHost? = null
    private lateinit var env: AppEnvironment
    private lateinit var control: BackupControl

    @BeforeTest fun setUp() {
        val instance = CWProject::class.java.getDeclaredField("instance").apply { isAccessible = true }
        savedInstance = instance.get(null)
        savedHome = System.getProperty("jsword.home")
        work = Files.createTempDirectory("module-paths").toRealPath().toFile()
        System.setProperty("jsword.home", File(work, "home").apply { mkdirs() }.path)
        CWProject::class.java.getDeclaredMethod("reset").apply { isAccessible = true }.invoke(null)
        CWProject.instance().setFrontendName("jsword-test")
        savedDownloadDir = SwordBookPathJvm.getSwordDownloadDir()
        dest = File(work, "modules").apply { mkdirs() }
        SwordBookPathJvm.setDownloadDir(dest)
        savedHost = try { DatabaseContainer.host } catch (_: IllegalStateException) { null }
        val databases = File(work, "databases").apply { mkdirs() }
        DatabaseContainer.installHost(FakeDatabaseHost(databases.path))
        env = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AppEnvironment::class.java)) { _, method, args ->
            when (method.name) {
                "databasePath" -> File(databases, args[0] as String).path
                "getTmpDir", "getCacheDir" -> work.path
                "getVersionNumber" -> 1L
                else -> error("unexpected environment call: ${method.name}")
            }
        } as AppEnvironment
        val dirs = object : AppDirectories {
            override val internalFilesDir: Path = File(work, "internal").path.toPath()
            override val modulesDir: Path = dest.path.toPath()
            override val manualInstallDir: Path = File(work, "manual").path.toPath()
            override val manualInstallDir2: Path = File(work, "manual2").path.toPath()
            override val manualReadingPlanDir: Path = File(work, "plans").path.toPath()
        }
        runCatching { stopKoin() }
        startKoin {
            modules(module {
                single<AppDirectories> { dirs }
                single<AppEnvironment> { env }
                single<CoreStrings> { StubCoreStrings() }
                single<DateTimeFormats> { DesktopDateTimeFormats() }
                single<EpubStoreEdge> { HostEpubStoreEdge }
                single<ReadOnlyModuleDbOpener> { HostReadOnlyModuleDbOpener() }
            })
        }
        control = BackupControl(
            dialogs = AppDialogController(), strings = StubCoreStrings(), env = env, settings = stub<AppSettings>(),
            windowControl = blank<WindowControl>(), cloudSync = blank<CloudSync>(), notifier = stub<UserNotifier>(), dirs = dirs,
        )
    }

    @AfterTest fun tearDown() {
        for (initials in listOf(SWORD, "OtherOwner", EPUB)) uninstall(initials)
        Books.installed().getBooks().filter { it.bookMetaData.getProperty("AndBibleMyBibleModule") != null }.forEach(::release)
        stopKoin()
        savedHost?.let { DatabaseContainer.installHost(it) }
        SwordBookPathJvm.setDownloadDir(savedDownloadDir)
        CWProject::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, savedInstance)
        savedHome?.let { System.setProperty("jsword.home", it) } ?: System.clearProperty("jsword.home")
        work.deleteRecursively()
    }

    private inline fun <reified T : Any> stub(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ -> error("unexpected call of ${m.name}") } as T

    /** Instantiates a final class without running its constructor: these collaborators are never touched here. */
    private inline fun <reified T : Any> blank(): T {
        val unsafe = Class.forName("sun.misc.Unsafe")
        val field = unsafe.getDeclaredField("theUnsafe").apply { isAccessible = true }
        return unsafe.getMethod("allocateInstance", Class::class.java).invoke(field.get(null), T::class.java) as T
    }

    private fun release(book: Book) {
        Activator.deactivate(book)
        ((book as? SwordBook)?.backend as? net.bible.service.sword.mybible.SqliteBackend)?.state?.close()
        book.epubBackend?.closeIfOpened()
        Books.installed().removeBook(book)
    }

    private fun uninstall(initials: String) { Books.installed().getBook(initials)?.let(::release) }

    private fun installed(initials: String) = assertNotNull(Books.installed().getBook(initials), "$initials is not installed")

    private fun restore(zip: File) = runBlocking { control.extractAndRegisterModuleArchive({ zip.source() }) }

    private fun backup(vararg books: Book): File = File(work, "backup.zip").also {
        runBlocking { control.createModulesZip(books.toList(), it.path.toPath()) }
    }

    private fun entries(zip: File): Map<String, ByteArray> = ZipFile(zip).use { z ->
        z.entries().asSequence().filter { it.name != "AndBibleBackupManifest.json" }
            .associate { e -> e.name to z.getInputStream(e).use { it.readBytes() } }
    }

    private fun zip(name: String, entries: Map<String, ByteArray>) = File(work, name).also { file ->
        ZipOutputStream(file.outputStream()).use { out ->
            for ((entry, bytes) in entries) { out.putNextEntry(ZipEntry(entry)); out.write(bytes); out.closeEntry() }
        }
    }

    // --- SWORD

    private fun swordEntries(): Map<String, ByteArray> {
        val root = File("../kotlin-sword/src/commonTest/resources/k4-modules/space dir/ä")
        val data = File(root, "modules/$SWORD").listFiles()!!.sortedBy { it.name }
        return mapOf("mods.d/$SWORD.conf" to File(root, "mods.d/$SWORD.conf").readBytes()) +
            data.associate { "modules/$SWORD/${it.name}" to it.readBytes() }
    }

    private fun assertSwordReadable() {
        val book = installed(SWORD)
        assertEquals("In the beginning God created the heaven and the earth.", book.getRawText(book.getKey("Gen.1.1")).trim())
    }

    private fun assertRestores(zip: File) {
        release(installed(SWORD))
        File(dest, "modules").deleteRecursively()
        File(dest, "mods.d").deleteRecursively()
        restore(zip)
        assertSwordReadable()
        for ((name, bytes) in swordEntries()) assertTrue(File(dest, name).readBytes().contentEquals(bytes), name)
    }

    @Test fun swordModuleRoundTrips() {
        restore(zip("in.zip", swordEntries()))
        val backup = backup(installed(SWORD))
        assertEquals(swordEntries().keys, entries(backup).keys)
        assertRestores(backup)
    }

    @Test fun oldWindowsBackupOfASwordModuleStillRestores() {
        restore(zip("in.zip", swordEntries()))
        assertRestores(zip("old.zip", swordEntries().mapKeys { it.key.replace('/', '\\') }))
    }

    /** #4469: files only the old version had go away; every file of the new version stays. */
    @Test fun replacingASwordModuleRemovesFilesOnlyTheOldVersionHad() {
        val archive = zip("in.zip", swordEntries())
        restore(archive)
        val obsolete = File(dest, "modules/$SWORD/obsolete.dat").apply { writeText("old version only") }
        val neighbour = File(dest, "modules/${SWORD}2/keep.dat").apply { parentFile.mkdirs(); writeText("another folder") }
        restore(archive)
        assertSwordReadable()
        for ((name, bytes) in swordEntries()) assertTrue(File(dest, name).readBytes().contentEquals(bytes), name)
        assertTrue(neighbour.exists(), "a folder whose name only starts alike is not the module's")
        assertFalse(obsolete.exists(), "obsolete file must be removed")
    }

    /** #4469: nothing is pruned when another module lives in, or around, the replaced module's folder. */
    @Test fun replacingASwordModuleKeepsFilesSharedWithAnotherModule() {
        // The case variant is last: it is skipped where the file system tells the two spellings apart.
        for (otherPath in listOf("./modules/$SWORD", "./modules/$SWORD/nested", "./modules/${SWORD.lowercase()}/nested")) {
            val archive = zip("in.zip", swordEntries())
            restore(archive)
            val conf = File(dest, "mods.d/otherowner.conf")
            conf.writeText(swordEntries().getValue("mods.d/$SWORD.conf").decodeToString()
                .replace("[$SWORD]", "[OtherOwner]").replace("./modules/$SWORD", otherPath))
            val shared = File(dest, "modules/$SWORD/nested/shared.dat").apply { parentFile.mkdirs(); writeText("other module's") }
            if (!File(dest, otherPath).exists()) continue // the case variant names the same folder only on Windows and macOS
            Books.installed().registerDriver(SwordBookDriver.instance())
            installed("OtherOwner")
            restore(archive)
            assertTrue(shared.exists(), "$otherPath: a file of another module was deleted")
            uninstall("OtherOwner"); conf.delete()
            uninstall(SWORD); File(dest, "modules").deleteRecursively()
        }
    }

    /** A directory link that needs no privilege: a junction on Windows, a symbolic link elsewhere. */
    private fun link(link: File, target: File) {
        if (File.separatorChar == '\\') {
            val exit = ProcessBuilder("cmd", "/c", "mklink", "/J", link.path, target.path).redirectErrorStream(true).start()
                .run { inputStream.readBytes(); waitFor() }
            assertEquals(0, exit, "mklink")
        } else Files.createSymbolicLink(link.toPath(), target.toPath())
    }

    /** #4469: replacing a module never deletes through a link, whether it is the module's folder or lies inside it. */
    @Test fun replacingASwordModuleDeletesNothingBehindALink() {
        val archive = zip("in.zip", swordEntries())
        val outside = File(work, "outside").apply { mkdirs() }
        val kept = File(outside, "keep.dat").apply { writeText("not the module's") }
        restore(archive)
        val inner = File(dest, "modules/$SWORD/linked")
        link(inner, outside)
        restore(archive)
        assertTrue(kept.exists(), "a file behind a link inside the module folder was deleted")
        Files.deleteIfExists(inner.toPath())

        val live = File(dest, "modules/$SWORD")
        release(installed(SWORD))
        live.listFiles()!!.forEach { it.copyTo(File(outside, it.name)) }
        live.deleteRecursively()
        link(live, outside)
        Books.installed().registerDriver(SwordBookDriver.instance())
        installed(SWORD)
        try {
            restore(archive)
        } catch (e: java.io.IOException) {
            // A symbolic link is refused before anything is changed; a junction is not recognised as one.
            assertEquals("Symlink in module transaction path", e.message)
        } finally {
            assertTrue(kept.exists(), "a file behind a linked module folder was deleted")
            uninstall(SWORD)
            Files.delete(live.toPath())
        }
    }

    /** #4319: a module folder that is a link to a place outside the module root is backed up under its own name. */
    @Test fun symlinkedModuleFolderGivesARestorableBackup() {
        restore(zip("in.zip", swordEntries()))
        val live = File(dest, "modules/$SWORD")
        val outside = File(work, "elsewhere/deep/$SWORD").apply { parentFile.mkdirs() }
        release(installed(SWORD))
        live.copyRecursively(outside)
        live.deleteRecursively()
        link(live, outside)
        Books.installed().registerDriver(SwordBookDriver.instance())
        val backup = backup(installed(SWORD))
        assertEquals(swordEntries().keys, entries(backup).keys)
        release(installed(SWORD))
        Files.delete(live.toPath())
        restore(backup)
        assertSwordReadable()
    }

    // --- MyBible

    private fun myBible(): File {
        val file = File(dest, "mybible/Paths.SQLite3").apply { parentFile.mkdirs() }
        val db = openSqlite(file.path)
        try {
            db.exec("CREATE TABLE info (name TEXT, value TEXT)")
            db.exec("INSERT INTO info VALUES ('description', 'Paths'), ('language', 'de')")
            db.exec("CREATE TABLE books (book_number NUMERIC, short_name TEXT, long_name TEXT)")
            db.exec("INSERT INTO books VALUES (10, 'Gen', 'Genesis')")
            db.exec("CREATE TABLE verses (book_number NUMERIC, chapter NUMERIC, verse NUMERIC, text TEXT)")
            db.exec("INSERT INTO verses VALUES (10, 1, 1, 'Am Anfang')")
        } finally { db.close() }
        return file
    }

    private fun myBibleBook() = Books.installed().getBooks().single { it.bookMetaData.getProperty("AndBibleMyBibleModule") != null }

    private fun myBibleRoundTrip(rename: (String) -> String) {
        addManuallyInstalledMyBibleBooks(startupDiscovery = true)
        val file = myBible()
        net.bible.service.sword.mybible.MyBibleVersificationStore.restore(file.path.toPath(), "German")
        assertTrue(addMyBibleBook(file.path.toPath()))
        val backup = entries(backup(myBibleBook()))
        assertEquals(setOf("mybible/Paths.SQLite3", "mybible/Paths.SQLite3.andbible-versification"), backup.keys)
        net.bible.service.sword.mybible.MyBibleVersificationStore.remove(file.path.toPath())
        release(myBibleBook())
        assertTrue(file.delete(), "the module must not stay locked")
        restore(zip("mybible.zip", backup.mapKeys { rename(it.key) }))
        val book = myBibleBook() as SwordBook
        assertEquals("German", book.versification.name)
        assertTrue(book.getRawText(book.getKey("Gen.1.1")).contains("Am Anfang"))
    }

    @Test fun myBibleModuleRoundTripsWithItsNumbering() = myBibleRoundTrip { it }

    @Test fun oldWindowsBackupOfAMyBibleModuleStillRestores() = myBibleRoundTrip { it.replace('/', '\\') }

    // --- EPUB

    private fun epub(): File {
        val dir = File(dest, "epub/$EPUB_DIR")
        fun put(name: String, text: String) = File(dir, name).apply { parentFile.mkdirs() }.writeText(text)
        put("META-INF/container.xml", """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
            <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
        put("OEBPS/content.opf", """<package xmlns="http://www.idpf.org/2007/opf" version="2.0">
            <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Paths</dc:title><dc:language>en</dc:language></metadata>
            <manifest><item id="ch1" href="Text/ch%201.xhtml" media-type="application/xhtml+xml"/>
            <item id="ch2" href="Text/ch2.xhtml" media-type="application/xhtml+xml"/></manifest>
            <spine><itemref idref="ch1"/><itemref idref="ch2"/></spine></package>""")
        fun chapter(body: String) = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>T</title></head><body>$body</body></html>"""
        put("OEBPS/Text/ch 1.xhtml", chapter("""<p id="top">First chapter.</p><p><a href="ch2.xhtml#there">next</a>
            <a href="#top">here</a><a href="https://example.org/">web</a><img src="../Images/p.png"/></p>"""))
        put("OEBPS/Text/ch2.xhtml", chapter("""<p id="there">Second chapter.</p><p><a href="../Text/ch%201.xhtml">back</a></p>"""))
        put("OEBPS/Images/p.png", "png")
        return dir
    }

    private fun discoverEpub() = assertTrue(addManuallyInstalledEpubBooks(StubCoreStrings(), env))

    private fun links(chapter: String): List<String> {
        val state = installed(EPUB).epubBackend!!.state
        val text = state.read(assertNotNull(runBlocking { state.getKey(chapter, "") }))
        return Regex("to-key=\"([^\"]*)\"").findAll(text).map { it.groupValues[1] }.toList()
    }

    /** Every link of the two chapters, followed the way `openEpubLink` does, and the image through the resource path. */
    private fun assertEpubLinksWork() {
        assertEquals(listOf("ch2", "ch1"), links("ch1"))
        assertEquals(listOf("ch1"), links("ch2"))
        val state = installed(EPUB).epubBackend!!.state
        assertTrue(state.read(assertNotNull(runBlocking { state.getKey("ch2", "there") })).contains("Second chapter."))
        val page = state.read(assertNotNull(runBlocking { state.getKey("ch1", "") }))
        assertTrue(page.contains("src=\"/epub/Images/p.png\""), page)
        assertNotNull(state.resourceFile("Images/p.png"))
    }

    /** #4468 */
    @Test fun epubLinksBetweenChaptersInASubfolderOpenTheTarget() {
        epub(); discoverEpub()
        assertEpubLinksWork()
    }

    /** #4468: the sources are gone after optimization, so an EPUB optimized by an old Windows version is corrected in place. */
    @Test fun epubOptimizedByAnOldWindowsVersionIsRepairedWhenOpened() {
        val dir = epub(); discoverEpub()
        release(installed(EPUB))
        val fragments = File(dir, "optimized").listFiles()!!.filter { it.name.endsWith(".xhtml.gz") }.sortedBy { it.name }
        assertEquals(2, fragments.size)
        for ((file, own) in fragments.zip(listOf("ch1", "ch2"))) {
            val path = file.path.toPath()
            writeFragment(path, readFragment(path).replace(Regex("to-key=\"[^\"]*\""), "to-key=\"$own\"")
                .replace("/epub/Images/p.png", "/epub/Images\\p.png"))
        }
        File(dir, "optimized/version.txt").writeText("3")
        discoverEpub()
        assertEpubLinksWork()
        assertEquals("3", File(dir, "optimized/version.txt").readText(), "the ordinals are still those of version 3")
        // Checked once: a second open does not read the fragments again.
        val times = fragments.map { it.setLastModified(1_000_000_000_000); it.lastModified() }
        release(installed(EPUB)); discoverEpub()
        assertEpubLinksWork()
        assertEquals(times, fragments.map { it.lastModified() })
    }

    @Test fun epubRoundTrips() = epubRoundTrip { it }

    @Test fun oldWindowsBackupOfAnEpubStillRestores() = epubRoundTrip { it.replace('/', '\\') }

    private fun epubRoundTrip(rename: (String) -> String) {
        val dir = epub(); discoverEpub()
        val backup = entries(backup(installed(EPUB)))
        assertTrue(backup.keys.all { it.startsWith("epub/$EPUB_DIR/") && '\\' !in it }, backup.keys.toString())
        net.bible.service.sword.epub.deleteEpubModule(dir.path.toPath())
        assertFalse(dir.exists())
        restore(zip("epub.zip", backup.mapKeys { rename(it.key) }))
        assertEpubLinksWork()
    }

    private companion object {
        const val SWORD = "K4ZTextBook"
        const val EPUB_DIR = "paths.epub"
        val EPUB = epubInitials(EPUB_DIR)
    }
}
