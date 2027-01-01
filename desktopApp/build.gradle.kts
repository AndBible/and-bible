import java.awt.image.BufferedImage
import java.awt.RenderingHints
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import javax.inject.Inject

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":desktopWebView2"))
    implementation(libs.jna) // NativeLibrary.addSearchPath for the WebView2 loader (WindowsEngineProvider)
    implementation(project(":sharedUi"))
    implementation(project(":sharedCore"))
    implementation(project(":sharedLogic"))
    implementation(libs.koin.core)
    runtimeOnly(libs.slf4j.simple) // without a provider kotlin-sword logs nothing (#4347)
    implementation(compose.desktop.currentOs)
    implementation(compose.material3) // the splash and startup-failed screens (DesktopAppRoot)
    // Dispatchers.Main on the AWT event thread: the hoisted host code (hostMain) uses Dispatchers.Main.
    implementation(libs.kotlinx.coroutines.swing)
    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinx.serialization.json)
    @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
    testImplementation(compose.uiTest)
}

// CEF natives for KCEF (:sharedUi's KcefWebEngine). KCEF 2025.03.23's JCEF Java API matches the JCEF natives of this
// JetBrains Runtime release (KCEF's release notes: "compatible with jbr-release-17.0.14b1367.22"). They are fetched
// once at build time into kcefNativesDir (KCEF's install dir); the app never downloads anything at run time.
// The dir is `build/kcef-natives/lib` (the package's JBR `lib`, as KCEF's installer lays it out); KcefWebEngine passes
// its jcef_helper, resources and locales paths to CEF explicitly.
val kcefJbrTag = "jbr-release-17.0.14b1367.22"

/**
 * The pinned SHA-512 digests of the natives archives of [kcefJbrTag], by `<os>-<arch>`. A `.checksum` served next to an
 * archive that disagrees with its pin fails the build.
 * - linux-x64: jbr_jcef-17.0.14-linux-x64-b1367.22.tar.gz, 193 MiB (SHA-256
 *   496e9a8b4bec55741b3f6cf1111ca3fab870aa6a176d62d870629e5c675a199e).
 * - windows-x64: jbr_jcef-17.0.14-windows-x64-b1367.22.tar.gz, 210 MiB; the pin equals both the JetBrains `.checksum`
 *   and a hash of our own download (W1, 2026-10-30).
 * Other OS/arch packages (linux-aarch64) are fetched unpinned, checked only against their `.checksum`.
 */
val kcefNativesDigests = mapOf(
    "linux-x64" to "1c875b43de4d20deb429a686331e4ea5c7c34c519569d1a3b785867d761ed002941203f79b19a338e4a49fab48a6cd4d35408a7356f55781e95c3d60c6c5a8d1",
    "windows-x64" to "1f737ebb5f389dc7cee875d5308b44cbd8e3cdaa239cb1a6f39761e3c449ea54c8117777ca37cd8b04fee488dc212a70575139308afd84e4d17bd6909a5b5bf7",
)
val kcefNativesDir = layout.buildDirectory.dir("kcef-natives/lib")

/** The build host as `<os>-<arch>` (`linux-x64`, `windows-x64`, ...): the packages are built on the OS they are for. */
val hostOs: String = System.getProperty("os.name").lowercase().let {
    when {
        it.contains("linux") -> "linux"
        it.contains("windows") -> "windows"
        it.contains("mac") -> "macos"
        else -> "unsupported"
    }
}
val hostArch: String = when (System.getProperty("os.arch")) {
    "amd64", "x86_64" -> "x64"
    "aarch64", "arm64" -> "aarch64"
    else -> "unsupported"
}
val hostTarget = "$hostOs-$hostArch"
val isWindowsHost = hostOs == "windows"
/** The targets the desktop distribution packages are built for (each on its own OS). */
val packageTargets = setOf("linux-x64", "windows-x64")

// sun.awt.X11 is only needed by the windowed-pane fallback (X11 focus helper); off-screen rendering does not use it.
// java.desktop has no sun.awt.X11 on Windows, where the JVM would warn about the unknown package on every start.
// Windows needs only AWT's mark that tells a finger from the mouse (AwtTouch, #4438).
val kcefJvmArgs = if (isWindowsHost) listOf("--add-exports", "java.desktop/sun.awt=ALL-UNNAMED") else listOf(
    "--add-opens", "java.desktop/sun.awt=ALL-UNNAMED", "--add-opens", "java.desktop/java.awt.peer=ALL-UNNAMED",
    "--add-opens", "java.desktop/sun.awt.X11=ALL-UNNAMED",
)

/**
 * Downloads the JBR JCEF package for this OS/arch (with its `.checksum`), verifies it, and lays it out as KCEF's install
 * dir (`install.lock` included), the layout KCEF's own installer produces: the package's `lib/` on Linux; on Windows its
 * `lib/` with the contents of `bin/` (libcef.dll, jcef.dll, jcef_helper.exe, ...) merged in. Linux x64/aarch64 and
 * Windows x64.
 */
abstract class PrepareKcefNatives : DefaultTask() {
    @get:Input abstract val packageUrl: Property<String>
    @get:Input @get:Optional abstract val expectedDigest: Property<String>
    @get:InputFile @get:Optional @get:PathSensitive(PathSensitivity.NONE) abstract val localArchive: RegularFileProperty
    @get:Internal abstract val installDir: DirectoryProperty
    @get:Internal abstract val downloadDir: DirectoryProperty
    /** True for the Windows layout (`bin/` merged into `lib/`, `libcef.dll`) and the Windows `tar.exe`. */
    @get:Input abstract val windowsLayout: Property<Boolean>
    @get:OutputFile abstract val installLock: RegularFileProperty
    @get:Inject abstract val exec: ExecOperations

    @TaskAction
    fun prepare() {
        val url = packageUrl.get()
        val downloads = downloadDir.get().asFile.apply { mkdirs() }
        val archive = localArchive.orNull?.asFile ?: File(downloads, url.substringAfterLast('/'))
        val checksumFile = File(downloads, archive.name + ".checksum")
        if (localArchive.isPresent) {
            val pin = expectedDigest.orNull ?: throw GradleException("A pinned digest is required for a local KCEF archive")
            if (!digestMatches(archive, pin)) throw GradleException("Checksum mismatch for local KCEF archive $archive")
        } else if (!runCatching { pinMatches(checksumFile) && checksumMatches(archive, checksumFile) }.getOrDefault(false)) {
            curl("$url.checksum", checksumFile)
            if (!pinMatches(checksumFile)) {
                throw GradleException(
                    "The .checksum served for $url (${digestIn(checksumFile)}) disagrees with the pinned digest " +
                        "${expectedDigest.get()}; refusing the natives",
                )
            }
            val part = File(downloads, archive.name + ".part")
            curl(url, part)
            if (!checksumMatches(part, checksumFile)) {
                part.delete()
                throw GradleException("Checksum mismatch for $url (expected ${checksumFile.readText().trim()})")
            }
            archive.delete()
            check(part.renameTo(archive)) { "Could not rename $part" }
        }

        val target = installDir.get().asFile
        // The whole build/kcef-natives tree is this task's: wipe it, so nothing of an earlier layout lingers.
        target.parentFile.deleteRecursively()
        val extract = File(target.parentFile, target.name + ".extract")
        extract.mkdirs()
        val windows = windowsLayout.get()
        // Windows: the system bsdtar, not a tar from a Unix tool set that may come first on the PATH (Git's GNU tar
        // reads `C:` as a remote host).
        val tar = if (windows) File(System.getenv("SystemRoot") ?: "C:\\Windows", "System32\\tar.exe").path else "tar"
        exec.exec { commandLine(tar, "-xzf", archive.absolutePath, "-C", extract.absolutePath) }
        val jbr = extract.listFiles()?.firstOrNull { File(it, "lib").isDirectory }
            ?: throw GradleException("No <jbr>/lib directory in ${archive.name}")
        Files.move(File(jbr, "lib").toPath(), target.toPath())
        if (windows) {
            val bin = File(jbr, "bin")
            if (!bin.isDirectory) throw GradleException("No <jbr>/bin directory in ${archive.name}")
            bin.listFiles().orEmpty().forEach { Files.move(it.toPath(), File(target, it.name).toPath()) }
        }
        extract.deleteRecursively()
        val cefLibrary = if (windows) "libcef.dll" else "libcef.so"
        check(File(target, cefLibrary).isFile) { "${archive.name} has no $cefLibrary" }
        installLock.get().asFile.writeText("$url\n")

        val bytes = target.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val summary = "CEF natives: ${archive.name} (archive ${archive.length() / 1_048_576} MiB) -> $target, ${bytes / 1_048_576} MiB unpacked"
        File(target.parentFile, "kcef-natives-size.txt").writeText(summary + "\n")
        logger.lifecycle(summary)
    }

