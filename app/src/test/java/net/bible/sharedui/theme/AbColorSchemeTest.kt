package net.bible.sharedui.theme

import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.hct.Hct
import net.bible.service.common.DisplayColorMode
import net.bible.sharedcore.reading.DEFAULT_WORKSPACE_COLOR_ARGB
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ORANGE = 0xFFFF8000.toInt()
private const val BLACK = 0xFF000000.toInt()
private const val LIGHT_GREY = 0xFFAAAAAA.toInt()
private const val WHITE = 0xFFFFFFFF.toInt()

/**
 * `ColorScheme` does not override `equals`, so two structurally identical schemes are not equal.
 * Its `toString()` enumerates every role, which makes it a complete structural comparison — that
 * completeness is the point: structural comparisons must cover roles nobody thought to list.
 */
private fun schemeOf(
    seed: Int?, dark: Boolean, mode: DisplayColorMode,
) = abColorScheme(seed, dark, mode).toString()

/** max-min over the RGB channels: 0 for a pure grey; a few units for Material's warm-tinted neutrals. */
private fun rgbSpread(argb: Int): Int {
    val r = (argb shr 16) and 0xFF; val g = (argb shr 8) and 0xFF; val b = argb and 0xFF
    return maxOf(r, g, b) - minOf(r, g, b)
}

class AbColorSchemeTest {
    @Test
    fun `MONOCHROME puts every role on ink or paper light and dark seed or not`() {
        for (dark in listOf(false, true)) for (seed in listOf(null, ORANGE)) {
            val scheme = abColorScheme(seed, dark, DisplayColorMode.MONOCHROME)
            allRolesOf(scheme).filter { it.first != "scrim" }.forEach { (name, argb) ->
                assertTrue("dark=$dark seed=$seed: $name was #%08X".format(argb),
                    argb == Color.Black.toArgb() || argb == Color.White.toArgb())
            }
            assertEquals("scrim must be transparent", 0, scheme.scrim.toArgb() ushr 24)
        }
    }

    @Test
    fun `MONOCHROME inverts selection`() {
        for (dark in listOf(false, true)) {
            val s = abColorScheme(null, dark, DisplayColorMode.MONOCHROME)
            val ink = if (dark) Color.White else Color.Black
            val paper = if (dark) Color.Black else Color.White
            assertEquals(ink, s.primaryContainer)
            assertEquals(paper, s.onPrimaryContainer)
            assertEquals(paper, s.surface)
            assertEquals(ink, s.onSurface)
        }
    }

    @Test
    fun `BW retains all pre Task 2 role values`() {
        legacyRoles.forEach { (key, expected) ->
            val (mode, dark, seed) = key.split("|")
            val actual = allRolesOf(abColorScheme(seed.toIntOrNull(), dark.toBoolean(), DisplayColorMode.valueOf(mode)))
            assertEquals(key, expected.split(","), actual.map { "%08X".format(it.second) })
        }
    }

    @Test
    fun `NORMAL uses the built-in Ink on paper default with no seed`() {
        assertEquals(DefaultThemeProposal.INK.scheme(false).toString(), schemeOf(null, false, DisplayColorMode.NORMAL))
        assertEquals(DefaultThemeProposal.INK.scheme(true).toString(), schemeOf(null, true, DisplayColorMode.NORMAL))
    }

    @Test
    fun `in NORMAL a null seed is the default workspace colour`() {
        listOf(false, true).forEach { dark ->
            assertEquals(
                "dark=$dark",
                schemeOf(DEFAULT_WORKSPACE_COLOR_ARGB, dark, DisplayColorMode.NORMAL),
                schemeOf(null, dark, DisplayColorMode.NORMAL),
            )
        }
    }

    private fun visibleRoles(s: androidx.compose.material3.ColorScheme) = listOf(
        "primary" to s.primary, "primaryContainer" to s.primaryContainer,
        "secondaryContainer" to s.secondaryContainer, "tertiaryContainer" to s.tertiaryContainer,
        "surface" to s.surface,
    )

