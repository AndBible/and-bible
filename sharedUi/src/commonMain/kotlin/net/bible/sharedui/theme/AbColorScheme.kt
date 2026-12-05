/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */

package net.bible.sharedui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.Contrast
import com.materialkolor.contrast.Contrast as ToneContrast
import com.materialkolor.hct.Hct
import com.materialkolor.palettes.TonalPalette
import com.materialkolor.scheme.DynamicScheme
import com.materialkolor.dislike.DislikeAnalyzer
import com.materialkolor.scheme.Variant
import com.materialkolor.temperature.TemperatureCache
import com.materialkolor.toColorScheme
import net.bible.service.common.DisplayColorMode
import net.bible.sharedcore.reading.isWorkspaceColorSet
import net.bible.sharedcore.theme.toGrayscaleArgb
import kotlin.math.roundToInt

private fun grayed(c: Color, mode: DisplayColorMode): Color =
    if (mode == DisplayColorMode.NORMAL) c else Color(toGrayscaleArgb(c.toArgb()))

/**
 * Grayscale EVERY role of a Material3 [ColorScheme] (not just the 6 accent roles): error,
 * surface/background, and all `onXxx`/container roles included. This enforces AndBible's
 * monochrome doctrine (CLAUDE.md: in BW "virtually everything should be grayscale") — e.g.
 * `MaterialTheme.colorScheme.error` must not render red on an e-ink screen. No-op in NORMAL
 * (each role maps to itself).
 */
private fun ColorScheme.grayscale(mode: DisplayColorMode): ColorScheme = copy(
    primary = grayed(primary, mode),
    onPrimary = grayed(onPrimary, mode),
    primaryContainer = grayed(primaryContainer, mode),
    onPrimaryContainer = grayed(onPrimaryContainer, mode),
    inversePrimary = grayed(inversePrimary, mode),
    secondary = grayed(secondary, mode),
    onSecondary = grayed(onSecondary, mode),
    secondaryContainer = grayed(secondaryContainer, mode),
    onSecondaryContainer = grayed(onSecondaryContainer, mode),
    tertiary = grayed(tertiary, mode),
    onTertiary = grayed(onTertiary, mode),
    tertiaryContainer = grayed(tertiaryContainer, mode),
    onTertiaryContainer = grayed(onTertiaryContainer, mode),
    background = grayed(background, mode),
    onBackground = grayed(onBackground, mode),
    surface = grayed(surface, mode),
    onSurface = grayed(onSurface, mode),
    surfaceVariant = grayed(surfaceVariant, mode),
    onSurfaceVariant = grayed(onSurfaceVariant, mode),
    surfaceTint = grayed(surfaceTint, mode),
    inverseSurface = grayed(inverseSurface, mode),
    inverseOnSurface = grayed(inverseOnSurface, mode),
    error = grayed(error, mode),
    onError = grayed(onError, mode),
    errorContainer = grayed(errorContainer, mode),
    onErrorContainer = grayed(onErrorContainer, mode),
    outline = grayed(outline, mode),
    outlineVariant = grayed(outlineVariant, mode),
    scrim = grayed(scrim, mode),
    surfaceBright = grayed(surfaceBright, mode),
    surfaceDim = grayed(surfaceDim, mode),
    surfaceContainer = grayed(surfaceContainer, mode),
    surfaceContainerHigh = grayed(surfaceContainerHigh, mode),
    surfaceContainerHighest = grayed(surfaceContainerHighest, mode),
    surfaceContainerLow = grayed(surfaceContainerLow, mode),
    surfaceContainerLowest = grayed(surfaceContainerLowest, mode),
)

/**
 * materialkolor TonalSpot with every palette's chroma capped at the seed's own HCT chroma.
 *
 * TonalSpot keeps only the seed's hue and forces fixed chromas (36/16/24/6/8). An achromatic seed
 * has an arbitrary hue (0 for black, ~209.5 for the greys), so plain TonalSpot turns black pink and
 * greys teal, and it over-saturates low-chroma colours (brown -> orange). Capping fixes both while
 * keeping TonalSpot's normalised tones; for a seed with chroma >= 36 it is identical to TonalSpot.
 * Mirrors materialkolor's `SchemeTonalSpot` constructor (2.1.1) apart from the caps.
 */
internal fun greySafeTonalSpot(seedArgb: Int, dark: Boolean): ColorScheme {
    val seed = Hct.fromInt(seedArgb)
    fun palette(hue: Double, tonalSpotChroma: Double) =
        TonalPalette.fromHueAndChroma(hue, minOf(tonalSpotChroma, seed.chroma))
    return DynamicScheme(
        sourceColorHct = seed,
        variant = Variant.TONAL_SPOT,
        isDark = dark,
        contrastLevel = Contrast.Default.value,
        primaryPalette = palette(seed.hue, 36.0),
        secondaryPalette = palette(seed.hue, 16.0),
        tertiaryPalette = palette((seed.hue + 60.0) % 360.0, 24.0),
        neutralPalette = palette(seed.hue, 6.0),
        neutralVariantPalette = palette(seed.hue, 8.0),
    ).toColorScheme(isAmoled = false)
}

