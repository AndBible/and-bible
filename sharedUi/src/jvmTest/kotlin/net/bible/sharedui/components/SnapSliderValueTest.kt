package net.bible.sharedui.components

import kotlin.test.Test
import kotlin.test.assertEquals

class SnapSliderValueTest {
    private val range = 0f..300f

    @Test fun snapsToNearestFive() {
        assertEquals(100, snapSliderValue(102.4f, 5, range))
        assertEquals(105, snapSliderValue(102.6f, 5, range))
        assertEquals(85, snapSliderValue(86f, 5, range))
    }

    @Test fun clampsToRangeEnds() {
        assertEquals(0, snapSliderValue(-10f, 5, range))
        assertEquals(300, snapSliderValue(299f, 5, range))
        assertEquals(300, snapSliderValue(400f, 5, range))
    }

    @Test fun stepOneKeepsPlainRounding() {
        assertEquals(103, snapSliderValue(102.6f, 1, range))
    }
}
