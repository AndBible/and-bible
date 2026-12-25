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

import {computed, onScopeDispose, Ref, ref} from "vue";
import {Config} from "@/composables/config";
import {cssFontFamily} from "@/utils";

/** Outline that makes text about as much heavier as the real bold of Roboto does. */
export const BOLD_STROKE = "0.04em";

/** Bold with less ink than this, relative to normal text, is not told apart from it in running text. */
const MIN_BOLD_RATIO = 1.2;

const SAMPLE = "Hamburgefonstiv";
const SAMPLE_SIZE = 32;

/**
 * The `-webkit-text-stroke-width` that bold text needs in [fontFamily]: `0` when the engine's own bold is visible.
 *
 * Android's `sans-serif-medium`, `-black`, `-thin` and `-condensed-medium` are families of one weight, and the WebView
 * draws their bold with the very same glyphs as normal text: it makes an artificial bold only when the face is much
 * lighter than the weight asked for. Which families are like that depends on the device's fonts, and an add-on font can
 * be too, so the drawn text is measured instead of looking at the name.
 */
export function boldStrokeFor(fontFamily: string): string {
    const canvas = document.createElement("canvas");
    canvas.width = SAMPLE_SIZE * SAMPLE.length;
    canvas.height = SAMPLE_SIZE * 2;
    const context = canvas.getContext("2d", {willReadFrequently: true});
    if (!context) return "0";

    const font = (weight: number) => `${weight} ${SAMPLE_SIZE}px ${cssFontFamily(fontFamily) || "sans-serif"}`;
    // The canvas ignores a font it cannot parse, and would then draw both weights alike.
    const before = context.font;
    context.font = font(700);
    if (context.font === before) return "0";

    const ink = (weight: number) => {
        context.clearRect(0, 0, canvas.width, canvas.height);
        context.font = font(weight);
        context.fillText(SAMPLE, 0, SAMPLE_SIZE * 1.4);
        const {data} = context.getImageData(0, 0, canvas.width, canvas.height);
        let sum = 0;
        for (let alpha = 3; alpha < data.length; alpha += 4) sum += data[alpha];
        return sum;
    };
    const normal = ink(400);
    return normal > 0 && ink(700) / normal < MIN_BOLD_RATIO ? BOLD_STROKE : "0";
}

/** [boldStrokeFor] the window's font; measured again when a font (of an add-on) has loaded. */
export function useBoldStroke(config: Config): Ref<string> {
    const fontsLoaded = ref(0);
    const onLoaded = () => { fontsLoaded.value++; };
    document.fonts?.addEventListener("loadingdone", onLoaded);
    onScopeDispose(() => document.fonts?.removeEventListener("loadingdone", onLoaded));

    return computed(() => {
        fontsLoaded.value;
        return boldStrokeFor(config.fontFamily);
    });
}
