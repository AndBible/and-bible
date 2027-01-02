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
package net.bible.android.view.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.view.activity.discrete.CalculatorComposeActivity
import net.bible.service.common.CommonUtils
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

/** #4176: with the calculator on, the options of a Verse widget (labels, Bibles) are loaded only after the PIN. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class VerseWidgetConfigPinTest {
    private val app = ApplicationProvider.getApplicationContext<TestBibleApplication>()
    private val wasInitialized = CommonUtils.initialized
    private lateinit var screen: ActivityController<VerseWidgetConfigActivity>

    @Before fun newProcessWithAWidget() {
        shadowOf(AppWidgetManager.getInstance(app)).addBoundWidget(WIDGET, AppWidgetProviderInfo().apply {
            provider = ComponentName(app, VerseWidgetReceiver::class.java)
        })
        CommonUtils.initialized = false
    }

    @After fun restore() {
        if (::screen.isInitialized) screen.close() // not when a test is skipped
        CommonUtils.realSharedPreferences.edit().remove("show_calculator").commit()
        CommonUtils.initialized = wasInitialized
    }

    private fun open(calculator: Boolean, widget: Int = WIDGET) {
        CommonUtils.realSharedPreferences.edit().putBoolean("show_calculator", calculator).commit()
        screen = Robolectric.buildActivity(VerseWidgetConfigActivity::class.java,
            Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget)).create()
        if (!screen.get().isFinishing) screen.start().resume()
    }

    private val activity get() = screen.get()

    /** The options come from the opened app, on a worker thread. */
    private fun optionsLoaded(): Boolean {
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (activity.optionsLoaded) return true
            if (!CommonUtils.initialized) return false
            Thread.sleep(20)
        }
        return false
    }

    private fun calculatorStarted(): Intent? = shadowOf(activity).nextStartedActivity
        ?.also { assertEquals(CalculatorComposeActivity::class.java.name, it.component?.className) }

    private fun assertLockedAndAsking(): Intent {
        val calculator = calculatorStarted()
        assertTrue("the PIN is asked", calculator != null)
        assertFalse(optionsLoaded())
        return calculator!!
    }

    @Test fun theOptionsAreLoadedAfterThePin() {
        open(calculator = true)
        val calculator = assertLockedAndAsking()
        assertFalse("the app is not opened", CommonUtils.initialized)
        shadowOf(activity).receiveResult(calculator, Activity.RESULT_OK, null)
        assertTrue(optionsLoaded())
        assertFalse(activity.isFinishing)
    }

    @Test fun withoutThePinTheWidgetIsNotPlaced() {
        open(calculator = true)
        shadowOf(activity).receiveResult(assertLockedAndAsking(), Activity.RESULT_CANCELED, null)
        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
        assertFalse(CommonUtils.initialized)
    }

    @Test fun rotationAfterThePinDoesNotAskAgain() {
        open(calculator = true)
        shadowOf(activity).receiveResult(assertLockedAndAsking(), Activity.RESULT_OK, null)
        assertTrue(optionsLoaded())
        screen.recreate()
        assertNull(calculatorStarted())
        assertTrue(optionsLoaded())
    }

    @Test fun rotationDuringThePinDoesNotAskTwice() {
        open(calculator = true)
        assertLockedAndAsking()
        screen.recreate()
        assertNull(calculatorStarted())
        assertFalse(optionsLoaded())
    }

    /** Like the app's other screens. */
    @Test fun leavingTheScreenLocksItAgain() {
        open(calculator = true)
        shadowOf(activity).receiveResult(assertLockedAndAsking(), Activity.RESULT_OK, null)
        assertTrue(optionsLoaded())
        screen.pause().stop()
        assertFalse(activity.optionsLoaded)
        screen.restart().start()
        assertTrue("the PIN is asked again", calculatorStarted() != null)
        assertFalse(activity.optionsLoaded)
    }

    @Test fun anotherWidgetIdClosesWithoutTheCalculator() {
        open(calculator = true, widget = WIDGET + 1)
        assertTrue(activity.isFinishing)
        assertNull(calculatorStarted())
    }

    @Test fun withTheCalculatorOffNoPinIsAsked() {
        org.junit.Assume.assumeFalse(net.bible.service.common.BuildVariant.Appearance.isDiscrete)
        open(calculator = false)
        assertTrue(optionsLoaded())
        assertNull(calculatorStarted())
    }

    private companion object { const val WIDGET = 77 }
}
