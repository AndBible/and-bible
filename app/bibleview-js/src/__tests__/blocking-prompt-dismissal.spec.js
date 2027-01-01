import {afterEach, describe, expect, it, vi} from "vitest";
import {flushPromises, mount} from "@vue/test-utils";
import {defineComponent, h, provide, reactive} from "vue";
import InputText from "@/components/modals/InputText.vue";
import AreYouSure from "@/components/modals/AreYouSure.vue";
import ModalDialog from "@/components/modals/ModalDialog.vue";
import {useModal} from "@/composables/modal";
import {androidKey, appSettingsKey, calculatedConfigKey, configKey, modalKey, stringsKey} from "@/types/constants";

let wrapper;

afterEach(() => {
    wrapper?.unmount();
    document.body.innerHTML = "";
    vi.unstubAllGlobals();
});

function mountPrompt(component) {
    document.body.innerHTML = '<div id="modals"></div>';
    vi.stubGlobal("ResizeObserver", class {
        observe() {}
        disconnect() {}
    });
    let modals;
    const host = defineComponent({
        setup() {
            modals = useModal({reportModalState() {}, reportPressInModal() {}});
            provide(modalKey, modals);
            return () => h(component);
        },
    });
    wrapper = mount(host, {
        attachTo: document.body,
        global: {
            provide: {
                [appSettingsKey]: reactive({topOffset: 0, bottomOffset: 0}),
                [configKey]: {},
                [calculatedConfigKey]: {},
                [androidKey]: {},
                [stringsKey]: {cancel: "Cancel", ok: "OK", yes: "Yes", inputPlaceholder: "Text"},
            },
            stubs: {FontAwesomeIcon: true},
        },
    });
    return {prompt: wrapper.findComponent(component), modals};
}

const dismissals = [
    ["toolbar", ".modal-toolbar button"],
    ["backdrop", ".modal-backdrop"],
    ["Escape", null],
    ["footer Cancel", ".modal-footer button"],
];

const prompts = [
    {name: "InputText", component: InputText, open: vm => vm.inputText("Original text"), cancelled: null},
    {name: "AreYouSure", component: AreYouSure, open: vm => vm.areYouSure(), cancelled: undefined},
];

for (const {name, component, open, cancelled} of prompts) {
    describe(`${name} with the real ModalDialog`, () => {
        it.each(dismissals)("%s cancels once and unmounts cleanly", async (_name, selector) => {
            const {prompt, modals} = mountPrompt(component);
            const settled = vi.fn();
            const result = open(prompt.vm).then(settled);
            await flushPromises();

            expect(prompt.findComponent(ModalDialog).exists()).toBe(true);
            expect(modals.modalOpen.value).toBe(true);
            expect(document.querySelector(".modal-content")).not.toBeNull();
            expect(settled).not.toHaveBeenCalled();

            const target = selector ? document.querySelector(selector) : document;
            const dismiss = () => selector
                ? target.click()
                : document.dispatchEvent(new KeyboardEvent("keyup", {key: "Escape"}));
            // Repeated user events before Vue unmounts must not settle twice.
            dismiss();
            dismiss();
            await flushPromises();

            expect(settled).toHaveBeenCalledExactlyOnceWith(cancelled);
            await result;
            expect(prompt.findComponent(ModalDialog).exists()).toBe(false);
            expect(document.querySelector(".modal-content")).toBeNull();
            expect(document.querySelector(".modal-backdrop")).toBeNull();
            expect(modals.modalOpen.value).toBe(false);

            document.dispatchEvent(new KeyboardEvent("keyup", {key: "Escape"}));
            await flushPromises();
            expect(settled).toHaveBeenCalledTimes(1);

            // The prompt remains usable after cancellation, with a fresh result.
            const reopened = vi.fn();
            const nextResult = open(prompt.vm).then(reopened);
            await flushPromises();
            expect(modals.modalOpen.value).toBe(true);
            expect(reopened).not.toHaveBeenCalled();
            document.querySelector(".modal-footer button").click();
            await flushPromises();
            expect(reopened).toHaveBeenCalledExactlyOnceWith(cancelled);
            await nextResult;
            expect(modals.modalOpen.value).toBe(false);
            expect(settled).toHaveBeenCalledTimes(1);
        });
    });
}

describe("Enter in InputText", () => {
    async function openPrompt() {
        const {prompt} = mountPrompt(InputText);
        const settled = vi.fn();
        prompt.vm.inputText("John 3:16").then(settled);
        await flushPromises();
        const press = async init => {
            const event = new KeyboardEvent("keydown", {key: "Enter", bubbles: true, cancelable: true, ...init});
            document.querySelector(".text-input").dispatchEvent(event);
            await flushPromises();
            return event;
        };
        return {settled, press};
    }

    it("submits the text like OK", async () => {
        const {settled, press} = await openPrompt();
        const input = document.querySelector(".text-input");
        input.value = "John 3:17";
        input.dispatchEvent(new Event("input"));
        const event = await press();
        expect(settled).toHaveBeenCalledExactlyOnceWith("John 3:17");
        // The note's editor gets the focus back: the key must not also make a new line there.
        expect(event.defaultPrevented).toBe(true);
        expect(document.querySelector(".modal-content")).toBeNull();
    });

    // Safari tells of the Enter that ends a composition after compositionend, only with the key code 229.
    // A held Enter can come from the button that opened the dialog.
    it.each([
        ["an Enter that confirms a composition", {isComposing: true}],
        ["Safari's Enter that confirms a composition", {keyCode: 229}],
        ["a repeated Enter", {repeat: true}],
        ["another key", {key: "a"}],
    ])("%s does not submit", async (_name, init) => {
        const {settled, press} = await openPrompt();
        await press(init);
        expect(settled).not.toHaveBeenCalled();
        expect(document.querySelector(".modal-content")).not.toBeNull();
        await press();
        expect(settled).toHaveBeenCalledExactlyOnceWith("John 3:16");
    });
});
