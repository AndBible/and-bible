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

    private fun share(file: Uri): ActivityController<InstallZipComposeActivity> {
        val intent = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, file)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData.newRawUri("module", file)
        return Robolectric.buildActivity(InstallZipComposeActivity::class.java, intent).also { screens += it }.create().start()
    }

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
                .create(state).start().get()
            assertNull("the calculator is not started twice", shadowOf(again).nextStartedActivity)
            assertFalse(again.isFinishing)
            answer(again, request, result)
            if (result == Activity.RESULT_OK) assertForwarded(file, again)
            else assertNull(shadowOf(again).nextStartedActivity)
            assertTrue(again.isFinishing)
        }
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
