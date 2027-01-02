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

package net.bible.android.view.activity

import android.app.Activity
import android.app.ActivityManager
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.activity.R
import net.bible.android.view.activity.base.damagedDataRecoveryIntent
import net.bible.android.view.activity.base.CrashSafeModeActivity
import net.bible.android.view.activity.base.firstTime
import net.bible.android.view.activity.discrete.CalculatorComposeActivity
import net.bible.android.view.activity.installzip.InstallZipEntryDecision
import net.bible.android.view.activity.installzip.installZipRedirectIntent
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.android.view.widget.VerseWidgetConfigActivity
import net.bible.android.view.widget.recoveryIntent
import net.bible.service.common.BuildVariant
import net.bible.service.common.CommonUtils
import net.bible.sharedcore.search.ReadingSearchRequest
import net.bible.test.assertOpensStartup
import net.bible.service.cloudsync.drivebrowser.AppLinkOAuthBrowser
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.bible.sharedcore.nav.NavRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAppTask
import org.robolectric.shadows.ShadowEnvironment
import org.robolectric.shadows.ShadowToast

/** Slice 8 E4 (spec §4 gate a): the boot handoff's two decisions, as plain functions. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class StartupHandoffTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun theStartRouteIsReadingOnlyWithAUsableBible() {
        assertEquals(NavRoutes.READING, startRouteForBoot(usable = true))
        assertEquals(NavRoutes.WELCOME, startRouteForBoot(usable = false))
    }

    /** Review Focus 2: a deep link on a fresh install must survive the Welcome. */
    @Test
    fun aDeepLinkCarriesOpenLinkAndReusesTheHostToEitherRoute() {
        val link = Intent(Intent.ACTION_VIEW, Uri.parse("https://read.andbible.org/Gen.1.1"))
        for (route in listOf(NavRoutes.READING, NavRoutes.WELCOME)) {
            val handoff = bootHandoffIntent(context, link, route)
            assertEquals(NavHostComposeActivity::class.java.name, handoff.component?.className)
            assertEquals(route, handoff.getStringExtra(NavHostComposeActivity.EXTRA_ROUTE))
            assertEquals("https://read.andbible.org/Gen.1.1", handoff.getStringExtra("openLink"))
            assertEquals(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP,
                handoff.flags and (Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            )
            assertFalse(handoff.flags and Intent.FLAG_ACTIVITY_MULTIPLE_TASK != 0)
        }
    }

    @Test
    fun aLauncherStartReusesTheTaskAndCarriesNoLink() {
        val handoff = bootHandoffIntent(context, Intent(Intent.ACTION_MAIN), NavRoutes.WELCOME)
        assertNull(handoff.getStringExtra("openLink"))
        assertEquals(
            Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP,
            handoff.flags and (Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
        assertFalse(handoff.flags and Intent.FLAG_ACTIVITY_MULTIPLE_TASK != 0)
    }

    @Test
    fun aRecentsRelaunchDoesNotReplayTheDeepLink() {
        val link = Intent(Intent.ACTION_VIEW, Uri.parse("https://read.andbible.org/Gen.1.1"))
            .addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        val handoff = bootHandoffIntent(context, link, NavRoutes.READING)
        assertNull(handoff.getStringExtra("openLink"))
        assertEquals(
            Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP,
            handoff.flags and (Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
    }

    private fun startedBy(launching: Intent, taskRoot: Boolean = true): Pair<Intent?, Boolean> {
        val startup = Robolectric.buildActivity(net.bible.android.activity.StartupActivity::class.java, launching)
        shadowOf(startup.get()).setIsTaskRoot(taskRoot)
        startup.create()
        return try {
            shadowOf(startup.get()).nextStartedActivity to startup.get().isFinishing
        } finally {
            startup.close()
        }
    }

    private val normalLauncher get() = net.bible.android.activity.StartupActivity::class.java

    /**
     * The first activity that a start with [launching] opens, past the recreate of the first start. Waits for it: after
     * the databases the start goes on asynchronously.
     */
    private fun firstStartedBy(launching: Intent, taskRoot: Boolean = true, pin: Boolean = false): Intent =
        withStart(launching, taskRoot, pin) { nextStarted(it) }

    private fun nextStarted(startup: Activity): Intent {
        val deadline = System.currentTimeMillis() + 30_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(startup).nextStartedActivity?.let { return it }
            check(System.currentTimeMillis() < deadline) { "nothing was started" }
            Thread.sleep(20)
        }
    }

    private fun <T> withStart(launching: Intent, taskRoot: Boolean, pin: Boolean, block: (Activity) -> T): T {
        val wasFirstTime = firstTime
        val storage = Environment.getExternalStorageState()
        firstTime = false
        ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED)
        CommonUtils.realSharedPreferences.edit().putBoolean("show_calculator", pin).commit()
        val startup = Robolectric.buildActivity(normalLauncher, launching)
        try {
            shadowOf(startup.get()).setIsTaskRoot(taskRoot)
            startup.create()
            return block(startup.get())
        } finally {
            startup.close()
            CommonUtils.realSharedPreferences.edit().remove("show_calculator").commit()
            ShadowEnvironment.setExternalStorageState(storage)
            firstTime = wasFirstTime
        }
    }

    private fun Intent.route() = getStringExtra(NavHostComposeActivity.EXTRA_ROUTE)

    private fun withBackupExtra(intent: Intent) = intent.putExtra(CrashSafeModeActivity.EXTRA_OPEN_BACKUP, true)

    private val verseLink = "https://read.andbible.org/John.3.16"

    /** #4176: with the calculator on, nothing of the app opens before the PIN. */
    @Test
    fun theBackupRequestDoesNotPassTheCalculator() {
        val starts = mapOf(
            "launcher" to (Intent(Intent.ACTION_MAIN) to true),
            "web link" to (view(verseLink).addCategory(Intent.CATEGORY_BROWSABLE) to false),
        )
        for ((source, start) in starts) {
            val first = firstStartedBy(withBackupExtra(start.first), taskRoot = start.second, pin = true)
            assertEquals(source, CalculatorComposeActivity::class.java.name, first.component?.className)
        }
    }

    /** The discrete flavour has the calculator always on. */
    @Test
    fun theBackupRequestDoesNotPassTheDiscreteCalculator() {
        org.junit.Assume.assumeTrue(BuildVariant.Appearance.isDiscrete)
        val first = firstStartedBy(withBackupExtra(Intent(Intent.ACTION_MAIN)))
        assertEquals(CalculatorComposeActivity::class.java.name, first.component?.className)
    }

    /** Only the crash safe mode asks for Backup: not a link from the web, and not a Recents relaunch. */
    @Test
    fun theBackupRequestIsIgnoredFromTheWebAndFromRecents() {
        org.junit.Assume.assumeFalse(BuildVariant.Appearance.isDiscrete)
        val starts = mapOf(
            "web address" to view(verseLink),
            "browsable" to Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_BROWSABLE),
            "selector" to Intent(Intent.ACTION_MAIN).apply { selector = view(verseLink) },
            "Recents" to Intent(Intent.ACTION_MAIN).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY),
        )
        for ((source, launching) in starts) {
            val first = firstStartedBy(withBackupExtra(launching), taskRoot = false)
            assertEquals(source, NavHostComposeActivity::class.java.name, first.component?.className)
            assertTrue("$source: ${first.route()}", first.route() in listOf(NavRoutes.READING, NavRoutes.WELCOME))
        }
    }

    @Test
    fun theSafeModeRestartOpensBackupFirst() {
        org.junit.Assume.assumeFalse(BuildVariant.Appearance.isDiscrete)
        val first = firstStartedBy(CrashSafeModeActivity.restartIntent(context, openBackup = true))
        assertEquals(NavRoutes.BACKUP, first.route())
    }

    @Test
    fun aRestartedWebLinkDoesNotCarryTheBackupRequest() {
        val restart = startedBy(withBackupExtra(view(verseLink))).first!!
        assertFalse(restart.hasExtra(CrashSafeModeActivity.EXTRA_OPEN_BACKUP))
    }

    /** The message names the app's sign-in: not under the calculator disguise, before the PIN. */
    @Test
    fun aStaleSignInRedirectSaysNothingUnderTheCalculator() {
        for (pin in listOf(true, false)) {
            ShadowToast.reset()
            firstStartedBy(view(redirect), taskRoot = false, pin = pin)
            // The discrete flavour has the calculator on whatever the preference says.
            val calculator = pin || BuildVariant.Appearance.isDiscrete
            assertEquals("calculator $pin", if (calculator) 0 else 1, ShadowToast.shownToastCount())
        }
    }

    /** The message of an interrupted sign-in waits for the PIN, also when the start is replaced by a launcher start. */
    @Test
    fun aStaleSignInRedirectIsReportedAfterThePin() {
        val onTop = view(redirect) to false
        val restarted = withCalculatorOn { startedBy(view(redirect)).first!! } to true
        for ((launching, taskRoot) in listOf(onTop, restarted)) for (result in listOf(Activity.RESULT_OK, Activity.RESULT_CANCELED)) {
            ShadowToast.reset()
            withStart(Intent(launching), taskRoot, pin = true) { startup ->
                val calculator = nextStarted(startup)
                assertEquals(CalculatorComposeActivity::class.java.name, calculator.component?.className)
                assertEquals("before the PIN", 0, ShadowToast.shownToastCount())
                shadowOf(startup).receiveResult(calculator, result, null)
                if (result == Activity.RESULT_OK) {
                    nextStarted(startup)
                    assertEquals(context.getString(R.string.google_drive_signin_interrupted), ShadowToast.getTextOfLatestToast())
                    assertEquals(1, ShadowToast.shownToastCount())
                } else {
                    shadowOf(Looper.getMainLooper()).idle()
                    assertTrue(startup.isFinishing)
                    assertEquals("no PIN", 0, ShadowToast.shownToastCount())
                }
            }
        }
    }

    private fun <T> withCalculatorOn(block: () -> T): T {
        CommonUtils.realSharedPreferences.edit().putBoolean("show_calculator", true).commit()
        try { return block() } finally { CommonUtils.realSharedPreferences.edit().remove("show_calculator").commit() }
    }

    /** A start that a browser or web view built may keep no web address; its category or selector tells it. */
    @Test
    fun aStartFromABrowserCannotChooseAScreen() {
        val install = NavRoutes.installZip(Intent.ACTION_SEND, listOf("https://example.org/module.zip"))
        val starts = mapOf(
            "browsable" to Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_BROWSABLE),
            "selector" to Intent(Intent.ACTION_MAIN).apply { selector = view(verseLink) },
        )
        for ((source, launching) in starts) {
            launching.putExtra(NavHostComposeActivity.EXTRA_ROUTE, install)
            assertEquals(source, NavRoutes.READING, bootHandoffIntent(context, launching, NavRoutes.READING).route())
        }
    }

    /** The app's own recovery start carries neither mark, whatever the screen was started with. */
    @Test
    fun theRecoveryStartIsNoBrowserStart() {
        org.junit.Assume.assumeFalse(BuildVariant.Appearance.isDiscrete)
        val screen = sharedFile(Intent.ACTION_VIEW).addCategory(Intent.CATEGORY_BROWSABLE)
            .apply { selector = view(verseLink) }
        val recovery = damagedDataRecoveryIntent(context, screen)
        assertNull(recovery.categories)
        assertNull(recovery.selector)
        assertEquals(screen.route(), afterRecovery(screen).route())
    }

    /**
     * #4450: Android only brings a task to the front, without starting anything, when the new intent equals (filterEquals)
     * the one the task was started with. A task started by a link must therefore not keep the link as its identity.
     */
    @Test
    fun aLinkThatStartsTheAppDoesNotBecomeTheIdentityOfTheTask() {
        val link = view("https://read.andbible.org/John.3.16")
        val (restart, finishing) = startedBy(link)
        assertNotNull("the link start must be restarted as a launcher start", restart)
        assertTrue(finishing)
        assertFalse("the same link must start the app again", restart!!.filterEquals(Intent(link).setComponent(restart.component)))
        // What the home screen sends: a tap on the icon then finds the task as after a normal start.
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(context.packageManager.getLaunchIntentForPackage(context.packageName)!!.component)
        assertTrue(restart.filterEquals(launcher))
        // CLEAR_TASK would reuse the task, and a reused task keeps the link as its identity (seen on API 36).
        val newTask = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        assertEquals("the restart gets a task of its own", newTask, restart.flags and (newTask or Intent.FLAG_ACTIVITY_CLEAR_TASK))

        val handoff = bootHandoffIntent(context, restart, NavRoutes.READING)
        assertEquals("https://read.andbible.org/John.3.16", handoff.getStringExtra("openLink"))
        val fromRecents = Intent(restart).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertNull(bootHandoffIntent(context, fromRecents, NavRoutes.READING).getStringExtra("openLink"))
    }

    /** A later link lands on top of the running app: a restart would leave the reading host behind in the old task. */
    @Test
    fun aLinkOnTopOfTheRunningAppIsNotRestarted() {
        val (restart, finishing) = startedBy(view("https://read.andbible.org/John.3.16"), taskRoot = false)
        assertNull(restart)
        assertFalse(finishing)
    }

    @Test
    fun aRestartNeverCarriesALinkFromRecentsOrASignInRedirect() {
        val fromRecents = view("https://read.andbible.org/John.3.16").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        for (launching in listOf(fromRecents, view(redirect))) {
            val (restart, _) = startedBy(launching)
            assertNull(bootHandoffIntent(context, restart, NavRoutes.READING).getStringExtra("openLink"))
            assertEquals(Intent.ACTION_MAIN, restart?.action)
        }
    }

    /** The app's other tasks as the system reports them; null is a task whose info cannot be read. */
    private fun withOtherTasks(vararg infos: ActivityManager.RecentTaskInfo?, block: () -> Unit) {
        val manager = shadowOf(context.getSystemService(ActivityManager::class.java))
        manager.setAppTasks(infos.map { info ->
            ShadowAppTask.newInstance().also { task -> info?.let { Shadow.extract<ShadowAppTask>(task).setTaskInfo(it) } }
        })
        try { block() } finally { manager.setAppTasks(emptyList()) }
    }

    @Suppress("DEPRECATION")
    private fun task(activities: Int, base: Class<*>) = ActivityManager.RecentTaskInfo().apply {
        taskId = OTHER_TASK
        persistentId = OTHER_TASK
        numActivities = activities
        baseActivity = ComponentName(context, base)
    }

    /** #4450: a restart would put a second reading host beside the one of the other task; the link goes there instead. */
    @Test
    fun aLinkIsNotRestartedWhileAnotherTaskOfTheAppLives() {
        for (base in listOf(NavHostComposeActivity::class.java, net.bible.android.activity.StartupActivity::class.java)) {
            withOtherTasks(task(1, base)) {
                val (restart, finishing) = startedBy(view("https://read.andbible.org/John.3.16"))
                assertNull("restarted beside a live ${base.simpleName}", restart)
                assertFalse(finishing)
            }
        }
    }

    /** An entry left in Recents has no activities. */
    @Test
    fun aTaskWithoutActivitiesDoesNotBlockTheRestart() = withOtherTasks(task(0, NavHostComposeActivity::class.java)) {
        assertNotNull(startedBy(view("https://read.andbible.org/John.3.16")).first)
    }

    /** The verse widget's configuration has a task of its own (empty taskAffinity) and never holds a reading host. */
    @Test
    fun theWidgetConfigurationDoesNotBlockTheRestart() = withOtherTasks(task(1, VerseWidgetConfigActivity::class.java)) {
        assertNotNull(startedBy(view("https://read.andbible.org/John.3.16")).first)
    }

    /** Unknown tasks count as live: the link still opens, only the restart is left out. */
    @Test
    fun aLinkIsNotRestartedWhenTheTasksCannotBeRead() = withOtherTasks(null) {
        val (restart, finishing) = startedBy(view("https://read.andbible.org/John.3.16"))
        assertNull(restart)
        assertFalse(finishing)
    }

    /** #4479: what starts the recovery question. */
    private fun recoveryStarts() = mapOf(
        "a screen" to damagedDataRecoveryIntent(context, null),
        "the notification" to shadowOf(CommonUtils.damagedDataRecoveryPendingIntent(context)).savedIntent,
        "a widget" to recoveryIntent(context),
    )

    @Test
    fun everyRecoveryStartIsDeclaredInTheManifest() {
        for (intent in recoveryStarts().values) assertOpensStartup(context, intent)
    }

    /** `changeAppIconAndName` disables the normal launcher name while the calculator icon is on, and the reverse. */
    @Test
    fun everyRecoveryStartResolvesWithTheCalculatorIcon() {
        org.junit.Assume.assumeFalse(BuildVariant.Appearance.isDiscrete)
        val pm = context.packageManager
        val normal = ComponentName(context.packageName, "net.bible.android.activity.StartupActivity")
        val calculator = ComponentName(context.packageName, "net.bible.android.view.activity.Calculator")
        pm.setComponentEnabledSetting(normal, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        pm.setComponentEnabledSetting(calculator, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        try {
            for ((source, intent) in recoveryStarts()) {
                assertEquals(source, calculator, intent.component)
                assertOpensStartup(context, intent)
            }
        } finally {
            for (name in listOf(normal, calculator)) {
                pm.setComponentEnabledSetting(name, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP)
            }
        }
    }

    /** What the reading host gets after the recovery question, when a screen started with [screen] met damaged data. */
    private fun afterRecovery(screen: Intent, route: String = NavRoutes.READING): Intent {
        val recovery = damagedDataRecoveryIntent(context, screen)
        val (restart, _) = startedBy(recovery)
        return bootHandoffIntent(context, restart ?: recovery, route)
    }

    @Test
    fun aLinkSurvivesTheRecovery() {
        val link = "https://read.andbible.org/John.3.16"
        val host = NavHostComposeActivity.intentFor(context, NavRoutes.READING).putExtra("openLink", link)
        for (screen in listOf(view(link), host)) {
            val handoff = afterRecovery(screen)
            assertEquals(link, handoff.getStringExtra("openLink"))
            assertEquals(NavRoutes.READING, handoff.getStringExtra(NavHostComposeActivity.EXTRA_ROUTE))
        }
    }

    private val file = Uri.parse("content://files/module.zip")

    private fun sharedFile(action: String, file: Uri = this.file): Intent {
        val original = Intent(action).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        original.clipData = ClipData.newRawUri("module", file)
        val decision = if (action == Intent.ACTION_VIEW) {
            original.setDataAndType(file, "application/zip")
            InstallZipEntryDecision.ConfirmThenEnqueue(file, action)
        } else {
            original.setType("application/zip").putExtra(Intent.EXTRA_STREAM, file)
            InstallZipEntryDecision.EnqueueNow(listOf(file), action)
        }
        return installZipRedirectIntent(original, context, decision)!!
    }

    /** A module file, shared or opened from a file manager: the install screen opens, and may still read the file. */
    @Test
    fun aSharedFileSurvivesTheRecovery() {
        org.junit.Assume.assumeFalse(BuildVariant.Appearance.isDiscrete)
        val onDisk = Uri.parse("file:///sdcard/module.zip")
        for ((action, file) in listOf(Intent.ACTION_VIEW to file, Intent.ACTION_SEND to file, Intent.ACTION_VIEW to onDisk))
        for (route in listOf(NavRoutes.READING, NavRoutes.WELCOME)) {
            val screen = sharedFile(action, file)
            val handoff = afterRecovery(screen, route)
            assertEquals(NavHostComposeActivity::class.java.name, handoff.component?.className)
            assertEquals(action, handoff.action)
            assertEquals(
                screen.getStringExtra(NavHostComposeActivity.EXTRA_ROUTE), handoff.getStringExtra(NavHostComposeActivity.EXTRA_ROUTE),
            )
            assertEquals(file, handoff.clipData?.getItemAt(0)?.uri)
            assertTrue("the grant travels", handoff.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertNull("a file is no Bible link", handoff.getStringExtra("openLink"))
        }
    }

    @Test
    fun aSearchSurvivesTheRecoveryOnceABibleIsUsable() {
        val search = NavRoutes.readingSearch(ReadingSearchRequest(query = "grace"))
        val screen = NavHostComposeActivity.intentFor(context, search)
        assertEquals(search, afterRecovery(screen).getStringExtra(NavHostComposeActivity.EXTRA_ROUTE))
        assertEquals(NavRoutes.WELCOME, afterRecovery(screen, NavRoutes.WELCOME).getStringExtra(NavHostComposeActivity.EXTRA_ROUTE))
    }

    /** The recovery start of a reading host that still holds an unopened link and a pending search: both go on. */
    @Test
    fun aLinkSurvivesTheRecoveryBesideASearch() {
        val link = "https://read.andbible.org/John.3.16"
        val search = NavRoutes.readingSearch(ReadingSearchRequest(query = "grace"))
        val screen = NavHostComposeActivity.intentFor(context, search).putExtra("openLink", link)
            .putExtra("anotherExtra", "not forwarded")
        val handoff = afterRecovery(screen)
        assertEquals(search, handoff.getStringExtra(NavHostComposeActivity.EXTRA_ROUTE))
        assertEquals(link, handoff.getStringExtra("openLink"))
        assertFalse(handoff.hasExtra("anotherExtra"))
    }

    /**
     * The link alias is BROWSABLE, and a browser's `intent:` link can add string extras: a tapped link must not choose a
     * screen. An install route with `SEND` would even skip the "do you want to install" question.
     */
    @Test
    fun aWebLinkOpensOnlyTheLink() {
        val install = NavRoutes.installZip(Intent.ACTION_SEND, listOf("https://example.org/module.zip"))
        val search = NavRoutes.readingSearch(ReadingSearchRequest(query = "grace"))
        val links = listOf("https://read.andbible.org/John.3.16", "HTTPS://read.andbible.org/John.3.16", "Http://read.andbible.org/John.3.16")
        for (url in links) for (route in listOf(install, search)) {
            val web = view(url).addCategory(Intent.CATEGORY_BROWSABLE).putExtra(NavHostComposeActivity.EXTRA_ROUTE, route)
            // As the root of its task the start is restarted; on top of the app it is handed off as it is.
            val restart = startedBy(web).first
            assertNotNull("$url $route: not restarted as a link start", restart)
            for (launching in listOf(web, restart!!)) {
                val handoff = bootHandoffIntent(context, launching, NavRoutes.READING)
                assertEquals("$url $route", NavRoutes.READING, handoff.getStringExtra(NavHostComposeActivity.EXTRA_ROUTE))
                assertEquals(url, handoff.getStringExtra("openLink"))
                assertNull(handoff.data)
            }
        }
    }

    /** StartupActivity is exported: a route that the reading host could not read would crash the app. */
    @Test
    fun aMalformedRouteIsIgnored() {
        val install = "documents/installZip"
        for (route in listOf(
            "reading/search?request=x", "reading/search", "$install?installUris=%25",
            // The reading host's navigation reads arguments by name, and any of a repeated one.
            "$install?xinstallUris=a&installUris=%25", "$install?installUris=a&installUris=%25",
            "$install?installUris=%25&installUris=a",
            // Alone, a ':' further on reads as the end of a scheme; behind the navigation's prefix it does not.
            "$install?installUris=%25&x=a:/b", "$install?installUris=%25&x=\n:/b",
        )) {
            val handoff = bootHandoffIntent(context, NavHostComposeActivity.intentFor(context, route), NavRoutes.READING)
            assertEquals(route, NavRoutes.READING, handoff.getStringExtra(NavHostComposeActivity.EXTRA_ROUTE))
        }
    }

    /**
     * No value means no files, as the reading host reads it; the app's own file picker route has none. An encoded name
     * is not the argument's name, to the navigation (`Uri.getQueryParameters`) either.
     */
    @Test
    fun anInstallRouteWithoutFilesIsTakenOver() {
        org.junit.Assume.assumeFalse(BuildVariant.Appearance.isDiscrete)
        val install = "documents/installZip"
        for (route in listOf(install, "$install?installUris", "$install?installUris=", "$install?xinstallUris=%25", "$install?install%55ris=%25")) {
            val handoff = bootHandoffIntent(context, NavHostComposeActivity.intentFor(context, route), NavRoutes.READING)
            // Rebuilt from what was read: the host never gets the string as it was sent.
            assertEquals(route, NavRoutes.installZip(), handoff.getStringExtra(NavHostComposeActivity.EXTRA_ROUTE))
        }
    }

    /** Rebuilding encodes again: a route that grows by it is nothing the app built, and could grow past an Intent's limit. */
    @Test
    fun anInstallRouteThatWouldGrowIsIgnored() {
        val route = "documents/installZip?installUris=" + "\u00e9".repeat(100)
        val handoff = bootHandoffIntent(context, NavHostComposeActivity.intentFor(context, route), NavRoutes.READING)
        assertEquals(NavRoutes.READING, handoff.getStringExtra(NavHostComposeActivity.EXTRA_ROUTE))
    }

    /** StartupActivity is exported: only a file to install and a search are taken over, and never from Recents. */
    @Test
    fun noOtherScreenIsReopened() {
        val settings = NavHostComposeActivity.intentFor(context, NavRoutes.BACKUP)
        assertEquals(NavRoutes.READING, afterRecovery(settings).getStringExtra(NavHostComposeActivity.EXTRA_ROUTE))
        val fromRecents = damagedDataRecoveryIntent(context, sharedFile(Intent.ACTION_SEND)).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertEquals(
            NavRoutes.READING,
            bootHandoffIntent(context, fromRecents, NavRoutes.READING).getStringExtra(NavHostComposeActivity.EXTRA_ROUTE),
        )
    }

    private companion object {
        const val OTHER_TASK = 4711
    }

    private val redirect = "https://read.andbible.org/oauth2/drive?code=c&state=s"
    private fun view(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url))

    @Test
    fun oauthRedirectIsNotHandedOffAsLink() {
        for (route in listOf(NavRoutes.READING, NavRoutes.WELCOME)) {
            assertNull(bootHandoffIntent(context, view(redirect), route).getStringExtra("openLink"))
        }
    }

    @Test
    fun verseLinkStillHandedOff() {
        val handoff = bootHandoffIntent(context, view("https://read.andbible.org/John.3.16"), NavRoutes.READING)
        assertEquals("https://read.andbible.org/John.3.16", handoff.getStringExtra("openLink"))
    }

    @Test
    fun routeDeliversToPendingAttempt() = runTest {
        val signIn = async { AppLinkOAuthBrowser(openUrl = {}).authorize { "https://accounts.google.com/?r=$it" } }
        runCurrent()
        assertEquals(OAuthRedirectOutcome.DELIVERED, routeOAuthRedirect(view(redirect)))
        assertEquals(redirect, signIn.await())
    }

    @Test
    fun routeWithoutPendingIsStale() {
        assertEquals(OAuthRedirectOutcome.STALE, routeOAuthRedirect(view(redirect)))
    }

    @Test
    fun routeFromHistoryIsIgnored() = runTest {
        val signIn = async {
            runCatching { AppLinkOAuthBrowser(openUrl = {}, timeoutMs = 10_000).authorize { "https://accounts.google.com/?r=$it" } }
        }
        runCurrent()
        val replay = view(redirect).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertEquals(OAuthRedirectOutcome.FROM_HISTORY, routeOAuthRedirect(replay))
        assertFalse(signIn.isCompleted)
        assertTrue(signIn.await().isFailure) // times out (virtual time), not completed by the replay
    }

    @Test
    fun nonViewIntentIsNotARedirect() {
        assertEquals(OAuthRedirectOutcome.NOT_A_REDIRECT, routeOAuthRedirect(Intent(Intent.ACTION_MAIN)))
        assertEquals(OAuthRedirectOutcome.NOT_A_REDIRECT, routeOAuthRedirect(Intent(Intent.ACTION_SEND, Uri.parse(redirect))))
        assertEquals(OAuthRedirectOutcome.NOT_A_REDIRECT, routeOAuthRedirect(view("https://read.andbible.org/John.3.16")))
        assertEquals(OAuthRedirectOutcome.NOT_A_REDIRECT, routeOAuthRedirect(null))
    }
}
