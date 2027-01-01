/*
 * Copyright (c) 2022-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.accrescent.bundletool)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

val jsDir = "bibleview-js"

// Signing is explicit: use ANDBIBLE_SIGNING_PROPERTIES from the release pipeline, or
// -Pandbible.sign=true to decrypt the committed keystore.properties.gpg in memory.
// Task names never trigger decryption: desktop/iOS release tasks and unsigned Android
// release checks must not prompt for the maintainer's YubiKey.
val keystoreGpgFile = rootProject.file("keystore.properties.gpg")
val wantsReleaseSigning: Boolean = providers.gradleProperty("andbible.sign").orNull == "true"

// A release run (`scripts/release/release-internal.sh`) decrypts all release secrets once, into a RAM dir, and points
// ANDBIBLE_SIGNING_PROPERTIES at the plaintext keystore.properties there: Gradle then loads that file and never runs gpg,
// so the run needs one YubiKey touch in total (spec docs/superpowers/specs/2026-11-10-release-internal-one-touch-design.md
// §5.1). The variable holds a path, not a secret, and wins over ANDBIBLE_RELEASE_KEYSTORE and keystore.properties.gpg.
val signingPropertiesFile: File? = System.getenv("ANDBIBLE_SIGNING_PROPERTIES")?.takeIf { it.isNotBlank() }?.let { File(it) }

val keystoreProperties: Properties = Properties().apply {
    val sessionProperties = signingPropertiesFile
    if (sessionProperties != null) {
        if (!sessionProperties.isFile || !sessionProperties.canRead()) {
            throw GradleException("ANDBIBLE_SIGNING_PROPERTIES points to a missing or unreadable file")
        }
        sessionProperties.inputStream().use { load(it) }
    } else if (wantsReleaseSigning) {
        if (!keystoreGpgFile.isFile) {
            throw GradleException("andbible.sign=true requires keystore.properties.gpg at the repository root")
        }
        val process = ProcessBuilder(
            "gpg", "--decrypt", "--quiet", keystoreGpgFile.absolutePath
        ).redirectErrorStream(false).start()
        val decrypted = process.inputStream.readBytes()
        val exitCode = process.waitFor()
        if (exitCode == 0) {
            load(ByteArrayInputStream(decrypted))
        } else {
            // Preserve the unsigned fallback after a failed explicit decrypt.
            // CI does not opt in and signs externally with apksigner instead.
            val stderr = process.errorStream.bufferedReader().readText()
            logger.warn("gpg --decrypt of keystore.properties.gpg failed (exit $exitCode): $stderr")
            logger.warn("Release signing will be skipped; APKs will be produced unsigned.")
        }
    }
}

/**
 * The "fake production" look for tutorial video captures: `-PvideoLook=true`, or `VIDEO_LOOK=true`
 * in local.properties (like APP_SUFFIX). Debug builds only. It changes appearance alone: the
 * release app name and icon (the src/debug resources and the generated "*Debug*" names are left
 * out), no `-beta` version suffix (unless -PversionNameSuffix is given), and BuildConfig.VIDEO_LOOK,
 * which hides the runtime debug traits (net.bible.service.common.VideoLook). The build stays
 * debuggable (adb, WebView CDP) and keeps its applicationIdSuffix. Off by default.
 */
val videoLook: Boolean = run {
    val explicit = providers.gradleProperty("videoLook").orNull
    val fromLocal = rootProject.file("local.properties").takeIf { it.exists() }?.let { f ->
        Properties().apply { f.inputStream().use { load(it) } }.getProperty("VIDEO_LOOK")
    }
    (explicit ?: fromLocal)?.trim()?.toBoolean() ?: false
}
if (videoLook) println("Video look: debug builds get the release name, icon and version string")

fun expandUserHome(path: String): String =
    if (path.startsWith("~/")) System.getProperty("user.home") + path.substring(1) else path

/**
 * The release keystore: `ANDBIBLE_RELEASE_KEYSTORE` if set; else the `storeFile` path from keystore.properties.gpg
 * (a host path); else, when that is missing, the same file name in `~/.release-secrets/` (the JailBee
 * `release-secrets` mount), so a container can sign with the mounted key. With ANDBIBLE_SIGNING_PROPERTIES set, only
 * that file's directory is used (see above).
 */
