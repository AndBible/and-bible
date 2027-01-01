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

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.android.view.widget.VerseWidgetConfigActivity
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