    private fun curl(url: String, out: File) {
        exec.exec { commandLine("curl", "-fsSL", "--retry", "2", "-o", out.absolutePath, url) }
    }

    /** The hex digest in a `.checksum` file (a SHA-256 or SHA-512 digest followed by the file name). */
    private fun digestIn(checksumFile: File): String =
        Regex("\\b[0-9a-fA-F]{64,128}\\b").find(checksumFile.readText())?.value?.lowercase()
            ?: throw GradleException("No digest in $checksumFile")

    /** True when no digest is pinned, or [checksumFile] carries exactly the pinned one. */
    private fun pinMatches(checksumFile: File): Boolean =
        !expectedDigest.isPresent || digestIn(checksumFile) == expectedDigest.get().lowercase()

    /** Whether [file] hashes to the digest in [checksumFile] (algorithm chosen by the digest's length). */
    private fun checksumMatches(file: File, checksumFile: File): Boolean {
        if (!file.isFile || !checksumFile.isFile) return false
        return digestMatches(file, digestIn(checksumFile))
    }

    private fun digestMatches(file: File, expected: String): Boolean {
        if (!file.isFile) return false
        val algorithm = when (expected.length) {
            64 -> "SHA-256"
            128 -> "SHA-512"
            else -> throw GradleException("Unknown digest length ${expected.length}")
        }
        val digest = MessageDigest.getInstance(algorithm)
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == expected
    }
}

val prepareKcefNatives by tasks.registering(PrepareKcefNatives::class) {
    group = "build"
    description = "Fetches the CEF natives ($kcefJbrTag) into build/kcef-natives/lib, KCEF's install dir."
    val (jbrVersion, jbrBuild) = kcefJbrTag.removePrefix("jbr-release-").split("b", limit = 2)
    val supported = hostTarget in setOf("linux-x64", "linux-aarch64", "windows-x64")
    packageUrl.set(
        if (supported) {
            "https://cache-redirector.jetbrains.com/intellij-jbr/jbr_jcef-$jbrVersion-$hostTarget-b$jbrBuild.tar.gz"
        } else {
            "unsupported:$hostTarget"
        },
    )
    providers.gradleProperty("andbible.kcefArchive").orNull?.let { localArchive.set(rootProject.file(it)) }
    windowsLayout.set(isWindowsHost)
    installDir.set(kcefNativesDir)
    kcefNativesDigests[hostTarget]?.let { expectedDigest.set(it) }
    downloadDir.set(layout.buildDirectory.dir("kcef-download"))
    installLock.set(kcefNativesDir.map { it.file("install.lock") })
    doFirst {
        if (packageUrl.get().startsWith("unsupported:")) {
            throw GradleException("CEF natives are bundled for Linux x64/aarch64 and Windows x64 only (${packageUrl.get()})")
        }
    }
}

/**
 * The distribution version of the desktop packages: `<versionMajorMinor>.<versionCode>` from the root
 * `version.properties`, e.g. `6.0.1230`. A .deb needs a numeric dotted version, so `versionNameSuffix` is not part of it.
 */
fun desktopPackageVersion(props: Properties): String {
    val majorMinor = props.getProperty("versionMajorMinor")?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw GradleException("version.properties has no versionMajorMinor")
    val code = props.getProperty("versionCode")?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw GradleException("version.properties has no versionCode")
    if (code.toIntOrNull() == null) throw GradleException("versionCode is not an integer: $code")
    return "$majorMinor.$code"
}

val rootVersionProperties = Properties().apply {
    rootProject.layout.projectDirectory.file("version.properties").asFile.inputStream().use { load(it) }
}
val desktopVersion = desktopPackageVersion(rootVersionProperties)
/**
 * MSIX manifest Publisher: the Partner Center publisher (`CN=<GUID>`) for the Store package. The default is
 * AndBible's Store publisher; `-PwindowsPublisher=...` overrides it (e.g. for VM test signing). The Store signs the
 * package itself.
 */
val windowsPublisher = providers.gradleProperty("windowsPublisher").orElse("CN=0BD0F79B-515F-4A81-8416-B8A107ED0154").get().also {
    require(it.startsWith("CN=") && it.isNotBlank() && it == it.trim()) { "windowsPublisher must be a distinguished name starting with CN=" }
}
val windowsIdentity = mapOf("NAME" to "SykerSoftware.AndBibleBibleStudy", "PUBLISHER" to windowsPublisher)
// MSIX only adds Open with candidates. jpackage MSI associations overwrite extension defaults, so keep them separate.
val windowsMsiAssociations = emptyMap<String, String>()
val windowsAssociations = mapOf(
    "zip" to "application/zip", "epub" to "application/epub+zip", "ttf" to "font/ttf",
    "csv" to "text/csv", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png",
    "webp" to "image/webp", "sqlite3" to "application/vnd.sqlite3",
)
val windowsTestSigning = providers.gradleProperty("windowsTestSigning").orElse("false").get().also {
    require(it == "true" || it == "false") { "windowsTestSigning must be true or false" }
}.toBoolean()
val windowsTimestampUrl = providers.gradleProperty("windowsTimestampUrl").orElse("http://timestamp.digicert.com").get().also {
    require(it.startsWith("https://") || it.startsWith("http://")) { "windowsTimestampUrl must be HTTP(S)" }
}
val windowsTimestampArgs = if (windowsTestSigning) emptyList() else listOf("/tr", windowsTimestampUrl, "/td", "SHA256")
val windowsUpgradeUuid = "8D66BF6B-67E6-4EFD-88AA-6C2C20D794A8"
val windowsPackageVersion = providers.gradleProperty("windowsPackageVersion").orElse(desktopVersion).get()
val windowsVersionParts = windowsPackageVersion.split('.')
require(windowsVersionParts.size == 3 && windowsVersionParts.all { it.matches(Regex("0|[1-9][0-9]*")) && (it.toIntOrNull() ?: -1) in 0..65535 }) {
    "windowsPackageVersion must have three numeric components in 0..65535"
}
require(windowsVersionParts[0].toInt() in 1..255 && windowsVersionParts[1].toInt() <= 255) { "MSI major/minor exceed 255" }
// Compose passes the project version to jpackage as `--app-version` (packageVersion/debPackageVersion do not reach it
// for Linux); unset it would be 1.0.0.
version = desktopVersion