fun releaseKeystorePath(storeFilePath: String): String {
    // ANDBIBLE_SIGNING_PROPERTIES: a relative storeFile sits next to that properties file (the RAM dir).
    signingPropertiesFile?.let { props ->
        val f = File(expandUserHome(storeFilePath))
        return (if (f.isAbsolute) f else File(props.absoluteFile.parentFile, storeFilePath)).path
    }
    System.getenv("ANDBIBLE_RELEASE_KEYSTORE")?.takeIf { it.isNotBlank() }?.let { return expandUserHome(it) }
    val configured = expandUserHome(storeFilePath)
    if (File(configured).exists()) return configured
    val mounted = File(System.getProperty("user.home"), ".release-secrets/" + File(configured).name)
    return if (mounted.exists()) mounted.path else configured
}

// The flavor dimension for the appearance of the app
val dimAppearanceName = "appearance"
val discreteFlavorName = "discrete"
// This is the "standard" applicationId.
// This value must remain the same as it has been since the original
// release in 2010 for continuity of updates for existing users.
val applicationIdStandard = "net.bible.android.activity"
// An alternative applicationId, to be used for the "discrete" flavor.
val applicationIdDiscrete = "com.app.calculator"
// An alternative applicationId, to be used for the "accrescent" flavor.
val applicationIdAccrescent = "org.andbible.andbible"

// The flavor dimension for the app's distribution channel
val dimDistributionChannelName = "distchannel"


fun getGitHash(): String =
    providers.exec {
        commandLine("git", "rev-parse", "--short", "HEAD")
    }.standardOutput.asText.get().trim()

fun getGitDescribe(): String =
    providers.exec {
        commandLine("git", "describe", "--always")
    }.standardOutput.asText.get().trim()

fun getGitCommitDate(): String =
    providers.exec {
        commandLine("git", "log", "-1", "--format=%ad", "--date=format:%d/%m/%y %H:%M:%S")
    }.standardOutput.asText.get().trim()

val npmVersion = "12"
val npmUpgrade by tasks.registering(Exec::class) {
    inputs.file("$jsDir/package.json")
    inputs.file("$jsDir/package-lock.json")
    outputs.file("$jsDir/node_modules/.bin/npm")
    workingDir = file(jsDir)
    // Workaround for F-droid, which has buggy npm version 5.8, that always fails when installing packages.
    if (System.getProperty("os.name").lowercase(Locale.ROOT).contains("windows")) {
        commandLine("npx.cmd", "npm@${npmVersion}", "ci", "--save-dev", "npm@${npmVersion}")
    }
    else {
        commandLine("npx", "npm@${npmVersion}", "ci", "--save-dev", "npm@${npmVersion}")
    }
}

val npmInstall by tasks.registering(Exec::class) {
    dependsOn(npmUpgrade)
    inputs.file("$jsDir/package.json")
    inputs.file("$jsDir/package-lock.json")
    outputs.dir("$jsDir/node_modules")

    workingDir = file(jsDir)
    if (System.getProperty("os.name").lowercase(Locale.ROOT).contains("windows")) {
        commandLine("$rootDir/app/$jsDir/node_modules/.bin/npm.cmd", "ci")
    }
    else {
        commandLine("node_modules/.bin/npm", "ci")
    }
}

abstract class BibleViewJsBuild : Exec() {
    @get:OutputDirectory
    abstract val assetDirectory: DirectoryProperty
}

// Each build type owns its output, including when debug and release are requested together.
val jsBuilds = listOf("debug", "release").associateWith { buildType ->
    tasks.register<BibleViewJsBuild>("jsBuild${buildType.replaceFirstChar { it.uppercaseChar() }}") {
        dependsOn(npmInstall)
        inputs.file("$jsDir/package.json")
        inputs.file("$jsDir/package-lock.json")
        inputs.file("$jsDir/vite.config.mts")
        inputs.file("$jsDir/index.html")
        inputs.file("$jsDir/tsconfig.json")
        inputs.dir("$jsDir/src")
        assetDirectory.set(layout.buildDirectory.dir("generated/bibleview-assets/$buildType"))
        val buildCmd = if (buildType == "debug") "build-debug" else "build-production"
        val npm = if (System.getProperty("os.name").lowercase(Locale.ROOT).contains("windows")) {
            "$rootDir/app/$jsDir/node_modules/.bin/npm.cmd"
        } else {
            "node_modules/.bin/npm"
        }
        workingDir = file(jsDir)
        commandLine(npm, "run", buildCmd, "--", "--outDir",
            assetDirectory.dir("bibleview-js").get().asFile.absolutePath, "--emptyOutDir")
    }
}

abstract class MainAssetsWithoutBibleView : Sync() {
    @get:OutputDirectory
    abstract val assetDirectory: DirectoryProperty
}

