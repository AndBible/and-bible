/*
 * Copyright (c) 2026 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

import Color from "color";

/** rgb(215, 13, 13) as a signed ARGB int, the day red-letter color unless the user picks another. */
export const defaultDayRedLetterColor = 0xFFD70D0D | 0;
/** rgb(255, 100, 100) as a signed ARGB int: brighter for legibility on dark backgrounds. */
export const defaultNightRedLetterColor = 0xFFFF6464 | 0;

export type RedLetterColors = {
    dayRedLetterColor?: number | null,
    nightRedLetterColor?: number | null,
}

/**
 * CSS color for the words of Jesus ("red letters") in the current mode, or null in monochrome mode, where
 * they keep the normal text color. A missing color (an older app config) falls back to the default.
 */
export function redLetterColor(colors: RedLetterColors, nightMode: boolean, monochromeMode: boolean): string | null {
    if (monochromeMode) return null;
    const argb = nightMode
        ? colors.nightRedLetterColor ?? defaultNightRedLetterColor
        : colors.dayRedLetterColor ?? defaultDayRedLetterColor;
    return Color(argb).hsl().string();
}
