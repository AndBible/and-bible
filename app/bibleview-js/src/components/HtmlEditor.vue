<!--
  - Copyright (c) 2021-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
  -
  - This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
  -
  - AndBible is free software: you can redistribute it and/or modify it under the
  - terms of the GNU General Public License as published by the Free Software Foundation,
  - either version 3 of the License, or (at your option) any later version.
  -
  - AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
  - without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  - See the GNU General Public License for more details.
  -
  - You should have received a copy of the GNU General Public License along with AndBible.
  - If not, see http://www.gnu.org/licenses/.
  -->

<template>
  <ModalDialog v-if="showHelp" @close="showHelp = false" blocking locate-top>
    {{ sprintf(strings.refParserHelp, "RefParser") }}
    <a @click="openDownloads">{{ strings.openDownloads }}</a>
    <template #title>
      {{ strings.inputReference }}
    </template>
  </ModalDialog>
  <InputText ref="inputText">
    {{ strings.inputReference }}
    <template #buttons>
      <button v-if="!hasRefParser" class="modal-action-button right" @touchstart.stop @click="showHelp = !showHelp">
        <FontAwesomeIcon icon="question-circle"/>
      </button>
      <button class="modal-action-button right" @touchstart.stop @click="refChooserDialog">
        <FontAwesomeIcon icon="hand-pointer"/>
      </button>
    </template>
  </InputText>
  <div @click.stop class="edit-area pell">
    <div ref="editorElement" class="html-editor"/>
    <div class="saved-notice" v-if="!dirty">
      <FontAwesomeIcon icon="save"/>
    </div>
  </div>
</template>

<script lang="ts" setup>
import {computed, inject, onBeforeUnmount, onMounted, onUnmounted, ref, shallowRef, withDefaults} from "vue";
import {useCommon} from "@/composables";
import {exec, init, queryCommandState} from "@/lib/pell/pell";
import InputText from "@/components/modals/InputText.vue";
import {useStrings} from "@/composables/strings";
import {FontAwesomeIcon} from "@fortawesome/vue-fontawesome";
import {faBible, faIndent, faListOl, faListUl, faOutdent, faRobot, faTimes,} from "@fortawesome/free-solid-svg-icons";
import type {NoteEditorContext} from "@/components/EditableText.vue";
import {icon} from "@fortawesome/fontawesome-svg-core";
import ModalDialog from "@/components/modals/ModalDialog.vue";
import {setupElementEventListener} from "@/utils";
import {androidKey, appSettingsKey, customFeaturesKey, keyboardKey} from "@/types/constants";
import {isInsideOwnScrollBox, scrollEditorToolbarIntoView, useCursorInShrinkingField, useToolbarTouches} from "@/composables/editor-toolbar";
import {editorLook, looksLike} from "@/composables/editor-look";
import {useNoteSave} from "@/composables/note-save";
import {NoteCaret, placeNoteCaret} from "@/composables/note-caret";
import DOMPurify from "dompurify";
import {OSIS_PURIFY_CONFIG, PURIFY_CONFIG} from "@/composables/slot-html-content";

const props = withDefaults(defineProps<{
    text: string,
    noteEditorContext?: NoteEditorContext | null,
    contentTypeName?: string
    /** The text is OSIS, whose elements are to be kept. */
    osis?: boolean
    /** Where the note was tapped to open it; the cursor goes to the end without it. */
    caret?: NoteCaret | null
    /** Opened with a tap, also one beside the text, and not with a button. */
    tapped?: boolean
    /** A whole page, not a note: the cursor stays at its start and nothing scrolls. */
    atStart?: boolean
}>(), {
    noteEditorContext: null,
    contentTypeName: "HTML",
    osis: false,
    caret: null,
    tapped: false,
    atStart: false
});
const emit = defineEmits(["save", "close"]);

const android = inject(androidKey)!;
const appSettings = inject(appSettingsKey)!;
const {parse, features} = inject(customFeaturesKey)!
const {editorMode} = inject(keyboardKey)!;
const hasRefParser = computed(() => features.has("RefParser"));
const editorElement = shallowRef<HTMLElement | null>(null);

type EditorElement = HTMLElement & { content: HTMLElement }

const editor = ref<EditorElement | null>(null);
const inputText = ref<InstanceType<typeof InputText> | null>(null);
const strings = useStrings();
const showHelp = ref(false);

const oList = {
    icon: icon(faListOl).html,
    title: 'Ordered List',
    state: () => queryCommandState('insertOrderedList'),
    result: () => exec('insertOrderedList')
};

const uList = {
    icon: icon(faListUl).html,
    title: 'Unordered List',
    state: () => queryCommandState('insertUnorderedList'),
    result: () => exec('insertUnorderedList')
}

const indent = {
    icon: icon(faIndent).html,
    title: 'Indent',
    result: () => exec('indent')
}

const outdent = {
    icon: icon(faOutdent).html,
    title: 'Indent',
    result: () => exec('outdent')
}

const close = {
    icon: icon(faTimes).html,
    class: "end",
    title: 'Close',
    managesFocus: true,
    result: () => {
        save();
        emit('close')
    }
}

