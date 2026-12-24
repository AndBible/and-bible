package net.bible.sharedui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import net.bible.sharedui.theme.LocalDisableAnimations
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class VolumeVerticalScrollTest {
    @Test
    fun oneVolumePageMovesByTheViewportRatherThanTheContentHeight() = runSkikoComposeUiTest(
        size = Size(400f, 600f), density = Density(1f),
    ) {
        val registry = VolumeScrollRegistry()
        val state = ScrollState(initial = 0)
        setContent {
            CompositionLocalProvider(
                LocalVolumeScrollRegistry provides registry,
                LocalDisableAnimations provides true,
            ) {
                Column(Modifier.width(200.dp).height(300.dp).volumeVerticalScroll(state)) {
                    repeat(20) { Spacer(Modifier.height(60.dp)) }
                }
            }
        }
        waitForIdle()
        runBlocking { assertTrue(registry.scrollPage(down = true)) }
        val distance = runOnIdle { state.value }
        assertTrue(distance in 240..285, "one volume page moved $distance px in a 300 px viewport")
    }
}
