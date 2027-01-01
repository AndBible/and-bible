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

// Hardware Esc while the Bible text holds the keyboard focus on Android (#4203). The WebView hands the key to the page
// and consumes it, so the activity never sees it. The page therefore decides, as desktop and iOS do: a bubble-phase
// listener reports an Esc that nothing in the page used (no preventDefault, no stopPropagation), that is not part of an
// IME composition and that is not typed into an editable (the note editors own Esc). Native then runs the host's Back
// for Esc (`NavHostComposeActivity.escapeBack`; auto-repeat keydowns are ignored), which never walks history or exits.

type EscapeWindow = Window & {androidEscape?: {escape: () => void}};

/** Whether a key pressed on [node] belongs to a text field or an editor. */
export function isEditable(node: EventTarget | null): boolean {
    const n = node as HTMLElement | null;
    if (!n || n.nodeType !== 1) return false;
    const tag = n.tagName;
    if (tag === "TEXTAREA" || tag === "SELECT") return true;
    if (tag === "INPUT") {
        const type = ((n as HTMLInputElement).type || "text").toLowerCase();
        return !["button", "checkbox", "radio", "submit", "reset", "range", "color", "image", "file"].includes(type);
    }
    return !!n.isContentEditable;
}

/** Installs the listener when the Android host offers `androidEscape`; returns its remover, or null without the bridge. */
export function installReadingEscape(w: Window = window): (() => void) | null {
    const bridge = (w as EscapeWindow).androidEscape;
    if (!bridge) return null;
    // The Android WebView reports a held key's auto-repeats with repeat=false (seen on API 34), so `e.repeat` alone does
    // not make a hold one action: a reported Esc also blocks further keydowns until its key-up (or a focus loss).
    let held = false;
    const release = () => { held = false; };
    const listener = (e: KeyboardEvent) => {
        if (e.key !== "Escape" || e.defaultPrevented || e.isComposing || e.keyCode === 229) return;
        if (e.repeat || held) return; // one action per press, like the native path: a held Esc must not close every layer
        if (e.ctrlKey || e.altKey || e.metaKey || e.shiftKey) return;
        if (isEditable(e.target)) return;
        held = true;
        try {
            bridge.escape();
        } catch (_) {
            // A missing or failing host must not break the page.
        }
    };
    const keyup = (e: KeyboardEvent) => { if (e.key === "Escape") release(); };
    w.addEventListener("keydown", listener, false);
    w.addEventListener("keyup", keyup, true);
    // A key-up can be lost to a native window or another app; any of these ends the hold so later presses still count.
    w.addEventListener("blur", release);
    w.addEventListener("focus", release);
    w.addEventListener("pagehide", release);
    w.document?.addEventListener("visibilitychange", release);
    return () => {
        w.removeEventListener("keydown", listener, false);
        w.removeEventListener("keyup", keyup, true);
        w.removeEventListener("blur", release);
        w.removeEventListener("focus", release);
        w.removeEventListener("pagehide", release);
        w.document?.removeEventListener("visibilitychange", release);
    };
}
