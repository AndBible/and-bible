package net.bible.sharedui.reading.host.slots

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.View
import android.view.Window
import android.view.WindowManager.LayoutParams
import android.widget.FrameLayout
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import net.bible.sharedui.R

/** Own the native window so its animation policy is installed before Android adds it. */
@Composable
internal actual fun GridChooserDialog(
    disableAnimations: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit,
) {
    val host = LocalView.current
    val parentComposition = rememberCompositionContext()
    val latestContent = rememberUpdatedState(content)
    val latestDismiss = rememberUpdatedState(onDismissRequest)
    val dialog = remember(host, parentComposition) {
        // Keep the host's dialog styling, but do not let PhoneWindow install a floating decor
        // that replaces MATCH_PARENT with a theme-constrained wrap-content window.
        val dialogTheme = TypedValue()
        host.context.theme.resolveAttribute(android.R.attr.dialogTheme, dialogTheme, true)
        val themedHost = if (dialogTheme.resourceId != 0) {
            ContextThemeWrapper(host.context, dialogTheme.resourceId)
        } else host.context
        ComponentDialog(themedHost, R.style.AbGridChooserWindow).apply {
            setCanceledOnTouchOutside(false)
            setOnCancelListener { latestDismiss.value() }
            val window = checkNotNull(window)
            window.requestFeature(Window.FEATURE_NO_TITLE)
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            WindowCompat.setDecorFitsSystemWindows(window, false)
            window.setLayout(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            window.addFlags(LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_INSET_DECOR)
            val attributes = window.attributes
            if (Build.VERSION.SDK_INT >= 28) {
                @Suppress("InlinedApi") // The constant is compiled in; an API 28-29 framework only stores the number.
                attributes.layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            if (Build.VERSION.SDK_INT >= 30) {
                attributes.fitInsetsSides = 0
                attributes.fitInsetsTypes = 0
            }
            window.attributes = attributes
            val hostFlags = (host.rootView.layoutParams as? LayoutParams)?.flags ?: 0
            if (hostFlags and LayoutParams.FLAG_SECURE != 0) {
                window.addFlags(LayoutParams.FLAG_SECURE)
            }
            val frame = object : FrameLayout(context), DialogWindowProvider {
                override val window = window
            }
            frame.setViewTreeViewModelStoreOwner(host.findViewTreeViewModelStoreOwner())
            frame.addView(ComposeView(context).apply {
                id = View.generateViewId()
                layoutDirection = host.layoutDirection
                setParentCompositionContext(parentComposition)
                setContent {
                    Box(Modifier.fillMaxSize().semantics { dialog() }) { latestContent.value() }
                }
            }, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            setContentView(frame)
            // Installing the decor reloads contrast enforcement from the window theme.
            window.configureChooserSystemBars()
        }
    }
    val window = checkNotNull(dialog.window)
    val defaultAnimation = remember(dialog) { window.attributes.windowAnimations }

    DisposableEffect(dialog) {
        window.setWindowAnimations(if (disableAnimations) 0 else defaultAnimation)
        dialog.show()
        onDispose { dialog.dismiss() }
    }
    SideEffect {
        val animation = if (disableAnimations) 0 else defaultAnimation
        if (window.attributes.windowAnimations != animation) window.setWindowAnimations(animation)
    }
}

@Suppress("DEPRECATION") // Android 15+ enforces edge-to-edge without these window colours.
private fun Window.configureChooserSystemBars() {
    // Android 15+ still adds a contrast scrim in three-button navigation unless opted out.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        isStatusBarContrastEnforced = false
        isNavigationBarContrastEnforced = false
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) return
    clearFlags(LayoutParams.FLAG_TRANSLUCENT_STATUS or LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
    addFlags(LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    statusBarColor = Color.TRANSPARENT
    // Android 6-7 can only draw light navigation buttons, even over a light chooser surface.
    navigationBarColor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Color.TRANSPARENT else Color.BLACK
}
