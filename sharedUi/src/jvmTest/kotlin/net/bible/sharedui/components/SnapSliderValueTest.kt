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

    // Ties: Kotlin roundToInt rounds half toward +infinity, so a raw value exactly halfway between two
    // multiples goes to the larger one. This is the documented rule; do not "fix" it to banker's rounding.
    @Test fun halfWayTiesRoundUp() {
        assertEquals(105, snapSliderValue(102.5f, 5, range))
        assertEquals(100, snapSliderValue(97.5f, 5, range))
        assertEquals(10, snapSliderValue(7.5f, 5, range))
        assertEquals(5, snapSliderValue(2.5f, 5, range))
    }

    // Multiples are measured from 0, but the range start is not a snap target: with 3..103 and step 5
    // the lowest reachable value is 5, and 3 can never be produced by a drag.
    @Test fun rangeNotStartingAtZeroClampsOnBothEnds() {
        val shifted = 3f..103f
        assertEquals(5, snapSliderValue(3f, 5, shifted))
        assertEquals(5, snapSliderValue(-50f, 5, shifted))
        assertEquals(100, snapSliderValue(100f, 5, shifted))
        assertEquals(103, snapSliderValue(500f, 5, shifted))
    }

    @Test fun rangeStartThatIsAMultipleIsReachable() {
        assertEquals(10, snapSliderValue(10f, 5, 10f..110f))
        assertEquals(10, snapSliderValue(0f, 5, 10f..110f))
    }

    // The end is not a multiple of the step: the snapped value above it (305) is clamped to the end,
    // so the thumb can still reach 303 instead of stopping at 300.
    @Test fun endThatIsNotAMultipleStaysReachable() {
        val unevenEnd = 0f..303f
        assertEquals(303, snapSliderValue(303f, 5, unevenEnd))
        assertEquals(303, snapSliderValue(302.9f, 5, unevenEnd))
        assertEquals(300, snapSliderValue(301f, 5, unevenEnd))
        assertEquals(303, snapSliderValue(320f, 5, unevenEnd))
    }

    // Step 1 is plain rounding and must clamp at both ends, never produce values outside the range.
    @Test fun stepOneClampsToRange() {
        assertEquals(0, snapSliderValue(-5f, 1, range))
        assertEquals(300, snapSliderValue(299.6f, 1, range))
        assertEquals(300, snapSliderValue(999f, 1, range))
        assertEquals(0, snapSliderValue(0.4f, 1, range))
    }

    @Test fun stepZeroIsTreatedAsPlainRounding() {
        assertEquals(103, snapSliderValue(102.6f, 0, range))
    }
}