compose.desktop {
    application {
        mainClass = "net.bible.desktop.MainKt"
        // The desktop runtime uses JNI and reflection (CEF, Room and Koin); keep the same unshrunk jars as the .deb.
        buildTypes.release.proguard.isEnabled.set(false)
        nativeDistributions {
            appResourcesRootDir.set(layout.buildDirectory.dir("desktop-resources"))
            targetFormats(if (isWindowsHost) TargetFormat.Msi else TargetFormat.Deb)
            // The launcher's name: /opt/andbible/bin/andbible on Linux, AndBible.exe on Windows.
            packageName = if (isWindowsHost) "AndBible" else "andbible"
            packageVersion = if (isWindowsHost) windowsPackageVersion else desktopVersion
            description = "Offline Bible study app"
            vendor = "AndBible"
            licenseFile.set(rootProject.layout.projectDirectory.file("LICENSE.txt"))
            // jlink module set: the suggestRuntimeModules result plus what TLS (jdk.crypto.ec) and HTTP clients
            // (java.net.http) need at run time, and jdk.localedata the non-English locales, which static analysis cannot see.
            modules("java.instrument", "java.management", "jdk.unsupported", "jdk.crypto.ec", "java.net.http", "jdk.localedata", "jdk.security.auth")
            // Windows screen readers enable Java Access Bridge via %USERPROFILE%\.accessibility.properties; without
            // jdk.accessibility in the jlink runtime, AWT fails at startup ("Failed to launch JVM").
            if (isWindowsHost) modules("jdk.accessibility")
            if (isWindowsHost) windowsMsiAssociations.forEach { (ext, mime) ->
                fileAssociation(mimeType = mime, extension = ext, description = "AndBible $ext file")
            }
            windows {
                iconFile.set(project.file("packaging/windows/andbible.ico"))
                upgradeUuid = windowsUpgradeUuid
                msiPackageVersion = windowsPackageVersion
                menu = true
                shortcut = true
                perUserInstall = true
            }
            linux {
                iconFile.set(project.file("packaging/linux/andbible.png"))
                // jpackage combines the vendor with this email to form the Maintainer field.
                debMaintainer = "help.andbible@gmail.com"
                menuGroup = "Education"
                appCategory = "Education"
            }
        }
        // The JCEF natives are JBR 17 builds: run on the JDK 17 toolchain, never on whatever JDK runs Gradle.
        javaHome = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(17)) }
            .get().metadata.installationPath.asFile.absolutePath
        jvmArgs += kcefJvmArgs
        // The version the app reports (DesktopAppEnvironment.versionName): `run` and the packaged launcher (.cfg) alike.
        jvmArgs += "-Dandbible.version=$desktopVersion"
        jvmArgs += "-Dandbible.versionCode=${rootVersionProperties.getProperty("versionCode").trim()}"
        jvmArgs += "-Dandbible.releaseKind=${providers.gradleProperty("desktopReleaseKind").orElse("dev").get()}"
    }
}
tasks.matching { it.name == "run" }.configureEach { if (!isWindowsHost) dependsOn(prepareKcefNatives) }
// `run` points the app at the natives in this build dir by absolute path. This must stay out of
// compose.desktop.application.jvmArgs: those land in the packaged app's .cfg and would beat the resources dir that
// the installed app resolves its natives from (CefNativesLocation). verifyPackagedConfig enforces that.
tasks.matching { it.name == "run" }.withType<JavaExec>().configureEach {
    if (!isWindowsHost) {
        jvmArgs("-Dkcef.installDir=${kcefNativesDir.get().asFile.absolutePath}")
        // Optional extra Chromium switches for Linux `run`.
        providers.gradleProperty("kcef.args").orNull?.let { jvmArgs("-Dkcef.args=$it") }
    }
}

// The CEF natives as app resources of this host's distribution (appResourcesRootDir/<os-arch>/kcef-natives), found
// at run time through compose.application.resources.dir.
val stageKcefNatives by tasks.registering(Sync::class) {
    dependsOn(prepareKcefNatives)
    from(kcefNativesDir)
    into(layout.buildDirectory.dir("desktop-resources/$hostTarget/kcef-natives"))
}
// Distribution packages: Linux x64 (on Linux) and Windows x64 (on Windows), each with its own JBR natives build.
val packagingTaskNames = setOf("prepareAppResources", "createDistributable", "createReleaseDistributable", "packageDeb", "packageReleaseDeb")
stageKcefNatives.configure {
    doFirst {
        if (hostTarget !in packageTargets) {
            throw GradleException("The desktop packages are built for ${packageTargets.joinToString()} only (this host is $hostTarget)")
        }
    }
}
val stageWindowsToastIcon by tasks.registering(Copy::class) {
    from(layout.projectDirectory.file("packaging/windows/andbible.ico"))
    into(layout.buildDirectory.dir("desktop-resources/windows-x64"))
}
tasks.matching { it.name in packagingTaskNames }.configureEach {
    if (isWindowsHost) dependsOn(stageWindowsToastIcon)
}

// Sync alone would leave the old Windows payload behind in an incremental dual-engine build.
val removeWindowsKcefNatives by tasks.registering(Delete::class) {
    delete(layout.buildDirectory.dir("desktop-resources/windows-x64/kcef-natives"))
}
tasks.matching { it.name in packagingTaskNames }.configureEach {
    if (isWindowsHost) dependsOn(removeWindowsKcefNatives) else dependsOn(stageKcefNatives)
}

// ---- WebView2 loader (Windows engine, #3933) --------------------------------------------------------------------
// WebView2Loader.dll (x64) and its licence come from the Microsoft.Web.WebView2 NuGet SDK, pinned by SHA-256 of the
// archive and of the extracted DLL. Only those two ZIP members are read; the app never downloads anything at run time.
val webView2Version = "1.0.4191.47"
val webView2ArchiveUrl = "https://api.nuget.org/v3-flatcontainer/microsoft.web.webview2/$webView2Version/microsoft.web.webview2.$webView2Version.nupkg"
val webView2ArchiveSha256 = "f492bbf547d0da329553b6727435b677579b1e9f91cc9e4a1ad029366d5f23d0"
val webView2LoaderSha256 = "c66e4a92fdc7a216118e43b7a5024ea2200e8c43f9310bf20d96a0084f82c5bc"
val webView2LoaderSize = 163680L
val webView2LoaderMember = "build/native/x64/WebView2Loader.dll"
val webView2LicenseMember = "LICENSE.txt"

/** The one implementation of the WebView2 pin checks, used by [PrepareWebView2Loader] and by verifyWebView2Pins. */
object WebView2Pins {
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Throws a [GradleException] unless [file] hashes to [expected] (SHA-256 hex). */
    fun requireSha256(file: File, expected: String, what: String) {
        val actual = sha256Hex(file)
        if (actual != expected.lowercase()) throw GradleException("SHA-256 mismatch for $what ($file): expected $expected, got $actual")
    }

    /** Copies exactly the ZIP members named in [members] (entry name to destination), never anything else; a missing member throws. */
    fun extractZipMembers(archive: File, members: Map<String, File>) {
        ZipFile(archive).use { zip ->
            for ((name, destination) in members) {
                val entry = zip.getEntry(name) ?: throw GradleException("${archive.name} has no member $name")
                destination.parentFile.mkdirs()
                zip.getInputStream(entry).use { input -> destination.outputStream().use { input.copyTo(it) } }
            }
        }
    }

