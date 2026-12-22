package net.bible.desktop

import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.util.jar.Attributes
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry
import net.bible.packaging.LinuxClasspathJar
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The packaging step that keeps the Linux launcher's data small (GitHub #4348). */
class LinuxClasspathJarTest {
    private val app = Files.createTempDirectory("classpath jar ").toFile()

    @AfterTest fun tearDown() { app.deleteRecursively() }

    private val entries = listOf(
        "desktopApp-1.jar",
        "a library with spaces-and-a-name-long-enough-to-wrap-the-seventy-two-byte-manifest-line-0123456789.jar",
        "resources/kcef-natives/jrt-fs.jar",
        "ääni#1%.jar",
    )

    private fun image(names: List<String> = entries): File {
        for (name in names) jar(File(app, name), "marker.txt", name)
        return File(app, "andbible.cfg").apply {
            writeText(
                "[Application]\n" + names.joinToString("") { "app.classpath=\$APPDIR/$it\n" } +
                    "app.mainclass=net.bible.desktop.MainKt\n\n[JavaOptions]\njava-options=-Dandbible.version=1\n",
            )
        }
    }

    private fun jar(file: File, name: String, content: String) {
        file.parentFile.mkdirs()
        JarOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry(name))
            it.write(content.toByteArray())
        }
    }

    @Test fun cfgNamesOnlyTheClasspathJarAndKeepsTheOtherLines() {
        val cfg = image()
        LinuxClasspathJar.pack(app)
        assertEquals(
            "[Application]\napp.classpath=\$APPDIR/andbible-classpath.jar\napp.mainclass=net.bible.desktop.MainKt\n" +
                "\n[JavaOptions]\njava-options=-Dandbible.version=1\n",
            cfg.readText(),
        )
        LinuxClasspathJar.verify(app)
    }

    /** The JVM's own reading of the manifest: every original entry is loaded, in the original order. */
    @Test fun theJvmSeesTheOriginalEntriesInTheOriginalOrder() {
        image()
        LinuxClasspathJar.pack(app)
        URLClassLoader(arrayOf(File(app, LinuxClasspathJar.JAR_NAME).toURI().toURL()), null).use { loader ->
            val seen = loader.getResources("marker.txt").toList().map { it.readText() }
            assertEquals(entries, seen)
        }
    }

    @Test fun manifestLinesAreAtMostSeventyTwoBytes() {
        image()
        LinuxClasspathJar.pack(app)
        JarFile(File(app, LinuxClasspathJar.JAR_NAME)).use { jar ->
            val text = jar.getInputStream(jar.getEntry("META-INF/MANIFEST.MF")).readBytes().decodeToString()
            assertTrue(text.split("\r\n").all { it.toByteArray().size <= 72 }, text)
        }
    }

    @Test fun packingFailsWhenAnEntryDoesNotExist() {
        image()
        File(app, "resources/kcef-natives/jrt-fs.jar").delete()
        val error = assertFailsWith<IllegalStateException> { LinuxClasspathJar.pack(app) }
        assertTrue("jrt-fs.jar" in error.message!!, error.message)
    }

    @Test fun packingFailsOnAnEntryOutsideTheAppDir() {
        image().appendText("app.classpath=/usr/share/java/x.jar\n")
        assertFailsWith<IllegalStateException> { LinuxClasspathJar.pack(app) }
    }

    @Test fun verifyFailsWhenTheCfgClassPathGrowsBack() {
        val cfg = image()
        LinuxClasspathJar.pack(app)
        cfg.writeText(cfg.readText().replace("app.mainclass", "app.classpath=\$APPDIR/desktopApp-1.jar\napp.mainclass"))
        assertFailsWith<IllegalStateException> { LinuxClasspathJar.verify(app) }
    }

    @Test fun verifyFailsWhenTheJarNamesAMissingEntry() {
        image()
        LinuxClasspathJar.pack(app)
        File(app, "desktopApp-1.jar").delete()
        val error = assertFailsWith<IllegalStateException> { LinuxClasspathJar.verify(app) }
        assertTrue("desktopApp-1.jar" in error.message!!, error.message)
    }

    @Test fun verifyFailsWhenTheCfgOutgrowsASmallPipe() {
        val cfg = image()
        LinuxClasspathJar.pack(app)
        cfg.appendText("java-options=-Dfiller=${"x".repeat(4096)}\n")
        assertFailsWith<IllegalStateException> { LinuxClasspathJar.verify(app) }
    }

    @Test fun verifyFailsOnAnUnpackedImage() {
        image()
        assertFailsWith<IllegalStateException> { LinuxClasspathJar.verify(app) }
    }

    @Test fun theManifestHasNoMainClass() {
        image()
        LinuxClasspathJar.pack(app)
        JarFile(File(app, LinuxClasspathJar.JAR_NAME)).use { jar ->
            val manifest: Manifest = jar.manifest
            assertEquals(null, manifest.mainAttributes.getValue(Attributes.Name.MAIN_CLASS))
        }
    }
}
