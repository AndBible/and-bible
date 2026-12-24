package net.bible.service.installzip

import kotlinx.coroutines.runBlocking
import net.bible.android.control.backup.BackupControl
import net.bible.android.control.page.window.WindowControl
import net.bible.service.cloudsync.CloudSync
import net.bible.sharedcore.platform.AppDirectories
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.UserNotifier
import net.bible.sharedcore.ui.dialog.AppDialogController
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.source
import org.crosswire.common.util.CWProject
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBookPathJvm
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * D6 Task 4: a module zip written by a Windows tool may carry `\` in its entry names (`mods.d\kjv.conf`). The scan
 * ([scanSwordZip], which feeds [InstallInspector]) must classify it as a SWORD zip and
 * [BackupControl.extractAndRegisterModuleArchive] must write the files at the normalised paths; a `..\` traversal
 * must be refused by both.
 */
class InstallInspectorBackslashTest {
    private lateinit var dest: File
    private lateinit var work: File
    private lateinit var tempHome: File
    private lateinit var savedDownloadDir: File
    private lateinit var savedInstance: Any
    private var savedHomeProperty: String? = null
    private var savedScanDefaults = true

    @BeforeTest fun setUp() {
        kotlin.test.assertNull(org.koin.mp.KoinPlatform.getKoinOrNull(), "a Koin context leaked into this test")
        savedScanDefaults = org.crosswire.jsword.book.sword.SwordBookPath.scanDefaultLocations
        org.crosswire.jsword.book.sword.SwordBookPath.scanDefaultLocations = false
        val instanceField = CWProject::class.java.getDeclaredField("instance").apply { isAccessible = true }
        savedInstance = instanceField.get(null)
        savedHomeProperty = System.getProperty("jsword.home")
        tempHome = Files.createTempDirectory("backslash-home").toFile()
        System.setProperty("jsword.home", tempHome.absolutePath)
        CWProject::class.java.getDeclaredMethod("reset").apply { isAccessible = true }.invoke(null)
        CWProject.instance().setFrontendName("jsword-test")
        savedDownloadDir = SwordBookPathJvm.getSwordDownloadDir()
        work = Files.createTempDirectory("backslash-work").toFile()
        dest = File(work, "modules").apply { mkdirs() }
        startKoin { modules(module { single<AppDirectories> { TestDirs(dest.absolutePath.toPath()) } }) }
        SwordBookPathJvm.setDownloadDir(dest)
    }

    @AfterTest fun tearDown() {
        stopKoin()
        SwordBookPathJvm.setDownloadDir(savedDownloadDir)
        org.crosswire.jsword.book.sword.SwordBookPath.scanDefaultLocations = savedScanDefaults
        CWProject::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, savedInstance)
        if (savedHomeProperty == null) System.clearProperty("jsword.home") else System.setProperty("jsword.home", savedHomeProperty)
        Books.installed().getBook(INITIALS)?.let { Books.installed().removeBook(it) }
        tempHome.deleteRecursively()
        work.deleteRecursively()
    }

    private class TestDirs(private val root: Path) : AppDirectories {
        override val internalFilesDir: Path = root / "internal"
        override val modulesDir: Path = root
        override val manualInstallDir: Path = root / "manual"
        override val manualInstallDir2: Path = root / "manual2"
        override val manualReadingPlanDir: Path = root / "plans"
    }

    private inline fun <reified T : Any> stub(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ ->
            error("unexpected call of ${T::class.simpleName}.${m.name}")
        } as T

    private inline fun <reified T : Any> blank(): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(field.get(null), T::class.java) as T
    }

    private fun backupControl() = BackupControl(
        dialogs = AppDialogController(), strings = stub<CoreStrings>(), env = stub<AppEnvironment>(),
        settings = stub<AppSettings>(), windowControl = blank<WindowControl>(), cloudSync = blank<CloudSync>(),
        notifier = stub<UserNotifier>(), dirs = TestDirs(dest.absolutePath.toPath()),
    )

    private fun fixtureRoot(): File {
        val root = File("../kotlin-sword/src/commonTest/resources/k4-modules/space dir/ä")
        check(File(root, "mods.d/$INITIALS.conf").isFile) { "K4 fixture not found from ${File(".").absolutePath}" }
        return root
    }

    /** The real fixture module, with every entry name written using `\` separators. */
    private fun fixtureEntries(): List<Pair<String, ByteArray>> {
        val root = fixtureRoot()
        val data = File(root, "modules/$INITIALS").listFiles()!!.sortedBy { it.name }
        return listOf("mods.d\\$INITIALS.conf" to File(root, "mods.d/$INITIALS.conf").readBytes()) +
            data.map { "modules\\$INITIALS\\${it.name}" to it.readBytes() }
    }

    private fun zip(entries: List<Pair<String, ByteArray>>): File {
        val file = File(work, "m.zip")
        ZipOutputStream(file.outputStream()).use { z ->
            for ((name, body) in entries) { z.putNextEntry(ZipEntry(name)); z.write(body); z.closeEntry() }
        }
        return file
    }

    @Test fun moduleBackupWithDocumentAssetsIsAccepted() {
        val manifest = """{"backupType":"MODULE_BACKUP","andBibleVersion":822}""".toByteArray()
        val assets = listOf("ttf/font.ttf", "background/image.png", "prompts/prompt.csv")
            .map { it to "asset".toByteArray() }
        val archive = zip(listOf("AndBibleBackupManifest.json" to manifest) + fixtureEntries() + assets)

        val scan = scanSwordZip(archive.absolutePath.toPath())

        assertFalse(scan.invalid, "a documents backup with supported assets must be accepted")
    }

    @Test fun moduleBackupWithOversizedManifestIsRejected() {
        val manifest = ("""{"backupType":"MODULE_BACKUP"}""" + " ".repeat(64 * 1024 + 1)).toByteArray()
        val archive = zip(listOf("AndBibleBackupManifest.json" to manifest, "ttf/font.ttf" to byteArrayOf(1)))

        assertTrue(scanSwordZip(archive.absolutePath.toPath()).invalid)
    }

    @Test fun ordinarySwordZipWithNonModuleBackupManifestScansAsPlainSwordModule() {
        val manifests = listOf(
            """{"backupType":"DB_BACKUP"}""", """{"backupType":"STUDYPAD"}""", "{",
            """{"backupType":"MODULE_BACKUP"}""" + " ".repeat(64 * 1024 + 1),
        )
        for (manifest in manifests) {
            val scan = scanSwordZip(zip(listOf("AndBibleBackupManifest.json" to manifest.toByteArray()) + fixtureEntries())
                .absolutePath.toPath())
            assertFalse(scan.invalid, "an ordinary SWORD zip must stay valid with manifest ${manifest.take(30)}")
            assertFalse(scan.isModuleBackup, "only a well-formed MODULE_BACKUP manifest makes a modules backup")
        }
    }

    @Test fun moduleBackupManifestAfterItsPayloadStillWorks() {
        val manifest = """{"backupType":"MODULE_BACKUP"}""".toByteArray()
        val scan = scanSwordZip(zip(fixtureEntries() + ("AndBibleBackupManifest.json" to manifest)).absolutePath.toPath())
        assertFalse(scan.invalid)
        assertTrue(scan.isModuleBackup)
    }

    @Test fun zipWithOnlyAManifestIsRejected() {
        for (type in listOf("MODULE_BACKUP", "DB_BACKUP")) {
            val manifest = """{"backupType":"$type"}""".toByteArray()
            assertTrue(scanSwordZip(zip(listOf("AndBibleBackupManifest.json" to manifest)).absolutePath.toPath()).invalid, type)
        }
    }

    @Test fun moduleBackupWithOnlyDirectoriesIsRejected() {
        val manifest = """{"backupType":"MODULE_BACKUP"}""".toByteArray()
        val archive = zip(listOf("AndBibleBackupManifest.json" to manifest, "epub/" to ByteArray(0)))

        assertTrue(scanSwordZip(archive.absolutePath.toPath()).invalid)
    }

    @Test fun backupValidationRejectsInvalidArchives() {
        val manifest = """{"backupType":"MODULE_BACKUP"}""".toByteArray()
        val header = "AndBibleBackupManifest.json" to manifest
        val validAsset = "ttf/font.ttf" to byteArrayOf(1)
        assertFalse(scanSwordZip(zip(listOf(validAsset, header)).absolutePath.toPath()).invalid)
        val invalidArchives = listOf(
            listOf(validAsset),
            listOf(header),
            listOf(header, "ttf/unknown.exe" to byteArrayOf(1)),
            listOf(header, validAsset, "other/file" to byteArrayOf(1)),
            listOf(header, validAsset, "../escape" to byteArrayOf(1)),
            listOf("AndBibleBackupManifest.json" to "{".toByteArray(), validAsset),
            listOf("AndBibleBackupManifest.json" to """{"backupType":"DB_BACKUP"}""".toByteArray(), validAsset),
        )
        for (entries in invalidArchives) {
            assertTrue(scanSwordZip(zip(entries).absolutePath.toPath()).invalid, "accepted ${entries.map { it.first }}")
        }
    }

    @Test fun backupRestoreDecisionPrecedesOverwriteAndCancellationNeverCommits() = runBlocking {
        val manifest = """{"backupType":"MODULE_BACKUP"}""".toByteArray()
        val archive = zip(listOf("AndBibleBackupManifest.json" to manifest) + fixtureEntries())
        File(dest, "mods.d/$INITIALS.conf").apply { parentFile.mkdirs(); writeText("existing") }
        var commits = 0
        val committer = Proxy.newProxyInstance(InstallCommitter::class.java.classLoader, arrayOf(InstallCommitter::class.java)) { _, method, _ ->
            if (method.name == "commitSwordZip") { commits++; Unit } else error("unexpected ${method.name}")
        } as InstallCommitter
        val runner = InstallJobRunner(InstallInspector(::determineLocalFileType), committer)
        suspend fun run(answers: List<Boolean>): Pair<InstallPhase, List<DecisionRequest>> {
            val decisions = mutableListOf<DecisionRequest>()
            val result = runner.runJob(
                source = InstallSource(archive.toURI().toString(), null, "renamed.zip", null),
                acquireTo = File(work, "acquired.zip").absolutePath.toPath(),
                openStream = { InstallStream(archive.source(), archive.length()) },
                isStudyPadExport = { false }, studyPadStats = { error("not a StudyPad") },
                swordZipScan = ::scanSwordZip, epubUpgradeCheck = { error("not an EPUB") },
                onPhase = {}, awaitDecision = { decisions += it; answers[decisions.lastIndex] },
            )
            return result to decisions
        }
        val (declined, first) = run(listOf(false))
        assertEquals(InstallPhase.Cancelled, declined)
        assertEquals(listOf(DecisionRequest.ModuleBackupRestore), first)
        assertEquals(0, commits)
        val (overwriteDeclined, second) = run(listOf(true, false))
        assertEquals(InstallPhase.Cancelled, overwriteDeclined)
        assertEquals(DecisionRequest.ModuleBackupRestore, second.first())
        assertTrue(second.last() is DecisionRequest.Overwrite)
        assertEquals(0, commits)
        val (accepted, third) = run(listOf(true, true))
        assertEquals(InstallPhase.Done, accepted)
        assertEquals(2, third.size)
        assertEquals(1, commits)
    }

    @Test fun backslashEntryNamesInstall() {
        val archive = zip(fixtureEntries())
        val scan = scanSwordZip(archive.absolutePath.toPath())
        assertFalse(scan.invalid, "a zip with backslash entry names must classify as a SWORD zip")
        assertFalse(scan.isEpub)
        assertEquals(fixtureEntries().size, scan.totalEntries)

        runBlocking { backupControl().extractAndRegisterModuleArchive({ archive.source() }, scan.totalEntries) }

        val root = fixtureRoot()
        assertContentEquals(File(root, "mods.d/$INITIALS.conf").readBytes(), File(dest, "mods.d/$INITIALS.conf").readBytes())
        for (f in File(root, "modules/$INITIALS").listFiles()!!) {
            val installed = File(dest, "modules/$INITIALS/${f.name}")
            assertTrue(installed.isFile, "missing ${installed.path}")
            assertContentEquals(f.readBytes(), installed.readBytes())
        }
        assertFalse(dest.walkTopDown().any { '\\' in it.name }, "no file name may contain a literal backslash")
    }

    /** Windows PowerShell 5.1 `Compress-Archive` writes directory entries as `mods.d\\` (no trailing `/`). */
    @Test fun backslashDirectoryEntriesInstall() {
        val dirs = listOf("mods.d\\", "modules\\", "modules\\$INITIALS\\").map { it to ByteArray(0) }
        val archive = zip(dirs + fixtureEntries())
        val scan = scanSwordZip(archive.absolutePath.toPath())
        assertFalse(scan.invalid)

        runBlocking { backupControl().extractAndRegisterModuleArchive({ archive.source() }, scan.totalEntries) }

        assertTrue(File(dest, "mods.d").isDirectory, "mods.d must be a directory, not a file")
        assertTrue(File(dest, "mods.d/$INITIALS.conf").isFile)
        assertTrue(File(dest, "modules/$INITIALS").isDirectory)
        assertTrue(File(dest, "modules/$INITIALS").listFiles()!!.isNotEmpty())
    }

    @Test fun backslashTraversalRefused() {
        val archive = zip(fixtureEntries() + ("..\\..\\evil" to "x".toByteArray()))
        assertTrue(scanSwordZip(archive.absolutePath.toPath()).invalid, "scan must refuse ..\\ traversal")
        assertFailsWith<IOException> {
            runBlocking { backupControl().extractAndRegisterModuleArchive({ archive.source() }) }
        }
        assertFalse(File(work, "evil").exists())
        assertFalse(File(work.parentFile, "evil").exists())
    }

    @Test fun rawTextArchiveRunsThroughInstallerAndReadsGenesis() = runBlocking {
        // Do not replace an existing registered book or write to the user's SWORD directory.
        kotlin.test.assertNull(Books.installed().getBook("K4RawText"))
        val root = File("../kotlin-sword/src/commonTest/resources/k4-modules/space dir/ä")
        val conf = File(root, "mods.d/K4RawText.conf")
        check(conf.isFile)
        val entries = listOf("mods.d/K4RawText.conf" to conf.readBytes()) +
            File(root, "modules/K4RawText").listFiles()!!.sortedBy { it.name }
                .map { "modules/K4RawText/${it.name}" to it.readBytes() }
        val archive = zip(entries)
        val watcher = net.bible.android.control.versification.BookInstallWatcher(
            net.bible.sharedcore.platform.OrderedLauncher(this),
            stub<net.bible.sharedcore.cloud.DocumentSyncStarter>(),
            stub<net.bible.service.cloudsync.DocumentSyncProvider>(),
            blank<net.bible.service.cloudsync.documents.DocumentSyncSettings>(),
            stub<net.bible.sharedlogic.platform.AddonCatalog>(),
        )
        val runner = InstallJobRunner(
            InstallInspector(::determineLocalFileType),
            DefaultInstallCommitter(backupControl(), stub(), stub(), {}, { watcher }),
        )
        val acquired = File(work, "acquired.zip").absolutePath.toPath()
        val phases = mutableListOf<InstallPhase>()
        try {
            val invalid = File(work, "invalid.zip").apply { writeBytes(byteArrayOf(0x50, 0x4b, 3, 4, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)) }
            val invalidResult = runner.runJob(
                source = InstallSource(invalid.toURI().toString(), null, "invalid.zip", null),
                acquireTo = acquired,
                openStream = { InstallStream(invalid.source(), invalid.length()) },
                isStudyPadExport = { false },
                studyPadStats = { error("not a StudyPad") },
                swordZipScan = ::scanSwordZip,
                epubUpgradeCheck = { error("not an EPUB") },
                onPhase = { phases += it },
                awaitDecision = { error("invalid archive must not request a decision") },
            )
            assertEquals(InstallPhase.Error(InstallError.INVALID_FILE, "invalid.zip"), invalidResult)
            assertFalse(File(acquired.toString()).exists())
            kotlin.test.assertNull(Books.installed().getBook("K4RawText"))
            phases.clear()
            val result = runner.runJob(
                source = InstallSource(archive.toURI().toString(), null, "fixture.zip", null),
                acquireTo = acquired,
                openStream = { InstallStream(archive.source(), archive.length()) },
                isStudyPadExport = { false },
                studyPadStats = { error("not a StudyPad") },
                swordZipScan = ::scanSwordZip,
                epubUpgradeCheck = { error("not an EPUB") },
                onPhase = { phases += it },
                awaitDecision = { error("fresh install must not request overwrite") },
            )
            assertEquals(InstallPhase.Done, result)
            assertEquals(InstallPhase.Done, phases.last())
            assertFalse(File(acquired.toString()).exists(), "acquired archive must be deleted")
            val book = kotlin.test.assertNotNull(Books.installed().getBook("K4RawText"))
            assertEquals("In the beginning God created the heaven and the earth.", book.getRawText(book.getKey("Gen.1.1")).trim())
        } finally {
            Books.installed().getBook("K4RawText")?.let { Books.installed().removeBook(it) }
        }
    }

    private companion object {
        const val INITIALS = "K4ZTextBook"
    }
}