    /**
     * Extracts the loader DLL and licence from an already digest-verified [archive] into [out], then checks the DLL's
     * size and SHA-256. On any failure [out] is deleted and a [GradleException] thrown.
     */
    fun extractLoader(archive: File, out: File, loaderMember: String, licenseMember: String, loaderSize: Long, loaderSha256: String) {
        out.deleteRecursively()
        out.mkdirs()
        try {
            val dll = File(out, "WebView2Loader.dll")
            extractZipMembers(archive, mapOf(loaderMember to dll, licenseMember to File(out, "LICENSE.txt")))
            if (dll.length() != loaderSize) throw GradleException("WebView2Loader.dll is ${dll.length()} bytes, expected $loaderSize")
            requireSha256(dll, loaderSha256, "WebView2Loader.dll")
        } catch (e: Throwable) {
            out.deleteRecursively()
            throw e
        }
    }
}

abstract class PrepareWebView2Loader : DefaultTask() {
    @get:Input abstract val archiveUrl: Property<String>
    @get:Input abstract val archiveSha256: Property<String>
    @get:Input abstract val loaderSha256: Property<String>
    @get:Input abstract val loaderSize: Property<Long>
    @get:Input abstract val loaderMember: Property<String>
    @get:Input abstract val licenseMember: Property<String>
    @get:InputFile @get:Optional @get:PathSensitive(PathSensitivity.NONE) abstract val localArchive: RegularFileProperty
    @get:Internal abstract val downloadDir: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val exec: ExecOperations

    @TaskAction
    fun prepare() {
        val archive = if (localArchive.isPresent) {
            localArchive.get().asFile.also { WebView2Pins.requireSha256(it, archiveSha256.get(), "local WebView2 archive") }
        } else {
            val downloads = downloadDir.get().asFile.apply { mkdirs() }
            val file = File(downloads, archiveUrl.get().substringAfterLast('/'))
            val cachedOk = file.isFile && WebView2Pins.sha256Hex(file) == archiveSha256.get().lowercase()
            if (!cachedOk) {
                file.delete()
                val part = File(downloads, file.name + ".part")
                exec.exec { commandLine("curl", "-fsSL", "--ssl-no-revoke", "--retry", "2", "-o", part.absolutePath, archiveUrl.get()) }
                try {
                    WebView2Pins.requireSha256(part, archiveSha256.get(), archiveUrl.get())
                } catch (e: GradleException) {
                    part.delete()
                    throw e
                }
                check(part.renameTo(file)) { "Could not rename $part" }
            }
            file
        }
        val out = outputDir.get().asFile
        WebView2Pins.extractLoader(archive, out, loaderMember.get(), licenseMember.get(), loaderSize.get(), loaderSha256.get())
        val dll = File(out, "WebView2Loader.dll")
        logger.lifecycle("WebView2 loader ${archiveUrl.get().substringAfterLast('/')}: ${dll.length()} bytes -> $out")
    }
}

val webView2LoaderDir = layout.buildDirectory.dir("webview2-loader")
val prepareWebView2Loader by tasks.registering(PrepareWebView2Loader::class) {
    group = "build"
    description = "Fetches the pinned Microsoft.Web.WebView2 SDK $webView2Version and extracts WebView2Loader.dll and LICENSE.txt into build/webview2-loader."
    archiveUrl.set(webView2ArchiveUrl)
    archiveSha256.set(webView2ArchiveSha256)
    loaderSha256.set(webView2LoaderSha256)
    loaderSize.set(webView2LoaderSize)
    loaderMember.set(webView2LoaderMember)
    licenseMember.set(webView2LicenseMember)
    // The override is verified against the same archive digest.
    providers.gradleProperty("andbible.webview2Archive").orNull?.let { localArchive.set(rootProject.file(it)) }
    downloadDir.set(layout.buildDirectory.dir("webview2-download"))
    outputDir.set(webView2LoaderDir)
}
// The loader as an app resource of the Windows distribution (found through compose.application.resources.dir).
val stageWebView2Loader by tasks.registering(Sync::class) {
    dependsOn(prepareWebView2Loader)
    from(webView2LoaderDir) { include("WebView2Loader.dll", "LICENSE.txt") }
    into(layout.buildDirectory.dir("desktop-resources/$hostTarget/webview2"))
}
// Only a Windows host packages (and downloads) it, so Linux builds never fetch it.
if (hostTarget == "windows-x64") {
    tasks.matching { it.name in packagingTaskNames }.configureEach { dependsOn(stageWebView2Loader) }
    tasks.matching { it.name == "run" }.configureEach { dependsOn(prepareWebView2Loader) }
    tasks.matching { it.name == "run" }.withType<JavaExec>().configureEach {
        jvmArgs("-Dwebview2.loaderDir=${webView2LoaderDir.get().asFile.absolutePath}")
    }
}

tasks.register("verifyWebView2Pins") {
    group = "verification"
    description = "Exercises the real WebView2Pins code (as used by prepareWebView2Loader) on a synthetic archive and test pins."
    doLast {
        val dir = Files.createTempDirectory("webview2-pins").toFile()
        try {
            val member = "build/native/x64/WebView2Loader.dll"
            val zipFile = File(dir, "x.nupkg")
            ZipOutputStream(zipFile.outputStream()).use { z ->
                for ((name, text) in listOf(member to "dll", "LICENSE.txt" to "lic", "other/huge.bin" to "no")) {
                    z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry()
                }
            }
            val dllFile = File(dir, "dll.bin").apply { writeText("dll") }
            val goodSha = WebView2Pins.sha256Hex(dllFile)
            fun extract(out: File, sha: String, size: Long = 3L, loaderMember: String = member) =
                WebView2Pins.extractLoader(zipFile, out, loaderMember, "LICENSE.txt", size, sha)
            fun fails(what: String, block: () -> Unit) {
                check(runCatching(block).exceptionOrNull() is GradleException) { "$what must throw a GradleException" }
            }

            val out = File(dir, "out")
            extract(out, goodSha)
            check(File(out, "WebView2Loader.dll").readText() == "dll" && File(out, "LICENSE.txt").readText() == "lic")
            check(out.list()!!.toSet() == setOf("WebView2Loader.dll", "LICENSE.txt")) { "only the two members may be extracted" }

            val bad = File(dir, "bad")
            fails("a wrong digest") { extract(bad, "0".repeat(64)) }
            check(!bad.exists()) { "a failed extraction must leave no output" }
            fails("a wrong size") { extract(bad, goodSha, size = 4L) }
            fails("a missing member") { extract(bad, goodSha, loaderMember = "missing.dll") }
            check(!bad.exists())
            WebView2Pins.requireSha256(dllFile, goodSha, "right digest")
            fails("a wrong archive digest") { WebView2Pins.requireSha256(dllFile, "0".repeat(64), "archive") }
        } finally {
            dir.deleteRecursively()
        }
    }
}
tasks.named("check") { dependsOn("verifyWebView2Pins") }

// Windows packaging checks the compiled MSI with PowerShell; container/Unix gates check the WiX source.
if (!isWindowsHost) {
    val verifyMsiPolicy by tasks.registering(Exec::class) {
        group = "verification"
        description = "Checks candidate-only Windows MSI associations without Windows tooling."
        commandLine("python3", "-I", layout.projectDirectory.file("packaging/windows/test_msi_policy.py").asFile.absolutePath)
    }
    tasks.named("test") { dependsOn(verifyMsiPolicy) }
    tasks.named("check") { dependsOn(verifyMsiPolicy) }
}

// Headless desktop Compose (no X server in the container / CI).
tasks.withType<Test>().configureEach {
    systemProperty("java.awt.headless", "true")
}

