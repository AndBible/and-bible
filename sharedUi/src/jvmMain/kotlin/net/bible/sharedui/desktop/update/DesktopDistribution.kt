package net.bible.sharedui.desktop.update

import net.bible.sharedcore.platform.desktop.DesktopPaths
import net.bible.sharedcore.platform.desktop.secrets.FileSecretBackend
import net.bible.sharedcore.platform.desktop.secrets.JavaKeyringBackend
import net.bible.sharedcore.platform.desktop.secrets.KeyringBackend
import java.nio.file.Files
import java.nio.file.Path

/** How this desktop app was installed; decides whether it checks GitHub for updates and where secrets are kept. */
enum class DesktopDistribution { DEV, GITHUB_PACKAGE, APT, APPIMAGE, FLATPAK, MSIX, SNAP }

/** Where the `.deb` installs the app. */
private const val DEB_INSTALL_DIR = "/opt/andbible/"

/** The source file of our apt repository, at the path that the setup instructions on deb.andbible.org give. */
private const val APT_SOURCE = "/etc/apt/sources.list.d/andbible.sources"

/**
 * Snap first: inside the andbible snap ([DesktopPaths.isAndBibleSnap]) the jpackage image would otherwise read as a
 * [DesktopDistribution.GITHUB_PACKAGE]. Another snap's leaked variables do not count.
 *
 * A `.deb` install is an [DesktopDistribution.APT] install while [aptSourceExists] (enabled, for a stable build): apt
 * then updates it. If the user removes or disables the source, it is a [DesktopDistribution.GITHUB_PACKAGE] again, so
 * the app's own update check comes back.
 */
fun detectDistribution(
    env: Map<String, String>,
    resourcesDir: String?,
    installDir: String?,
    aptSourceExists: () -> Boolean = { false },
): DesktopDistribution = when {
    DesktopPaths.isAndBibleSnap(env::get) -> DesktopDistribution.SNAP
    "FLATPAK_ID" in env -> DesktopDistribution.FLATPAK
    "APPIMAGE" in env -> DesktopDistribution.APPIMAGE
    installDir?.contains("\\WindowsApps\\", ignoreCase = true) == true -> DesktopDistribution.MSIX
    resourcesDir != null && installDir?.startsWith(DEB_INSTALL_DIR) == true && aptSourceExists() -> DesktopDistribution.APT
    resourcesDir != null -> DesktopDistribution.GITHUB_PACKAGE
    else -> DesktopDistribution.DEV
}

/**
 * The distribution of the running process (environment and jpackage launcher properties). Our apt repository has stable
 * releases only, so a beta or test `.deb` stays a [DesktopDistribution.GITHUB_PACKAGE] even with the source: its own
 * update check is the only one that knows newer betas.
 */
fun currentDistribution(
    env: Map<String, String> = System.getenv(),
    property: (String) -> String? = System::getProperty,
    aptSource: Path = Path.of(APT_SOURCE),
): DesktopDistribution =
    detectDistribution(env, property("compose.application.resources.dir"), property("jpackage.app-path")) {
        DesktopChannel.fromReleaseKind(property("andbible.releaseKind")) == DesktopChannel.PRODUCTION && aptSourceEnabled(aptSource)
    }

private val DISABLED_SOURCE = Regex("""^Enabled:\s*(no|false|without|off|disable|0)\s*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

/**
 * Whether apt uses the [source] file. An Ubuntu release upgrade keeps third-party sources but adds `Enabled: no`; then
 * apt no longer updates the app. A file that exists but cannot be read counts as enabled, because apt reads it as root.
 */
internal fun aptSourceEnabled(source: Path): Boolean =
    Files.exists(source) && !DISABLED_SOURCE.containsMatchIn(runCatching { Files.readString(source) }.getOrDefault(""))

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

/** Only self-managed installs check GitHub; apt, Flatpak, MSIX and snap installs are updated from their own source. */
val DesktopDistribution.checksForUpdates: Boolean
    get() = this == DesktopDistribution.GITHUB_PACKAGE || this == DesktopDistribution.APPIMAGE

fun desktopBuildNumber(version: String): Int? =
    version.substringAfterLast('.', "").toIntOrNull()?.takeIf { it > 0 }
