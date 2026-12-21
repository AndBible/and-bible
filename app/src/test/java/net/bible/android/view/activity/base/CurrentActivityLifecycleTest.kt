package net.bible.android.view.activity.base

import android.os.Bundle
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class CurrentActivityLifecycleTest {
    open class ProbeActivity : ActivityBase() {
        override val doNotInitializeApp = true
        override val allowThemeChange = false
        override val disableBaseSetupUi = true
    }

    class FinishOnCreateActivity : ProbeActivity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            finish()
        }
    }

    @Test
    fun destroyWithoutStopReleasesActivityFinishedInOnCreate() {
        val controller = Robolectric.buildActivity(FinishOnCreateActivity::class.java).create()
        val activity = controller.get()
        try {
            assertTrue(activity.isFinishing)
            assertSame(activity, CurrentActivityHolder.currentActivity)
        } finally {
            controller.destroy()
        }

        assertNull(CurrentActivityHolder.currentActivity)
        assertEquals(null to false, CurrentActivityHolder.currentActivityChanges.value)
    }

    @Test
    fun destroyingNonCurrentActivityDoesNotClearCurrentOrLeaveAStaleFallback() {
        val older = Robolectric.buildActivity(ProbeActivity::class.java).create()
        val current = Robolectric.buildActivity(ProbeActivity::class.java).create()
        try {
            // A covered host can be activated again before it has stopped (for example, on resume).
            CurrentActivityHolder.activate(older.get())
            CurrentActivityHolder.activate(current.get())
            older.destroy()
            assertSame(current.get(), CurrentActivityHolder.currentActivity)
            assertEquals(current.get() to true, CurrentActivityHolder.currentActivityChanges.value)
        } finally {
            current.destroy()
        }

        assertNull(CurrentActivityHolder.currentActivity)
    }

    @Test
    fun destroyAfterStopDoesNotEmitBackgroundAgain() {
        val positions = mutableListOf<AppPosition>()
        val subscription = CurrentActivityHolder.appPositionChanges.subscribe { positions += it }
        try {
            Robolectric.buildActivity(ProbeActivity::class.java).create().start().stop().destroy()
            assertEquals(listOf(AppPosition.FOREGROUND, AppPosition.BACKGROUND), positions)
        } finally {
            subscription.cancel()
        }
    }
}