// Bundles the Vite-built app/bibleview-js (plus the PoC fixture) as classpath resources under bibleview-js/.
val bibleViewGenerated = layout.buildDirectory.dir("generated/bibleview")
val prepareBibleViewBundle by tasks.registering(Exec::class) {
    val script = layout.projectDirectory.file("scripts/copy-bibleview.sh")
    val jsDir = rootProject.layout.projectDirectory.dir("app/bibleview-js")
    inputs.file(script)
    inputs.dir(jsDir.dir("src"))
    inputs.file(jsDir.file("package-lock.json"))
    inputs.file(jsDir.file("package.json"))
    for (name in listOf("public")) {
        if (jsDir.dir(name).asFile.isDirectory) inputs.dir(jsDir.dir(name))
    }
    jsDir.asFile.listFiles { f -> f.isFile && (f.name == "index.html" || f.name.startsWith("vite.config.") || (f.name.startsWith("tsconfig") && f.name.endsWith(".json"))) }
        ?.forEach { inputs.file(it) }
    inputs.file(jsDir.file("ios/poc-document.json"))
    outputs.dir(bibleViewGenerated)
    val dest = bibleViewGenerated.map { it.dir("bibleview-js").asFile.absolutePath }
    commandLine("sh", script.asFile.absolutePath, dest.get())
}
sourceSets.main {
    resources.srcDir(prepareBibleViewBundle.map { bibleViewGenerated.get().asFile })
}
tasks.named("processResources") { dependsOn(prepareBibleViewBundle) }

// Raw resources the real app reads from the classpath (iOS copies the same files into its bundle, iosApp/project.yml):
// the repository site map, the licence page of the help dialog and the two LLM system prompts. Copied at build time from
// app/src/main/res/raw, so they are not duplicated in git; the packaged app gets them inside the app jar.
val desktopRawResources = layout.buildDirectory.dir("generated/desktop-raw")
val desktopRawResourceNames = listOf("repositories.txt", "license.html", "llm_agent_system_prompt.md", "llm_text_transformation_system_prompt.md")
val prepareDesktopRawResources by tasks.registering(Sync::class) {
    from(rootProject.layout.projectDirectory.dir("app/src/main/res/raw")) { include(desktopRawResourceNames) }
    into(desktopRawResources)
    doLast {
        val missing = desktopRawResourceNames
            .filterNot { File(desktopRawResources.get().asFile, it).isFile }
        if (missing.isNotEmpty()) throw GradleException("Missing raw resources in app/src/main/res/raw: $missing")
    }
}
sourceSets.main {
    resources.srcDir(prepareDesktopRawResources)
}

// Reading plans and a deterministic index, available from directories and packaged jars.
val desktopReadingPlans = layout.buildDirectory.dir("generated/desktop-readingplans")
val prepareDesktopReadingPlans by tasks.registering(Sync::class) {
    from(rootProject.layout.projectDirectory.dir("app/src/main/assets/readingplan")) { include("*.properties"); into("readingplan") }
    into(desktopReadingPlans)
    doLast {
        val dir = desktopReadingPlans.get().dir("readingplan").asFile
        dir.mkdirs()
        File(dir, "index.txt").writeText(dir.listFiles().orEmpty().filter { it.name.endsWith(".properties") }
            .map { it.name.removeSuffix(".properties") }.sorted().joinToString("\n", postfix = "\n"))
    }
}
sourceSets.main { resources.srcDir(prepareDesktopReadingPlans) }

tasks.named("check") { dependsOn("verifyDesktopVersion") }
tasks.register("verifyDesktopVersion") {
    group = "verification"
    description = "Checks desktopPackageVersion on in-memory property sets."
    doLast {
        fun props(vararg pairs: Pair<String, String>) = Properties().apply { pairs.forEach { (k, v) -> setProperty(k, v) } }
        check(desktopPackageVersion(props("versionMajorMinor" to "6.0", "versionCode" to "1230")) == "6.0.1230")
        for ((label, bad) in listOf(
            "missing versionCode" to props("versionMajorMinor" to "6.0"),
            "missing versionMajorMinor" to props("versionCode" to "1230"),
            "non-integer versionCode" to props("versionMajorMinor" to "6.0", "versionCode" to "abc"),
        )) {
            val threw = runCatching { desktopPackageVersion(bad) }.isFailure
            check(threw) { "desktopPackageVersion should throw for $label" }
        }
    }
}

/**
 * Fails unless the finished package ([listing]: its `tar -tv` / `dpkg-deb -c` lines) has the Linux class path jar,
 * readable by every user. Catches a dropped [packLinuxClasspath] call (GitHub #4348).
 */
fun checkPackedClasspathJar(listing: List<String>, what: String) {
    val line = listing.singleOrNull { it.endsWith("/lib/app/andbible-classpath.jar") }
    check(line != null && line.startsWith("-rw-r--r--")) { "andbible-classpath.jar is missing or not -rw-r--r-- in $what: $line" }
}

// A relocatable tar.gz of the createDistributable app image. eachFile below keeps the executable bits, so jcef_helper
// stays executable.
val desktopTarball by tasks.registering(Tar::class) {
    group = "distribution"
    description = "Packs the app image into build/compose/binaries/main/andbible-<version>-linux-x64.tar.gz."
    val image = tasks.named("createDistributable")
    dependsOn(image)
    doFirst { if (hostTarget != "linux-x64") throw GradleException("desktopTarball is Linux x64 only (this host is $hostTarget)") }
    from(layout.buildDirectory.dir("compose/binaries/main/app"))
    compression = Compression.GZIP
    // Gradle's copy spec writes 0644 for every file unless told otherwise: carry the executable bit over explicitly.
    eachFile { if (file.canExecute()) permissions { unix("rwxr-xr-x") } }
    doLast {
        val listing = ProcessBuilder("tar", "-tvzf", archiveFile.get().asFile.absolutePath).redirectErrorStream(true).start()
            .inputStream.bufferedReader().readLines()
        val helperLine = listing.singleOrNull { it.endsWith("/kcef-natives/jcef_helper") }
        check(helperLine != null && helperLine.startsWith("-rwx")) { "jcef_helper is not executable in the tarball: $helperLine" }
        checkPackedClasspathJar(listing, "the tarball")
    }
    archiveFileName.set("andbible-$desktopVersion-linux-x64.tar.gz")
    destinationDirectory.set(layout.buildDirectory.dir("compose/binaries/main"))
}

/**
 * jpackage copies app resources without their file modes, so the natives that must be executable (`jcef_helper`,
 * `cef_server`, ...) arrive as 0644. Gives every file under [target] the executable bits it has in [source] (the staged
 * natives). Done at package time so the app never has to chmod anything at run time.
 */
fun restoreNativeModes(source: File, target: File) {
    source.walkTopDown().filter { it.isFile && it.canExecute() }.forEach { src ->
        val dst = File(target, src.relativeTo(source).path)
        if (dst.isFile) dst.setExecutable(true, false)
    }
}

// GitHub #4348: the Linux launcher crashes on small pipes when the .cfg is big, so the class path goes into one jar's
// manifest. Why, and when this can go: LinuxClasspathJar.java. The tarball, AppImage, snap and Flatpak are made from
// the app image; packageDeb runs its own jpackage and needs the same step.
val linuxClasspathJarSource = layout.projectDirectory.file("packaging/linux/java/net/bible/packaging/LinuxClasspathJar.java")
sourceSets.test { java.srcDir("packaging/linux/java") }
fun packLinuxClasspath(appDir: File) {
    val java = File(System.getProperty("java.home"), "bin/java")
    val process = ProcessBuilder(java.absolutePath, linuxClasspathJarSource.asFile.absolutePath, "pack", appDir.absolutePath)
        .redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().use { it.readText() }
    if (process.waitFor() != 0) throw GradleException("Packing the Linux class path of $appDir failed:\n$output")
}

