package net.bible.android

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import net.bible.android.control.activity.ActivityKind
import net.bible.android.control.event.UserMessage
import net.bible.android.control.event.UserMessages
import net.bible.android.view.activity.base.CurrentActivityHolder
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.service.common.BuildVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * #4266 review: a background sync error (a sign-in that needs the user) is a system notification on Android; the docs
 * say tapping it opens the sync settings. It had no content intent, so tapping it did nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class SyncErrorNotificationTest {
    private val app: BibleApplication = ApplicationProvider.getApplicationContext()
    private val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /**
     * Posts a background error and returns the one notification it made. Standard flavour only: the discrete flavour
     * posts no error notification at all (see [theDiscreteFlavourPostsNoErrorNotification]).
     */
    private fun postAndGet(kind: ActivityKind): android.app.Notification {
        assumeFalse("the discrete flavour posts no error notification", BuildVariant.Appearance.isDiscrete)
        return post(kind).single()
    }

    private fun post(kind: ActivityKind, showReportButton: Boolean = false): List<android.app.Notification> {
        val saved = CurrentActivityHolder.liveActivitiesForTest()
        CurrentActivityHolder.forgetActivitiesForTest()
        try {
            manager.cancelAll()
            UserMessages.errorNotification("Could not sign in", showReportButton = showReportButton, background = true, kind = kind)
            ShadowLooper.idleMainLooper()
            return shadowOf(manager).allNotifications
        } finally {
            CurrentActivityHolder.restoreActivitiesForTest(saved)
        }
    }

    @Test fun tappingABackgroundSyncErrorOpensTheSyncSettings() {
        val notification = postAndGet(ActivityKind.SYNC)
        val pending = notification.contentIntent
        assertNotNull("tapping must open something", pending)
        val intent = shadowOf(pending).savedIntent
        assertEquals(NavHostComposeActivity::class.java.name, intent.component?.className)
        assertEquals(net.bible.sharedcore.nav.NavRoutes.SYNC_SETTINGS, intent.getStringExtra(NavHostComposeActivity.EXTRA_ROUTE))
        assertTrue("marked as a notification tap (resume lock)", intent.getBooleanExtra(net.bible.service.device.EXTRA_FROM_NOTIFICATION, false))
    }

    /**
     * With the calculator disguise on, the tap goes through the PIN gate like every other notification tap. Reads the
     * content intent directly, so it also runs in the discrete flavour (which posts no error notification).
     */
    @Test fun withTheCalculatorOnTheTapGoesThroughThePinGate() {
        val prefs = net.bible.service.common.CommonUtils.realSharedPreferences
        val previous = prefs.getBoolean("show_calculator", false)
        prefs.edit().putBoolean("show_calculator", true).commit()
        try {
            val message = UserMessage.ErrorNotification("Could not sign in", null, showReportButton = false,
                background = true, kind = ActivityKind.SYNC)
            val intent = shadowOf(app.syncErrorContentIntent(message)).savedIntent
            assertNull("no direct route past the PIN", intent.getStringExtra(NavHostComposeActivity.EXTRA_ROUTE))
            assertEquals(android.content.Intent.ACTION_MAIN, intent.action)
        } finally {
            prefs.edit().putBoolean("show_calculator", previous).commit()
        }
    }

    private fun <T> withCalculator(on: Boolean, block: () -> T): T {
        val prefs = net.bible.service.common.CommonUtils.realSharedPreferences
        val previous = prefs.getBoolean("show_calculator", false)
        prefs.edit().putBoolean("show_calculator", on).commit()
        try { return block() } finally { prefs.edit().putBoolean("show_calculator", previous).commit() }
    }

    /** #4176: the button opens the report screen, which has no PIN gate of its own. */
    @Test fun theReportButtonIsLeftOutWhileTheCalculatorIsOn() {
        assumeFalse("the discrete flavour posts no error notification", BuildVariant.Appearance.isDiscrete)
        val buttons = listOf(false, true).map { calculator ->
            withCalculator(calculator) { post(ActivityKind.OTHER, showReportButton = true).single().actions?.size ?: 0 }
        }
        assertEquals(listOf(1, 0), buttons)
    }

    /** A notification from before the calculator was turned on still has its button. */
    @Test fun theReportScreenClosesWhileTheCalculatorIsOn() = withCalculator(true) {
        val wasInitialized = net.bible.service.common.CommonUtils.initialized
        net.bible.service.common.CommonUtils.initialized = false
        val screen = org.robolectric.Robolectric.buildActivity(net.bible.android.view.activity.base.ErrorActivity::class.java)
        try {
            assertTrue(screen.create().get().isFinishing)
            org.junit.Assert.assertFalse("the app is not opened", net.bible.service.common.CommonUtils.initialized)
        } finally {
            screen.close()
            net.bible.service.common.CommonUtils.initialized = wasInitialized
        }
    }

    @Test fun otherBackgroundErrorsKeepNoContentIntent() {
        val kind = ActivityKind.entries.first { it != ActivityKind.SYNC }
        assertNull(postAndGet(kind).contentIntent)
    }

    /** A notification would name the app the disguise hides, so the discrete flavour shows none. */
    @Test fun theDiscreteFlavourPostsNoErrorNotification() {
        assumeTrue(BuildVariant.Appearance.isDiscrete)
        assertTrue(post(ActivityKind.SYNC).isEmpty())
    }
}
