package net.bible.android.view.compose.dialog

import android.app.Dialog
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.window.DialogProperties
import net.bible.android.TEST_SDK
import net.bible.sharedui.components.AbModalBottomSheet
import net.bible.sharedui.components.dialog.AbDialogButton
import net.bible.sharedui.components.dialog.AbDialogShell
import net.bible.sharedui.components.dialog.DialogButtonRole
import net.bible.sharedui.theme.AbTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * #4202: sheets and dialogs are their own windows, so the activity never sees their Esc. The key goes to the dialog
 * window's callback, which must treat an unconsumed plain Esc as the dialog's Back.
 */
@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// API 35: the platform's own Esc fallback (a BACK) is not what is under test; see the sheet tests.
@Config(sdk = [35], application = android.app.Application::class)
class EscapeClosesDialogTest {
    @get:Rule val compose = createComposeRule()

    private fun key(action: Int, code: Int = KeyEvent.KEYCODE_ESCAPE, meta: Int = 0, flags: Int = 0): KeyEvent {
        val t = SystemClock.uptimeMillis()
        return KeyEvent(t, t, action, code, 0, meta, 0, 0, flags, 0)
    }

    private fun Dialog.press(code: Int = KeyEvent.KEYCODE_ESCAPE, meta: Int = 0) {
        window!!.callback.dispatchKeyEvent(key(KeyEvent.ACTION_DOWN, code, meta))
        window!!.callback.dispatchKeyEvent(key(KeyEvent.ACTION_UP, code, meta))
        compose.waitForIdle()
    }

    private fun showSheet(onDismiss: () -> Unit) = compose.setContent {
        AbTheme { AbModalBottomSheet(onDismissRequest = onDismiss) { Text("sheet body") } }
    }

    private fun showDialog(properties: DialogProperties = DialogProperties(), onDismiss: () -> Unit) = compose.setContent {
        AbTheme {
            AbDialogShell(
                onDismissRequest = onDismiss,
                buttons = { AbDialogButton("OK", DialogButtonRole.Confirm, onClick = {}) },
                content = { Text("dialog body") },
                properties = properties,
            )
        }
    }

    @Test
    fun escDismissesModalBottomSheet() {
        var dismissed = 0
        showSheet { dismissed++ }
        compose.onNodeWithText("sheet body")
        ShadowDialog.getLatestDialog().press()
        // The sheet slides out first, then reports the dismiss.
        compose.waitUntil(5_000) { dismissed > 0 }
        assertEquals(1, dismissed)
    }

    @Test
    fun escDismissesDialogShell() {
        var dismissed = 0
        showDialog { dismissed++ }
        ShadowDialog.getLatestDialog().press()
        assertEquals(1, dismissed)
    }

    @Test
    fun escHonoursDismissOnBackPressFalse() {
        var dismissed = 0
        showDialog(DialogProperties(dismissOnBackPress = false)) { dismissed++ }
        ShadowDialog.getLatestDialog().press()
        assertEquals(0, dismissed)
    }

    @Test
    fun otherKeyDoesNotDismissDialog() {
        var dismissed = 0
        showDialog { dismissed++ }
        ShadowDialog.getLatestDialog().press(code = KeyEvent.KEYCODE_A)
        assertEquals(0, dismissed)
    }

    /** A view in the dialog that uses Esc itself (a text field, a key handler) keeps it: no dismiss. */
    @Test
    fun escConsumedByTheDialogsViewsDoesNotDismiss() {
        var dismissed = 0
        var seen = 0
        val focus = FocusRequester()
        compose.setContent {
            AbTheme {
                AbDialogShell(
                    onDismissRequest = { dismissed++ },
                    buttons = { AbDialogButton("OK", DialogButtonRole.Confirm, onClick = {}) },
                    content = {
                        Box(
                            Modifier.size(40.dp).focusRequester(focus).focusable().onPreviewKeyEvent {
                                if (it.key == Key.Escape) { seen++; true } else false
                            },
                        )
                        LaunchedEffect(Unit) { focus.requestFocus() }
                    },
                )
            }
        }
        compose.waitForIdle()
        ShadowDialog.getLatestDialog().press()
        assertEquals("sanity: the view saw the Esc", true, seen > 0)
        assertEquals(0, dismissed)
    }

    @Test
    fun ctrlEscDoesNotDismissSheet() {
        var dismissed = 0
        showSheet { dismissed++ }
        ShadowDialog.getLatestDialog().press(meta = KeyEvent.META_CTRL_ON)
        assertEquals(0, dismissed)
    }

    @Test
    fun keyUpWithoutKeyDownAndCancelledKeyUpDoNotDismiss() {
        var dismissed = 0
        showDialog { dismissed++ }
        val cb = ShadowDialog.getLatestDialog().window!!.callback
        cb.dispatchKeyEvent(key(KeyEvent.ACTION_UP))
        cb.dispatchKeyEvent(key(KeyEvent.ACTION_DOWN))
        cb.dispatchKeyEvent(key(KeyEvent.ACTION_UP, flags = KeyEvent.FLAG_CANCELED))
        compose.waitForIdle()
        assertEquals(0, dismissed)
    }

    @Test
    fun repeatedKeyDownGivesOneDismiss() {
        var dismissed = 0
        showDialog { dismissed++ }
        val cb = ShadowDialog.getLatestDialog().window!!.callback
        repeat(3) { cb.dispatchKeyEvent(key(KeyEvent.ACTION_DOWN)) }
        cb.dispatchKeyEvent(key(KeyEvent.ACTION_UP))
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }
}