// The jpackage app image layout differs per OS: <name>/lib/app on Linux, <name>/app on Windows.
val appImageAppDir = if (isWindowsHost) "compose/binaries/main/app/AndBible/app" else "compose/binaries/main/app/andbible/lib/app"
tasks.matching { it.name == "createDistributable" || it.name == "createReleaseDistributable" }.configureEach {
    if (!isWindowsHost) inputs.file(linuxClasspathJarSource)
    doLast {
        val release = name == "createReleaseDistributable"
        val appDir = if (release) appImageAppDir.replace("binaries/main/", "binaries/main-release/") else appImageAppDir
        val natives = layout.buildDirectory.dir("$appDir/resources/kcef-natives").get().asFile
        val config = layout.buildDirectory.file("$appDir/${if (isWindowsHost) "AndBible" else "andbible"}.cfg").get().asFile
        if (isWindowsHost) {
            check(!natives.exists()) { "Windows must not include the retired KCEF payload ($natives)" }
        } else {
            restoreNativeModes(kcefNativesDir.get().asFile, natives)
            val helper = File(natives, "jcef_helper")
            check(helper.isFile && helper.canExecute()) { "jcef_helper is missing or not executable in the app image ($helper)" }
            packLinuxClasspath(config.parentFile)
        }
        val cfg = config
        check(cfg.isFile) { "No app image .cfg at $cfg" }
        // A build-machine path here would beat the resources dir on the user's machine (CefNativesLocation).
        check("kcef.installDir" !in cfg.readText()) { "$cfg must not contain kcef.installDir" }
        if (isWindowsHost) {
            val loader = layout.buildDirectory.dir("$appDir/resources/webview2").get().asFile
            check(File(loader, "WebView2Loader.dll").isFile) { "WebView2Loader.dll is missing from the app image ($loader)" }
            check("webview2.loaderDir" !in cfg.readText()) { "$cfg must not contain webview2.loaderDir" }
        }
    }
}

val linuxMetadata = layout.projectDirectory.file("packaging/linux/org.andbible.AndBible.metainfo.xml")
val linuxDesktop = layout.projectDirectory.file("packaging/linux/org.andbible.AndBible.desktop")
val appImageToolUrl = "https://github.com/AppImage/appimagetool/releases/download/1.9.1/appimagetool-x86_64.AppImage"
// Verified against the downloaded 1.9.1 release asset and its GitHub release digest.
val appImageToolSha256 = "ed4ce84f0d9caff66f50bcca6ff6f35aae54ce8135408b3fa33abfc3cb384eb0"
val appImageTool = layout.buildDirectory.file("appimage-tools/appimagetool-1.9.1-x86_64.AppImage")
fun runLinuxPackagingTool(command: List<String>, environment: Map<String, String> = emptyMap()) {
    val builder = ProcessBuilder(command).redirectErrorStream(true)
    builder.environment().putAll(environment)
    val process = builder.start()
    val output = process.inputStream.bufferedReader().use { it.readText() }
    check(process.waitFor() == 0) { "${command.first()} failed:\n$output" }
    if (output.isNotBlank()) logger.lifecycle(output.trimEnd())
}
val appImageRuntimeUrl = "https://github.com/AppImage/type2-runtime/releases/download/20251108/runtime-x86_64"
// Verified against the downloaded 20251108 release asset and its GitHub release digest.
val appImageRuntimeSha256 = "2fca8b443c92510f1483a883f60061ad09b46b978b2631c807cd873a47ec260d"
val appImageRuntime = layout.buildDirectory.file("appimage-tools/runtime-20251108-x86_64")
fun downloadPinned(url: String, expected: String, output: File) {
    output.parentFile.mkdirs()
    val partial = File(output.parentFile, output.name + ".part")
    try {
        runLinuxPackagingTool(listOf("curl", "-fsSL", "--retry", "2", "-o", partial.absolutePath, url))
        val digest = MessageDigest.getInstance("SHA-256")
        partial.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        check(digest.digest().joinToString("") { "%02x".format(it) } == expected) { "SHA-256 mismatch for $url" }
        Files.move(partial.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING)
        check(output.setExecutable(true, false)) { "Cannot make $output executable" }
    } finally {
        partial.delete()
    }
}
val downloadAppImageTool by tasks.registering {
    inputs.property("url", appImageToolUrl)
    inputs.property("sha256", appImageToolSha256)
    outputs.file(appImageTool)
    doLast { downloadPinned(appImageToolUrl, appImageToolSha256, appImageTool.get().asFile) }
}
val downloadAppImageRuntime by tasks.registering {
    inputs.property("url", appImageRuntimeUrl)
    inputs.property("sha256", appImageRuntimeSha256)
    outputs.file(appImageRuntime)
    doLast { downloadPinned(appImageRuntimeUrl, appImageRuntimeSha256, appImageRuntime.get().asFile) }
}

tasks.register("validateLinuxMetadata") {
    group = "verification"
    inputs.files(linuxMetadata, linuxDesktop)
    doLast {
        runLinuxPackagingTool(listOf("appstreamcli", "validate", "--no-net", linuxMetadata.asFile.absolutePath))
        runLinuxPackagingTool(listOf("desktop-file-validate", linuxDesktop.asFile.absolutePath))
    }
}

tasks.register("packageAppImage") {
    group = "distribution"
    dependsOn("createReleaseDistributable", downloadAppImageTool, downloadAppImageRuntime, "validateLinuxMetadata")
    inputs.files(appImageRuntime, appImageTool)
    val releaseImage = layout.buildDirectory.dir("compose/binaries/main-release/app/andbible")
    inputs.dir(releaseImage).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(linuxMetadata, linuxDesktop, layout.projectDirectory.file("packaging/linux/AppRun"),
        layout.projectDirectory.file("packaging/linux/andbible.png"))
    inputs.property("version", desktopVersion)
    val output = layout.buildDirectory.file("appimage/andbible-desktop-$desktopVersion-x86_64.AppImage")
    outputs.file(output)
    doLast {
        check(hostTarget == "linux-x64") { "AppImage requires Linux x64 (this host is $hostTarget)" }
        val stage = layout.buildDirectory.dir("appimage/AppDir").get().asFile
        val image = releaseImage.get().asFile
        check(File(image, "bin/andbible").isFile) { "Release distributable missing at $image" }
        // Earlier runs may have copied read-only runtime files; make the owned staging tree removable.
        if (stage.exists()) {
            stage.walkTopDown().forEach { check(it.setWritable(true, true)) { "Cannot make $it writable" } }
            check(stage.deleteRecursively()) { "Cannot remove previous AppDir $stage" }
        }
        sync {
            from(image) { into("usr/lib/andbible") }
            from(linuxMetadata) { into("usr/share/metainfo") }
            from(layout.projectDirectory.file("packaging/linux/andbible.png")) { rename { "org.andbible.AndBible.png" } }
            from(layout.projectDirectory.file("packaging/linux/AppRun"))
            into(stage)
            eachFile { if (file.canExecute()) permissions { unix("rwxr-xr-x") } }
        }
        stage.walkTopDown().forEach { check(it.setWritable(true, true)) { "Cannot make $it writable" } }
        File(stage, "org.andbible.AndBible.desktop").writeText(linuxDesktop.asFile.readText()
            .replace("Exec=/opt/andbible/bin/andbible %F", "Exec=andbible %F")
            .replace("Icon=/opt/andbible/lib/andbible.png", "Icon=org.andbible.AndBible"))
        check(File(stage, "AppRun").setExecutable(true, false))
        output.get().asFile.parentFile.mkdirs()
        runLinuxPackagingTool(
            listOf(appImageTool.get().asFile.absolutePath, "--appimage-extract-and-run", "--runtime-file",
                appImageRuntime.get().asFile.absolutePath, stage.absolutePath, output.get().asFile.absolutePath),
            mapOf("ARCH" to "x86_64"),
        )
    }
}