/** Minimum text/container tone contrast (WCAG AA for normal text) for [exactWorkspaceScheme]. */
private const val EXACT_MIN_TONE_RATIO = 4.5

/**
 * Tone contrast [exactWorkspaceScheme] aims for first, strongest first, before settling for [EXACT_MIN_TONE_RATIO].
 * The nearest tone that merely reaches 4.5:1 gives a white seed grey (#777777) icons, and the 75 % document title
 * drawn from it falls well below AA; aiming high keeps white toolbars near-black like M3's tone 10 / 90 pairs.
 */
private val EXACT_PREFERRED_TONE_RATIOS = doubleArrayOf(10.0, 7.0)

/** WCAG contrast ratio of two opaque colours by relative luminance. */
fun wcagRatio(a: Color, b: Color): Double {
    val la = a.luminance().toDouble(); val lb = b.luminance().toDouble()
    return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
}

/**
 * [content] at [baseAlpha] over [container], with the alpha raised in steps until the blended colour reaches
 * [minRatio] against the container (or alpha 1 is reached). Keeps secondary text (the document title) readable
 * on any workspace colour; unchanged whenever [baseAlpha] already suffices.
 */
fun readableSecondaryColor(content: Color, container: Color, baseAlpha: Float = 0.75f, minRatio: Double = 4.5): Color {
    var alpha = baseAlpha
    while (alpha < 1f) {
        val blended = content.copy(alpha = alpha).compositeOver(container)
        if (wcagRatio(blended, container) >= minRatio) break
        alpha = minOf(1f, alpha + 0.05f)
    }
    return content.copy(alpha = alpha)
}

/**
 * The scheme of a workspace colour shown exactly: `primaryContainer == seedArgb` (ARGB equality) in light
 * and dark for every seed, which [greySafeTonalSpot] and plain Fidelity only approximate (Fidelity caps
 * or lifts the container tone: white becomes #E2E2E2 in dark, black becomes #1B1B1B in light).
 *
 * Built like materialkolor 2.1.1 `SchemeFidelity` (hue and chroma of the seed for primary, secondary
 * `max(chroma - 32, 0.5)`, tertiary the disliked-fixed complement, neutral `chroma / 8`, neutral variant
 * `chroma / 8 + 4`) but every palette chroma is capped at the seed's own chroma, so achromatic seeds stay
 * achromatic in every role (a pure-grey seed gets chroma 0 palettes, as its HCT chroma of up to ~3 would tint
 * the roles). The container and its `on` colour are then overridden: `onPrimaryContainer`
 * is a tone of the primary palette whose tone contrast against the seed tone is at least
 * [EXACT_MIN_TONE_RATIO] (via [ToneContrast], never a luminance threshold), checked on the real resulting
 * colour; if neither side reaches it, the better of tone 0 and 100 wins.
 * All other roles (surfaces, `primary`, buttons) stay M3-consistent.
 */
internal fun exactWorkspaceScheme(seedArgb: Int, dark: Boolean): ColorScheme {
    val seed = Hct.fromInt(seedArgb)
    // A pure grey (r == g == b) still has HCT chroma up to ~3 (white: 2.9, hue 209), enough to tint
    // every role blue; cap those seeds' palettes at zero so they stay truly achromatic.
    val isGrey = ((seedArgb shr 16) and 0xFF) == ((seedArgb shr 8) and 0xFF) &&
        ((seedArgb shr 8) and 0xFF) == (seedArgb and 0xFF)
    val cap = if (isGrey) 0.0 else seed.chroma
    fun palette(hue: Double, chroma: Double) = TonalPalette.fromHueAndChroma(hue, minOf(chroma, cap))
    val complement = DislikeAnalyzer.fixIfDisliked(TemperatureCache(seed).complement)
    val primary = palette(seed.hue, seed.chroma)  // capped like the rest
    val base = DynamicScheme(
        sourceColorHct = seed,
        variant = Variant.FIDELITY,
        isDark = dark,
        contrastLevel = Contrast.Default.value,
        primaryPalette = primary,
        secondaryPalette = palette(seed.hue, maxOf(seed.chroma - 32.0, 0.5)),
        tertiaryPalette = palette(complement.hue, complement.chroma),
        neutralPalette = palette(seed.hue, seed.chroma / 8.0),
        neutralVariantPalette = palette(seed.hue, seed.chroma / 8.0 + 4.0),
    ).toColorScheme(isAmoled = false)

    val seedTone = seed.tone
    fun ratioOf(argb: Int) = ToneContrast.ratioOfTones(Hct.fromInt(argb).tone, seedTone)
    // Strongest contrast first: a ladder of ratios (10, 7, then the 4.5 floor), each tried on the darker and the
    // lighter side, the better-contrasting passing tone winning; then the extreme tones 0 / 100.
    val ladder = (EXACT_PREFERRED_TONE_RATIOS.toList() + EXACT_MIN_TONE_RATIO).map { ratio ->
        listOf(ToneContrast.darker(seedTone, ratio), ToneContrast.lighter(seedTone, ratio))
            .filter { it >= 0.0 }.map { primary.tone(it.roundToInt()) }.filter { ratioOf(it) >= ratio }
    }
    val extremes = listOf(0, 100).map { primary.tone(it) }
    val on = ladder.firstOrNull { it.isNotEmpty() }?.maxByOrNull(::ratioOf) ?: extremes.maxByOrNull(::ratioOf)!!
    return base.copy(primaryContainer = Color(seedArgb), onPrimaryContainer = Color(on))
}

