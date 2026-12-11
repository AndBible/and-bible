package net.bible.sharedui.components

import android.view.KeyEvent
import android.view.Window
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider

@Composable
actual fun EscapeClosesDialog() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = generateSequence(view.parent) { it.parent }
            .filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
        val original = window?.callback
        if (window == null || original == null) return@DisposableEffect onDispose {}
        val wrapper = EscapeBackWindowCallback(original, window::superDispatchKeyEvent) {
            // The owner hangs on the dialog's content view, not on the decor view above it.
            (view.findViewTreeOnBackPressedDispatcherOwner() ?: window.decorView.findViewTreeOnBackPressedDispatcherOwner())
                ?.onBackPressedDispatcher?.onBackPressed()
        }
        window.callback = wrapper
        onDispose {
            // Restore only if nobody wrapped on top of us meanwhile.
            if (window.callback === wrapper) window.callback = original
        }
    }
}

/**
 * Window callback that answers a plain Esc the dialog's views did not consume ([viewsDispatch] is the window's
 * `superDispatchKeyEvent`: a text field or a Compose key handler that uses Esc keeps it). Key-down is taken, a
 * completed key-up runs [back]. The [delegate] (the Dialog) never sees such an Esc, so a release that would turn it
 * into a fallback BACK cannot press Back a second time. Every other key goes to [delegate] as before.
 */
internal class EscapeBackWindowCallback(
    private val delegate: Window.Callback,
    private val viewsDispatch: (KeyEvent) -> Boolean,
    private val back: () -> Unit,
) : Window.Callback by delegate {
    private var escapeDown = false

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_ESCAPE || !event.hasNoModifiers()) return delegate.dispatchKeyEvent(event)
        if (viewsDispatch(event)) {
            escapeDown = false
            return true
        }
        when (event.action) {
            KeyEvent.ACTION_DOWN -> escapeDown = true
            KeyEvent.ACTION_UP -> {
                val pressed = escapeDown
                escapeDown = false
                if (pressed && !event.isCanceled) back()
            }
        }
        return true
    }
}