// packageDeb runs its own jpackage, so its .deb is unpacked, given the executable bits back and rebuilt under the same
// name. The Version field is then checked against version.properties, so the .deb can never drift from the tarball.
tasks.matching { it.name == "packageDeb" || it.name == "packageReleaseDeb" }.configureEach {
    inputs.file(linuxClasspathJarSource)
    doLast {
        val binaries = if (name == "packageReleaseDeb") "main-release" else "main"
        val debDir = layout.buildDirectory.dir("compose/binaries/$binaries/deb").get().asFile
        val deb = debDir.listFiles { f -> f.name.endsWith(".deb") }?.singleOrNull()
            ?: throw GradleException("Expected exactly one .deb in $debDir")
        fun run(vararg cmd: String): String {
            val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            if (p.waitFor() != 0) throw GradleException("${cmd.joinToString(" ")} failed:\n$out")
            return out.trim()
        }
        val work = layout.buildDirectory.dir("deb-fix").get().asFile.apply { deleteRecursively(); mkdirs() }
        val unpacked = File(work, "pkg")
        run("dpkg-deb", "-R", deb.absolutePath, unpacked.absolutePath)
        // D3b: replace the jpackage-registered launcher, not a second desktop menu entry.
        val desktopTemplate = layout.projectDirectory.file("packaging/linux/org.andbible.AndBible.desktop").asFile
        val desktopEntry = File(unpacked, "opt/andbible/lib/andbible-andbible.desktop")
        check(desktopEntry.isFile) { "Missing jpackage desktop entry: $desktopEntry" }
        desktopEntry.writeText(desktopTemplate.readText())
        check("Exec=/opt/andbible/bin/andbible %F" in desktopEntry.readText())
        // Advertising generic MIME handlers can make AndBible the desktop's fallback default.
        check(desktopEntry.readLines().none { it.startsWith("MimeType=") })
        check("Icon=/opt/andbible/lib/andbible.png" in desktopEntry.readText())
        check(File(unpacked, "opt/andbible/lib/andbible.png").isFile)
        check(unpacked.walkTopDown().count { it.isFile && it.extension == "desktop" } == 1)
        check("andbible-andbible.desktop" in File(unpacked, "DEBIAN/postinst").readText())
        val natives = File(unpacked, "opt/andbible/lib/app/resources/kcef-natives")
        check(natives.isDirectory) { "No kcef-natives in the .deb ($natives)" }
        restoreNativeModes(kcefNativesDir.get().asFile, natives)
        packLinuxClasspath(File(unpacked, "opt/andbible/lib/app"))
        // jpackage appends a release to the version ("6.0.1230-1"); the package version is exactly version.properties.
        val control = File(unpacked, "DEBIAN/control")
        control.writeText(control.readText().replace(Regex("(?m)^Version: .*$"), "Version: $desktopVersion"))
        val fixed = File(work, "andbible_${desktopVersion}_amd64.deb")
        run("dpkg-deb", "--root-owner-group", "-Zxz", "--build", unpacked.absolutePath, fixed.absolutePath)
        deb.delete()
        val finalDeb = File(debDir, fixed.name)
        Files.move(fixed.toPath(), finalDeb.toPath(), StandardCopyOption.REPLACE_EXISTING)
        work.deleteRecursively()
        val version = run("dpkg-deb", "-f", finalDeb.absolutePath, "Version")
        check(version == desktopVersion) { "The .deb Version is $version, expected $desktopVersion" }
        val maintainer = run("dpkg-deb", "-f", finalDeb.absolutePath, "Maintainer")
        check(maintainer == "AndBible <help.andbible@gmail.com>") { "Unexpected .deb Maintainer: $maintainer" }
        val listing = run("dpkg-deb", "-c", finalDeb.absolutePath).lines()
        checkPackedClasspathJar(listing, "the .deb")
        val helperLine = listing.singleOrNull { it.endsWith("/kcef-natives/jcef_helper") }
        check(helperLine != null && helperLine.startsWith("-rwxr-xr-x")) { "jcef_helper is not executable in the .deb: $helperLine" }
    }
}

// Windows x64: the app image (AndBible.exe, its JVM and WebView2 loader) and a zip of it.
// The browser is the installed Evergreen runtime, never bundled Chromium. Built on Windows: jpackage cannot cross-build.
val createWindowsAppImage by tasks.registering {
    group = "distribution"
    description = "Builds the Windows x64 app image build/compose/binaries/main/app/AndBible (AndBible.exe)."
    dependsOn("createDistributable")
    doFirst { if (hostTarget != "windows-x64") throw GradleException("createWindowsAppImage needs a Windows x64 host (this host is $hostTarget)") }
}
val packageWindowsZip by tasks.registering(Zip::class) {
    group = "distribution"
    description = "Packs the Windows app image into build/compose/binaries/main/andbible-<version>-windows-x64.zip."
    dependsOn(createWindowsAppImage)
    from(layout.buildDirectory.dir("compose/binaries/main/app"))
    archiveFileName.set("andbible-$desktopVersion-windows-x64.zip")
    destinationDirectory.set(layout.buildDirectory.dir("compose/binaries/main"))
    doFirst { if (hostTarget != "windows-x64") throw GradleException("packageWindowsZip needs a Windows x64 host (this host is $hostTarget)") }
    doLast {
        val names = ZipFile(archiveFile.get().asFile).use { zip -> zip.entries().asSequence().map { it.name }.toSet() }
        check(names.none { it.contains("/kcef-natives/") || it.endsWith("/libcef.dll") || it.endsWith("/jcef_helper.exe") }) {
            "The Windows archive must not include Chromium natives"
        }
        for (required in listOf("AndBible/AndBible.exe", "AndBible/app/AndBible.cfg", "AndBible/runtime/bin/java.dll",
            "AndBible/app/resources/webview2/WebView2Loader.dll", "AndBible/app/resources/webview2/LICENSE.txt",
            "AndBible/app/resources/andbible.ico")) {
            check(required in names) { "$required is missing from ${archiveFile.get().asFile.name}" }
        }
    }
}


