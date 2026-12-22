package net.bible.sharedui.reading.host.slots

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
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
        ComponentDialog(host.context).apply {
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