    /** The reported bug: black came out pink-red and greys teal under TonalSpot. */
    @Test
    fun `black grey and white seeds stay achromatic under the grey-safe default`() {
        listOf(BLACK, LIGHT_GREY, WHITE).forEach { seed ->
            listOf(false, true).forEach { dark ->
                val s = abColorScheme(seed, dark, DisplayColorMode.NORMAL)
                visibleRoles(s).forEach { (n, c) ->
                    assertTrue(
                        "seed #%06X dark=$dark: $n #%06X has RGB spread %d".format(
                            0xFFFFFF and seed, 0xFFFFFF and c.toArgb(), rgbSpread(c.toArgb())),
                        rgbSpread(c.toArgb()) <= 4,
                    )
                }
            }
        }
    }

    /** #4069: colour e-ink is the MONOCHROME ink/paper scheme; only bookmark highlights differ. */
    @Test
    fun `COLOR_EINK is the MONOCHROME scheme, seed or no seed`() {
        for (dark in listOf(false, true)) for (seed in listOf(null, DEFAULT_WORKSPACE_COLOR_ARGB, ORANGE)) {
            assertEquals("dark=$dark seed=$seed", schemeOf(null, dark, DisplayColorMode.MONOCHROME),
                schemeOf(seed, dark, DisplayColorMode.COLOR_EINK))
        }
    }

    @Test
    fun `a seed moves primary towards the seed's hue`() {
        val seeded = abColorScheme(ORANGE, false, DisplayColorMode.NORMAL)
        val stock = lightColorScheme()
        assertTrue(
            "seeded primary should be nearer the seed hue than the stock primary is",
            hueDistance(seeded.primary.toArgb(), ORANGE) < hueDistance(stock.primary.toArgb(), ORANGE),
        )
    }

    @Test
    fun `BW ignores the seed`() {
        assertEquals(
            schemeOf(null, false, DisplayColorMode.BW),
            schemeOf(ORANGE, false, DisplayColorMode.BW),
        )
    }

    @Test
    fun `BW returns a fully greyscaled scheme`() {
        assertAllGrey("BW", abColorScheme(ORANGE, false, DisplayColorMode.BW))
        assertAllGrey("BW (dark)", abColorScheme(ORANGE, true, DisplayColorMode.BW))
    }

    /** The counterpart of the two above: NORMAL must NOT be greyscaled, or the pass is a no-op bug. */
    @Test
    fun `NORMAL keeps its hues`() {
        val roles = rolesOf(abColorScheme(ORANGE, false, DisplayColorMode.NORMAL))
        assertTrue(
            "a seeded NORMAL scheme must contain coloured roles",
            roles.any { (_, argb) -> !isGrey(argb) },
        )
    }

    private val exactSeeds = listOf(0xFFFFFFFF, 0xFF000000, 0xFF808080, 0xFFEEEEEE, 0xFF1565C0, 0xFFFF8000).map { it.toInt() }
    private val achromaticSeeds = listOf(0xFFFFFFFF, 0xFF000000, 0xFF808080, 0xFFEEEEEE).map { it.toInt() }
    private fun exact(seed: Int?, dark: Boolean, mode: DisplayColorMode = DisplayColorMode.NORMAL) =
        abColorScheme(seed, dark, mode, exactWorkspaceColor = true)

    @Test
    fun `exact scheme makes primaryContainer the seed in light and dark`() {
        for (dark in listOf(false, true)) for (seed in exactSeeds) {
            assertEquals("dark=$dark seed=#%08X".format(seed), seed, exact(seed, dark).primaryContainer.toArgb())
        }
    }