val windowsMsixStage = layout.buildDirectory.dir("windows-msix/staging")
// The MSIX declares every language of the Microsoft Store listing (scripts/release/ms_store_locales.json, shared with
// ms_store_listing.py), en-us first as the default; Partner Center shows a language's listing only if the package declares it.
val windowsStoreLanguagesFile = rootProject.layout.projectDirectory.file("scripts/release/ms_store_locales.json")
val windowsPackageLanguages: List<String> by lazy {
    @Suppress("UNCHECKED_CAST")
    val table = groovy.json.JsonSlurper().parse(windowsStoreLanguagesFile.asFile) as Map<String, List<Any>>
    val keys = table.values.map { it[0] as String }
    check(keys.size == keys.toSet().size && "en-us" in keys) { "Invalid ${windowsStoreLanguagesFile.asFile}" }
    listOf("en-us") + keys.filter { it != "en-us" }.sorted()
}
val generateWindowsManifest by tasks.registering {
    val template = layout.projectDirectory.file("packaging/windows/AppxManifest.xml.template")
    val icon = layout.projectDirectory.file("packaging/linux/andbible.png")
    inputs.files(template, icon, windowsStoreLanguagesFile)
    inputs.property("identity", windowsIdentity)
    inputs.property("version", windowsPackageVersion)
    inputs.property("associations", windowsAssociations)
    inputs.property("msiAssociations", windowsMsiAssociations)
    inputs.property("timestamp", windowsTimestampUrl)
    inputs.property("testSigning", windowsTestSigning)
    outputs.dir(windowsMsixStage)
    outputs.file(layout.buildDirectory.file("windows-msix/packaging-policy.properties"))
    doLast {
        val stage = windowsMsixStage.get().asFile.apply { mkdirs() }
        var manifest = template.asFile.readText()
        (windowsIdentity + ("VERSION" to "$windowsPackageVersion.0")).forEach { (key, value) ->
            val escaped = value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
            manifest = manifest.replace("@$key@", escaped)
        }
        manifest = manifest.replace("@RESOURCE_LANGUAGES@",
            windowsPackageLanguages.joinToString("") { "<Resource Language=\"$it\" />" })
        File(stage, "AppxManifest.xml").writeText(manifest)
        val policy = File(stage.parentFile, "packaging-policy.properties")
        Properties().apply {
            setProperty("msi.extensions", windowsMsiAssociations.keys.joinToString(","))
            setProperty("timestamp.url", windowsTimestampUrl)
            setProperty("test.signing", windowsTestSigning.toString())
            setProperty("timestamp.args", windowsTimestampArgs.joinToString("|"))
        }.also { policy.outputStream().use { out -> it.store(out, null) } }
        val source = javax.imageio.ImageIO.read(icon.asFile) ?: error("Cannot read app icon")
        val assets = File(stage, "Assets").apply { mkdirs() }
        for ((name, size) in listOf("StoreLogo" to 50, "Square150x150Logo" to 150, "Square44x44Logo" to 44)) {
            val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
            val graphics = image.createGraphics()
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            graphics.drawImage(source, 0, 0, size, size, null)
            graphics.dispose()
            check(javax.imageio.ImageIO.write(image, "png", File(assets, "$name.png")))
        }
    }
}
tasks.named<Test>("test") {
    dependsOn(generateWindowsManifest)
    systemProperty("windowsPackageVersion", windowsPackageVersion)
    systemProperty("storeLocalesJson", windowsStoreLanguagesFile.asFile.absolutePath)
    systemProperty("expectedTimestamp", windowsTimestampUrl)
    systemProperty("expectedTestSigning", windowsTestSigning.toString())
    systemProperty("expectedPublisher", windowsPublisher)
}

fun windowsSdkTool(name: String): String {
    val sdk = System.getenv("WindowsSdkDir")?.let(::File)
        ?: File(System.getenv("ProgramFiles(x86)") ?: "C:\\Program Files (x86)", "Windows Kits\\10")
    val bin = File(sdk, "bin")
    return bin.listFiles().orEmpty().filter { it.isDirectory && it.name.matches(Regex("[0-9]+(\\.[0-9]+)+")) }
        .sortedByDescending { it.name.split('.').joinToString("") { part -> part.padStart(8, '0') } }
        .map { File(it, "x64/$name.exe") }.firstOrNull { it.isFile }?.absolutePath
        ?: throw GradleException("Windows SDK $name.exe not found under $bin; install Windows SDK desktop tools")
}

fun runWindowsTool(command: List<String>, wixDir: File? = null) {
    val builder = ProcessBuilder(command).redirectErrorStream(true)
    if (wixDir != null) {
        val environment = builder.environment()
        val pathKey = environment.keys.firstOrNull { it.equals("PATH", ignoreCase = true) } ?: "PATH"
        environment[pathKey] = "${wixDir.absolutePath};${environment[pathKey].orEmpty()}"
    }
    val process = builder.start()
    val output = process.inputStream.bufferedReader().use { it.readText() }
    check(process.waitFor() == 0) { "Windows packaging tool failed: ${command.first()}\n$output" }
    if (output.isNotBlank()) logger.lifecycle(output)
}

fun signWindowsArtifact(file: File) {
    val cert = System.getenv("ANDBIBLE_WIN_CERT")
    val password = System.getenv("ANDBIBLE_WIN_CERT_PASSWORD")
    if (cert.isNullOrBlank() && password.isNullOrBlank()) {
        logger.lifecycle("${file.name}: unsigned")
    } else {
        require(!cert.isNullOrBlank() && !password.isNullOrBlank()) { "Both ANDBIBLE_WIN_CERT and ANDBIBLE_WIN_CERT_PASSWORD are required" }
        runWindowsTool(listOf(windowsSdkTool("signtool"), "sign", "/fd", "SHA256", "/f", cert, "/p", password) + windowsTimestampArgs + file.absolutePath)
    }
}

tasks.register("packageWindowsMsix") {
    group = "distribution"
    dependsOn("createWindowsAppImage", generateWindowsManifest)
    doLast {
        check(hostTarget == "windows-x64") { "Windows x64 is required" }
        val stage = layout.buildDirectory.dir("windows-msix/package").get().asFile
        sync {
            from(windowsMsixStage)
            from(layout.buildDirectory.dir("compose/binaries/main/app/AndBible"))
            into(stage)
        }
        val output = layout.buildDirectory.file("compose/binaries/main/andbible-$windowsPackageVersion-windows-x64.msix").get().asFile
        output.parentFile.mkdirs()
        runWindowsTool(listOf(windowsSdkTool("makeappx"), "pack", "/o", "/d", stage.absolutePath, "/p", output.absolutePath))
        signWindowsArtifact(output)
    }
}
tasks.register("packageWindowsMsi") {
    group = "distribution"
    dependsOn(createWindowsAppImage)
    val composeMsi = tasks.named<org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask>("packageMsi")
    dependsOn(rootProject.tasks.named("unzipWix"))
    doLast {
        check(hostTarget == "windows-x64") { "Windows x64 is required" }
        val dir = layout.buildDirectory.dir("compose/binaries/main/msi").get().asFile
        dir.mkdirs()
        val msi = File(dir, "AndBible-$windowsPackageVersion.msi")
        msi.delete()
        val associationsDir = layout.buildDirectory.dir("windows-msi/associations").get().asFile.apply { mkdirs() }
        val associationArgs = windowsMsiAssociations.flatMap { (ext, mime) ->
            val association = File(associationsDir, "$ext.properties")
            association.writeText("extension=$ext\nmime-type=$mime\ndescription=AndBible $ext file\n")
            listOf("--file-associations", association.absolutePath)
        }
        val jpackage = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(17)) }
            .get().metadata.installationPath.file("bin/jpackage.exe").asFile.absolutePath
        runWindowsTool(listOf(
            jpackage, "--type", "msi", "--app-image",
            layout.buildDirectory.dir("compose/binaries/main/app/AndBible").get().asFile.absolutePath,
            "--resource-dir", project.file("packaging/windows/jpackage-resources").absolutePath,
            "--dest", dir.absolutePath, "--name", "AndBible", "--app-version", windowsPackageVersion,
            "--description", "Offline Bible study app", "--vendor", "AndBible",
            "--license-file", rootProject.file("LICENSE.txt").absolutePath,
            "--win-dir-chooser", "--win-per-user-install", "--win-shortcut", "--win-menu",
            "--win-upgrade-uuid", windowsUpgradeUuid,
        ) + associationArgs, composeMsi.get().wixToolsetDir.get().asFile)
        check(msi.isFile) { "Expected MSI at $msi" }
        runWindowsTool(listOf(
            "powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File",
            project.file("packaging/windows/test-msi-ui.ps1").absolutePath, "-Msi", msi.absolutePath,
        ))
        runWindowsTool(listOf(
            "powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File",
            project.file("packaging/windows/test-msi-associations.ps1").absolutePath,
        ))
        val output = layout.buildDirectory.file("compose/binaries/main/andbible-$windowsPackageVersion-windows-x64.msi").get().asFile
        Files.copy(msi.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING)
        signWindowsArtifact(output)
    }
}
