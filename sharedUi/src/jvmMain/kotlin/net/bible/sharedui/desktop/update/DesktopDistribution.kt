package net.bible.sharedui.desktop.update

import net.bible.sharedcore.platform.desktop.DesktopPaths
import net.bible.sharedcore.platform.desktop.secrets.FileSecretBackend
import net.bible.sharedcore.platform.desktop.secrets.JavaKeyringBackend
import net.bible.sharedcore.platform.desktop.secrets.KeyringBackend

/** How this desktop app was installed; decides whether it checks GitHub for updates and where secrets are kept. */
enum class DesktopDistribution { DEV, GITHUB_PACKAGE, APPIMAGE, FLATPAK, MSIX, SNAP }

/**
 * Snap first: snapd sets `SNAP_NAME`/`SNAP` for the confined app, whose jpackage image would otherwise read as a
 * [DesktopDistribution.GITHUB_PACKAGE]. Blank values are ignored.
 */
fun detectDistribution(env: Map<String, String>, resourcesDir: String?, installDir: String?): DesktopDistribution = when {
    !env["SNAP_NAME"].isNullOrBlank() || !env["SNAP"].isNullOrBlank() -> DesktopDistribution.SNAP
    "FLATPAK_ID" in env -> DesktopDistribution.FLATPAK
    "APPIMAGE" in env -> DesktopDistribution.APPIMAGE
    installDir?.contains("\\WindowsApps\\", ignoreCase = true) == true -> DesktopDistribution.MSIX
    resourcesDir != null -> DesktopDistribution.GITHUB_PACKAGE
    else -> DesktopDistribution.DEV
}

/** The distribution of the running process (environment and jpackage launcher properties). */
fun currentDistribution(env: Map<String, String> = System.getenv()): DesktopDistribution =
    detectDistribution(env, System.getProperty("compose.application.resources.dir"), System.getProperty("jpackage.app-path"))

/**
 * The secret backend factory for [distribution]: in a snap the owner-only [FileSecretBackend] at
 * [DesktopPaths.secretsFile] (strict confinement auto-connects no keyring, and sync credentials must persist),
 * elsewhere [keyring], the OS keyring.
 */
fun desktopSecretBackend(
    distribution: DesktopDistribution,
    paths: DesktopPaths,
    keyring: () -> KeyringBackend = { JavaKeyringBackend() },
): () -> KeyringBackend =
    if (distribution == DesktopDistribution.SNAP) { { FileSecretBackend(paths.secretsFile) } } else keyring

/** Only self-managed installs check GitHub; Flatpak, MSIX and snap installs are updated by their store. */
val DesktopDistribution.checksForUpdates: Boolean
    get() = this == DesktopDistribution.GITHUB_PACKAGE || this == DesktopDistribution.APPIMAGE

fun desktopBuildNumber(version: String): Int? =
    version.substringAfterLast('.', "").toIntOrNull()?.takeIf { it > 0 }
