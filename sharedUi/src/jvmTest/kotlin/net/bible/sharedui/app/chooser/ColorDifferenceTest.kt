/*
 * Copyright (c) 2027 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.sharedui.app.chooser

import net.bible.sharedcore.theme.hexOf
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals

/** A colour in CIE L*a*b* (D65). */
internal class Lab(val l: Double, val a: Double, val b: Double)

/** The two common kinds of red-green colour blindness, as full dichromacy (Machado et al. 2009, severity 1.0). */
internal enum class ColorBlindness(val matrix: List<List<Double>>) {
    PROTAN(listOf(listOf(0.152286, 1.052583, -0.204868), listOf(0.114503, 0.786281, 0.099216), listOf(-0.003882, -0.048116, 1.051998))),
    DEUTAN(listOf(listOf(0.367322, 0.860646, -0.227968), listOf(0.280085, 0.672501, 0.047413), listOf(-0.011820, 0.042940, 0.968881))),
}

private fun linearRgb(argb: Int): List<Double> = listOf(16, 8, 0).map { shift ->
    val v = ((argb shr shift) and 0xFF) / 255.0
    if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
}

/** [argb] in L*a*b*, as seen with normal colour vision or with [blindness]. */
internal fun labOf(argb: Int, blindness: ColorBlindness? = null): Lab {
    val seen = linearRgb(argb)
    val (r, g, b) = blindness?.matrix?.map { row -> row.zip(seen) { m, v -> m * v }.sum().coerceIn(0.0, 1.0) } ?: seen
    fun f(t: Double) = if (t > 216.0 / 24389) cbrt(t) else (24389.0 / 27 * t + 16) / 116
    val x = f((0.4124564 * r + 0.3575761 * g + 0.1804375 * b) / 0.95047)
    val y = f(0.2126729 * r + 0.7151522 * g + 0.0721750 * b)
    val z = f((0.0193339 * r + 0.1191920 * g + 0.9503041 * b) / 1.08883)
    return Lab(116 * y - 16, 500 * (x - y), 200 * (y - z))
}

/** The CIEDE2000 colour difference: about 1 is just noticeable side by side, above 10 is different at a glance. */
internal fun ciede2000(p: Lab, q: Lab): Double {
    fun rad(deg: Double) = deg * kotlin.math.PI / 180
    fun chroma7(c: Double) = sqrt(c.pow(7) / (c.pow(7) + 25.0.pow(7)))
    val g = 0.5 * (1 - chroma7((hypot(p.a, p.b) + hypot(q.a, q.b)) / 2))
    val a1 = p.a * (1 + g)
    val a2 = q.a * (1 + g)
    val c1 = hypot(a1, p.b)
    val c2 = hypot(a2, q.b)
    fun hue(b: Double, a: Double) = if (a == 0.0 && b == 0.0) 0.0 else (atan2(b, a) * 180 / kotlin.math.PI + 360) % 360
    val h1 = hue(p.b, a1)
    val h2 = hue(q.b, a2)
    val grey = c1 * c2 == 0.0
    val dh = when {
        grey -> 0.0
        h2 - h1 > 180 -> h2 - h1 - 360
        h2 - h1 < -180 -> h2 - h1 + 360
        else -> h2 - h1
    }
    val dH = 2 * sqrt(c1 * c2) * sin(rad(dh / 2))
    val l = (p.l + q.l) / 2
    val c = (c1 + c2) / 2
    val h = when {
        grey -> h1 + h2
        abs(h1 - h2) <= 180 -> (h1 + h2) / 2
        h1 + h2 < 360 -> (h1 + h2 + 360) / 2
        else -> (h1 + h2 - 360) / 2
    }
    val t = 1 - 0.17 * cos(rad(h - 30)) + 0.24 * cos(rad(2 * h)) + 0.32 * cos(rad(3 * h + 6)) - 0.20 * cos(rad(4 * h - 63))
    val x = (q.l - p.l) / (1 + 0.015 * (l - 50).pow(2) / sqrt(20 + (l - 50).pow(2)))
    val y = (c2 - c1) / (1 + 0.045 * c)
    val z = dH / (1 + 0.015 * c * t)
    val rt = -sin(rad(60 * exp(-((h - 275) / 25).pow(2)))) * 2 * chroma7(c)
    return sqrt(x * x + y * y + z * z + rt * y * z)
}

internal fun colorDifference(a: Int, b: Int, blindness: ColorBlindness? = null): Double =
    ciede2000(labOf(a, blindness), labOf(b, blindness))

class ColorDifferenceTest {
    /** Reference pairs of Sharma, Wu and Dalal (2005), chosen from the hue, chroma and rotation branches. */
    @Test fun ciede2000_matches_the_published_reference_pairs() {
        fun check(expected: Double, p: Lab, q: Lab) = assertEquals(expected, ciede2000(p, q), 0.0001)
        check(2.0425, Lab(50.0, 2.6772, -79.7751), Lab(50.0, 0.0, -82.7485))
        check(2.3669, Lab(50.0, 0.0, 0.0), Lab(50.0, -1.0, 2.0))
        check(7.2195, Lab(50.0, 2.49, -0.001), Lab(50.0, -2.49, 0.0011))
        check(27.1492, Lab(50.0, 2.5, 0.0), Lab(73.0, 25.0, -18.0))
        check(1.2644, Lab(60.2574, -34.0099, 36.2677), Lab(60.4626, -34.1751, 39.4387))
        check(0.9082, Lab(2.0776, 0.0795, -1.1350), Lab(0.9033, -0.0636, -0.5514))
    }

    @Test fun srgb_converts_to_lab() {
        val red = labOf(0xFFFF0000.toInt())
        assertEquals(53.24, red.l, 0.05, hexOf(0xFFFF0000.toInt()))
        assertEquals(80.09, red.a, 0.05)
        assertEquals(67.20, red.b, 0.05)
        assertEquals(0.0, colorDifference(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt()), 1e-9)
    }
}
