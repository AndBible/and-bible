package net.bible.sharedui.reading.host.slots

import android.content.Context
import android.graphics.Point
import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

@Composable
internal actual fun isPhoneScreen(): Boolean {
    // Read so that a fold or a move to another display asks again.
    val density = LocalConfiguration.current.densityDpi / 160f
    return LocalContext.current.shortestScreenSidePx() < 600 * density
}

private fun Context.shortestScreenSidePx(): Int {
    val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val bounds = windowManager.maximumWindowMetrics.bounds
        if (!bounds.isEmpty) return minOf(bounds.width(), bounds.height())
    }
    val size = Point()
    @Suppress("DEPRECATION")
    windowManager.defaultDisplay.getRealSize(size)
    return minOf(size.x, size.y)
}

/**
 * Read from the host's own window, not from Compose: `containerSize` can keep the size from before a rotation (#4220),
 * and below API 30 the host's decor consumes the insets, so Compose sees no system bars while the sheet's window has them.
 */
@Composable
internal actual fun sheetOfferedHeightPx(): Int {
    LocalConfiguration.current // a rotation asks again
    val view = LocalView.current
    val bars = ViewCompat.getRootWindowInsets(view)
        ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
    val height = view.rootView.height
    return if (bars == null || height <= 0) composeWindowOfferedHeightPx() else height - bars.top - bars.bottom
}
