/*
 * Copyright (c) 2022-2022 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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
package net.bible.android.view.activity.installzip

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.view.activity.discrete.CalculatorComposeActivity
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.service.common.CommonUtils
import net.bible.sharedcore.nav.NavRoutes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** #4176: with the calculator on, a shared or opened file goes on to the install screen only after the PIN. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class InstallZipPinTest {
    private val file = Uri.parse("content://com.example.files/doc/module.zip")
    private val otherFile = Uri.parse("content://com.example.files/doc/other.zip")

    @Before fun calculatorOn() { CommonUtils.realSharedPreferences.edit().putBoolean("show_calculator", true).commit() }
    private val screens = mutableListOf<ActivityController<InstallZipComposeActivity>>()

    @After fun closeAndTurnTheCalculatorOff() {
        screens.forEach { it.close() }
        CommonUtils.realSharedPreferences.edit().remove("show_calculator").commit()
    }

    /** A share as a sender builds it; with the same type, two of them differ only in what Android does not compare. */
    private fun shareIntent(file: Uri): Intent {
        val intent = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, file)
            .setClass(ApplicationProvider.getApplicationContext(), InstallZipComposeActivity::class.java)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData.newRawUri("module", file)
        return intent
    }

    /** Opens the entry in the task of the app that shares, unless [taskRoot]. */
    private fun open(intent: Intent, taskRoot: Boolean = false): ActivityController<InstallZipComposeActivity> {
        val controller = Robolectric.buildActivity(InstallZipComposeActivity::class.java, intent).also { screens += it }
        shadowOf(controller.get()).setIsTaskRoot(taskRoot)
        return controller.create().start()
    }

    private fun share(file: Uri) = open(shareIntent(file))

    /** The request code with which the calculator, and nothing else, was started. */
    private fun calculatorRequest(activity: Activity): Int {
        val started = shadowOf(activity).nextStartedActivityForResult
        assertEquals(CalculatorComposeActivity::class.java.name, started.intent.component?.className)
        // Robolectric lists the same start here too.
        assertEquals(started.intent, shadowOf(activity).nextStartedActivity)
        assertNull("nothing else is started", shadowOf(activity).nextStartedActivity)
        assertFalse("waits for the answer", activity.isFinishing)
        return started.requestCode
    }

    private fun answer(activity: Activity, requestCode: Int, result: Int) {
        ReflectionHelpers.callInstanceMethod<Any?>(
            Activity::class.java, activity, "dispatchActivityResult",
            ClassParameter.from(String::class.java, null), ClassParameter.from(Int::class.javaPrimitiveType, requestCode),
            ClassParameter.from(Int::class.javaPrimitiveType, result), ClassParameter.from(Intent::class.java, null),
            ClassParameter.from(String::class.java, "test"),
        )
    }

    private fun assertForwarded(file: Uri, activity: Activity) {
        val started = shadowOf(activity).nextStartedActivity
        assertEquals(NavHostComposeActivity::class.java.name, started?.component?.className)
        assertEquals(NavRoutes.installZip(Intent.ACTION_SEND, listOf(file.toString())), started.getStringExtra(NavHostComposeActivity.EXTRA_ROUTE))
        assertEquals("the file travels, which is what grants it again", file, started.clipData?.getItemAt(0)?.uri)
        assertTrue(started.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue(activity.isFinishing)
    }

    @Test fun theFileGoesOnAfterThePin() {
        val activity = share(file).get()
        answer(activity, calculatorRequest(activity), Activity.RESULT_OK)
        assertForwarded(file, activity)
    }

    @Test fun withoutThePinNothingIsStarted() {
        val activity = share(file).get()
        answer(activity, calculatorRequest(activity), Activity.RESULT_CANCELED)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertTrue(activity.isFinishing)
    }

    /** A recreation, or the death of the process, while the calculator is open: its answer comes to the new instance. */
    @Test fun aRecreatedScreenWaitsForTheSameAnswer() {
        for (result in listOf(Activity.RESULT_OK, Activity.RESULT_CANCELED)) {
            val first = share(file)
            val request = calculatorRequest(first.get())
            val state = android.os.Bundle()
            first.saveInstanceState(state)
            val again = Robolectric.buildActivity(InstallZipComposeActivity::class.java, first.get().intent).also { screens += it }
                .also { shadowOf(it.get()).setIsTaskRoot(true) }.create(state).start().get()
            assertNull("the calculator is not started twice", shadowOf(again).nextStartedActivity)
            assertFalse(again.isFinishing)
            answer(again, request, result)
            if (result == Activity.RESULT_OK) assertForwarded(file, again)
            else assertNull(shadowOf(again).nextStartedActivity)
            assertTrue(again.isFinishing)
        }
    }

    /**
     * Android only brings a task to the front, delivering nothing, when a new intent equals (filterEquals) the one the task
     * was started with. The PIN would then install the earlier file.
     */
    @Test fun aShareThatStartsItsOwnTaskDoesNotBecomeItsIdentity() {
        val first = open(shareIntent(file), taskRoot = true).get()
        val restart = shadowOf(first).nextStartedActivity!!
        assertEquals(InstallZipComposeActivity::class.java.name, restart.component?.className)
        assertTrue(first.isFinishing)
        assertFalse("the next share is delivered", restart.filterEquals(shareIntent(otherFile)))
        val second = shadowOf(open(shareIntent(file), taskRoot = true).get()).nextStartedActivity!!
        assertFalse("also a later start of this kind", restart.filterEquals(second))
        val ownTask = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        assertEquals(ownTask, restart.flags and ownTask)

        val again = open(restart, taskRoot = true).get()
        answer(again, calculatorRequest(again), Activity.RESULT_OK)
        assertForwarded(file, again)
    }

    /**
     * A task that stays in Recents after the entry is gone carries the label "Install Bible Module", which gives the
     * calculator disguise away. The system removes a document task once its last activity finishes, whether the PIN was
     * refused or the install screen was closed, and keeps it listed while the PIN is waited for.
     */
    @Test fun theOwnTaskLeavesRecentsWhenItEnds() {
        val restart = shadowOf(open(shareIntent(file), taskRoot = true).get()).nextStartedActivity!!
        assertTrue(restart.flags and Intent.FLAG_ACTIVITY_NEW_DOCUMENT != 0)
        assertEquals(0, restart.flags and Intent.FLAG_ACTIVITY_RETAIN_IN_RECENTS)
        assertEquals(0, restart.flags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
    }

    @Test fun aSenderThatKeepsTheShareOutOfRecentsStillDoes() {
        val hidden = shareIntent(file).addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        val restart = shadowOf(open(hidden, taskRoot = true).get()).nextStartedActivity!!
        assertTrue(restart.flags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS != 0)
    }

    @Test fun aSecondShareAsksForItself() {
        val first = share(file).get()
        val firstRequest = calculatorRequest(first)
        val second = share(otherFile).get()
        answer(second, calculatorRequest(second), Activity.RESULT_OK)
        assertForwarded(otherFile, second)
        assertNull("the first still waits", shadowOf(first).nextStartedActivity)
        assertFalse(first.isFinishing)
        answer(first, firstRequest, Activity.RESULT_CANCELED)
        assertNull(shadowOf(first).nextStartedActivity)
    }
}
