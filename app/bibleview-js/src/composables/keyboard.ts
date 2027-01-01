/*
 * Copyright (c) 2021-2022 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

import {setupDocumentEventListener, setupWindowEventListener} from "@/utils";
import {UseAndroid} from "@/composables/android";
import {useScroll} from "@/composables/scroll";
import {computed, ComputedRef, onBeforeUnmount, onMounted, ref, watch} from "vue";
import {sortBy} from "lodash";
import {isEditable} from "@/bridge/reading-escape";

const altKeys: Set<string> = new Set(["ArrowUp", "ArrowDown", "ArrowLeft", "ArrowRight", "KeyM", "KeyO"]);
const ctrlKeys: Set<string> = new Set(["KeyC", "KeyF", "KeyB", "KeyW"]);
const editorCtrlKeys: Set<string> = new Set(["KeyB", "KeyC"]);

const keys: Set<string> = new Set(["ArrowUp", "ArrowDown", "Space"]);
const handleJsSide: Set<string> = new Set(["ArrowUp", "ArrowDown"]);

type KeyboardEventHandler = ((event: any) => boolean) | (() => boolean)

/**
 * @param scrollToTextEnd handles End pressed on [target] outside text fields; returns false when the key is for the
 *     browser (a list of a dialog, an open editor)
 */
export function useKeyboard(
    {onKeyDown, setEditing}: UseAndroid,
    {doScrolling}: ReturnType<typeof useScroll>,
    lineHeight: ComputedRef<number>,
    scrollToTextEnd: (target: EventTarget | null) => boolean,
) {
    const editorMode = ref(0);
    const isEditing = computed(() => editorMode.value > 0);

    watch(isEditing, value => {
        setEditing(value);
    })

    let handlers: {priority: number, handler: KeyboardEventHandler}[] = [];

    function setupKeyboardListener(handler: KeyboardEventHandler, priority: number = 0) {
        onMounted(() => {
            handlers.push({handler, priority});
            handlers = sortBy(handlers, [v => -v.priority]);
        })
        onBeforeUnmount(() => {
            const idx = handlers.findIndex( v => v.handler === handler && v.priority === priority);
            handlers.splice(idx, 1);
        })
    }

    function executeCustomHandlers(e: KeyboardEvent) {
        for(const h of handlers) {
            const result = h.handler(e);
            if(result) return true;
        }
        return false;
    }

    function handleReadingKey(e: KeyboardEvent) {
        if (isEditing.value && (window as any).__abNativeReadingChords === true && !e.metaKey &&
            !(e.ctrlKey && e.altKey) && ((e.ctrlKey && ctrlKeys.has(e.code)) || (e.altKey && altKeys.has(e.code)))) return;
        if(executeCustomHandlers(e)) {
            e.preventDefault();
            e.stopPropagation();
            return;
        }
        // Keep this chord contract aligned with sharedUi's ReadingShortcuts.kt. Command is not Control.
        if (e.metaKey || (e.ctrlKey && e.altKey)) return;
        // The browser's own End goes to the end of the page, an empty space below the text (#4445).
        if (e.key === "End" && !e.altKey && !e.shiftKey && !isEditable(e.target)) {
            if (scrollToTextEnd(e.target)) {
                e.preventDefault();
                e.stopPropagation();
            }
            return;
        }
        if (keys.has(e.code) || (e.altKey && altKeys.has(e.code)) || (e.ctrlKey && ctrlKeys.has(e.code))) {
            console.log("Base listener", e);
            let key = e.code;
            if (isEditing.value && (e.altKey || (e.ctrlKey && (editorCtrlKeys.has(e.code) || (window as any).__abNativeReadingChords === true)))) {
                // The editor owns copy, bold and Option navigation, without a delayed native editing flag.
                return;
            }
            if (e.altKey) {
                key = "Alt" + key;
            }
            if (e.ctrlKey) {
                key = "Ctrl" + key;
            }

            if(handleJsSide.has(key)) {
                if(isEditing.value) return
                else if(key === "ArrowDown") {
                    doScrolling(window.scrollY + lineHeight.value, 50);
                } else if(key === "ArrowUp") {
                    doScrolling(window.scrollY - lineHeight.value, 50);
                }
            } else {
                if(key === "Space" && isEditing.value) return;
                onKeyDown(key);
            }
            e.preventDefault();
            e.stopPropagation();
        }
    }

    setupDocumentEventListener("keydown", (e: KeyboardEvent) => {
        // UIKit owns modified reading chords on iOS: WKContentView can bubble a press without a DOM keydown.
        // Never execute the same chord again if WebKit also emits it. Plain arrows/Space stay DOM-owned.
        const nativeChord = !e.metaKey && !(e.ctrlKey && e.altKey) &&
            ((e.ctrlKey && ctrlKeys.has(e.code)) || (e.altKey && altKeys.has(e.code)));
        if ((window as any).__abNativeReadingChords === true && nativeChord) return;
        handleReadingKey(e);
    });
    setupWindowEventListener("andbible-native-reading-key", (event: Event) => {
        const detail = (event as CustomEvent<KeyboardEventInit>).detail;
        const key = detail.code?.startsWith("Key") ? detail.code.slice(3).toLowerCase() : detail.code;
        handleReadingKey(new KeyboardEvent("keydown", {...detail, key}));
    });

    return {editorMode, isEditing, setupKeyboardListener};
}
