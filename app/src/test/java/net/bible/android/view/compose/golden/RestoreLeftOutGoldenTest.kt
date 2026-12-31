package net.bible.android.view.compose.golden

import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeFontScaleOption
import com.github.takahirom.roborazzi.RoborazziComposeOption
import net.bible.android.TEST_SDK
import net.bible.android.control.backup.leftOutSectionsRequest
import net.bible.android.platform.AndroidCoreStrings
import net.bible.service.db.ALL_DB_FILENAMES
import net.bible.sharedcore.ui.dialog.ShownDialog
import net.bible.sharedui.components.AppDialogHost
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** #4414: the production requests of a restore that has to leave out some or all sections, drawn by the production host. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [TEST_SDK], application = android.app.Application::class)
class RestoreLeftOutGoldenTest {
    private val strings get() = AndroidCoreStrings(RuntimeEnvironment.getApplication())
    private val titles get() = ALL_DB_FILENAMES.map { strings.databaseTitle(it) }
    private val ax5 = listOf<RoborazziComposeOption>(RoborazziComposeFontScaleOption(3f))

    @Composable private fun Dialog(canContinue: Boolean, newer: List<String>, damaged: List<String> = emptyList()) = AppDialogHost(
        shown = ShownDialog(1, leftOutSectionsRequest(strings, canContinue, newer, damaged)),
        permission = null, onRespond = { _, _ -> }, onPermissionChoice = {}, onPermissionDismiss = {}, onOpenExternal = {},
    )

    @Test fun some_matrix() = captureMatrix("RestoreLeftOut", "some", heightDp = 640) { Dialog(true, titles.take(1)) }

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "ar")
    fun some_rtl() = captureRtl("RestoreLeftOut", "some", heightDp = 640) { Dialog(true, titles.take(1)) }

    @Test fun someAx5() =
        captureGolden("RestoreLeftOut", "someAx5", GoldenMode.LIGHT, heightDp = 640, captureOptions = ax5) { Dialog(true, titles.take(1)) }

    @Test fun someNewerSomeDamaged() =
        captureMatrix("RestoreLeftOut", "newerAndDamaged", heightDp = 640) { Dialog(true, titles.take(2), titles.subList(2, 3)) }

    @Test fun all_matrix() = captureMatrix("RestoreLeftOut", "all", heightDp = 640) { Dialog(false, titles) }
}
