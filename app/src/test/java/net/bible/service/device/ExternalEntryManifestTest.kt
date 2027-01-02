package net.bible.service.device

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import net.bible.android.TestBibleApplication
import net.bible.android.view.activity.base.ErrorActivity
import net.bible.android.view.activity.installzip.InstallZipComposeActivity
import net.bible.service.common.BuildVariant
import net.bible.service.device.speak.TextToSpeechNotificationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Check the merged variant manifest, not just intent filters (explicit intents bypass filters). */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [33])
class ExternalEntryManifestTest {
    private val app = ApplicationProvider.getApplicationContext<TestBibleApplication>()

    @Test fun moduleInstallerIsExternalOnlyInStandard() {
        val info = app.packageManager.getActivityInfo(ComponentName(app, InstallZipComposeActivity::class.java), 0)
        assertEquals(!BuildVariant.Appearance.isDiscrete, info.exported)
    }

    /** Only the app's own notification button starts it. */
    @Test fun errorReporterIsNeverExternal() {
        assertFalse(app.packageManager.getActivityInfo(ComponentName(app, ErrorActivity::class.java), 0).exported)
    }

    /** Its senders are the app's own explicit intents: the notification's buttons and the speech service. */
    @Test fun speechNotificationReceiverIsNeverExternal() {
        val receiver = ComponentName(app, TextToSpeechNotificationManager.NotificationReceiver::class.java)
        assertFalse(app.packageManager.getReceiverInfo(receiver, 0).exported)
    }

    /**
     * Every component that another app can reach, with the permission its caller needs. A new one fails here: export it
     * only with a reason, and check what it shows or does while the calculator is on.
     */
    @Test fun exportedComponentsAreExactlyTheListedOnes() {
        val expected = EXPORTED + (if (BuildVariant.Appearance.isDiscrete) emptyList() else EXPORTED_STANDARD) +
            // Google Play services are a dependency of every distribution channel but F-Droid (app/build.gradle.kts).
            (if (BuildVariant.DistributionChannel.isFdroid) emptyList() else EXPORTED_PLAY_SERVICES)
        assertEquals(
            expected.map { "${it.name} ${it.permission}" }.sorted().joinToString("\n"),
            exportedComponents().filterNot { entry -> TEST_AND_DEBUG_ONLY.any { entry.startsWith(it) } }.sorted().joinToString("\n"),
        )
    }

    private fun exportedComponents(): List<String> {
        val info = app.packageManager.getPackageInfo(app.packageName,
            PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or
                PackageManager.GET_PROVIDERS or PackageManager.MATCH_DISABLED_COMPONENTS)
        val found = info.activities.orEmpty().filter { it.exported }.map { "${it.name} ${it.permission}" } +
            info.receivers.orEmpty().filter { it.exported }.map { "${it.name} ${it.permission}" } +
            info.services.orEmpty().filter { it.exported }.map { "${it.name} ${it.permission}" } +
            info.providers.orEmpty().filter { it.exported }.map { "${it.name} ${it.readPermission} ${it.writePermission}" }
        // Each kind was really read, so that a missing entry means "not exported".
        assertTrue(info.activities!!.any { !it.exported } && info.receivers!!.any { !it.exported })
        assertTrue(info.services!!.any { !it.exported } && info.providers!!.any { !it.exported })
        return found
    }

    @Test fun standardShareToInstallRemainsResolvable() {
        val matches = app.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_SEND).setType("application/zip").addCategory(Intent.CATEGORY_DEFAULT),
            PackageManager.MATCH_DEFAULT_ONLY,
        )
        assertEquals(!BuildVariant.Appearance.isDiscrete,
            matches.any { it.activityInfo.name == InstallZipComposeActivity::class.java.name && it.activityInfo.exported })
    }

    private class Exported(val name: String, val permission: String?, @Suppress("unused") val reason: String)

    private companion object {
        val EXPORTED = listOf(
            Exported("net.bible.android.view.activity.Calculator", null,
                "launcher icon while religious symbols are hidden (always in discrete); starts StartupActivity, which asks for the PIN"),
            Exported("net.bible.service.device.speak.AndBibleMediaButtonReceiver", null,
                "the system sends headset buttons here; starts no speech in a process that has not opened the app while the calculator is on"),
            Exported("androidx.glance.appwidget.GlanceRemoteViewsService", "android.permission.BIND_REMOTEVIEWS",
                "the system reads the rows of a widget"),
            Exported("androidx.work.impl.background.systemjob.SystemJobService", "android.permission.BIND_JOB_SERVICE",
                "the system's job scheduler"),
            Exported("androidx.work.impl.diagnostics.DiagnosticsReceiver", "android.permission.DUMP", "adb only"),
            Exported("androidx.profileinstaller.ProfileInstallReceiver", "android.permission.DUMP", "adb only"),
        )

        val EXPORTED_PLAY_SERVICES = listOf(
            Exported("com.google.android.gms.auth.api.signin.RevocationBoundService",
                "com.google.android.gms.auth.api.signin.permission.REVOCATION_NOTIFICATION", "Google Play services only"),
        )

        private const val WIDGET = "the system sends widget updates here; it draws the widget and opens no screen"
        val EXPORTED_STANDARD = listOf(
            Exported("net.bible.android.activity.StartupActivity", null,
                "launcher icon and read.andbible.org links; asks for the PIN before anything opens"),
            Exported("net.bible.android.view.activity.installzip.InstallZipComposeActivity", null,
                "module files shared or opened from another app; asks for the PIN before it goes on"),
            Exported("net.bible.android.view.widget.VerseWidgetConfigActivity", null,
                "the home screen opens it to configure a Verse widget; asks for the PIN before its options are loaded"),
            Exported("net.bible.android.view.widget.VerseWidgetReceiver", null, WIDGET),
            Exported("net.bible.android.activity.SpeakWidgetManager\$SmallSpeakControlWidget", null, WIDGET),
            Exported("net.bible.android.activity.SpeakWidgetManager\$MiddleSpeakControlWidget", null, WIDGET),
            Exported("net.bible.android.activity.SpeakWidgetManager\$LargeSpeakControlWidget", null, WIDGET),
            Exported("net.bible.android.activity.SpeakWidgetManager\$SpeakTextControlWidget", null, WIDGET),
            Exported("net.bible.android.activity.SpeakWidgetManager\$SpeakBookmarkWidget", null, WIDGET),
        )

        /** Merged into debug and test builds only (ui-tooling, ui-test-manifest, androidx.test). */
        val TEST_AND_DEBUG_ONLY = listOf(
            "androidx.compose.ui.tooling.PreviewActivity ", "androidx.activity.ComponentActivity ",
            "androidx.test.core.app.InstrumentationActivityInvoker\$",
        )
    }
}
