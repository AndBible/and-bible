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

/** Pins `packaging/snap/`: the strict-confinement promises of `snapcraft.yaml`, the launcher and the staging script. */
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
        assertTrue("name: andbible" in yamlCode)
        assertTrue("base: core24" in yamlCode)
        assertTrue("confinement: strict" in yamlCode)
        assertTrue("grade: stable" in yamlCode)
        assertTrue("  amd64:" in yamlCode)
        assertTrue("    extensions: [gnome]" in yamlCode)
        assertTrue("adopt-info: metadata" in yamlCode)
        assertTrue("    command-chain: [bin/andbible-snap-env]" in yamlCode)
        assertTrue("    common-id: org.andbible.AndBible" in yamlCode)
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

    @Test fun launcherMovesEveryXdgHomeToSnapUserCommonAndKeepsArguments() {
        val common = File(tmp, "common")
        val result = run(
            listOf("sh", File(snapDir, "andbible-snap-env").path, "sh", "-c", "env; printf '<%s>\\n' \"$@\"", "sh", "a b", "--x"),
            mapOf("SNAP_USER_COMMON" to common.path, "XDG_DATA_HOME" to "/per-revision/data", "HOME" to "/per-revision"),
            clearEnv = true,
        )
        assertEquals(0, result.code, result.output)
        for ((variable, folder) in listOf("DATA" to "data", "CONFIG" to "config", "CACHE" to "cache", "STATE" to "state")) {
            assertTrue("XDG_${variable}_HOME=${common.path}/$folder" in result.output.lines(), result.output)
            assertTrue(File(common, folder).isDirectory, folder)
        }
        assertTrue("HOME=/per-revision" in result.output.lines(), "HOME is left to snapd")
        assertTrue(result.output.lines().containsAll(listOf("<a b>", "<--x>")), result.output)
    }

    @Test fun launcherRefusesToRunOutsideASnap() {
        val result = run(listOf("sh", File(snapDir, "andbible-snap-env").path, "true"), clearEnv = true)
        assertNotEquals(0, result.code)
        assertTrue("SNAP_USER_COMMON" in result.output, result.output)
    }

    /** A minimal jpackage-image tarball, like `desktopTarball`'s: `andbible/bin/andbible` and `andbible/lib/app/andbible.cfg`. */
    private fun tarball(version: String): File {
        val image = File(tmp, "image-$version/andbible").apply { File(this, "bin").mkdirs(); File(this, "lib/app").mkdirs() }
        File(image, "bin/andbible").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
        File(image, "lib/app/andbible.cfg").writeText(
            "[Application]\napp.mainclass=net.bible.desktop.MainKt\n\n[JavaOptions]\njava-options=-Dandbible.version=$version\n" +
                "java-options=-Dandbible.releaseKind=beta\n",
        )
        val out = File(tmp, "andbible-$version-linux-x64.tar.gz")
        assertEquals(0, run(listOf("tar", "-czf", out.path, "-C", image.parentFile.path, "andbible")).code)
        return out
    }

    @Test fun prepareStagesTheProjectWhenTheVersionsAgree() {
        val work = File(tmp, "work")
        val result = run(listOf("sh", File(snapDir, "prepare-snap.sh").path, tarball(metaVersion).path, work.path))
        assertEquals(0, result.code, result.output)
        assertEquals(yaml, File(work, "snapcraft.yaml").readText())
        assertTrue(File(work, "andbible-linux-x64.tar.gz").isFile)
        for (name in listOf("org.andbible.AndBible.metainfo.xml", "org.andbible.AndBible.desktop", "andbible.png")) {
            assertTrue(File(work, "linux/$name").isFile, name)
        }
        assertTrue(File(work, "linux/andbible-snap-env").canExecute())
    }

    @Test fun prepareRefusesAVersionTheMetainfoDoesNotName() {
        val result = run(listOf("sh", File(snapDir, "prepare-snap.sh").path, tarball("6.0.1").path, File(tmp, "work").path))
        assertNotEquals(0, result.code)
        assertTrue("Version mismatch" in result.output, result.output)
        assertFalse(File(tmp, "work/snapcraft.yaml").exists())
    }

    @Test fun prepareRefusesATarballThatIsNotAnAppImage() {
        val bogus = File(tmp, "bogus").apply { mkdirs(); File(this, "x").writeText("x") }
        val out = File(tmp, "bogus.tar.gz")
        assertEquals(0, run(listOf("tar", "-czf", out.path, "-C", bogus.path, "x")).code)
        val result = run(listOf("sh", File(snapDir, "prepare-snap.sh").path, out.path, File(tmp, "work").path))
        assertNotEquals(0, result.code)
        assertTrue("not a jpackage app image" in result.output, result.output)
    }

    @Test fun snapDesktopEntryIsRewrittenForTheSnapApp() {
        // The shared .desktop file points at the .deb's /opt paths; the snap's metadata part rewrites both lines.
        assertTrue(yaml.contains("s|^Exec=.*|Exec=andbible %F|"))
        assertTrue(yaml.contains("s|^Icon=.*|Icon=org.andbible.AndBible|"))
        assertTrue(yaml.contains("andbible.png: usr/share/icons/hicolor/512x512/apps/org.andbible.AndBible.png"))
    }
}
