package net.bible.sharedui.reading.host.slots

import android.content.Context
import android.graphics.Point
import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

@Composable
internal actual fun isPhoneScreen(): Boolean {
    // Read so that a fold or a move to another display asks again.
    val density = LocalConfiguration.current.densityDpi / 160f
    return LocalContext.current.shortestScreenSidePx() < 600 * density
}

private fun Context.shortestScreenSidePx(): Int {
    val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        return windowManager.maximumWindowMetrics.bounds.run { minOf(width(), height()) }
    }
    val size = Point()
    @Suppress("DEPRECATION")
    windowManager.defaultDisplay.getRealSize(size)
    return minOf(size.x, size.y)
}
