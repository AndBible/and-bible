package net.bible.sharedui.components

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import net.bible.sharedui.components.dialog.AbDialogShell
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Issue #4335: a closing layer must lose its hover actions before it starts closing, and only its own.
 * The UIKit side ([LayerHoverPort] on iOS) is faked; what is tested is which handles are silenced and when.
 */
@OptIn(ExperimentalTestApi::class)
class LayerHoverGuardTest {
    private class FakePort : LayerHoverPort {
        val handles = linkedSetOf<Any>("main scene")
        val log = mutableListOf<String>()
        override fun hoverHandles(): Set<Any> = handles.toSet()
        override fun silence(handle: Any) { log += "silenced $handle" }
        override fun restore(handle: Any) { log += "restored $handle" }
    }

    /** Stands in for a `Dialog`: attaches its recognizer when created, closes in its own `onDispose`. */
    @Composable
    private fun FakeLayer(port: FakePort, name: String) {
        remember { port.handles += name }
        DisposableEffect(Unit) {
            onDispose {
                port.log += "closed $name"
                port.handles -= name
            }
        }
    }

    @Test
    fun closingSilencesOnlyTheLayersOwnRecognizerBeforeTheLayerCloses() = runComposeUiTest {
        val port = FakePort()
        var showFirst by mutableStateOf(true)
        var showSecond by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalLayerHoverPort provides port) {
                if (showFirst) {
                    val before = rememberLayerHoverSnapshot()
                    FakeLayer(port, "first")
                    SilenceLayerHoverOnClose(before)
                }
                if (showSecond) {
                    val before = rememberLayerHoverSnapshot()
                    FakeLayer(port, "second")
                    SilenceLayerHoverOnClose(before)
                }
            }
        }
        waitForIdle()
        assertEquals(emptyList(), port.log)

        showSecond = false
        waitForIdle()
        assertEquals(listOf("silenced second", "closed second"), port.log)

        port.log.clear()
        showFirst = false
        waitForIdle()
        assertEquals(listOf("silenced first", "closed first"), port.log, "the main scene's recognizer is never silenced")
    }

    // A Material dropdown keeps its popup while it animates out and reuses it when reopened in that time: the reopened
    // menu gets that recognizer's hover back. Another host's closing layer, still attached, is never restored.
    @Test
    fun reopeningDuringTheExitAnimationRestoresOnlyTheReusedRecognizer() = runComposeUiTest {
        val port = FakePort()
        var expanded by mutableStateOf(true)
        var popupPresent by mutableStateOf(true)
        var otherClosing by mutableStateOf(false)
        setContent {
            CompositionLocalProvider(LocalLayerHoverPort provides port) {
                if (otherClosing) FakeLayer(port, "other") // silenced below, still animating out
                val history = rememberLayerHoverHistory()
                val before = if (expanded) rememberLayerHoverSnapshot(history) else emptySet()
                if (popupPresent) FakeLayer(port, "menu")
                if (expanded) SilenceLayerHoverOnClose(before, history)
            }
        }
        waitForIdle()
        expanded = false // the popup stays while its exit animation runs
        waitForIdle()
        assertEquals(listOf("silenced menu"), port.log)

        port.log.clear()
        otherClosing = true
        waitForIdle()
        port.silence("other")
        expanded = true // reopened before the popup went: the same popup is reused
        waitForIdle()
        assertEquals(listOf("silenced other", "restored menu"), port.log)

        port.log.clear()
        expanded = false
        popupPresent = false
        waitForIdle()
        assertEquals(listOf("silenced menu", "closed menu"), port.log)

        port.log.clear()
        expanded = true // a fresh popup: nothing left to restore
        popupPresent = true
        waitForIdle()
        assertEquals(emptyList(), port.log)
    }

    // A host that makes a NEW layer while its old one is still closing must not give the closing one its hover back:
    // cancelling it when its view goes would call into Compose again (the #4335 crash).
    @Test
    fun aNewLayerWhileTheOldOneClosesLeavesTheOldOneSilenced() = runComposeUiTest {
        val port = FakePort()
        var expanded by mutableStateOf(true)
        var oldPresent by mutableStateOf(true)
        var newPresent by mutableStateOf(false)
        setContent {
            CompositionLocalProvider(LocalLayerHoverPort provides port) {
                val history = rememberLayerHoverHistory()
                val before = if (expanded) rememberLayerHoverSnapshot(history) else emptySet()
                if (oldPresent) FakeLayer(port, "old")
                if (newPresent) FakeLayer(port, "new")
                if (expanded) SilenceLayerHoverOnClose(before, history)
            }
        }
        waitForIdle()
        expanded = false
        waitForIdle()
        assertEquals(listOf("silenced old"), port.log)

        port.log.clear()
        expanded = true
        newPresent = true
        waitForIdle()
        assertEquals(emptyList(), port.log, "the closing layer stays silenced")
        oldPresent = false
        waitForIdle()
        assertEquals(listOf("closed old"), port.log)
    }

    @Test
    fun abDialogShellSilencesTheRecognizerItsDialogBrought() = runComposeUiTest {
        // The real Dialog creates its layer between the shell's snapshot (first query) and its guard (second query).
        val port = object : LayerHoverPort {
            var queries = 0
            val silenced = mutableListOf<Any>()
            override fun hoverHandles(): Set<Any> = if (queries++ == 0) setOf("main scene") else setOf("main scene", "dialog")
            override fun silence(handle: Any) { silenced += handle }
        }
        var show by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalLayerHoverPort provides port) {
                if (show) AbDialogShell(onDismissRequest = {}, buttons = {}, content = { Text("body") })
            }
        }
        waitForIdle()
        assertEquals(emptyList(), port.silenced)
        show = false
        waitForIdle()
        assertEquals(listOf<Any>("dialog"), port.silenced)
    }
}