/**
 * The single seed → [ColorScheme] derivation for the whole app (A/B batch 4b).
 *
 * Deliberately NOT `@Composable`: the BibleView `set_config` payload derives the Vue layer's
 * chrome colours from this same function, outside any composition. Two derivation paths would
 * eventually disagree; one cannot.
 *
 * The returned scheme is **final** — seeding *and* the display-mode greyscale pass both happen
 * here. They used to be two steps, with `AbTheme` applying `grayscale(colorMode)` on top; that
 * left the second consumer (the BibleView payload) free to forget it, which it did: COLOR_EINK
 * shipped seeded-but-coloured roles to the Vue chrome while Compose greyscaled them. Folding the
 * pass in makes that drift impossible by construction rather than by a second condition that both
 * call sites must remember to write.
 *
 * - **NORMAL** -> an unset workspace colour (null or the stored `#444444` sentinel; see
 *   [isWorkspaceColorSet]) uses the built-in default theme, [activeDefaultThemeProposal]
 *   ([DefaultThemeProposal.INK], "Ink on paper", unless a dev switch picked another; VIOLET =
 *   Compose's stock Material 3 scheme). With [useSystemColors] on and a platform
 *   [systemColorSchemeProvider] (Android 12+), the system's dynamic "Material You" scheme
 *   replaces it; elsewhere the flag is ignored.
 *   A chosen colour uses [greySafeTonalSpot], keeping low-chroma seeds muted, or, with
 *   [exactWorkspaceColor] on, [exactWorkspaceScheme] (`primaryContainer` is the seed exactly, text on it
 *   readable). The flag changes nothing without a chosen colour and is ignored in the other modes.
 *   Unseeded goldens and previews render the same default theme as the app.
 * - **MONOCHROME, COLOR_EINK** -> two-tone ink/paper scheme, with transparent scrim; seed ignored.
 *   COLOR_EINK differs only in the bookmark highlight colours, which are not scheme roles (#4069).
 * - **BW** -> the seed is ignored: the stock scheme is greyscaled so contrast is
 *   consistent across workspaces on black-and-white screens.
 */
fun abColorScheme(
    seedArgb: Int?,
    dark: Boolean,
    colorMode: DisplayColorMode,
    useSystemColors: Boolean = false,
    exactWorkspaceColor: Boolean = false,
): ColorScheme {
    val stock = if (dark) darkColorScheme() else lightColorScheme()
    return when (colorMode) {
        DisplayColorMode.NORMAL -> {
            if (!isWorkspaceColorSet(seedArgb)) {
                val system = if (useSystemColors) systemColorSchemeProvider?.invoke(dark) else null
                system ?: activeDefaultThemeProposal.scheme(dark) ?: stock
            }
            else if (exactWorkspaceColor) exactWorkspaceScheme(seedArgb!!, dark)
            else greySafeTonalSpot(seedArgb!!, dark)
        }
        DisplayColorMode.MONOCHROME, DisplayColorMode.COLOR_EINK -> monochromeScheme(dark)
        DisplayColorMode.BW -> stock.grayscale(colorMode)
    }
}

/** Every role is ink or paper; selection inverts and sheet/dialog edges replace the scrim. */
private fun monochromeScheme(dark: Boolean): ColorScheme {
    val ink = monoInk(dark)
    val paper = monoPaper(dark)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = ink, onPrimary = paper, primaryContainer = ink, onPrimaryContainer = paper,
        inversePrimary = paper,
        secondary = ink, onSecondary = paper, secondaryContainer = paper, onSecondaryContainer = ink,
        tertiary = ink, onTertiary = paper, tertiaryContainer = paper, onTertiaryContainer = ink,
        background = paper, onBackground = ink,
        surface = paper, onSurface = ink, surfaceVariant = paper, onSurfaceVariant = ink,
        surfaceTint = paper, inverseSurface = ink, inverseOnSurface = paper,
        error = ink, onError = paper, errorContainer = paper, onErrorContainer = ink,
        outline = ink, outlineVariant = ink, scrim = Color.Transparent,
        surfaceBright = paper, surfaceDim = paper,
        surfaceContainer = paper, surfaceContainerHigh = paper, surfaceContainerHighest = paper,
        surfaceContainerLow = paper, surfaceContainerLowest = paper,
    )
}