    @Test
    fun `exact scheme text on the container reaches 4_5 to 1 by tone`() {
        for (dark in listOf(false, true)) for (seed in exactSeeds) {
            val on = exact(seed, dark).onPrimaryContainer.toArgb()
            val ratio = com.materialkolor.contrast.Contrast.ratioOfTones(Hct.fromInt(on).tone, Hct.fromInt(seed).tone)
            assertTrue("dark=$dark seed=#%08X ratio=$ratio".format(seed), ratio >= 4.5)
        }
    }

    @Test
    fun `exact scheme document title at 75 percent alpha stays AA readable over the container`() {
        val seeds = exactSeeds + listOf(0xFFFFE4E1, 0xFFE6F2FF, 0xFFFFFF00, 0xFFD50000, 0xFF2E7D32, 0xFF9E9E9E, 0xFF555555).map { it.toInt() }
        for (dark in listOf(false, true)) for (seed in seeds) {
            val scheme = exact(seed, dark)
            val container = scheme.primaryContainer
            val title = readableSecondaryColor(scheme.onPrimaryContainer, container, 0.75f)
            val blended = title.compositeOver(container)
            val ratio = wcagRatio(blended, container)
            assertTrue("dark=$dark seed=#%08X title ratio=$ratio".format(seed), ratio >= 4.5)
            val icons = wcagRatio(scheme.onPrimaryContainer, container)
            assertTrue("dark=$dark seed=#%08X icon ratio=$icons".format(seed), icons >= 4.5)
        }
    }

    @Test
    fun `exact scheme prefers strong contrast over the bare 4_5 minimum`() {
        // White seed used to get #777777 (barely 4.5 by tone, ~2.8 once the title is at 75 % alpha).
        for ((seed, dark) in listOf(WHITE to false, 0xFFEEEEEE.toInt() to false, BLACK to true)) {
            val s = exact(seed, dark)
            val r = wcagRatio(s.onPrimaryContainer, s.primaryContainer)
            assertTrue("seed=#%08X dark=$dark ratio=$r".format(seed, dark), r >= 7.0)
        }
    }

    @Test
    fun `readableSecondaryColor leaves an already readable alpha alone`() {
        val c = readableSecondaryColor(Color.Black, Color.White, 0.75f)
        assertEquals(0.75f, c.alpha, 0.001f)
    }

    @Test
    fun `exact scheme keeps achromatic seeds achromatic in every role`() {
        for (dark in listOf(false, true)) for (seed in achromaticSeeds) {
            // The error roles come from Material's fixed red error palette, not the seed.
            allRolesOf(exact(seed, dark)).filter { it.first != "scrim" && !it.first.contains("rror") }.forEach { (name, argb) ->
                // Not HCT chroma: a pure grey already measures 1.3-2.9 there (CAM16), so use the RGB spread.
                assertTrue("dark=$dark seed=#%08X $name was #%08X".format(seed, argb), rgbSpread(argb) <= 1)
            }
        }
    }

    @Test
    fun `flag off is the unchanged default derivation`() {
        for (dark in listOf(false, true)) for (seed in exactSeeds) {
            assertEquals(
                abColorScheme(seed, dark, DisplayColorMode.NORMAL).toString(),
                abColorScheme(seed, dark, DisplayColorMode.NORMAL, exactWorkspaceColor = false).toString(),
            )
        }
    }

    @Test
    fun `flag on without a workspace colour changes nothing`() {
        for (dark in listOf(false, true)) for (seed in listOf(null, DEFAULT_WORKSPACE_COLOR_ARGB)) {
            assertEquals(
                abColorScheme(seed, dark, DisplayColorMode.NORMAL).toString(),
                exact(seed, dark).toString(),
            )
        }
    }

    @Test
    fun `flag is ignored in BW MONOCHROME and COLOR_EINK`() {
        for (dark in listOf(false, true)) for (mode in listOf(DisplayColorMode.BW, DisplayColorMode.MONOCHROME, DisplayColorMode.COLOR_EINK)) {
            assertEquals(
                "mode=$mode dark=$dark",
                abColorScheme(WHITE, dark, mode).toString(),
                exact(WHITE, dark, mode).toString(),
            )
        }
    }
}

