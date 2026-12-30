package net.bible.sharedui.navigation

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** #4411: the size a long book name gets in the full-screen chooser. */
@OptIn(ExperimentalTestApi::class)
class GridFittingStyleTest {
    private val style = TextStyle(fontSize = 20.sp, lineHeight = 24.sp, letterSpacing = 0.sp)

    private fun sizeOf(name: String, roomFor: String): Float {
        var size = 0f
        runComposeUiTest {
            setContent {
                val measurer = rememberTextMeasurer()
                val width = measurer.measure(roomFor, style, density = Density(1f)).size.width
                size = measurer.fittingStyle(name, style, width, 100, Density(1f)).fontSize.value
            }
        }
        return size
    }

    @Test fun aWordThatDoesNotFitShrinks() {
        assertTrue(sizeOf("Deuteronomy", roomFor = "Deutero") < 20f)
    }

    /** Scripts without spaces wrap between characters, so two lines at full size show the whole name. */
    @Test fun aNameWithoutSpacesThatWrapsKeepsItsSize() {
        assertEquals(20f, sizeOf("帖撒羅尼迦前書", roomFor = "帖撒羅尼迦"))
        assertEquals(20f, sizeOf("เธสะโลนิกา", roomFor = "เธสะโลนิ"))
    }
}
