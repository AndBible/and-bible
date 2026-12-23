import java.util.Base64 as JBase64
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kover)
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlinMultiplatformLibrary)
    alias(libs.plugins.kotlin.serialization)
}

// The schema-export fixtures of :sharedData's commonTest (ExportFixtures.kt, plus the generated SchemaExports.kt) are
// shared by copying, not by adding sharedData's whole test source dir: that dir holds unrelated tests and expect
// declarations without actuals here. The copy is regenerated on every build, so it cannot drift.
val sharedDataFixtures by tasks.registering(Sync::class) {
    dependsOn(":sharedData:generateSchemaFixtures")
    from(project(":sharedData").layout.projectDirectory.file("src/commonTest/kotlin/net/bible/shareddata/fixtures/ExportFixtures.kt"))
    from(project(":sharedData").layout.buildDirectory.dir("generated/schemaFixtures/commonTest/kotlin/net/bible/shareddata/fixtures"))
    into(layout.buildDirectory.dir("generated/sharedDataFixtures/commonTest/kotlin/net/bible/shareddata/fixtures"))
}

// The Native test runner has no resource files, and the startup acceptance tests of :sharedLogic and :sharedUi need a
// real SWORD module. Embed the small K4RawText module of kotlin-sword's frozen test corpus as bytes in a generated
// `StartupFixture`; the tests write it into a temp directory (modelled on kotlin-sword's K4FixtureResources generator).
val startupFixtureDir = layout.buildDirectory.dir("generated/startupFixture/kotlin")
val generateStartupFixture by tasks.registering {
    val root = rootProject.layout.projectDirectory.dir("kotlin-sword/src/commonTest/resources/k4-modules/space dir/\u00e4")
    val wanted = listOf("mods.d/K4RawText.conf", "modules/K4RawText/nt", "modules/K4RawText/nt.vss", "modules/K4RawText/ot", "modules/K4RawText/ot.vss")
    inputs.files(wanted.map { root.file(it) }).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(startupFixtureDir)
    doLast {
        val out = startupFixtureDir.get().file("net/bible/sharedlogic/fixtures/StartupFixture.kt").asFile
        out.parentFile.mkdirs()
        out.bufferedWriter().use { w ->
            w.appendLine("// GENERATED test-only fixture bytes. Do not edit.")
            w.appendLine("package net.bible.sharedlogic.fixtures")
            w.appendLine("import kotlin.io.encoding.Base64")
            w.appendLine("import kotlin.io.encoding.ExperimentalEncodingApi")
            w.appendLine("/** The K4RawText module (relative to a SWORD root: mods.d/, modules/). */")
            w.appendLine("@OptIn(ExperimentalEncodingApi::class)")
            w.appendLine("object StartupFixture {")
            w.appendLine("    val files: Map<String, ByteArray> by lazy { mapOf(")
            for (name in wanted) {
                val file = root.file(name).asFile
                check(file.isFile) { "Missing startup fixture file: $file" }
                val chunks = JBase64.getEncoder().encodeToString(file.readBytes()).chunked(60_000)
                w.appendLine("        \"$name\" to Base64.decode(arrayOf<String>(")
                chunks.forEach { w.appendLine("            \"$it\",") }
                w.appendLine("        ).joinToString(\"\")),")
            }
            w.appendLine("    ) }")
            w.appendLine("}")
        }
    }
}

kotlin {
    jvmToolchain(17)
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }

    android {
        namespace = "net.bible.sharedlogic"
        compileSdk = 36
        minSdk = 23
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    jvm()
    iosArm64()
    iosSimulatorArm64()

    // Intermediate source set shared by the iOS targets and the JVM target (not Android): host code that
    // iOS and the desktop app both use. See the desktop port audit, section 2.1.
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)
    applyDefaultHierarchyTemplate {
        common {
            group("host") {
                withJvm()
                group("ios")
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":sharedData"))
            api(project(":sharedCore"))
            api(project(":kotlin-sword"))
            api(libs.koin.core)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.atomicfu)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kaml)
        }
        // I2 step 0: Darwin engine for iOS HTTP (spec C5; streams C and D)
        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
        jvmMain.dependencies {
            implementation(libs.ktor.client.okhttp)   // Google Drive HTTP engine on desktop
        }
        getByName("hostMain").dependencies {
            implementation(libs.jetbrains.markdown)
        }
        commonTest {
            kotlin.srcDir(sharedDataFixtures.map { layout.buildDirectory.dir("generated/sharedDataFixtures/commonTest/kotlin").get().asFile })
        }
        commonTest.dependencies {
            implementation(libs.androidx.sqlite.bundled)
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.koin.test)
            implementation("com.squareup.okio:okio-fakefilesystem:3.9.0")
        }
        // The RSA verifier uses JCA on both Java platforms; keep one implementation.
        androidMain { kotlin.srcDir("src/jvmMain/kotlin/net/bible/sharedlogic/security") }
        jvmTest {
            kotlin.srcDir(project(":sharedData").file("src/jvmTestFixtures/kotlin"))
            // In-memory fake Drive v3 server + FakeGoogleAuth; shared with :app's unit tests.
            kotlin.srcDir("src/jvmTestFixtures/kotlin")
            kotlin.srcDir("src/iosMain/kotlin/net/bible/service/cloudsync/ios/policy")
            kotlin.srcDir("src/iosTest/kotlin/net/bible/service/cloudsync/ios/stubs")
            kotlin.srcDir("src/iosTest/kotlin/net/bible/service/cloudsync/ios/policy")
            kotlin.srcDir("src/iosTest/kotlin/net/bible/service/cloudsync/ios/backuperror")
            dependencies {
                implementation(libs.androidx.sqlite.bundled.jvm)
                implementation(libs.ktor.client.mock)
            }
        }
    }
}

// The default hierarchy creates iosTest after this script is evaluated.
kotlin.sourceSets.configureEach {
    if (name == "iosTest" || name == "jvmTest") kotlin.srcDir(generateStartupFixture)
}

// Keep ordinary test runs uninstrumented.
if (providers.gradleProperty("coverage").isPresent) {
    kover {
        currentProject {
            createVariant("shared") { add("jvm") }
        }
    }
} else {
    kover { disable() }
}

// Store-screenshot demo content: turns a demo-content YAML into a normal AndBible database backup zip (the generator
// lives in jvmTest, next to the round-trip test that restores it through BackupControl).
//   ./gradlew :sharedLogic:generateDemoBackup -PdemoContent=<yaml> -PdemoOut=<zip>   (paths relative to the repo root)
val generateDemoBackup by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Generates a demo database backup zip from a demo-content YAML (-PdemoContent, -PdemoOut)."
    val testCompilation = kotlin.jvm().compilations.getByName("test")
    dependsOn(testCompilation.compileTaskProvider)
    classpath = files(testCompilation.output.allOutputs, testCompilation.runtimeDependencyFiles)
    mainClass.set("net.bible.demo.DemoBackupGeneratorKt")
    workingDir = rootProject.projectDir
    doFirst {
        val content = providers.gradleProperty("demoContent").orNull
        val out = providers.gradleProperty("demoOut").orNull
        require(content != null && out != null) { "Pass -PdemoContent=<yaml> and -PdemoOut=<zip>" }
        args("--content", rootProject.file(content).absolutePath, "--out", rootProject.file(out).absolutePath)
    }
}