// Old checkouts may retain an ignored bundle here. Never let it compete with variant assets.
val mainAssetsWithoutBibleView by tasks.registering(MainAssetsWithoutBibleView::class) {
    from("src/main/assets") { exclude("bibleview-js/**") }
    assetDirectory.set(layout.buildDirectory.dir("generated/main-assets"))
    into(assetDirectory)
}

// Explicit JS consumers still prepare dist; Android variants never depend on this shared output.
val jsBuildProductionDist by tasks.registering(Exec::class) {
    dependsOn(npmInstall)
    inputs.file("$jsDir/package.json")
    inputs.file("$jsDir/package-lock.json")
    inputs.file("$jsDir/vite.config.mts")
    inputs.file("$jsDir/index.html")
    inputs.file("$jsDir/tsconfig.json")
    inputs.dir("$jsDir/src")
    outputs.dir("$jsDir/dist")
    workingDir = file(jsDir)
    val npm = if (System.getProperty("os.name").lowercase(Locale.ROOT).contains("windows")) {
        "$rootDir/app/$jsDir/node_modules/.bin/npm.cmd"
    } else {
        "node_modules/.bin/npm"
    }
    commandLine(npm, "run", "build-production", "--", "--outDir", "dist", "--emptyOutDir")
}
val jsBuild by tasks.registering { dependsOn(jsBuildProductionDist) }
val buildLoaderJs by tasks.registering { dependsOn(jsBuildProductionDist) }

val jsTests by tasks.registering(Exec::class) {
    dependsOn(npmInstall)
    workingDir = file(jsDir)
    commandLine("node_modules/.bin/npm", "run", "test:unit")
}

tasks.named("check").configure { dependsOn(jsTests) }

