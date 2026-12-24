@file:OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)

package net.bible.sharedui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlin.math.min

/**
 * The largest font scale at which two title rows (24 sp + 16 sp) still fit a 56 dp bar (40 sp * 23/17 = 54 dp).
 * The cap of every fixed-height bar on iOS (its largest non-accessibility text size), and of the reading toolbar's
 * two-row title everywhere (#4369).
 */
@kotlin.native.HiddenFromObjC
const val TWO_ROW_BAR_FONT_SCALE_CAP: Float = 23f / 17f

/**
 * No cap unless the host explicitly supplies one; Android keeps its system font scaling, except where a bar passes
 * its own `maxScale` to [CappedBarFontScale].
 */
@kotlin.native.HiddenFromObjC
val LocalBarFontScaleCap: ProvidableCompositionLocal<Float> = staticCompositionLocalOf { Float.POSITIVE_INFINITY }

/**
 * The density [CappedBarFontScale] replaced, so popups launched from a capped bar (menus) can restore
 * it with [UncappedFontScale]. `null` outside a capped bar.
 */
@kotlin.native.HiddenFromObjC
val LocalUncappedDensity: ProvidableCompositionLocal<Density?> = staticCompositionLocalOf { null }

/**
 * Apply only around fixed-height bars, never around scrollable content or Bible text. [maxScale] is for content that
 * is cut off above a known scale on every platform; the host's cap still applies when it is lower.
 */
@Composable
@kotlin.native.HiddenFromObjC
fun CappedBarFontScale(maxScale: Float = Float.POSITIVE_INFINITY, content: @Composable () -> Unit) {
    val current = LocalDensity.current
    val capped = min(current.fontScale, min(maxScale, LocalBarFontScaleCap.current))
    CompositionLocalProvider(
        LocalDensity provides Density(current.density, fontScale = capped),
        // Keep the first (outermost) uncapped density if bars nest.
        LocalUncappedDensity provides (LocalUncappedDensity.current ?: current),
        content = content,
    )
}

/**
 * Restores the system font scale inside a menu popup that is declared within a capped bar. A no-op
 * when no bar capped the scale (Android, or outside a bar).
 */
@Composable
@kotlin.native.HiddenFromObjC
fun UncappedFontScale(content: @Composable () -> Unit) {
    val original = LocalUncappedDensity.current
    if (original == null) {
        content()
    } else {
        CompositionLocalProvider(
            LocalDensity provides original,
            LocalUncappedDensity provides null,
            content = content,
        )
    }
}
