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
package net.bible.android.control.report

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import net.bible.android.AppDialogControllerResetRule
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.activity.R
import net.bible.android.view.activity.base.CrashSafeModeActivity
import net.bible.android.view.activity.base.CurrentActivityHolder
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.service.common.BuildVariant
import net.bible.service.common.CommonUtils
import net.bible.sharedcore.nav.NavRoutes
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogResult
import net.bible.test.assertOpensStartup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.koin.java.KoinJavaComponent
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * #4176: a crash early in the start (before `Application.onCreate`, in a content provider, during the database open or
 * `initializeApp`) must still lead to a crash report on the next start, and the records must survive until the user
 * acts on them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class StartupCrashGuardTest {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val dialogReset = AppDialogControllerResetRule()

    private val app get() = ApplicationProvider.getApplicationContext<TestBibleApplication>()
    private val originalExit = CrashSafeModeActivity.exitProcess

    @org.junit.Before fun neverEndTheTestJvm() {
        CrashSafeModeActivity.exitProcess = {}
        // FileProvider caches its roots per authority in a static map: an earlier test's (deleted) data directory
        // would refuse this test's files.
        androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
            .let { (it.get(null) as MutableMap<*, *>).clear() }
    }

    @After fun reset() {
        StartupCrashGuard.resetForTest()
        CrashSafeModeActivity.resetForTest()
        CrashSafeModeActivity.exitProcess = originalExit
        CommonUtils.realSharedPreferences.edit(commit = true) { remove("app-crashed-count"); remove("app-crashed-time") }
    }

    /** A new process: what `BibleApplication.attachBaseContext` does, without the process-global handler. */
    private fun startProcess(dir: File): Boolean = StartupCrashGuard.start(app, StartupCrashStore(dir), installHandler = false)

    private fun crash(e: Throwable): List<Throwable> {
        val handedOn = mutableListOf<Throwable>()
        StartupCrashGuard.Handler { _, t -> handedOn += t }.uncaughtException(Thread.currentThread(), e)
        return handedOn
    }

    private fun showSafeMode(intent: Intent): org.robolectric.android.controller.ActivityController<CrashSafeModeActivity> {
        val controller = Robolectric.buildActivity(CrashSafeModeActivity::class.java, intent).setup()
        shadowOf(Looper.getMainLooper()).idle()
        val binding = controller.get().binding
        assertEquals("The safe mode must offer the report", app.getString(R.string.startup_crash_lead), binding.lead.text.toString())
        assertTrue(binding.sendReport.isShown)
        assertTrue(binding.backupRestore.isShown)
        assertTrue(binding.tryAgain.isShown)
        return controller
    }

    @Test fun aThrowDuringStartupLeavesThePendingRecordAndTheNextStartShowsTheReportDialog() {
        val dir = tmp.newFolder("crash")
        assertFalse(startProcess(dir))
        val providerCrash = RuntimeException(
            "Unable to get provider androidx.startup.InitializationProvider: java.lang.RuntimeException: " +
                "Failed to create an instance of androidx.work.impl.WorkDatabase",
        )
        assertEquals("The crash goes on to the system's handler", listOf<Throwable>(providerCrash), crash(providerCrash))
        val pending = File(dir, "pending.txt").readText()
        assertTrue(pending, pending.contains("Failed to create an instance of androidx.work.impl.WorkDatabase"))
        assertTrue(pending, pending.contains("startup phase '${StartupCrashGuard.PHASE_APPLICATION}'"))
        assertTrue(pending, pending.contains("R8 map id: "))

        // The provider that crashed the start is off for the next start, or no activity could ever show.
        val provider = ComponentName(app.packageName, "androidx.startup.InitializationProvider")
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, app.packageManager.getComponentEnabledSetting(provider))

        // The next start: the launcher's StartupActivity hands over to the safe mode before anything else.
        assertTrue(startProcess(dir))
        assertEquals("The safe mode's own start keeps it off", PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            app.packageManager.getComponentEnabledSetting(provider))
        assertFalse("The recorded crash is not counted again as an unfinished start",
            File(dir, "pending.txt").readText().contains("Unfinished start"))
        val startup = Robolectric.buildActivity(net.bible.android.activity.StartupActivity::class.java).create()
        try {
            val next = shadowOf(startup.get()).nextStartedActivity
            assertEquals(CrashSafeModeActivity::class.java.name, next.component?.className)
            assertTrue(startup.get().isFinishing)
            val safeMode = showSafeMode(next)
            safeMode.close()
        } finally {
            startup.close()
        }
    }

    @Test fun aRestoredReadingHostHandsOverToTheSafeModeBeforeInitialisingTheApp() {
        val dir = tmp.newFolder("crash")
        startProcess(dir)
        // initializeApp threw in the last run (a restored task goes straight to the reading host).
        val failure = runCatching {
            StartupCrashGuard.phase(StartupCrashGuard.PHASE_INITIALIZE_APP) { throw IllegalStateException("initializeApp failed") }
        }.exceptionOrNull()!!
        // The phase's breadcrumb is gone by the time the exception reaches the handler; it is still a startup crash.
        crash(failure)
        assertTrue(startProcess(dir))

        CurrentActivityHolder.forgetActivitiesForTest()
        val host = Robolectric.buildActivity(NavHostComposeActivity::class.java,
            NavHostComposeActivity.intentFor(app, NavRoutes.READING)).create(Bundle())
        try {
            val activity = host.get()
            assertTrue(activity.isFinishing)
            assertEquals(CrashSafeModeActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)
            assertNull("Nothing of the host's start may run, not even the base activity's", CurrentActivityHolder.currentActivity)
        } finally {
            host.close()
        }
    }

    /** The last run died in the database open without an exception; Android says [exitReason] (null: no record). */
    private fun dieDuringDatabaseOpen(dir: File, exitReason: Int? = null) {
        startProcess(dir)
        StartupCrashGuard.markPhase(StartupCrashGuard.PHASE_DATABASES)
        StartupCrashGuard.resetForTest()
        if (exitReason != null) addExitReason(exitReason)
    }

    private fun addExitReason(reason: Int, timestamp: Long = System.currentTimeMillis()) {
        val am = app.getSystemService(android.app.ActivityManager::class.java)
        shadowOf(am).addApplicationExitInfo(
            org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setProcessName(app.packageName)
                .setReason(reason)
                .setTimestamp(timestamp)
                .build(),
        )
    }

    private fun assertUnfinishedStartIsOneOrdinaryCrash(exitReason: Int?) {
        val dir = tmp.newFolder("crash")
        dieDuringDatabaseOpen(dir, exitReason)
        // One death in a long start (a low-memory kill while in the background) is not yet a crash loop.
        assertFalse("One unfinished start alone must not start the safe mode", startProcess(dir))
        assertTrue(File(dir, "pending.txt").readText().contains("did not finish startup phase '${StartupCrashGuard.PHASE_DATABASES}'"))
        StartupCrashGuard.resetForTest()
        // The second within the hour is.
        dieDuringDatabaseOpen(dir, exitReason)
        assertTrue("Two unfinished starts within an hour offer the report", startProcess(dir))
        val safeMode = showSafeMode(CrashSafeModeActivity.intent(app))
        safeMode.close()
    }

    @Test fun anUnfinishedStartWithoutAnExitReasonCountsAsOneOrdinaryCrash() = assertUnfinishedStartIsOneOrdinaryCrash(null)

    @Config(sdk = [29])
    @Test fun anUnfinishedStartBeforeAndroid11CountsAsOneOrdinaryCrash() = assertUnfinishedStartIsOneOrdinaryCrash(null)

    @Test fun anUnfinishedStartEndedByASignalCountsAsOneOrdinaryCrash() =
        assertUnfinishedStartIsOneOrdinaryCrash(android.app.ApplicationExitInfo.REASON_SIGNALED)

    @Test fun anUnfinishedStartEndedByAnAnrCountsAsOneOrdinaryCrash() =
        assertUnfinishedStartIsOneOrdinaryCrash(android.app.ApplicationExitInfo.REASON_ANR)

    @Test fun anUnfinishedStartEndedByANativeCrashOrAnInitializationFailureIsAStartupCrash() {
        for (reason in listOf(
            android.app.ApplicationExitInfo.REASON_CRASH_NATIVE,
            android.app.ApplicationExitInfo.REASON_CRASH,
            android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
        )) {
            val dir = tmp.newFolder("crash-$reason")
            dieDuringDatabaseOpen(dir, reason)
            assertTrue("Exit reason $reason during the start offers the report at once", startProcess(dir))
            StartupCrashGuard.resetForTest()
        }
    }

    @Test fun anExitRecordOlderThanTheUnfinishedStartIsNotItsReason() {
        val dir = tmp.newFolder("crash")
        // A crash last week was recorded; then the battery died during a start, which leaves no record.
        dieDuringDatabaseOpen(dir)
        addExitReason(android.app.ApplicationExitInfo.REASON_CRASH, timestamp = System.currentTimeMillis() - 7 * 24 * ONE_HOUR)
        assertFalse("Last week's crash must not make this death a startup crash", startProcess(dir))
        val pending = File(dir, "pending.txt").readText()
        assertTrue(pending, pending.contains("is older"))
    }

    @Test fun aProviderLeftSwitchedOffIsSwitchedOnAgainAtANormalStart() {
        val dir = tmp.newFolder("crash")
        // The safe mode switched it off, then the user cleared the app's storage: the records are gone, the
        // component setting is not.
        val provider = ComponentName(app.packageName, "androidx.startup.InitializationProvider")
        app.packageManager.setComponentEnabledSetting(provider, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        assertFalse(startProcess(dir))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, app.packageManager.getComponentEnabledSetting(provider))
    }

    @Test fun theRealInitializationProviderInstallsByHandWithoutAnException() {
        val dir = tmp.newFolder("crash")
        val provider = ComponentName(app.packageName, "androidx.startup.InitializationProvider")
        app.packageManager.setComponentEnabledSetting(provider, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        assertFalse(startProcess(dir))
        // The provider the feature exists for, not the debug stand-in: its onCreate runs the manifest's initialisers.
        StartupCrashGuard.installReenabledProviders(app)
        // androidx.startup / WorkManager are transitive (not on the compile classpath): reflection.
        val cl = app.classLoader
        val initializer = cl.loadClass("androidx.startup.AppInitializer").getMethod("getInstance", Context::class.java).invoke(null, app)
        assertNotNull(initializer)
        val work = cl.loadClass("androidx.work.WorkManager").getMethod("getInstance", Context::class.java).invoke(null, app)
        assertNotNull("WorkManager must be initialised by the provider's initialisers", work)
    }

    @Test fun aProviderSwitchedOnAgainIsInstalledInTheCurrentProcess() {
        val dir = tmp.newFolder("crash")
        val provider = ComponentName(app.packageName, net.bible.android.DebugStartupCrashProvider::class.java.name)
        app.packageManager.setComponentEnabledSetting(provider, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        assertFalse(startProcess(dir))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, app.packageManager.getComponentEnabledSetting(provider))
        // The framework listed this process's providers before the switch: Application.onCreate installs it itself,
        // and a provider that still crashes fails the start the way the framework's install would.
        org.robolectric.shadows.ShadowSystemProperties.override("debug.andbible.crash_at_startup", "1")
        try {
            val failure = runCatching { StartupCrashGuard.installReenabledProviders(app) }.exceptionOrNull()
            assertNotNull("The provider's onCreate must run", failure)
            assertEquals(provider.className, failedProviderClass(failure!!))
            // Only once: a second call installs nothing (it would throw again).
            StartupCrashGuard.installReenabledProviders(app)
            // The crash reaches the handler: recorded, and the provider is off again for the safe mode.
            crash(failure)
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, app.packageManager.getComponentEnabledSetting(provider))
            assertTrue(startProcess(dir))
            assertTrue("Widgets stay quiet without the provider", StartupCrashGuard.safeModeWithoutProviders(app))
        } finally {
            org.robolectric.shadows.ShadowSystemProperties.override("debug.andbible.crash_at_startup", "0")
        }
    }

    @Test fun theRecordsStayUntilTheUserActsInTheSafeMode() {
        val dir = tmp.newFolder("crash")
        startProcess(dir)
        crash(RuntimeException("Unable to get provider androidx.startup.InitializationProvider: boom"))
        assertTrue(startProcess(dir))
        val provider = ComponentName(app.packageName, "androidx.startup.InitializationProvider")

        var exited = false
        CrashSafeModeActivity.exitProcess = { exited = true }
        val safeMode = showSafeMode(CrashSafeModeActivity.intent(app))
        // Shown, but not acted on: a kill now must offer the report again.
        assertTrue(StartupCrashStore(dir).needsReport())
        StartupCrashGuard.resetForTest()
        assertTrue("Still offered on the start after", startProcess(dir))

        safeMode.get().binding.tryAgain.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(StartupCrashStore(dir).needsReport())
        assertFalse(File(dir, "pending.txt").exists())
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, app.packageManager.getComponentEnabledSetting(provider))
        val restart = shadowOf(safeMode.get()).nextStartedActivity
        assertEquals(net.bible.android.activity.StartupActivity::class.java.name, restart.component?.className)
        assertTrue(exited)
        safeMode.close()
    }

    /** The icon can stay on the calculator after the app's storage is cleared: the normal launcher name is then disabled. */
    @Test fun bothRestartsOpenTheStartupWithTheCalculatorIcon() {
        org.junit.Assume.assumeFalse(BuildVariant.Appearance.isDiscrete)
        val pm = app.packageManager
        val normal = ComponentName(app.packageName, "net.bible.android.activity.StartupActivity")
        val calculator = ComponentName(app.packageName, "net.bible.android.view.activity.Calculator")
        pm.setComponentEnabledSetting(normal, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        pm.setComponentEnabledSetting(calculator, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        try {
            for (openBackup in listOf(false, true)) {
                assertOpensStartup(app, CrashSafeModeActivity.restartIntent(app, openBackup))
            }
        } finally {
            for (name in listOf(normal, calculator)) {
                pm.setComponentEnabledSetting(name, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP)
            }
        }
    }

    @Test fun sendReportEmailsTheTraceWithTheVersionCodeAndMapId() {
        val dir = tmp.newFolder("crash")
        startProcess(dir)
        crash(IllegalStateException("Failed to create an instance of androidx.work.impl.WorkDatabase"))
        assertTrue(startProcess(dir))
        val safeMode = showSafeMode(CrashSafeModeActivity.intent(app))
        try {
            safeMode.get().binding.sendReport.performClick()
            val chooser = shadowOf(safeMode.get()).nextStartedActivity
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            @Suppress("DEPRECATION")
            val email = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            val subject = email.getStringExtra(Intent.EXTRA_SUBJECT)!!
            assertTrue(subject, subject.contains("(${net.bible.android.activity.BuildConfig.VERSION_CODE})"))
            val text = email.getStringExtra(Intent.EXTRA_TEXT)!!
            assertTrue(text, text.contains("R8 map id: "))
            assertTrue(text, text.contains("Failed to create an instance of androidx.work.impl.WorkDatabase"))
            assertEquals(Intent.ACTION_SEND_MULTIPLE, email.action)
            @Suppress("DEPRECATION")
            assertEquals(1, email.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM)!!.size)
            // Sending is acting on it: the next start is a normal one.
            assertFalse(StartupCrashStore(dir).needsReport())
            assertFalse(safeMode.get().isFinishing)
        } finally {
            safeMode.close()
        }
    }

    @Test fun anErrorThrownByAProvidersOnCreateNamesTheProvider() {
        // The framework wraps only exceptions ("Unable to get provider ..."); an Error comes through as it is.
        val error = ExceptionInInitializerError("static init failed").apply {
            stackTrace = arrayOf(
                StackTraceElement("androidx.startup.InitializationProvider", "onCreate", "InitializationProvider.java", 52),
                StackTraceElement("android.content.ContentProvider", "attachInfo", "ContentProvider.java", 2412),
                StackTraceElement("android.content.ContentProvider", "attachInfo", "ContentProvider.java", 2382),
                StackTraceElement("android.app.ActivityThread", "installProvider", "ActivityThread.java", 7500),
            )
        }
        assertEquals("androidx.startup.InitializationProvider", failedProviderClass(error))
        // Thrown while the framework created it: its static initialiser, which called into a helper.
        val staticInit = NoClassDefFoundError("x").apply {
            stackTrace = arrayOf(
                StackTraceElement("com.example.Helper", "<clinit>", "Helper.kt", 3),
                StackTraceElement("com.example.CrashingProvider", "<clinit>", "CrashingProvider.kt", 7),
                StackTraceElement("java.lang.Class", "newInstance", "Class.java", -2),
                StackTraceElement("androidx.core.app.CoreComponentFactory", "instantiateProvider", "CoreComponentFactory.java", 67),
                StackTraceElement("android.app.ActivityThread", "installProvider", "ActivityThread.java", 7480),
            )
        }
        assertEquals("com.example.CrashingProvider", failedProviderClass(staticInit))
        assertNull(failedProviderClass(IllegalStateException("not from a provider")))
    }

    @Test fun onlyTheCrashLogcatAndScreenshotOfTheseCrashesAreAttached() {
        val dir = tmp.newFolder("crash")
        val logDir = File(app.filesDir, "log").apply { mkdirs() }
        val logcat = File(logDir, LAST_CRASH_LOGCAT_FILE).apply { writeText("old logcat") }
        val screenshot = File(logDir, LAST_CRASH_SCREENSHOT_FILE).apply { writeText("screenshot") }
        try {
            // An unrelated crash of yesterday left its logcat; this crash's own handler saved a screenshot.
            logcat.setLastModified(System.currentTimeMillis() - 20 * ONE_HOUR)
            startProcess(dir)
            crash(RuntimeException("boom"))
            assertTrue(startProcess(dir))
            val safeMode = showSafeMode(CrashSafeModeActivity.intent(app))
            try {
                safeMode.get().binding.sendReport.performClick()
                @Suppress("DEPRECATION")
                val email = shadowOf(safeMode.get()).nextStartedActivity.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
                @Suppress("DEPRECATION")
                val uris = email.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM)!!.map { it.toString() }
                assertEquals(uris.toString(), 2, uris.size)
                assertTrue(uris.toString(), uris.any { it.endsWith(LAST_CRASH_SCREENSHOT_FILE) })
            } finally {
                safeMode.close()
            }
        } finally {
            logcat.delete()
            screenshot.delete()
        }
    }

    @Test fun aStartTheUserClosedIsNotACrash() {
        val dir = tmp.newFolder("crash")
        // Swiped away during a long database migration.
        dieDuringDatabaseOpen(dir, android.app.ApplicationExitInfo.REASON_USER_REQUESTED)
        assertFalse(startProcess(dir))
        assertFalse(StartupCrashStore(dir).needsReport())
        assertFalse(File(dir, "pending.txt").exists())
    }

    /** The clocks of [timedStore]: a start at [wall], [uptime] ms after the device was switched on. */
    private var wall = 1_766_800_000_000L
    private var uptime = 50_000L
    private fun timedStore(dir: File) = StartupCrashStore(dir, { wall }, { uptime })
    private fun passTime(ms: Long) { wall += ms; uptime += ms }

    /** The record the next start makes of the start that left its breadcrumb in [dir]. */
    private fun nextStartsRecord(dir: File, details: (StartupCrashStore.Breadcrumb) -> String = { "details" }): String {
        timedStore(dir).onProcessStart(details)
        return File(dir, "pending.txt").readText()
    }

    @Test fun anUnfinishedStartTellsItsLastStepAndHowLongItHadRun() {
        val dir = tmp.newFolder("crash")
        timedStore(dir).apply {
            markPhase("application", sinceProcessStart = 80)
            passTime(5); markStep("sqlite")
            passTime(400); markStep("koin")
        }
        passTime(60_000) // The user tries again a minute later: not part of the dead start's time.
        val record = nextStartsRecord(dir)
        assertTrue(record, record.contains("startup phase 'application'"))
        assertTrue(record, record.contains("Last step: 'koin', begun 405 ms after the phase"))
        assertTrue(record, record.contains("sqlite 5, koin 405"))
        assertTrue(record, record.contains("80 ms after the process was created"))
        assertFalse("The breadcrumb is used up", File(dir, "breadcrumb.txt").exists())
    }

    @Test fun whereAndroidTellsWhenTheProcessEndedTheRecordSaysHowLongTheStartRan() {
        fun recordWithEnd(endedAfter: Long): String {
            val dir = tmp.newFolder()
            timedStore(dir).markPhase("application")
            val exit = StartupCrashStore.LastExit(StartupCrashStore.LastExit.Kind.UNCLEAR, "ANR", wall + endedAfter)
            timedStore(dir).onProcessStart({ "details" }, { exit })
            return File(dir, "pending.txt").readText()
        }
        assertTrue(recordWithEnd(7_300).contains("Android saw the process end 7300 ms after the phase began"))
        assertFalse("A clock that went back tells nothing", recordWithEnd(-5).contains("Android saw"))
    }

    @Test fun aClockChangeDuringTheStartDoesNotChangeItsDuration() {
        val dir = tmp.newFolder("crash")
        timedStore(dir).apply {
            markPhase("application")
            wall -= 86_400_000L
            uptime += 30
            markStep("koin")
        }
        assertTrue(nextStartsRecord(dir).contains("'koin', begun 30 ms after"))
    }

    @Test fun theFactsOfTheStartStayWithItsLaterPhases() {
        val dir = tmp.newFolder("crash")
        timedStore(dir).apply {
            markPhase("application")
            addFacts(listOf("Memory: 100 MB free\nof 1900 MB"))
            clearPhase()
            markPhase("startup-databases")
        }
        val breadcrumb = StartupCrashStore(dir).breadcrumb!!
        assertEquals("startup-databases", breadcrumb.phase)
        assertEquals("A fact is one line", listOf("Memory: 100 MB free of 1900 MB"), breadcrumb.facts)
        assertTrue("The steps of the finished phase are gone", breadcrumb.steps.isEmpty())
        assertTrue(nextStartsRecord(dir).contains("Memory: 100 MB free of 1900 MB"))
    }

    @Test fun aStepOutsideAPhaseLeavesNoBreadcrumb() {
        val dir = tmp.newFolder("crash")
        timedStore(dir).apply {
            markStep("too early")
            addFacts(listOf("too early"))
            markPhase("application")
            clearPhase()
            markStep("too late")
        }
        assertFalse("The finished start must not look unfinished", File(dir, "breadcrumb.txt").exists())
    }

    @Test fun aBreadcrumbOfAnOlderVersionStillReads() {
        val dir = tmp.newFolder("crash")
        File(dir, "breadcrumb.txt").writeText("startup-databases")
        assertEquals(
            StartupCrashStore.Breadcrumb("startup-databases"),
            StartupCrashStore(dir).breadcrumb,
        )
        val record = nextStartsRecord(dir)
        assertTrue(record, record.contains("did not finish startup phase 'startup-databases'"))
        assertFalse(record, record.contains("Last step"))
        assertEquals(1, StartupCrashStore(dir).readState().count)
    }

    @Test fun aBrokenBreadcrumbIsStillAnUnfinishedStart() {
        // Cut off in the middle of a line, values that are no numbers, unknown lines, a file of zeros (power loss).
        mapOf(
            "application\nstart 17668\nstep x koin\nstep 12\nstep 99999999999999999999 a\nfuture 1\n\nste" to "application",
            "\u0000\u0000\u0000" to "unknown",
            "application\u0000\nstep 7 koin" to "application",
        ).forEach { (content, phase) ->
            val dir = tmp.newFolder()
            File(dir, "breadcrumb.txt").writeText(content)
            assertEquals(phase, StartupCrashStore(dir).breadcrumb?.phase)
            assertTrue(nextStartsRecord(dir).contains("did not finish startup phase '$phase'"))
            assertEquals(1, StartupCrashStore(dir).readState().count)
        }
        val empty = tmp.newFolder()
        File(empty, "breadcrumb.txt").writeText("")
        assertNull(StartupCrashStore(empty).breadcrumb)
    }

    @Test fun detailsThatThrowDoNotLoseTheUnfinishedStart() {
        val dir = tmp.newFolder("crash")
        timedStore(dir).apply { markPhase("application"); markStep("koin") }
        val record = nextStartsRecord(dir) { throw NoSuchMethodError("no such call on this phone") }
        assertTrue(record, record.contains("'koin'"))
        assertTrue(record, record.contains("NoSuchMethodError"))
        assertEquals(1, StartupCrashStore(dir).readState().count)
        assertFalse("It must not be counted again", File(dir, "breadcrumb.txt").exists())
    }

    @Test fun anExitReasonThatThrowsDoesNotLoseTheUnfinishedStart() {
        val dir = tmp.newFolder("crash")
        timedStore(dir).markPhase("application")
        assertFalse(StartupCrashStore(dir).onProcessStart({ "details" }, { throw IllegalStateException("no exit") }))
        assertEquals(1, StartupCrashStore(dir).readState().count)
    }

    @Test fun aBreadcrumbThatCannotBeWrittenDoesNotStopTheGuard() {
        // The crash directory is a file: every write fails, as with a full disk.
        val notADir = tmp.newFile("crash")
        assertFalse(startProcess(notADir))
        StartupCrashGuard.markStep("koin")
        assertNotNull(StartupCrashGuard.store)
    }

    @Test fun afterAFailedFirstWriteNoStepTakesThePlaceOfThePhase() {
        // The file opens, but writing fails: a full disk. Space freed later must not let a step become the first line.
        org.junit.Assume.assumeTrue("Needs a device file on which every write fails", File("/dev/full").exists())
        val dir = tmp.newFolder("crash")
        java.nio.file.Files.createSymbolicLink(File(dir, "breadcrumb.txt").toPath(), File("/dev/full").toPath())
        val store = timedStore(dir)
        assertTrue(runCatching { store.markPhase("application") }.exceptionOrNull() is java.io.IOException)
        // No phase is in progress, so neither writes anything (a write would throw here).
        store.markStep("koin")
        store.addFacts(listOf("fact"))
    }

    /** Starts the guard with its handler, as a device does; gives the JVM's handler back. True when it was installed. */
    private fun startInstallsTheHandler(store: StartupCrashStore): Boolean {
        val original = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(null)
        return try {
            StartupCrashGuard.start(app, store, installHandler = true)
            Thread.getDefaultUncaughtExceptionHandler() is StartupCrashGuard.Handler
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original)
        }
    }

    @Test fun anErrorWhileWritingTheBreadcrumbNeitherStopsTheStartNorTheHandler() {
        var outOfMemory = true
        val store = StartupCrashStore(tmp.newFolder("crash"), { wall }, { if (outOfMemory) throw OutOfMemoryError("test") else uptime })
        assertTrue("The crash handler must be installed all the same", startInstallsTheHandler(store))
        StartupCrashGuard.markPhase(StartupCrashGuard.PHASE_DATABASES)
        outOfMemory = false
        StartupCrashGuard.markPhase(StartupCrashGuard.PHASE_DATABASES)
        outOfMemory = true
        StartupCrashGuard.markStep("koin")
        assertEquals(StartupCrashGuard.PHASE_DATABASES, store.phase)
    }

    @Test fun anUnfinishedStartThatCannotBeRecordedLeavesTheGuardWorkingForThisStart() {
        for (unwritable in listOf("pending.txt", "state.txt")) {
            val dir = tmp.newFolder()
            timedStore(dir).apply { markPhase("startup-databases"); markStep("old") }
            File(dir, unwritable).mkdir() // Every write to it fails, as on a full disk.
            val store = timedStore(dir)
            assertTrue("$unwritable: the crash handler must be installed", startInstallsTheHandler(store))
            assertEquals("$unwritable: this start has its own breadcrumb", StartupCrashGuard.PHASE_APPLICATION, store.phase)
        }
    }

    @Test fun theRecordSaysThatTheFactsAreOfTheProcessStartNotOfThePhaseThatDied() {
        val dir = tmp.newFolder("crash")
        timedStore(dir).apply {
            markPhase("application")
            addFacts(listOf("Process started for: the background"))
            clearPhase()
            markPhase("startup-databases")
        }
        val record = nextStartsRecord(dir)
        assertTrue(record, record.contains(
            "Noted once, when the process started (not when phase 'startup-databases' ended):\nProcess started for: the background\n",
        ))
    }

    /** Starts the guard as a device does, and keeps what the start writes into the breadcrumb after it is cleared. */
    class GuardedStartApplication : TestBibleApplication() {
        lateinit var keptBreadcrumb: File
        override fun attachBaseContext(newBase: Context) {
            val dir = File(newBase.filesDir, StartupCrashStore.DIR_NAME).apply { mkdirs() }
            keptBreadcrumb = File(dir, "kept.txt")
            java.nio.file.Files.createSymbolicLink(File(dir, "breadcrumb.txt").toPath(), keptBreadcrumb.toPath())
            StartupCrashGuard.start(newBase, StartupCrashStore(dir), installHandler = false)
            super.attachBaseContext(newBase)
        }
    }

    /** A step missing here would make a report name the step before it: a new part of the start gets its own step. */
    @Config(application = GuardedStartApplication::class)
    @Test fun theApplicationsStartMarksEachOfItsSteps() {
        val kept = ApplicationProvider.getApplicationContext<GuardedStartApplication>().keptBreadcrumb
        val dir = tmp.newFolder("crash")
        kept.copyTo(File(dir, "breadcrumb.txt"))
        val breadcrumb = StartupCrashStore(dir).breadcrumb!!
        assertEquals(StartupCrashGuard.PHASE_APPLICATION, breadcrumb.phase)
        assertEquals(
            listOf(
                "check-providers", "ui-locale", "content-providers", "reenabled-providers", "database-host", "compose",
                "temporary-files", "user-messages", "jsword-environment", "sqlite", "folders", "koin", "koin-services",
                "install-watcher", "activity-center", "upgrade-preferences", "progress-notifications", "night-mode",
                "notification-channels",
            ),
            breadcrumb.steps.map { it.name },
        )
        assertFalse("The finished start leaves no breadcrumb", File(kept.parentFile, "breadcrumb.txt").exists())
    }

    @Test fun theUnfinishedStartOfARealProcessTellsAboutTheDevice() {
        val dir = tmp.newFolder("crash")
        startProcess(dir)
        StartupCrashGuard.markStep("koin")
        StartupCrashGuard.resetForTest()
        startProcess(dir)
        val record = File(dir, "pending.txt").readText()
        listOf(
            "Last step: 'koin'", "ABIs: \\w", "process: (32|64)-bit", "Installed: first at \\d", "At the process start: version \\d",
            "Memory at the process start: \\d+ MB free of \\d+ MB", "Free storage at the process start: \\d+ MB",
            "Process started for: .*\\(process importance \\d+\\)",
        ).forEach { assertTrue("$it missing in: $record", Regex(it).containsMatchIn(record)) }
        assertFalse("No paths", record.contains(app.filesDir.path))
    }

    @Test fun theProcessImportanceTellsTheScreenFromTheBackground() {
        fun importance(value: Int) = StartupCrashGuard.startedFor(value)
        assertTrue(importance(android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND).startsWith("the screen"))
        assertTrue(importance(android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE).startsWith("the background"))
        assertTrue(importance(android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED).startsWith("the background"))
        assertTrue(importance(0).startsWith("unknown"))
        assertTrue(importance(android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE).startsWith("unknown"))
    }

    private val screen = android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    private val background = android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE

    /** A process of [importance] starts and dies in [phase] without a trace. True when it started in safe mode. */
    private fun startAndDie(
        dir: File, importance: Int, phase: String = StartupCrashGuard.PHASE_APPLICATION, exitReason: Int? = null,
    ): Boolean {
        val safeMode = startWithImportance(dir, importance)
        if (phase != StartupCrashGuard.PHASE_APPLICATION) StartupCrashGuard.markPhase(phase)
        StartupCrashGuard.resetForTest()
        if (exitReason != null) addExitReason(exitReason)
        return safeMode
    }

    private fun startWithImportance(dir: File, importance: Int): Boolean {
        val am = shadowOf(app.getSystemService(android.app.ActivityManager::class.java))
        am.setProcesses(listOf(
            android.app.ActivityManager.RunningAppProcessInfo(app.packageName, android.os.Process.myPid(), null)
                .also { it.importance = importance },
        ))
        try {
            return startProcess(dir)
        } finally {
            am.setProcesses(emptyList())
        }
    }

    private fun unfinishedStarts(dir: File) = File(dir, "pending.txt").readText().split("=== Unfinished start").size - 1

    @Config(sdk = [29])
    @Test fun backgroundStartsThatDiedForAnUnknownReasonAreReportedButDoNotOpenTheSafeMode() {
        val dir = tmp.newFolder("crash")
        assertFalse(startAndDie(dir, background))
        assertFalse(startAndDie(dir, background))
        assertFalse("No start for the screen has failed", startAndDie(dir, screen))
        assertEquals("Both are in the report", 2, unfinishedStarts(dir))
        assertTrue(File(dir, "pending.txt").readText().contains("Not counted for the safe mode"))
        assertNull("No crash is counted yet", StartupCrashStore(dir).firstCrashTime())

        assertFalse("One failed start for the screen is one ordinary crash", startAndDie(dir, screen))
        assertEquals(1, StartupCrashStore(dir).readState().count)
        assertTrue("The second one opens the safe mode", startWithImportance(dir, screen))
        assertEquals("The report has the background ones too", 4, unfinishedStarts(dir))
    }

    @Test fun aBackgroundStartWithoutAnExitRecordOnNewAndroidIsNotCountedEither() {
        val dir = tmp.newFolder("crash")
        repeat(2) { startAndDie(dir, background) }
        assertFalse(startWithImportance(dir, screen))
        assertEquals(2, unfinishedStarts(dir))
    }

    private fun assertTwoDeathsOpenTheSafeMode(
        importance: Int, phase: String = StartupCrashGuard.PHASE_APPLICATION, exitReason: Int? = null,
    ) {
        val dir = tmp.newFolder()
        assertFalse(startAndDie(dir, importance, phase, exitReason))
        assertFalse(startAndDie(dir, importance, phase, exitReason))
        assertTrue("importance $importance, phase $phase, exit reason $exitReason", startWithImportance(dir, screen))
        StartupCrashGuard.resetForTest()
    }

    @Config(sdk = [29])
    @Test fun startsForTheScreenThatDiedForAnUnknownReasonCount() = assertTwoDeathsOpenTheSafeMode(screen)

    @Config(sdk = [29])
    @Test fun startsOfAnUnknownKindThatDiedForAnUnknownReasonCount() =
        assertTwoDeathsOpenTheSafeMode(android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE)

    @Config(sdk = [29])
    @Test fun laterPhasesOfABackgroundStartCount() =
        assertTwoDeathsOpenTheSafeMode(background, phase = StartupCrashGuard.PHASE_DATABASES)

    @Test fun backgroundStartsThatEndedBySignalCount() =
        assertTwoDeathsOpenTheSafeMode(background, exitReason = android.app.ApplicationExitInfo.REASON_SIGNALED)

    @Test fun backgroundStartsThatEndedByAnAnrCount() =
        assertTwoDeathsOpenTheSafeMode(background, exitReason = android.app.ApplicationExitInfo.REASON_ANR)

    @Test fun backgroundStartsThatAndroidRecordedWithAnUnknownReasonCount() =
        assertTwoDeathsOpenTheSafeMode(background, exitReason = android.app.ApplicationExitInfo.REASON_UNKNOWN)

    @Test fun onlyTheApplicationPhaseOfABackgroundStartIsNotCounted() {
        val dir = tmp.newFolder("crash")
        File(dir, "breadcrumb.txt").writeText("startup-databases\nstart 1766800000000 80\norigin background\n")
        assertEquals(true, StartupCrashStore(dir).breadcrumb!!.startedInBackground)
        nextStartsRecord(dir)
        assertEquals(1, StartupCrashStore(dir).readState().count)
    }

    @Test fun aNativeCrashInABackgroundStartOpensTheSafeModeAtOnce() {
        val dir = tmp.newFolder("crash")
        startAndDie(dir, background, exitReason = android.app.ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertTrue(startWithImportance(dir, screen))
    }

    @Config(sdk = [29])
    @Test fun aJavaCrashInABackgroundStartOpensTheSafeModeAtOnce() {
        val dir = tmp.newFolder("crash")
        startWithImportance(dir, background)
        crash(RuntimeException("boom"))
        assertTrue(startWithImportance(dir, screen))
    }

    @Test fun onlyTheBreadcrumbsOwnFieldMakesItABackgroundStart() {
        // The English text of a fact, no value (cut off) or an unknown one: counted, as before.
        for (lines in listOf("fact Process started for: the background (process importance 300)", "origin", "origin backgr")) {
            val dir = tmp.newFolder()
            File(dir, "breadcrumb.txt").writeText("application\nstart 1766800000000 80\n$lines\n")
            assertNull(lines, StartupCrashStore(dir).breadcrumb!!.startedInBackground)
            nextStartsRecord(dir)
            assertEquals(lines, 1, StartupCrashStore(dir).readState().count)
        }
    }

    /** A background start dies now and the next start records it, uncounted. */
    private fun recordABackgroundDeath(dir: File) {
        timedStore(dir).apply { markPhase("application"); addFacts(listOf("first"), startedInBackground = true) }
        assertTrue(nextStartsRecord(dir).contains("first"))
        assertEquals(0, StartupCrashStore(dir).readState().count)
    }

    @Test fun anUncountedRecordExpiresAfterAnHour() {
        val dir = tmp.newFolder("crash")
        recordABackgroundDeath(dir)
        passTime(ONE_HOUR - 1)
        timedStore(dir).onProcessStart({ "details" })
        assertTrue("Within the hour it stays", File(dir, "pending.txt").exists())
        passTime(2)
        timedStore(dir).onProcessStart({ "details" })
        assertFalse(File(dir, "pending.txt").exists())
    }

    @Test fun anExpiredUncountedRecordIsNotInTheReportOfALaterCrash() {
        // No process start in between: the app that recorded it kept running until it crashed itself.
        val dir = tmp.newFolder("crash")
        recordABackgroundDeath(dir)
        passTime(5 * 24 * ONE_HOUR)
        timedStore(dir).recordCrash("main", RuntimeException("boom"), "details")
        val pending = File(dir, "pending.txt").readText()
        assertTrue(pending, pending.contains("boom"))
        assertFalse(pending, pending.contains("first"))
        assertEquals(1, StartupCrashStore(dir).readState().count)
        assertEquals("The hour runs from the counted crash", wall, StartupCrashStore(dir).firstCrashTime())
    }

    @Test fun anExpiredUncountedRecordIsNotInALaterBugReport() {
        // The app has run since it recorded the death; the user sends an ordinary bug report.
        val dir = tmp.newFolder("crash")
        recordABackgroundDeath(dir)
        StartupCrashGuard.start(app, timedStore(dir), installHandler = false)
        val report = { BugReport.createErrorText() }
        assertTrue("Within the hour it is in the report", report().contains("Unfinished start"))
        passTime(ONE_HOUR + 1)
        assertFalse(report().contains("Unfinished start"))
    }

    @Test fun anUncountedRecordWhoseTimeCannotBeWrittenIsNotKept() {
        val dir = tmp.newFolder("crash")
        timedStore(dir).apply { markPhase("application"); addFacts(listOf("first"), startedInBackground = true) }
        File(dir, "state.txt").mkdir()
        assertFalse(timedStore(dir).onProcessStart({ "details" }))
        assertFalse("It would never expire", File(dir, "pending.txt").exists())
    }

    @Test fun anExpiredUncountedRecordDoesNotTakeANewOneWithIt() {
        val dir = tmp.newFolder("crash")
        recordABackgroundDeath(dir)
        passTime(ONE_HOUR + 1)
        timedStore(dir).apply { markPhase("application"); addFacts(listOf("second"), startedInBackground = true) }
        val record = nextStartsRecord(dir)
        assertTrue(record, record.contains("second"))
        assertFalse(record, record.contains("first"))
        // The new record got a time of its own, so it expires too.
        passTime(ONE_HOUR + 1)
        timedStore(dir).onProcessStart({ "details" })
        assertFalse(File(dir, "pending.txt").exists())
    }

    /** A start for the screen dies now and the next start records it, counted. True when that one is in safe mode. */
    private fun recordAScreenDeath(dir: File): Boolean {
        timedStore(dir).apply { markPhase("application"); addFacts(emptyList(), startedInBackground = false) }
        return timedStore(dir).onProcessStart({ "details" })
    }

    @Test fun anUncountedRecordDoesNotMoveTheHourOfACountedOne() {
        val dir = tmp.newFolder("crash")
        assertFalse(recordAScreenDeath(dir))
        passTime(ONE_HOUR * 5 / 6)
        timedStore(dir).apply { markPhase("application"); addFacts(emptyList(), startedInBackground = true) }
        nextStartsRecord(dir)
        passTime(ONE_HOUR * 5 / 6)
        assertFalse("The hour runs from the first counted start", recordAScreenDeath(dir))
    }

    @Test fun theHourOfTheCountedRecordsDoesNotStartFromAnUncountedOne() {
        val dir = tmp.newFolder("crash")
        recordABackgroundDeath(dir)
        passTime(ONE_HOUR * 5 / 6)
        assertFalse(recordAScreenDeath(dir))
        passTime(ONE_HOUR / 3)
        assertTrue("Two counted starts within 20 minutes", recordAScreenDeath(dir))
    }

    @Test fun theUpdateIsPlacedBeforeOrAfterTheUnfinishedStart() {
        val start = 1_766_800_000_000L
        assertTrue(StartupCrashGuard.installedText(start - 90_000_000, start - 120_000, start).contains("last update 2 min before that start"))
        assertTrue(StartupCrashGuard.installedText(start - 90_000_000, start + 60_000, start).contains("after that start"))
        assertTrue(StartupCrashGuard.installedText(start - 60_000, start - 60_000, start).contains("not updated since"))
        assertTrue(StartupCrashGuard.installedText(start - 90_000_000, start - 120_000, null).contains("last update "))
    }

    @Test fun aSecondEntryDoesNotEndTheSafeModeProcess() {
        val dir = tmp.newFolder("crash")
        startProcess(dir)
        crash(RuntimeException("boom"))
        assertTrue(startProcess(dir))
        var exited = false
        CrashSafeModeActivity.exitProcess = { exited = true }
        val first = showSafeMode(CrashSafeModeActivity.intent(app))
        first.pause().stop() // Home
        // A widget or notification tap: its screen hands over to the safe mode again.
        val again = CrashSafeModeActivity.intent(app)
        assertEquals("A live safe-mode screen is reused, not cleared away", 0, again.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK)
        // On a device singleTask hands the intent to the live screen; a second instance (as here) must not end the
        // process either.
        val second = Robolectric.buildActivity(CrashSafeModeActivity::class.java, again).setup()
        // Even if the old one goes (the system clears it), the process the new one runs in stays.
        first.get().finish()
        first.destroy()
        assertFalse("The process must not end under the live safe-mode screen", exited)
        second.get().finish()
        second.pause().stop().destroy()
        assertTrue("The last one leaving ends the uninitialised process", exited)
    }

    @Test fun leavingTheSafeModeAfterSendingEndsItsProcess() {
        val dir = tmp.newFolder("crash")
        startProcess(dir)
        crash(RuntimeException("boom"))
        assertTrue(startProcess(dir))
        var exited = false
        CrashSafeModeActivity.exitProcess = { exited = true }
        val safeMode = showSafeMode(CrashSafeModeActivity.intent(app))
        safeMode.get().binding.sendReport.performClick()
        assertFalse(exited)
        safeMode.get().finish() // Back
        safeMode.pause().stop().destroy()
        assertTrue("The uninitialised process must not serve the next start", exited)
    }

    @Test fun withTheCalculatorOnThereIsNoSafeModeAndNoProviderIsSwitchedOff() {
        CommonUtils.realSharedPreferences.edit(commit = true) { putBoolean("show_calculator", true) }
        try {
            val dir = tmp.newFolder("crash")
            assertFalse(startProcess(dir))
            crash(RuntimeException("Unable to get provider androidx.startup.InitializationProvider: boom"))
            val provider = ComponentName(app.packageName, "androidx.startup.InitializationProvider")
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, app.packageManager.getComponentEnabledSetting(provider))
            assertFalse("Nothing may show before the PIN", startProcess(dir))
            // checkCrash offers it after the calculator.
            assertTrue(StartupCrashGuard.needsReport())
        } finally {
            CommonUtils.realSharedPreferences.edit(commit = true) { remove("show_calculator") }
        }
    }

    @Test fun theClassicCrashCheckKeepsTheCounterUntilTheUserAnswers() {
        CommonUtils.realSharedPreferences.edit(commit = true) {
            putInt("app-crashed-count", 2)
            putLong("app-crashed-time", System.currentTimeMillis() - 1000)
        }
        val dialogs = KoinJavaComponent.get<AppDialogController>(AppDialogController::class.java)
        val host = Robolectric.buildActivity(NavHostComposeActivity::class.java,
            NavHostComposeActivity.intentFor(app, NavRoutes.WELCOME)).setup()
        try {
            @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
            val job = GlobalScope.launch(Dispatchers.Main) { ErrorReportControl.checkCrash(host.get()) }
            shadowOf(Looper.getMainLooper()).idle()
            val pending = requireNotNull(dialogs.pending.value) { "checkCrash must offer the report" }
            assertEquals("Not reset while the question is open", 2, CommonUtils.realSharedPreferences.getInt("app-crashed-count", 0))
            dialogs.respond(pending.id, AppDialogResult.Cancel)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(job.isCompleted)
            assertEquals(0, CommonUtils.realSharedPreferences.getInt("app-crashed-count", -1))
        } finally {
            dialogs.cancelAll()
            host.close()
        }
    }
}