/**
 * The roles the Vue payload ships plus a spread of the rest (error/surface/outline), named so a
 * failure says which one leaked colour. Not the full 36 — the point is to catch "the pass did not
 * run", which shows up on any of these.
 */
private fun rolesOf(s: androidx.compose.material3.ColorScheme): List<Pair<String, Int>> = listOf(
    "primary" to s.primary.toArgb(),
    "onPrimary" to s.onPrimary.toArgb(),
    "primaryContainer" to s.primaryContainer.toArgb(),
    "onPrimaryContainer" to s.onPrimaryContainer.toArgb(),
    "secondaryContainer" to s.secondaryContainer.toArgb(),
    "onSecondaryContainer" to s.onSecondaryContainer.toArgb(),
    "tertiary" to s.tertiary.toArgb(),
    "error" to s.error.toArgb(),
    "surface" to s.surface.toArgb(),
    "background" to s.background.toArgb(),
    "outline" to s.outline.toArgb(),
    "surfaceTint" to s.surfaceTint.toArgb(),
)

private fun isGrey(argb: Int): Boolean {
    val r = (argb shr 16) and 0xFF
    val g = (argb shr 8) and 0xFF
    val b = argb and 0xFF
    return r == g && g == b
}

private fun assertAllGrey(what: String, scheme: androidx.compose.material3.ColorScheme) {
    rolesOf(scheme).forEach { (name, argb) ->
        assertTrue("$what: $name should be grey but was #%06X".format(0xFFFFFF and argb), isGrey(argb))
    }
}

/** Circular distance in degrees between the hues of two ARGB colours. */
private fun hueDistance(a: Int, b: Int): Float {
    val d = kotlin.math.abs(hueOf(a) - hueOf(b))
    return if (d > 180f) 360f - d else d
}