android {
    sourceSets.getByName("main").assets.setSrcDirs(emptyList<String>())
    sourceSets.getByName("test").kotlin.srcDir(project(":sharedData").file("src/jvmTestFixtures/kotlin"))
    sourceSets.getByName("test").kotlin.srcDir(project(":sharedLogic").file("src/jvmTestFixtures/kotlin"))
    compileSdk = 36

    // version.properties (repo root) is the one version source for Android and iOS.
    val versionProps = Properties().apply {
        val f = rootProject.file("version.properties")
        if (!f.exists()) throw GradleException("version.properties is missing at ${f.absolutePath}")
        f.inputStream().use { load(it) }
    }
    fun requiredVersionProp(key: String): String =
        versionProps.getProperty(key)?.trim()
            ?: throw GradleException("version.properties has no '$key' key")
    val appVersionCode = requiredVersionProp("versionCode").toIntOrNull()
        ?: throw GradleException("version.properties: versionCode must be an integer")
    val appVersionNameSuffix = (project.findProperty("versionNameSuffix") as String?)
        ?: requiredVersionProp("versionNameSuffix")

    /** these config values override those in AndroidManifest.xml (which no longer declares a version) */
    defaultConfig {
        versionCode = appVersionCode
        versionName = "${requiredVersionProp("versionMajorMinor")}.$appVersionCode$appVersionNameSuffix"
        applicationId = applicationIdStandard
        minSdk = 23
        targetSdk = 36
        vectorDrawables.useSupportLibrary = true
        buildConfigField("String", "GitHash", "\"${getGitHash()}\"")
        buildConfigField("String", "GitDescribe", "\"${getGitDescribe()}\"")
        buildConfigField("String", "CommitDate", "\"${getGitCommitDate()}\"")
        // Default theme (net.bible.sharedui.theme.DefaultThemeProposal). Blank = the shipped default
        // (INK, "Ink on paper"); compare another with -PdefaultThemeProposal=VIOLET (old stock), AMBER, ...
        buildConfigField("String", "DEFAULT_THEME_PROPOSAL",
            "\"${project.findProperty("defaultThemeProposal") as String? ?: ""}\"")
        // VideoLook (net.bible.service.common): only the debug buildType can switch it on.
        buildConfigField("boolean", "VIDEO_LOOK", "false")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        testApplicationId = "org.andbible.tests"
    }

    signingConfigs {
        create("release") {
            val storeFilePath = keystoreProperties.getProperty("storeFile")
            if (storeFilePath != null) {
                storeFile = file(releaseKeystorePath(storeFilePath))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystoreProperties.getProperty("storeFile") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            val propsFile = rootProject.file("local.properties")
            if (propsFile.exists()) {
                val props = Properties()
                FileInputStream(propsFile).use { props.load(it) }

                val appSuffix: String? = props["PROD_APP_SUFFIX"] as String?
                println("Prod app suffix: $appSuffix")

                if (appSuffix != null) {
                    applicationIdSuffix = appSuffix
                }
            }
        }
        debug {
            // Debug builds default to a ".debug" applicationId suffix so they can be
            // installed alongside the production app. local.properties is gitignored, so
            // relying on APP_SUFFIX there is not portable; APP_SUFFIX (when present) still
            // overrides this default for setups that need a different suffix.
            var appSuffix = ".debug"
            val propsFile = rootProject.file("local.properties")
            if (propsFile.exists()) {
                val props = Properties()
                FileInputStream(propsFile).use { props.load(it) }

                (props["APP_SUFFIX"] as String?)?.let { appSuffix = it }
            }
            println("App suffix: $appSuffix")
            applicationIdSuffix = appSuffix

            // The debug source set used to hard-code "*Debug*" into these three names. That made
            // every debug build installed side by side look identical — same label, same icon —
            // in the launcher and, worse, in the system "open with" chooser, which is how a
            // module/StudyPad file reaches the app. Derive the marker from applicationIdSuffix
            // instead: a ".debug" build reads *Debug*, an APP_SUFFIX=".foo" one reads *Foo*, so
            // the label always names the applicationId that actually got installed. The matching
            // icon override is src/debug/res/drawable/ic_launcher_background.xml.
            val appLabelMarker = appSuffix.removePrefix(".")
                .ifEmpty { "debug" }
                .replaceFirstChar { it.uppercase() }
            if (videoLook) {
                // Release name and icon: no generated "*Debug*" names, and the src/debug resources
                // (violet icon background, wrench logo, "*Debug*" strings) are dropped below.
                buildConfigField("boolean", "VIDEO_LOOK", "true")
            } else {
                resValue("string", "app_name_short", "Bible Study *$appLabelMarker*")
                resValue("string", "app_name_medium", "Bible Study (AndBible) *$appLabelMarker*")
                resValue("string", "app_name_long", "AndBible: Bible Study *$appLabelMarker*")
            }
//			minifyEnabled true
//			useProguard true
//			proguardFiles getDefaultProguardFile("proguard-android.txt"), "proguard-rules.pro"
//			zipAlignEnabled true
        }
    }

    flavorDimensions += listOf(dimAppearanceName, dimDistributionChannelName)

    productFlavors {
        create("standard") {
            dimension = dimAppearanceName
            isDefault = true
        }

        create(discreteFlavorName) {
            dimension = dimAppearanceName
        }

        create("googleplay") {
            dimension = dimDistributionChannelName
            isDefault = true
        }

        create("fdroid") {
            dimension = dimDistributionChannelName
            // F-Droid builds the release from source on its own build server, so its R8 mapping never reaches us and
            // obfuscated crash reports from F-Droid users could not be retraced: keep this flavour unobfuscated (#4160,
            // docs/r8-obfuscation.md). Play's obfuscation threshold does not apply here.
            proguardFile("proguard-fdroid.pro")
        }

        create("samsung") {
            dimension = dimDistributionChannelName
        }

        create("huawei") {
            dimension = dimDistributionChannelName
        }

        create("amazon") {
            dimension = dimDistributionChannelName
        }

        create("github") {
            dimension = dimDistributionChannelName
            // Room 2.8.x requires minSdkVersion 23 (2.7.x allowed 21). Since the app uses
            // Room pervasively, API 21-22 could not run it anyway; align github with the
            // app default (23) rather than force the merge with tools:overrideLibrary.
            minSdk = 23
        }

        create("accrescent") {
            dimension = dimDistributionChannelName
        }
    }

    lint {
        disable +="MissingTranslation"
        disable += "ExtraTranslation"
        disable +="InvalidPackage"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // prevent logger errors
        unitTests {
            isReturnDefaultValues = true
            isIncludeAndroidResources = true
            all {
                test ->
                  // The forked unit-test JVM has no explicit heap by default (independent of the
                  // Gradle daemon's -Xmx and of container RAM). Running the whole Roborazzi golden
                  // suite (hundreds of bitmaps loaded/compared) together with the full :app unit suite
                  // in one fork can OOM near the edge. The default heap is 4g; -PtestHeap=<size> (e.g. 2g)
                  // overrides it. A fork's RSS is about heap + 2.7 GiB (metaspace, JVM overhead, native;
                  // spec "Where the memory goes").
                  test.maxHeapSize = (findProperty("testHeap") as String?) ?: "4g"
                  // The suite runs in N JVMs: -PtestForks=N, default min(4, cores / 2) (each fork gets the heap above).
                  // -PtestForks=1 restores the old single-JVM run, e.g. to tell a global-state leak from a race.
                  test.maxParallelForks = (findProperty("testForks") as String?)?.toInt()?.coerceAtLeast(1)
                      ?: (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
                  test.systemProperty("mono.audit.report", System.getProperty("mono.audit.report") ?: "")
                  test.systemProperty("k5.project.root", rootProject.projectDir.absolutePath)
                  for (flag in listOf("k5.oracle.write", "k5.oracle.check", "k5.timing.out", "k5.timing.label")) {
                      System.getProperty(flag)?.let { test.systemProperty(flag, it) }
                  }
                  // Robolectric names each test's temp folder after the test, so on Windows the paths of files
                  // native SQLite opens there (search index, journals) can pass MAX_PATH (260) under %TEMP%.
                  // A short temp root keeps them below it. Override with -PtestTmpDir=<dir>.
                  (providers.gradleProperty("testTmpDir").orNull
                      ?: if (org.gradle.internal.os.OperatingSystem.current().isWindows)
                          File(rootDir.toPath().root.toFile(), "abtmp").path else null
                  )?.let { tmpDir ->
                      test.systemProperty("java.io.tmpdir", tmpDir)
                      test.doFirst { File(tmpDir).mkdirs() }
                  }
                  test.testLogging {
                    events("passed", "skipped", "failed")
                    setExceptionFormat("full")
                }
            }
        }
        managedDevices {
            localDevices {
                create("emulator") {
                    device = "Pixel 3"
                    apiLevel = 31
                    systemImageSource = "aosp"
                }
            }
        }
    }

    bundle {
        language {
            enableSplit = false
        }
        density {
            enableSplit = false
        }
        abi {
            enableSplit = false
        }
    }

    packaging {
        resources.excludes.add("META-INF/LICENSE.txt")
        resources.excludes.add("META-INF/NOTICE.txt")
        resources.excludes.add("META-INF/DEPENDENCIES")
        resources.excludes.add("META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
        compose = true
        // Needed by the debug buildType's resValue() calls, which derive the app's display name
        // from applicationIdSuffix so two debug builds installed side by side are tellable apart.
        resValues = true
    }

    namespace = "net.bible.android.activity"

    if (videoLook) {
        // The debug source set's res only carries the debug icon, logo and "*Debug*" strings.
        sourceSets.getByName("debug").res.setSrcDirs(emptyList<String>())
    }
}

kotlin {
    jvmToolchain(17)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

if(gradle.startParameter.taskNames.any { it.contains("Fdroid") }) {
    println("Fdroid build: excluding Google Drive stuff")
    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
        println("Excluding ${name}")
        exclude("**/googledrive/*")
    }
}

androidComponents {
    onVariants(selector().all()) { variant ->
        variant.sources.assets?.apply {
            addGeneratedSourceDirectory(mainAssetsWithoutBibleView) { it.assetDirectory }
            addGeneratedSourceDirectory(jsBuilds.getValue(variant.buildType!!)) { it.assetDirectory }
        }
    }
    if (videoLook && project.findProperty("versionNameSuffix") == null) {
        // A production release has no "-beta" suffix (scripts/increment-version.sh); without it
        // the debug build also stops counting as beta (no beta notice, no beta-only settings).
        val versionProps = Properties().apply {
            rootProject.file("version.properties").inputStream().use { load(it) }
        }
        val productionVersionName =
            "${versionProps.getProperty("versionMajorMinor").trim()}.${versionProps.getProperty("versionCode").trim()}"
        onVariants(selector().withBuildType("debug")) { variant ->
            variant.outputs.forEach { it.versionName.set(productionVersionName) }
        }
    }
    // Every minified build checks that R8 kept the no-argument constructors libraries call by reflection (Room
    // *_Impl, WorkManager InputMerger, androidx.startup Initializer). A missing one crash-looped 6.0.1279 at
    // startup (#4175); see app/proguard-rules.pro and docs/r8-obfuscation.md.
    onVariants(selector().all()) { variant ->
        if (!variant.isMinifyEnabled) return@onVariants
        val cap = variant.name.replaceFirstChar { it.uppercase() }
        val minifyTask = "minify${cap}WithR8"
        val mapping = variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.OBFUSCATION_MAPPING_FILE)
        // R8's DEX output (shared by the APK and the AAB). An internal AGP path: if AGP moves it, the script finds no
        // DEX and exits 2, so the build fails loudly instead of passing unchecked.
        val dexDir = layout.buildDirectory.dir("intermediates/dex/${variant.name}/$minifyTask")
        val check = tasks.register<Exec>("checkR8ReflectiveConstructors$cap") {
            group = "verification"
            description = "Fails when R8 removed a constructor that a library calls by reflection (#4175)."
            val script = rootProject.file("scripts/check-r8-reflective-constructors.py")
            inputs.file(script)
            inputs.file(mapping)
            inputs.dir(dexDir)
            dependsOn(minifyTask) // dexDir has no producer wiring of its own
            commandLine("python3", "-I", script.absolutePath, mapping.get().asFile.absolutePath,
                "--dex-dir", dexDir.get().asFile.absolutePath)
        }
        tasks.matching { it.name == minifyTask }.configureEach { finalizedBy(check) }
        // A failing check must not leave a fresh APK/AAB in the outputs folders.
        tasks.matching { it.name == "package$cap" || it.name == "package${cap}Bundle" || it.name == "bundle$cap" }.configureEach { dependsOn(check) }
    }
    // Every minified variant can check its code, libraries included, for calls newer than minSdk (#3856;
    // docs/r8-obfuscation.md). It is a gate of the GitHub builds only: the other channels ship nearly the same code, and
    // a false alarm must not stop a store release.
    onVariants(selector().all()) { variant ->
        if (!variant.isMinifyEnabled) return@onVariants
        val cap = variant.name.replaceFirstChar { it.uppercase() }
        val minifyTask = "minify${cap}WithR8"
        val mapping = variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.OBFUSCATION_MAPPING_FILE)
        val dexDir = layout.buildDirectory.dir("intermediates/dex/${variant.name}/$minifyTask")
        val apiVersions = sdkComponents.sdkDirectory.map { it.file("platforms/android-${android.compileSdk}/data/api-versions.xml") }
        val check = tasks.register<Exec>("checkDexApiLevel$cap") {
            group = "verification"
            description = "Fails when the app or a library calls an Android or Java API newer than minSdk (#3856)."
            val script = rootProject.file("scripts/check-dex-api-level.py")
            val allowList = rootProject.file("scripts/dex-api-level-allow.txt")
            inputs.files(script, allowList, mapping)
            inputs.dir(dexDir)
            dependsOn(minifyTask) // dexDir has no producer wiring of its own
            commandLine("python3", "-I", script.absolutePath, dexDir.get().asFile.absolutePath,
                "--mapping", mapping.get().asFile.absolutePath, "--allow", allowList.absolutePath,
                "--api-versions", apiVersions.get().asFile.absolutePath, "--min-sdk", variant.minSdk.apiLevel)
        }
        if (variant.productFlavors.any { (_, flavor) -> flavor == "github" }) {
            // As above: a failing check must not leave a fresh APK/AAB in the outputs folders.
            tasks.matching { it.name == "package$cap" || it.name == "package${cap}Bundle" || it.name == "bundle$cap" }.configureEach { dependsOn(check) }
        }
    }
    val discreteSelector = selector().withFlavor(dimAppearanceName to discreteFlavorName )
    // Set the applicationId to a more discrete alternative.
    // Replace only the "standard" prefix, in order to preserve any
    // suffixes that are contributed by the build types or product flavors.
    onVariants(discreteSelector) { variant ->
        val originalAppId = variant.applicationId.get()
        val alternateAppId = originalAppId.replace(applicationIdStandard, applicationIdDiscrete)
        variant.applicationId.set(alternateAppId)
        println("Reconfigured variant ${variant.name} with applicationId '${alternateAppId}' (was ${originalAppId})")
    }
    val accrescentSelector = selector().withFlavor(dimDistributionChannelName to "accrescent")
    // Set the applicationId for Accrescent variant.
    // Replace only the "standard" prefix, in order to preserve any
    // suffixes that are contributed by the build types or product flavors.
    onVariants(accrescentSelector) { variant ->
        val originalAppId = variant.applicationId.get()
        val alternateAppId = originalAppId.replace(applicationIdStandard, applicationIdAccrescent)
        variant.applicationId.set(alternateAppId)
        println("Reconfigured variant ${variant.name} with applicationId '${alternateAppId}' (was ${originalAppId})")
    }
    beforeVariants(selector()
        .withFlavor(dimAppearanceName to "discrete")
    ) { variant ->
        for((dimension, value) in variant.productFlavors) {
            if(dimension == dimDistributionChannelName && !listOf("github").contains(value)) {
                variant.enable = false
            }
        }
    }
}


dependencies {
    // Room 3 is processed (KSP, schema export) only in :sharedData; :app uses its generated databases.
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation("androidx.drawerlayout:drawerlayout:1.2.0")
    implementation("androidx.media:media:1.7.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")
    implementation(libs.androidx.lifecycle.runtime.ktx)
    // Kept deliberately: after the Z-late epilogue the whole tree's only androidx.preference use in
    // CODE is CommonUtils.realSharedPreferences' PreferenceManager.getDefaultSharedPreferences.
    // (Four res/xml files still carry androidx.preference element tags, but nothing inflates them --
    // they are SettingsIconParityTest fixtures, parsed as raw XML. See that call site's comment.)
    implementation("androidx.preference:preference:1.2.1")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("net.objecthunter:exp4j:0.4.8")
    implementation(libs.kaml)

    for(variantImplementation in listOf("googleplay", "github", "amazon", "samsung", "huawei", "accrescent").map { "${it}Implementation" }) {
        // Google Drive authorization (AuthorizationClient); Drive itself is the shared Ktor adapter.
        variantImplementation("com.google.android.gms:play-services-auth:21.6.0")
    }
    // The Java Drive client only for the frozen old-app fixture (LegacyDriveAdapter) in the compatibility tests.
    testImplementation("com.google.apis:google-api-services-drive:v3-rev20230212-2.0.0") {
        exclude("org.apache.httpcomponents")
        exclude("com.google.guava.guava")
    }
    testImplementation("com.google.guava:guava:32.0.1-android")
    testImplementation("com.google.api-client:google-api-client-android:2.2.0") {
        exclude("org.apache.httpcomponents")
    }
    //implementation("androidx.recyclerview:recyclerview-selection:1.0.0")

    implementation("com.google.android.material:material:1.12.0")

    implementation(libs.androidx.room3.runtime)
    implementation(libs.androidx.sqlite.bundled)

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.atomicfu)
    implementation(libs.ktor.client.okhttp)

    implementation("com.madgag.spongycastle:core:1.58.0.0")
    //implementation("com.madgag.spongycastle:prov:1.58.0.0")
    //implementation("com.madgag.spongycastle:pkix:1.58.0.0")
    //implementation("com.madgag.spongycastle:pg:1.58.0.0")

    implementation(libs.koin.core)
    implementation(libs.koin.android)

    implementation("org.apache.commons:commons-lang3:3.12.0") // make sure this is the same version that commons-text depends on
    implementation("org.apache.commons:commons-text:1.9")

    implementation(project(":kotlin-sword")) {
        exclude("org.apache.httpcomponents")
    }

    implementation(project(":sharedCore"))
    implementation(project(":sharedData"))
    implementation(project(":sharedLogic"))

    implementation(project(":sharedUi"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material.icons.extended)  // Icons.Filled, Icons.AutoMirrored etc.
    debugImplementation(libs.androidx.compose.ui.tooling)
    // Glance 1.1.1 pulls WorkManager 2.7.1 (and room-runtime 2.2.5) from 2021; declare a maintained one (#4175).
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    testImplementation(libs.androidx.glance.appwidget.testing)

    implementation(libs.slf4j.android) // without it kotlin-sword logs nothing (#4347)

    testImplementation(libs.snakeyaml) // oracle for YamlToJsonParityTest
    testImplementation(libs.materialkolor) // Hct/Contrast oracle for AbColorSchemeTest (exact workspace colour)
    testImplementation("org.jdom:jdom2:2.0.6.1")
    testImplementation("jaxen:jaxen:2.0.0")

    // Keep 0.22.0 while minSdk is 23: 0.23.0-0.24.0 need API 30 (Objects.requireNonNullElseGet, #3856) and later versions
    // API 24 (Map.putIfAbsent, List.forEach). scripts/check-dex-api-level.py checks a release build for such calls.
    implementation("org.commonmark:commonmark:0.22.0")
    implementation("org.commonmark:commonmark-ext-gfm-tables:0.22.0")

    // Next cloud related dependencies
    implementation("com.github.nextcloud:android-library:2.20.0") {
        exclude(group = "org.ogce", module = "xpp3") // unused in Android and brings wrong Junit version
    }
    implementation("commons-httpclient:commons-httpclient:3.1@jar")  // Make sure this is same version as in NextCloud lib
    implementation("org.apache.jackrabbit:jackrabbit-webdav:2.13.5") // Make sure this is same version as in NextCloud lib


    debugImplementation("com.facebook.stetho:stetho:1.6.0")

    // TESTS
    //testImplementation("com.github.AndBible:robolectric:4.3.1-andbible3")
    testImplementation(libs.robolectric)
    testImplementation(libs.ktor.client.mock)
    testImplementation("com.squareup.okhttp3:okhttp-tls:5.2.1")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.2.1")
    //testImplementation("org.robolectric:shadows-multidex:4.3.1")
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    testImplementation(libs.androidx.compose.material.icons.extended)  // DragHandle etc. in golden tests
    testImplementation("androidx.compose.ui:ui-test-junit4")  // createComposeRule, for AbSearchableOptionSheetContentTest
    debugImplementation("androidx.compose.ui:ui-test-manifest")  // registers the ComponentActivity createComposeRule() launches
    testImplementation("com.nhaarman.mockitokotlin2:mockito-kotlin:2.2.0")
    testImplementation("org.hamcrest:hamcrest-library:2.2")
    testImplementation("org.mockito:mockito-core:3.12.4")
    testImplementation("junit:junit:4.13.2")
    testImplementation(libs.koin.test)
    testImplementation(libs.koin.test.junit4)
    testImplementation(libs.kotlinx.coroutines.test)  // runTest, for InstallServiceController's async facade

    // Android instrumentation testing

    // Core library
    androidTestImplementation("androidx.test:core:1.5.0")

    // AndroidJUnitRunner and JUnit Rules
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.test:rules:1.5.0")

    // Assertions
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.ext:truth:1.5.0")
    androidTestImplementation("com.google.truth:truth:1.1.4")

    // Espresso dependencies
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
    androidTestImplementation("androidx.test.espresso:espresso-contrib:3.5.1") {
        // https://github.com/android/android-test/issues/861#issuecomment-1067448610
        exclude(group="org.checkerframework", module="checker")
    }
    androidTestImplementation("androidx.test.espresso:espresso-intents:3.5.1")
    androidTestImplementation("androidx.test.espresso:espresso-accessibility:3.5.1") {
        // https://github.com/android/android-test/issues/861#issuecomment-872582819
        exclude(group="org.checkerframework", module="checker")
    }
    
    androidTestImplementation("androidx.test.espresso:espresso-web:3.5.1")
    androidTestImplementation("androidx.test.espresso.idling:idling-concurrent:3.5.1")

    // The following Espresso dependency can be either "implementation"
    // or "androidTestImplementation", depending on whether you want the
    // dependency to appear on your APK's compile classpath or the test APK
    // classpath.
    androidTestImplementation("androidx.test.espresso:espresso-idling-resource:3.5.1")
}

// Bundletool configuration for Accrescent APK set building.
// Reads the same credentials as the release signingConfig (keystore.properties.gpg).
bundletool {
    val storeFilePath = keystoreProperties.getProperty("storeFile")
    if (storeFilePath != null) {
        signingConfig {
            storeFile.set(file(releaseKeystorePath(storeFilePath)))
            storePassword.set(keystoreProperties.getProperty("storePassword"))
            keyAlias.set(keystoreProperties.getProperty("keyAlias"))
            keyPassword.set(keystoreProperties.getProperty("keyPassword"))
        }
        println("✓ Accrescent signing configuration loaded from keystore.properties.gpg")
    } else if (wantsReleaseSigning) {
        println("ℹ Release signing credentials unavailable — release artifacts will be unsigned")
    }
}

// Nextcloud's android-library 2.20.0 brings bcpkix-jdk18on 1.80, whose POM asks for bcutil-jdk18on by the range
// [1.80,1.81). Resolving a range lists the module's versions from the repositories, and that lookup failed in CI
// ("Could not find any matches for org.bouncycastle:bcutil-jdk18on:[1.80,1.81)" in the Compose golden screenshots job)
// while the unit test job of the same workflow run resolved it. Replace every Bouncy Castle range by the version it
// resolved to (1.80.2), so no listing is needed. Revisit this pin when the Nextcloud library is bumped.
val bouncyCastleVersion = "1.80.2"
configurations.configureEach {
    resolutionStrategy.eachDependency {
        val version = requested.version
        if (requested.group == "org.bouncycastle" && version != null && (version.startsWith("[") || version.startsWith("("))) {
            useVersion(bouncyCastleVersion)
            because("pin Bouncy Castle ranges: the CI range lookup is fragile")
        }
    }
}

// Unit tests (Robolectric, on the JVM) need the bundled SQLite's JVM natives instead of the Android ones.
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach { exclude(group = "androidx.sqlite", module = "sqlite-bundled-android") }
dependencies { testImplementation(libs.androidx.sqlite.bundled.jvm) }
