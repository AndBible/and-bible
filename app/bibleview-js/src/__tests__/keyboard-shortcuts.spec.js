import {afterEach, describe, expect, it, vi} from "vitest";
import {mount} from "@vue/test-utils";
import {defineComponent, nextTick, ref} from "vue";
import {useKeyboard} from "@/composables/keyboard";

const wrappers = [];
afterEach(() => { for (const wrapper of wrappers.splice(0)) wrapper.unmount(); });

function keyboard() {
    const commands = [];
    const scrollToTextEnd = vi.fn(() => true);
    let api;
    wrappers.push(mount(defineComponent({
        setup() {
            api = useKeyboard({onKeyDown: key => commands.push(key), setEditing: vi.fn()},
                {doScrolling: vi.fn()}, ref(20), scrollToTextEnd);
            return () => null;
        },
    })));
    const press = (code, modifiers = {}) => {
        const event = new KeyboardEvent("keydown", {code, bubbles: true, cancelable: true, ...modifiers});
        document.dispatchEvent(event);
        return event;
    };
    return {commands, api, press, scrollToTextEnd};
}

describe("reading shortcut ownership", () => {
    it("keeps editor copy, bold and Option navigation in the editor", async () => {
        const {commands, api, press} = keyboard();
        api.editorMode.value++;
        await nextTick();
        for (const [code, modifiers] of [
            ["KeyB", {ctrlKey: true}], ["KeyC", {ctrlKey: true}],
            ["ArrowDown", {altKey: true}], ["ArrowLeft", {altKey: true}],
        ]) expect(press(code, modifiers).defaultPrevented).toBe(false);
        expect(commands).toEqual([]);
        expect(press("KeyF", {ctrlKey: true}).defaultPrevented).toBe(true);
        expect(commands).toEqual(["CtrlKeyF"]);
    });

    it("leaves End to the editor while a note is edited, wherever the focus is (#4445)", async () => {
        const {api, press, scrollToTextEnd} = keyboard();
        api.editorMode.value++;
        await nextTick();
        // As after a tap on the editor's toolbar: the key does not come from the text field itself.
        expect(press("End", {key: "End"}).defaultPrevented).toBe(false);
        expect(scrollToTextEnd).not.toHaveBeenCalled();
        api.editorMode.value--;
        await nextTick();
        expect(press("End", {key: "End"}).defaultPrevented).toBe(true);
    });

    it("is editing only while an editor is open", () => {
        const {api} = keyboard();
        const editing = [-1, 0, 1, 2].map(open => { api.editorMode.value = open; return api.isEditing.value; });
        expect(editing).toEqual([false, false, true, true]);
    });

    it("does not reinterpret Command or mixed Control+Option as reading chords", () => {
        const {commands, press} = keyboard();
        for (const modifiers of [{metaKey: true, ctrlKey: true}, {ctrlKey: true, altKey: true}]) {
            expect(press("KeyF", modifiers).defaultPrevented).toBe(false);
        }
        expect(commands).toEqual([]);
    });

    it("does not swallow retired Option+W and unmapped Option+G", () => {
        const {commands, press} = keyboard();
        expect(press("KeyW", {altKey: true}).defaultPrevented).toBe(false);
        expect(press("KeyG", {altKey: true}).defaultPrevented).toBe(false);
        expect(commands).toEqual([]);
    });

    it("uses one native owner on iOS even when WebKit also sends the DOM keydown", () => {
        window.__abNativeReadingChords = true;
        try {
            const {commands, press} = keyboard();
            press("KeyF", {ctrlKey: true});
            expect(commands).toEqual([]);
            window.dispatchEvent(new CustomEvent("andbible-native-reading-key", {
                detail: {code: "KeyF", ctrlKey: true},
            }));
            expect(commands).toEqual(["CtrlKeyF"]);
        } finally { delete window.__abNativeReadingChords; }
    });

    it("preserves the key value required by priority handlers on the native route", () => {
        const {commands, api} = keyboard();
        let receivedKey;
        // Register within a component so the composable's mount/unmount owns the handler.
        wrappers.push(mount(defineComponent({setup() {
            api.setupKeyboardListener(e => { receivedKey = e.key; return e.key === "b"; });
            return () => null;
        }})));
        window.dispatchEvent(new CustomEvent("andbible-native-reading-key", {
            detail: {code: "KeyB", ctrlKey: true},
        }));
        expect(receivedKey).toBe("b");
        expect(commands).toEqual([]);
    });

    it("leaves unsupported native chords available to DOM priority handlers on iOS", () => {
        window.__abNativeReadingChords = true;
        try {
            const {api, press} = keyboard();
            let notes = 0;
            wrappers.push(mount(defineComponent({setup() {
                api.setupKeyboardListener(e => { if (e.code === "KeyN") { notes++; return true; } return false; });
                return () => null;
            }})));
            press("KeyN", {ctrlKey: true});
            expect(notes).toBe(1);
        } finally { delete window.__abNativeReadingChords; }
    });

    it("leaves all native iOS reading chords to the editor while editing", () => {
        window.__abNativeReadingChords = true;
        try {
            const {commands, api, press} = keyboard();
            let handled = 0;
            wrappers.push(mount(defineComponent({setup() {
                api.setupKeyboardListener(() => { handled++; return true; });
                return () => null;
            }})));
            api.editorMode.value++;
            for (const code of ["KeyF", "KeyB", "KeyC", "KeyW"]) {
                expect(press(code, {ctrlKey: true}).defaultPrevented).toBe(false);
                window.dispatchEvent(new CustomEvent("andbible-native-reading-key", {detail: {code, ctrlKey: true}}));
            }
            for (const code of ["ArrowDown", "ArrowUp", "ArrowLeft", "ArrowRight", "KeyM", "KeyO"]) {
                expect(press(code, {altKey: true}).defaultPrevented).toBe(false);
                window.dispatchEvent(new CustomEvent("andbible-native-reading-key", {detail: {code, altKey: true}}));
            }
            expect(commands).toEqual([]);
            expect(handled).toBe(0);
        } finally { delete window.__abNativeReadingChords; }
    });

    it("checks editor ownership at dispatch time for the native iOS route", async () => {
        const {commands, api} = keyboard();
        // Prove the native route is live before checking the editor gate.
        window.dispatchEvent(new CustomEvent("andbible-native-reading-key", {
            detail: {code: "KeyB", ctrlKey: true},
        }));
        expect(commands).toEqual(["CtrlKeyB"]);
        api.editorMode.value++;
        // No nextTick: a delayed native setEditing notification must not decide ownership.
        window.dispatchEvent(new CustomEvent("andbible-native-reading-key", {
            detail: {code: "KeyB", ctrlKey: true},
        }));
        expect(commands).toEqual(["CtrlKeyB"]);
    });

    it("delivers all reading chords with a legacy desktop bridge and no native ownership flag", () => {
        window.webkit = {messageHandlers: {bridge: {}}};
        try {
            const {commands, press} = keyboard();
            for (const code of ["KeyF", "KeyB", "KeyC", "KeyW"]) press(code, {ctrlKey: true});
            for (const code of ["ArrowDown", "ArrowUp", "ArrowLeft", "ArrowRight", "KeyM", "KeyO"]) press(code, {altKey: true});
            expect(commands).toEqual(["CtrlKeyF", "CtrlKeyB", "CtrlKeyC", "CtrlKeyW", "AltArrowDown", "AltArrowUp", "AltArrowLeft", "AltArrowRight", "AltKeyM", "AltKeyO"]);
        } finally { delete window.webkit; }
    });

    it("delivers each supported reading chord once", () => {
        const {commands, press} = keyboard();
        for (const code of ["KeyF", "KeyB", "KeyC", "KeyW"]) press(code, {ctrlKey: true});
        for (const code of ["ArrowDown", "ArrowUp", "ArrowLeft", "ArrowRight", "KeyM", "KeyO"]) {
            press(code, {altKey: true});
        }
        expect(commands).toEqual(["CtrlKeyF", "CtrlKeyB", "CtrlKeyC", "CtrlKeyW", "AltArrowDown",
            "AltArrowUp", "AltArrowLeft", "AltArrowRight", "AltKeyM", "AltKeyO"]);
    });
});