private fun hueOf(argb: Int): Float {
    val r = ((argb shr 16) and 0xFF) / 255f
    val g = ((argb shr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    val max = maxOf(r, g, b); val min = minOf(r, g, b); val c = max - min
    if (c == 0f) return 0f
    val h = when (max) {
        r -> ((g - b) / c) % 6f
        g -> ((b - r) / c) + 2f
        else -> ((r - g) / c) + 4f
    } * 60f
    return if (h < 0f) h + 360f else h
}

private fun allRolesOf(s: androidx.compose.material3.ColorScheme): List<Pair<String, Int>> = listOf(
    "primary" to s.primary.toArgb(),
    "onPrimary" to s.onPrimary.toArgb(),
    "primaryContainer" to s.primaryContainer.toArgb(),
    "onPrimaryContainer" to s.onPrimaryContainer.toArgb(),
    "inversePrimary" to s.inversePrimary.toArgb(),
    "secondary" to s.secondary.toArgb(),
    "onSecondary" to s.onSecondary.toArgb(),
    "secondaryContainer" to s.secondaryContainer.toArgb(),
    "onSecondaryContainer" to s.onSecondaryContainer.toArgb(),
    "tertiary" to s.tertiary.toArgb(),
    "onTertiary" to s.onTertiary.toArgb(),
    "tertiaryContainer" to s.tertiaryContainer.toArgb(),
    "onTertiaryContainer" to s.onTertiaryContainer.toArgb(),
    "background" to s.background.toArgb(),
    "onBackground" to s.onBackground.toArgb(),
    "surface" to s.surface.toArgb(),
    "onSurface" to s.onSurface.toArgb(),
    "surfaceVariant" to s.surfaceVariant.toArgb(),
    "onSurfaceVariant" to s.onSurfaceVariant.toArgb(),
    "surfaceTint" to s.surfaceTint.toArgb(),
    "inverseSurface" to s.inverseSurface.toArgb(),
    "inverseOnSurface" to s.inverseOnSurface.toArgb(),
    "error" to s.error.toArgb(),
    "onError" to s.onError.toArgb(),
    "errorContainer" to s.errorContainer.toArgb(),
    "onErrorContainer" to s.onErrorContainer.toArgb(),
    "outline" to s.outline.toArgb(),
    "outlineVariant" to s.outlineVariant.toArgb(),
    "scrim" to s.scrim.toArgb(),
    "surfaceBright" to s.surfaceBright.toArgb(),
    "surfaceDim" to s.surfaceDim.toArgb(),
    "surfaceContainer" to s.surfaceContainer.toArgb(),
    "surfaceContainerHigh" to s.surfaceContainerHigh.toArgb(),
    "surfaceContainerHighest" to s.surfaceContainerHighest.toArgb(),
    "surfaceContainerLow" to s.surfaceContainerLow.toArgb(),
    "surfaceContainerLowest" to s.surfaceContainerLowest.toArgb(),
)

// Captured at ec7f2fe19 before production edits; never regenerate to accept drift. NORMAL rows were
// dropped when Theme style made NORMAL style-derived with a default seed (covered by its own tests).
private val legacyRoles = mapOf(
    "BW|false|null" to "FF606060,FFFFFFFF,FFE4E4E4,FF141414,FFC9C9C9,FF5F5F5F,FFFFFFFF,FFE3E3E3,FF1C1C1C,FF606060,FFFFFFFF,FFE5E5E5,FF1B1B1B,FFFAFAFA,FF1C1C1C,FFFAFAFA,FF1C1C1C,FFE3E3E3,FF474747,FF606060,FF303030,FFF1F1F1,FF4F4F4F,FFFFFFFF,FFE5E5E5,FF1C1C1C,FF767676,FFC7C7C7,FF000000,FFFAFAFA,FFDADADA,FFEFEFEF,FFE8E8E8,FFE2E2E2,FFF4F4F4,FFFFFFFF",
    "BW|false|-32768" to "FF606060,FFFFFFFF,FFE4E4E4,FF141414,FFC9C9C9,FF5F5F5F,FFFFFFFF,FFE3E3E3,FF1C1C1C,FF606060,FFFFFFFF,FFE5E5E5,FF1B1B1B,FFFAFAFA,FF1C1C1C,FFFAFAFA,FF1C1C1C,FFE3E3E3,FF474747,FF606060,FF303030,FFF1F1F1,FF4F4F4F,FFFFFFFF,FFE5E5E5,FF1C1C1C,FF767676,FFC7C7C7,FF000000,FFFAFAFA,FFDADADA,FFEFEFEF,FFE8E8E8,FFE2E2E2,FFF4F4F4,FFFFFFFF",
    "BW|true|null" to "FFC9C9C9,FF2F2F2F,FF474747,FFE4E4E4,FF606060,FFC7C7C7,FF313131,FF484848,FFE3E3E3,FFCACACA,FF313131,FF484848,FFE5E5E5,FF131313,FFE2E2E2,FF131313,FFE2E2E2,FF474747,FFC7C7C7,FFC9C9C9,FFE2E2E2,FF303030,FFC9C9C9,FF2A2A2A,FF3D3D3D,FFE5E5E5,FF919191,FF474747,FF000000,FF393939,FF131313,FF202020,FF2A2A2A,FF353535,FF1C1C1C,FF0E0E0E",
    "BW|true|-32768" to "FFC9C9C9,FF2F2F2F,FF474747,FFE4E4E4,FF606060,FFC7C7C7,FF313131,FF484848,FFE3E3E3,FFCACACA,FF313131,FF484848,FFE5E5E5,FF131313,FFE2E2E2,FF131313,FFE2E2E2,FF474747,FFC7C7C7,FFC9C9C9,FFE2E2E2,FF303030,FFC9C9C9,FF2A2A2A,FF3D3D3D,FFE5E5E5,FF919191,FF474747,FF000000,FF393939,FF131313,FF202020,FF2A2A2A,FF353535,FF1C1C1C,FF0E0E0E",
)
