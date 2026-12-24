package net.bible.sharedui.desktop.update

import net.bible.sharedcore.platform.desktop.DesktopPaths
import net.bible.sharedcore.platform.desktop.secrets.DesktopSecretStore
import net.bible.sharedcore.platform.desktop.secrets.FileSecretBackend
import net.bible.sharedcore.platform.desktop.secrets.KeyringBackend
import net.bible.sharedcore.platform.desktop.secrets.SessionMemoryBackend
import net.bible.sharedcore.platform.desktop.DesktopDeviceSettings
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopDistributionTest {
    @Test fun packageVersionRequiresValidBuildNumber() {
        assertEquals(1232, desktopBuildNumber("6.0.1232"))
        assertEquals(null, desktopBuildNumber("dev"))
        assertEquals(null, desktopBuildNumber("6.0.invalid"))
        assertEquals(null, desktopBuildNumber("6.0.0"))
    }

    @Test fun detectsEachDistribution() {
        assertEquals(DesktopDistribution.FLATPAK, detectDistribution(mapOf("FLATPAK_ID" to "x", "APPIMAGE" to "x"), "resources", null))
        assertEquals(DesktopDistribution.APPIMAGE, detectDistribution(mapOf("APPIMAGE" to "x"), "resources", null))
        assertEquals(DesktopDistribution.MSIX, detectDistribution(emptyMap(), "resources", "C:\\Program Files\\WindowsApps\\AndBible"))
        assertEquals(DesktopDistribution.GITHUB_PACKAGE, detectDistribution(emptyMap(), "resources", null))
        assertEquals(DesktopDistribution.DEV, detectDistribution(emptyMap(), null, null))
        assertTrue(DesktopDistribution.APPIMAGE.checksForUpdates)
        assertTrue(DesktopDistribution.GITHUB_PACKAGE.checksForUpdates)
        assertFalse(DesktopDistribution.FLATPAK.checksForUpdates)
        assertFalse(DesktopDistribution.MSIX.checksForUpdates)
        assertFalse(DesktopDistribution.DEV.checksForUpdates)
    }

    @Test fun snapIsDetectedBeforeEveryOtherSignal() {
        // snapd sets SNAP_NAME for every confined app; the jpackage image inside still has a resources dir.
        assertEquals(DesktopDistribution.SNAP, detectDistribution(mapOf("SNAP_NAME" to "andbible"), "resources", null))
        assertEquals(DesktopDistribution.SNAP,
            detectDistribution(mapOf("SNAP_NAME" to "andbible", "FLATPAK_ID" to "x", "APPIMAGE" to "x"), "resources", null))
        assertEquals(DesktopDistribution.SNAP, detectDistribution(mapOf("SNAP_NAME" to "andbible"), null, null))
    }

    @Test fun anotherSnapsLeakedVariablesAreNotASnapInstall() {
        // A .deb started from a classic-snap IDE's terminal inherits SNAP_NAME=code and SNAP: it keeps its keyring
        // and its update checks.
        val leaked = mapOf("SNAP_NAME" to "code", "SNAP" to "/snap/code/180", "SNAP_USER_COMMON" to "/home/ada/snap/code/common")
        assertEquals(DesktopDistribution.GITHUB_PACKAGE, detectDistribution(leaked, "resources", null))
        assertEquals(DesktopDistribution.APPIMAGE, detectDistribution(leaked + ("APPIMAGE" to "x"), "resources", null))
        assertEquals(DesktopDistribution.GITHUB_PACKAGE, detectDistribution(mapOf("SNAP" to "/snap/andbible/3"), "resources", null))
        assertEquals(DesktopDistribution.GITHUB_PACKAGE, detectDistribution(mapOf("SNAP_NAME" to ""), "resources", null))
    }

    @Test fun snapNeverChecksForUpdates() {
        // The Snap Store refreshes the snap; a GitHub download prompt would be wrong and could not install anyway.
        assertFalse(DesktopDistribution.SNAP.checksForUpdates)
    }

    @Test fun aptSourceMakesADebInstallAnAptInstall() {
        val deb = "/opt/andbible/bin/andbible"
        assertEquals(DesktopDistribution.APT, detectDistribution(emptyMap(), "resources", deb) { true })
        // Without the source (never added, or removed later) nothing updates the .deb: the app checks again.
        val manual = detectDistribution(emptyMap(), "resources", deb) { false }
        assertEquals(DesktopDistribution.GITHUB_PACKAGE, manual)
        assertTrue(manual.checksForUpdates)
        assertEquals(DesktopDistribution.GITHUB_PACKAGE, detectDistribution(emptyMap(), "resources", deb))
    }

    @Test fun aptSourceDoesNotAffectOtherInstallTypes() {
        val deb = "/opt/andbible/bin/andbible"
        fun detect(env: Map<String, String>, resources: String?, app: String?) = detectDistribution(env, resources, app) { true }
        assertEquals(DesktopDistribution.SNAP, detect(mapOf("SNAP_NAME" to "andbible"), "resources", deb))
        assertEquals(DesktopDistribution.FLATPAK, detect(mapOf("FLATPAK_ID" to "x"), "resources", deb))
        assertEquals(DesktopDistribution.APPIMAGE, detect(mapOf("APPIMAGE" to "x"), "resources", deb))
        assertEquals(DesktopDistribution.DEV, detect(emptyMap(), null, null))
        assertEquals(DesktopDistribution.GITHUB_PACKAGE, detect(emptyMap(), "resources", "/home/ada/andbible/bin/andbible"))
        assertEquals(DesktopDistribution.GITHUB_PACKAGE, detect(emptyMap(), "resources", "/opt/andbible-6/bin/andbible"))
        assertEquals(DesktopDistribution.GITHUB_PACKAGE, detect(emptyMap(), "resources", null))
    }

    @Test fun disabledOrMissingAptSourceDoesNotCount() {
        val directory = Files.createTempDirectory("apt-source")
        try {
            val source = directory.resolve("andbible.sources")
            assertFalse(aptSourceEnabled(source))
            val text = "Types: deb\nURIs: https://deb.andbible.org\nSuites: stable\n"
            for ((content, enabled) in mapOf(
                text to true,
                "${text}Enabled: yes\n" to true,
                "$text# Enabled: no\n" to true,
                "Enabled: no\n$text" to false, // what a Ubuntu release upgrade writes
                "${text}enabled:false" to false,
            )) {
                Files.writeString(source, content)
                assertEquals(enabled, aptSourceEnabled(source), content)
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun unreadableAptSourceCountsAsEnabled() {
        // apt reads the source as root, so it still updates the app. A directory cannot be read as text by any user.
        val directory = Files.createTempDirectory("andbible.sources")
        try {
            assertTrue(aptSourceEnabled(directory))
        } finally {
            directory.toFile().delete()
        }
    }

    @Test fun onlyStableDebBuildsLeaveUpdatesToApt() {
        // The apt repository has stable releases only: a beta or test build would never hear of the next beta.
        val source = Files.createTempFile("andbible", ".sources")
        try {
            fun detect(kind: String?) = currentDistribution(
                env = emptyMap(),
                property = mapOf(
                    "compose.application.resources.dir" to "resources",
                    "jpackage.app-path" to "/opt/andbible/bin/andbible",
                    "andbible.releaseKind" to kind,
                )::get,
                aptSource = source,
            )
            assertEquals(DesktopDistribution.APT, detect("production"))
            for (kind in listOf("beta", "test")) {
                assertEquals(DesktopDistribution.GITHUB_PACKAGE, detect(kind), kind)
                assertTrue(detect(kind).checksForUpdates, kind)
            }
            Files.delete(source)
            assertEquals(DesktopDistribution.GITHUB_PACKAGE, detect("production"))
        } finally {
            Files.deleteIfExists(source)
        }
    }

    @Test fun aptNeverChecksForUpdates() {
        assertFalse(DesktopDistribution.APT.checksForUpdates)
    }

    @Test fun snapKeepsSecretsInTheConfigFileAndOthersUseTheKeyring() {
        val root = Files.createTempDirectory("secret-backend")
        try {
            val env = mapOf("SNAP_NAME" to "andbible", "SNAP_USER_COMMON" to root.resolve("common").toString())
            val paths = DesktopPaths(env::get, "Linux", root)
            val keyring = SessionMemoryBackend()
            for (distribution in DesktopDistribution.entries) {
                val backend: KeyringBackend = desktopSecretBackend(distribution, paths) { keyring }()
                if (distribution == DesktopDistribution.SNAP) assertTrue(backend is FileSecretBackend, "$distribution")
                else assertTrue(backend === keyring, "$distribution")
            }
            // A sync password stored through the snap's store survives a new store (the next app start).
            val prefs = DesktopDeviceSettings(paths.config.resolve("device-settings.properties"))
            val snap = desktopSecretBackend(DesktopDistribution.SNAP, paths) { error("the keyring must not be opened in a snap") }
            DesktopSecretStore.create(prefs, snap).put("webdav_password", "pw")
            assertEquals("pw", DesktopSecretStore.create(prefs, snap).get("webdav_password"))
            assertEquals(root.resolve("common/config/andbible/secrets.properties"), paths.secretsFile)
            assertTrue(Files.isRegularFile(paths.secretsFile))
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
