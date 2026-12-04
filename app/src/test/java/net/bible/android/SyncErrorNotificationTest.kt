package net.bible.android

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import net.bible.android.control.activity.ActivityKind
import net.bible.android.control.event.UserMessages
import net.bible.android.view.activity.base.CurrentActivityHolder
import net.bible.android.view.activity.nav.NavHostComposeActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    private fun postAndGet(kind: ActivityKind): android.app.Notification {
        val saved = CurrentActivityHolder.liveActivitiesForTest()
        CurrentActivityHolder.forgetActivitiesForTest()
        try {
            manager.cancelAll()
            UserMessages.errorNotification("Could not sign in", showReportButton = false, background = true, kind = kind)
            ShadowLooper.idleMainLooper()
            return shadowOf(manager).allNotifications.single()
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

    /** With the calculator disguise on, the tap goes through the PIN gate like every other notification tap. */
    @Test fun withTheCalculatorOnTheTapGoesThroughThePinGate() {
        val prefs = net.bible.service.common.CommonUtils.realSharedPreferences
        val previous = prefs.getBoolean("show_calculator", false)
        prefs.edit().putBoolean("show_calculator", true).commit()
        try {
            val intent = shadowOf(postAndGet(ActivityKind.SYNC).contentIntent).savedIntent
            assertNull("no direct route past the PIN", intent.getStringExtra(NavHostComposeActivity.EXTRA_ROUTE))
            assertEquals(android.content.Intent.ACTION_MAIN, intent.action)
        } finally {
            prefs.edit().putBoolean("show_calculator", previous).commit()
        }
    }

    @Test fun otherBackgroundErrorsKeepNoContentIntent() {
        val kind = ActivityKind.entries.first { it != ActivityKind.SYNC }
        assertNull(postAndGet(kind).contentIntent)
    }
}
