/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */
package net.bible.desktop

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Pins `packaging/snap/`: the strict-confinement promises of `snapcraft.yaml` and the staging script's layout. */
class SnapPackagingTest {
    private val snapDir = File("../packaging/snap")
    private val yaml = File(snapDir, "snapcraft.yaml").readText()
    private val yamlCode = yaml.lines().map { it.substringBefore('#').trimEnd() }.filter { it.isNotBlank() }
    private val metainfo = File("packaging/linux/org.andbible.AndBible.metainfo.xml").readText()
    private val metaVersion = Regex("""<release version="([^"]+)"""").find(metainfo)!!.groupValues[1]
    private val tmp = Files.createTempDirectory("snap-packaging").toFile()

    @AfterTest fun cleanUp() { tmp.deleteRecursively() }

    private class Result(val code: Int, val output: String)

    private fun run(command: List<String>, env: Map<String, String> = emptyMap(), clearEnv: Boolean = false): Result {
        val builder = ProcessBuilder(command).redirectErrorStream(true)
        if (clearEnv) builder.environment().clear()
        builder.environment().putAll(env + ("PATH" to (System.getenv("PATH") ?: "/usr/bin:/bin")))
        val process = builder.start()
        val output = process.inputStream.bufferedReader().readText()
        return Result(process.waitFor(), output)
    }

    @Test fun snapIsStrictCore24Amd64WithTheGnomeExtension() {
        for (line in listOf(
            "name: andbible", "base: core24", "confinement: strict", "grade: stable", "  amd64:", "    extensions: [gnome]",
            "adopt-info: metadata", "    command: opt/andbible/bin/andbible", "    common-id: org.andbible.AndBible",
            "    desktop: usr/share/applications/org.andbible.AndBible.desktop",
            "    parse-info: [usr/share/metainfo/org.andbible.AndBible.metainfo.xml]",
        )) assertTrue(line in yamlCode, line)
        // The parts dump prepare-snap.sh's final layout: no organize or scriptlets whose order could break the build.
        for (fragile in listOf("organize:", "override-build:", "source-type:", "command-chain:")) {
            assertFalse(yamlCode.any { fragile in it }, fragile)
        }
    }

    @Test fun plugsAreExactlyTheAutoConnectableSetPlusRemovableMedia() {
        val start = yamlCode.indexOf("    plugs:")
        val plugs = yamlCode.drop(start + 1).takeWhile { it.startsWith("      - ") }.map { it.removePrefix("      - ") }
        assertEquals(listOf("network", "home", "removable-media", "browser-support", "opengl", "audio-playback"), plugs)
        // Each of these needs manual store review or a trusted publisher; the snap must pass automatic review.
        for (forbidden in listOf("allow-sandbox", "password-manager-service", "classic", "devmode", "personal-files", "system-files")) {
            assertFalse(yamlCode.any { forbidden in it }, "$forbidden must not appear in snapcraft.yaml code")
        }
    }

    /** A minimal jpackage-image tarball, like `desktopTarball`'s: `andbible/bin/andbible` and `andbible/lib/app/andbible.cfg`. */
    private fun tarball(version: String): File {
        val image = File(tmp, "image-$version/andbible").apply { File(this, "bin").mkdirs(); File(this, "lib/app").mkdirs() }
        File(image, "bin/andbible").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
        File(image, "lib/app/andbible.cfg").writeText(
            "[Application]\napp.mainclass=net.bible.desktop.MainKt\n\n[JavaOptions]\njava-options=-Dandbible.version=$version\n" +
                "java-options=-Dandbible.releaseKind=beta\n",
        )
        // desktopTarball writes explicit modes (0755 executables, 0644 otherwise), whatever the builder's umask.
        image.walkTopDown().forEach {
            val mode = if (it.isDirectory || it.name == "andbible") "rwxr-xr-x" else "rw-r--r--"
            Files.setPosixFilePermissions(it.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString(mode))
        }
        val out = File(tmp, "andbible-$version-linux-x64.tar.gz")
        assertEquals(0, run(listOf("tar", "-czf", out.path, "-C", image.parentFile.path, "andbible")).code)
        return out
    }

    private fun prepare(tarball: File, work: File): Result =
        // umask 077 as in the container: the staged snap must still be readable for its user.
        run(listOf("sh", "-c", "umask 077; exec sh \"$0\" \"$@\"", File(snapDir, "prepare-snap.sh").path, tarball.path, work.path))

    @Test fun prepareStagesTheFinalLayoutWhenTheVersionsAgree() {
        val work = File(tmp, "work")
        val result = prepare(tarball(metaVersion), work)
        assertEquals(0, result.code, result.output)
        assertEquals(yaml, File(work, "snapcraft.yaml").readText())
        val launcher = File(work, "app/opt/andbible/bin/andbible")
        assertTrue(launcher.canExecute())
        assertTrue(File(work, "app/opt/andbible/lib/app/andbible.cfg").isFile)
        val share = File(work, "metadata/usr/share")
        assertEquals(
            File("packaging/linux/org.andbible.AndBible.metainfo.xml").readText(),
            File(share, "metainfo/org.andbible.AndBible.metainfo.xml").readText(),
        )
        assertTrue(File(share, "icons/hicolor/512x512/apps/org.andbible.AndBible.png").isFile)
        // The icon path in snapcraft.yaml is relative to the work directory.
        val icon = yamlCode.single { it.startsWith("icon: ") }.removePrefix("icon: ")
        assertTrue(File(work, icon).isFile, icon)
        val desktop = File(share, "applications/org.andbible.AndBible.desktop").readLines()
        assertTrue("Exec=andbible %F" in desktop, desktop.toString())
        assertTrue("Icon=\${SNAP}/meta/gui/icon.png" in desktop, desktop.toString())
        assertTrue("StartupWMClass=net-bible-desktop-MainKt" in desktop)
        assertFalse(desktop.any { "/opt/andbible" in it }, desktop.toString())
        val readable = java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--")
        assertEquals(readable, Files.getPosixFilePermissions(File(share, "applications/org.andbible.AndBible.desktop").toPath()))
        assertEquals(readable, Files.getPosixFilePermissions(File(work, "app/opt/andbible/lib/app/andbible.cfg").toPath()))
        assertEquals(java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"), Files.getPosixFilePermissions(launcher.toPath()))
    }

    @Test fun prepareRefusesAWorkDirectoryThatIsAFileOrNotEmpty() {
        val file = File(tmp, "file").apply { writeText("x") }
        assertTrue("not a folder" in prepare(tarball(metaVersion), file).output)
        val full = File(tmp, "full").apply { mkdirs(); File(this, "x").writeText("x") }
        assertTrue("not empty" in prepare(tarball(metaVersion), full).output)
    }

    @Test fun prepareRefusesAVersionTheMetainfoDoesNotName() {
        val result = prepare(tarball("6.0.1"), File(tmp, "work"))
        assertNotEquals(0, result.code)
        assertTrue("Version mismatch" in result.output, result.output)
        assertFalse(File(tmp, "work/snapcraft.yaml").exists())
    }

    @Test fun prepareRefusesATarballThatIsNotAnAppImage() {
        val bogus = File(tmp, "bogus").apply { mkdirs(); File(this, "x").writeText("x") }
        val out = File(tmp, "bogus.tar.gz")
        assertEquals(0, run(listOf("tar", "-czf", out.path, "-C", bogus.path, "x")).code)
        val result = prepare(out, File(tmp, "work"))
        assertNotEquals(0, result.code)
        assertTrue("not a jpackage app image" in result.output, result.output)
    }
}