const bibleLink = {
    name: 'bibleLink',
    icon: icon(faBible).html,
    title: 'Insert bible reference',
    managesFocus: true,
    result: async () => {
        const originalRange = document.getSelection()?.getRangeAt(0);
        //Always add the "en" language, so at least the english parser always exists.
        let error = ""

        if (originalRange) {
            let text: string | null = originalRange.toString();
            let parsed = "";
            //Keep trying to get a bible reference until either
            //    * It is successfully parsed (parsed != "") or
            //    * The user cancels (text === null)
            while (parsed === "" && text !== null) {
                text = await inputText.value!.inputText(text, error);
                if (text !== null) {
                    parsed = await android.parseRef(text)
                    if(parsed === "") {
                        parsed = parse(text)
                    }
                    if (parsed === "") {
                        error = strings.invalidReference;
                    } else {
                        error = "";
                    }
                }
            }
            if (text !== null) {
                document.getSelection()!.removeAllRanges();
                if (originalRange) {
                    document.getSelection()!.addRange(originalRange);
                }
                if (!originalRange || originalRange.collapsed) {
                    exec('insertHTML', `<a href="osis://?osis=${parsed}">${text}</a>`);
                } else {
                    exec('createLink', `osis://?osis=${parsed}`)
                }
            }
            editor.value!.content.focus();
        }
    }
}

const editText = ref(props.text);
const look = editorLook(props.text, (property, value) => looksLike(editor.value!.content, property, value));
// What is saved is not [editText] itself, which can have a look that the browser added.
const {dirty, save, savedText} = useNoteSave(editText, text => emit('save', text), text => look.remove(text));

const aiAction = {
    icon: icon(faRobot).html,
    title: 'AI',
    managesFocus: true,
    result: () => {
        if (!props.noteEditorContext) return;
        save();
        android.noteEditorLlmAction(
            props.noteEditorContext.entityType,
            props.noteEditorContext.entityId,
            savedText(),
            props.contentTypeName
        );
        emit('close');
    }
}

const divider = {divider: true};

function openDownloads() {
    showHelp.value = false;
    android.openDownloads();
}

async function refChooserDialog() {
    inputText.value!.setText(await android.refChooserDialog());
}

function scrollToCursor() {
    const el = editorElement.value;
    if (!el || !editor.value?.content.contains(document.activeElement)) return;
    const actionbar = el.querySelector('.pell-actionbar');
    if (!actionbar) return;
    scrollEditorToolbarIntoView(actionbar, appSettings.topOffset, appSettings.bottomOffset, appSettings.disableAnimations, appSettings.activeWindow);
}

// When the on-screen keyboard opens/closes, the visual viewport changes and the editor
// toolbar may end up hidden behind the keyboard. Scroll to keep cursor and toolbar visible.
function onViewportResize() {
    scrollToCursor();
}

onMounted(() => {
    editor.value = init({
        element: editorElement.value!,
        onChange: (html: string) => {
            look.remember(html);
            editText.value = html;
        },
        actions: [
            'bold', 'italic', 'underline', divider, oList, uList, divider, outdent, indent, divider, bibleLink,
            ...(props.noteEditorContext && appSettings.llmConfigured ? [divider, aiAction] : []),
            close
        ],
    });
    // The text can come from an AI model (#4422). [editText] stays as it is: a note that is only opened is not saved.
    editor.value!.content.innerHTML = DOMPurify.sanitize(editText.value, props.osis ? OSIS_PURIFY_CONFIG : PURIFY_CONFIG);
    // As in the Markdown editor: the focus alone would show the start of the text.
    const {content} = editor.value!;
    content.focus({preventScroll: props.atStart || (props.tapped && !isInsideOwnScrollBox(content))});
    if (!props.atStart) {
        // After a tap the page only stays where the tapped place was; without that place it does not move.
        placeNoteCaret(editor.value!.content, props.caret, appSettings.topOffset, appSettings.bottomOffset,
            !props.tapped || !!props.caret);
        // Opened with the edit button: no keyboard may open to resize the view, so the toolbar is shown at once.
        if (!props.tapped) scrollToCursor();
    }
    editorMode.value ++;
    window.visualViewport?.addEventListener("resize", onViewportResize);
});

useToolbarTouches(() => editorElement.value?.querySelector('.pell-actionbar'));
useCursorInShrinkingField(() => editor.value?.content);

// Esc closes the editor on key-up; marking the key-down used keeps the page from also reporting it as an Esc-Back to
// the host (focus on the toolbar button would otherwise close Find as well, #4203).
setupElementEventListener(editorElement, "keydown", e => {
    if (e.key === "Escape") e.preventDefault();
})

setupElementEventListener(editorElement, "keyup", e => {
    if (e.key === "Escape") {
        save();
        emit('close')
        e.stopPropagation()
    }
})

onBeforeUnmount(() => {
    window.visualViewport?.removeEventListener("resize", onViewportResize);
});

onUnmounted(() => {
    editorMode.value --;
})

const {sprintf} = useCommon();
</script>
<style lang="scss">
@use "@/lib/pell/pell.scss" as pell;
@use "@/common.scss" as *;
@use "@/editor-common.scss";

.edit-area .pell-content {
  padding: 0 7px 5px 7px;
  z-index: 1;
  position: relative;
}

.header {
  display: flex;
  justify-content: space-between;
  width: 100%;
}
</style>
