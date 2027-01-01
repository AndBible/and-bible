<!--
  - Copyright (c) 2021-2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
      <button class="modal-action-button right" @touchstart.stop @click="refChooserDialogHandler">
        <FontAwesomeIcon icon="hand-pointer"/>
      </button>
    </template>
  </InputText>
  <div @click.stop class="edit-area pell">
    <!-- Not v-model: it leaves out the word that the keyboard is still composing, so that word was not saved (#4399).
         The text is that of the field after every input, so rendering again does not write to the field and end the
         word. Only a change made by the editor itself (toolbar, undo) does. -->
    <textarea
        ref="textareaEl"
        class="md-content"
        :value="editText"
        @input="editText = ($event.target as HTMLTextAreaElement).value"
        @keydown="handleKeyDown"
    />
    <!-- mousedown: a press on the bar leaves the focus, and so the keyboard, in the text (#4367) -->
    <div ref="actionbarEl" class="pell-actionbar" @mousedown.prevent>
      <div ref="headingWrapperEl" class="md-popup-wrapper">
        <button class="pell-button" @click="toggleMenu('heading')"><FontAwesomeIcon :icon="faHeading"/></button>
        <div v-if="showHeadingMenu" class="md-popup-menu" :style="popupMenuStyle">
          <button class="md-popup-option" @click="selectHeading(1)">H1</button>
          <button class="md-popup-option" @click="selectHeading(2)">H2</button>
          <button class="md-popup-option" @click="selectHeading(3)">H3</button>
        </div>
      </div>
      <div ref="textStyleWrapperEl" class="md-popup-wrapper">
        <button class="pell-button" @click="toggleMenu('textStyle')"><FontAwesomeIcon :icon="faFont"/></button>
        <div v-if="showTextStyleMenu" class="md-popup-menu" :style="popupMenuStyle">
          <button class="md-popup-option" @click="applyTextStyle('**', '**')"><FontAwesomeIcon :icon="faBold"/></button>
          <button class="md-popup-option" @click="applyTextStyle('*', '*')"><FontAwesomeIcon :icon="faItalic"/></button>
          <button class="md-popup-option" @click="applyTextStyle('<u>', '</u>')"><FontAwesomeIcon :icon="faUnderline"/></button>
        </div>
      </div>
      <span class="pell-divider"/>
      <button class="pell-button" @click="toggleLinePrefix('1. ')"><FontAwesomeIcon :icon="faListOl"/></button>
      <button class="pell-button" @click="toggleLinePrefix('- ')"><FontAwesomeIcon :icon="faListUl"/></button>
      <div ref="indentWrapperEl" class="md-popup-wrapper">
        <button class="pell-button" @click="toggleMenu('indent')"><FontAwesomeIcon :icon="faIndent"/></button>
        <div v-if="showIndentMenu" class="md-popup-menu" :style="popupMenuStyle">
          <button class="md-popup-option" @click="applyIndent(1)"><FontAwesomeIcon :icon="faIndent"/></button>
          <button class="md-popup-option" @click="applyIndent(-1)"><FontAwesomeIcon :icon="faOutdent"/></button>
        </div>
      </div>
      <span class="pell-divider"/>
      <button class="pell-button" :disabled="!canUndo" @click="undo"><FontAwesomeIcon :icon="faUndo"/></button>
      <button class="pell-button" :disabled="redoStack.length === 0" @click="redo"><FontAwesomeIcon :icon="faRedo"/></button>
      <button class="pell-button" @click="insertBibleLink"><FontAwesomeIcon :icon="faBible"/></button>
      <template v-if="noteEditorContext && appSettings.llmConfigured">
        <span class="pell-divider"/>
        <button class="pell-button" @click="triggerAi"><FontAwesomeIcon :icon="faRobot"/></button>
      </template>
      <button class="pell-button end" @click="closeEditor"><FontAwesomeIcon :icon="faTimes"/></button>
    </div>
    <div class="saved-notice" v-if="!dirty">
      <FontAwesomeIcon icon="save"/>
    </div>
  </div>
</template>

<script lang="ts" setup>
import {computed, inject, nextTick, onBeforeUnmount, onMounted, onUnmounted, reactive, ref, watch, withDefaults} from "vue";
import {useCommon} from "@/composables";
import InputText from "@/components/modals/InputText.vue";
import {useStrings} from "@/composables/strings";
import {FontAwesomeIcon} from "@fortawesome/vue-fontawesome";
import {faBold, faItalic, faUnderline, faListOl, faListUl, faIndent, faOutdent, faBible, faTimes, faHeading, faUndo, faRedo, faFont, faRobot} from "@fortawesome/free-solid-svg-icons";
import type {NoteEditorContext} from "@/components/EditableText.vue";
import {debounce} from "lodash";
import ModalDialog from "@/components/modals/ModalDialog.vue";
import {androidKey, appSettingsKey, customFeaturesKey, keyboardKey} from "@/types/constants";
import {findScrollContainer, isInsideOwnScrollBox, scrollEditorToolbarIntoView, useCursorInShrinkingField, useToolbarTouches} from "@/composables/editor-toolbar";
import {useNoteSave} from "@/composables/note-save";

const props = withDefaults(defineProps<{
    text: string,
    noteEditorContext?: NoteEditorContext | null,
    contentTypeName?: string
    /** Opened with a tap and not with a button. */
    tapped?: boolean
    /** A whole page, not a note: the cursor starts at its start and nothing scrolls. */
    atStart?: boolean
}>(), {
    noteEditorContext: null,
    contentTypeName: "MARKDOWN",
    tapped: false,
    atStart: false
});
const emit = defineEmits(["save", "close"]);

const android = inject(androidKey)!;
const appSettings = inject(appSettingsKey)!;
const {parse, features} = inject(customFeaturesKey)!;
const {editorMode} = inject(keyboardKey)!;
const hasRefParser = computed(() => features.has("RefParser"));
const textareaEl = ref<HTMLTextAreaElement | null>(null);
const actionbarEl = ref<HTMLElement | null>(null);
const headingWrapperEl = ref<HTMLElement | null>(null);
const textStyleWrapperEl = ref<HTMLElement | null>(null);
const indentWrapperEl = ref<HTMLElement | null>(null);

useToolbarTouches(() => actionbarEl.value);
useCursorInShrinkingField(() => textareaEl.value);

const inputText = ref<InstanceType<typeof InputText> | null>(null);
const strings = useStrings();
const showHelp = ref(false);

const editText = ref(props.text);
const {dirty, save} = useNoteSave(editText, text => emit("save", text));
const showHeadingMenu = ref(false);
const showTextStyleMenu = ref(false);
const showIndentMenu = ref(false);

interface EditorState {
    text: string;
    selectionStart: number;
    selectionEnd: number;
}

const undoStack = reactive<EditorState[]>([]);
const redoStack = reactive<EditorState[]>([]);
const MAX_UNDO = 100;
const checkpoint = reactive<EditorState>({text: props.text, selectionStart: 0, selectionEnd: 0});
let programmaticChange = false;

const canUndo = computed(() => undoStack.length > 0 || editText.value !== checkpoint.text);

function updateCheckpoint() {
    const ta = textareaEl.value;
    checkpoint.text = editText.value;
    checkpoint.selectionStart = ta?.selectionStart ?? 0;
    checkpoint.selectionEnd = ta?.selectionEnd ?? 0;
}

const commitTyping = debounce(() => {
    if (editText.value === checkpoint.text) return;
    undoStack.push({text: checkpoint.text, selectionStart: checkpoint.selectionStart, selectionEnd: checkpoint.selectionEnd});
    if (undoStack.length > MAX_UNDO) undoStack.shift();
    redoStack.length = 0;
    updateCheckpoint();
}, 800);

function flushTyping() {
    commitTyping.cancel();
    if (editText.value !== checkpoint.text) {
        undoStack.push({text: checkpoint.text, selectionStart: checkpoint.selectionStart, selectionEnd: checkpoint.selectionEnd});
        if (undoStack.length > MAX_UNDO) undoStack.shift();
        updateCheckpoint();
    }
}

function pushUndo() {
    const ta = textareaEl.value;
    if (!ta) return;
    flushTyping();
    undoStack.push({text: editText.value, selectionStart: ta.selectionStart, selectionEnd: ta.selectionEnd});
    if (undoStack.length > MAX_UNDO) undoStack.shift();
    redoStack.length = 0;
    programmaticChange = true;
}

function restoreState(ta: HTMLTextAreaElement, state: EditorState) {
    programmaticChange = true;
    editText.value = state.text;
    checkpoint.text = state.text;
    checkpoint.selectionStart = state.selectionStart;
    checkpoint.selectionEnd = state.selectionEnd;
    nextTick(() => {
        ta.focus();
        ta.selectionStart = state.selectionStart;
        ta.selectionEnd = state.selectionEnd;
    });
}

function undo() {
    const ta = textareaEl.value;
    if (!ta) return;
    commitTyping.cancel();

    // If there's uncommitted typing, undo it first
    if (editText.value !== checkpoint.text) {
        redoStack.push({text: editText.value, selectionStart: ta.selectionStart, selectionEnd: ta.selectionEnd});
        restoreState(ta, checkpoint);
        return;
    }

    if (undoStack.length === 0) return;
    redoStack.push({text: editText.value, selectionStart: ta.selectionStart, selectionEnd: ta.selectionEnd});
    restoreState(ta, undoStack.pop()!);
}

function redo() {
    const ta = textareaEl.value;
    if (!ta || redoStack.length === 0) return;
    commitTyping.cancel();
    undoStack.push({text: editText.value, selectionStart: ta.selectionStart, selectionEnd: ta.selectionEnd});
    restoreState(ta, redoStack.pop()!);
}

function closeAllMenus() {
    showHeadingMenu.value = false;
    showTextStyleMenu.value = false;
    showIndentMenu.value = false;
}

function toggleMenu(menu: 'heading' | 'textStyle' | 'indent') {
    const wasOpen = menu === 'heading' ? showHeadingMenu.value
        : menu === 'textStyle' ? showTextStyleMenu.value
            : showIndentMenu.value;
    closeAllMenus();
    if (!wasOpen) {
        if (menu === 'heading') showHeadingMenu.value = true;
        else if (menu === 'textStyle') showTextStyleMenu.value = true;
        else showIndentMenu.value = true;
        nextTick(placeOpenMenu);
    }
}

// Viewport position of the open toolbar popup menu. The menus are position: fixed, not
// absolute: the editor can be inside scrolling containers that would clip a menu opening
// above the toolbar (#4094).
const popupMenuStyle = ref<Record<string, string>>({});

function openMenuWrapper(): HTMLElement | null {
    if (showHeadingMenu.value) return headingWrapperEl.value;
    if (showTextStyleMenu.value) return textStyleWrapperEl.value;
    if (showIndentMenu.value) return indentWrapperEl.value;
    return null;
}

/**
 * Places the open popup menu against the viewport, above its toggle button, or below it when
 * the space above is too small for the menu and the space below is larger.
 */
function placeOpenMenu() {
    const wrapperEl = openMenuWrapper();
    const menuEl = wrapperEl?.querySelector<HTMLElement>(".md-popup-menu");
    if (!wrapperEl || !menuEl) return;
    const anchor = wrapperEl.getBoundingClientRect();
    const menuHeight = menuEl.getBoundingClientRect().height;
    const viewportHeight = window.innerHeight;
    const openBelow = anchor.top < menuHeight && viewportHeight - anchor.bottom > anchor.top;
    popupMenuStyle.value = openBelow
        ? {position: "fixed", left: `${anchor.left}px`, top: `${anchor.bottom}px`}
        : {position: "fixed", left: `${anchor.left}px`, bottom: `${viewportHeight - anchor.top}px`};
}

function selectHeading(level: number) {
    closeAllMenus();
    toggleHeading(level);
}

function applyTextStyle(prefix: string, suffix: string) {
    closeAllMenus();
    wrapSelection(prefix, suffix);
}

function applyIndent(direction: number) {
    closeAllMenus();
    changeIndent(direction);
}

function autoResize() {
    const ta = textareaEl.value;
    if (ta) {
        // Save scroll positions to prevent a jump when resetting height: the document's, and
        // that of an inline editor's scrolling ancestor, which the collapse clamps to the top
        // (#3870). In the bookmark modal the textarea itself scrolls, bounded by its max-height;
        // Chromium keeps its scrollTop across the height reset (guarded by
        // tests/note-editor-scroll.browser.mjs), so it needs no save/restore (#4337).
        const scrollY = window.scrollY;
        const container = findScrollContainer(ta);
        const containerScrollTop = container?.scrollTop ?? 0;
        ta.style.height = "0";
        ta.style.height = ta.scrollHeight + "px";
        // Restore scroll positions if they shifted during resize
        if (window.scrollY !== scrollY) {
            window.scrollTo({top: scrollY});
        }
        if (container && container.scrollTop !== containerScrollTop) {
            container.scrollTop = containerScrollTop;
        }
    }
}

watch(editText, () => {
    nextTick(autoResize);
    if (programmaticChange) {
        programmaticChange = false;
        updateCheckpoint();
    } else {
        commitTyping();
    }
});

function openDownloads() {
    showHelp.value = false;
    android.openDownloads();
}

async function refChooserDialogHandler() {
    inputText.value?.setText(await android.refChooserDialog());
}

function replaceSelection(replacement: string, cursorOffset?: number) {
    pushUndo();
    const ta = textareaEl.value;
    if (!ta) return;
    const start = ta.selectionStart;
    const end = ta.selectionEnd;
    const before = ta.value.substring(0, start);
    const after = ta.value.substring(end);
    editText.value = before + replacement + after;

    const newPos = cursorOffset !== undefined ? start + cursorOffset : start + replacement.length;
    setCursorAfterEdit(newPos);
}

function wrapSelection(prefix: string, suffix: string) {
    const ta = textareaEl.value;
    if (!ta) return;
    const start = ta.selectionStart;
    const end = ta.selectionEnd;
    const selected = ta.value.substring(start, end);

    if (selected) {
        replaceSelection(prefix + selected + suffix);
    } else {
        replaceSelection(prefix + suffix, prefix.length);
    }
}

function getLineStart(text: string, pos: number): number {
    const idx = text.lastIndexOf("\n", pos - 1);
    return idx === -1 ? 0 : idx + 1;
}

function setCursorAfterEdit(position: number) {
    const ta = textareaEl.value;
    if (!ta) return;
    nextTick(() => {
        ta.focus();
        ta.selectionStart = position;
        ta.selectionEnd = position;
    });
}

function getLineContext(pos: number) {
    const ta = textareaEl.value!;
    const lineStart = getLineStart(ta.value, pos);
    const lineEnd = ta.value.indexOf("\n", pos);
    const actualLineEnd = lineEnd === -1 ? ta.value.length : lineEnd;
    const line = ta.value.substring(lineStart, actualLineEnd);
    const before = ta.value.substring(0, lineStart);
    const after = ta.value.substring(actualLineEnd);
    return {lineStart, lineEnd: actualLineEnd, line, before, after};
}

function toggleHeading(level: number) {
    pushUndo();
    const ta = textareaEl.value;
    if (!ta) return;
    const start = ta.selectionStart;
    const {lineStart, line, before, after} = getLineContext(start);
    const prefix = "#".repeat(level) + " ";

    const headingMatch = line.match(/^(#{1,6})\s/);
    if (headingMatch) {
        const stripped = line.substring(headingMatch[0].length);
        if (headingMatch[1].length === level) {
            editText.value = before + stripped + after;
            setCursorAfterEdit(Math.max(lineStart, start - headingMatch[0].length));
        } else {
            editText.value = before + prefix + stripped + after;
            setCursorAfterEdit(start + prefix.length - headingMatch[0].length);
        }
    } else {
        editText.value = before + prefix + line + after;
        setCursorAfterEdit(start + prefix.length);
    }
}

function toggleLinePrefix(prefix: string) {
    pushUndo();
    const ta = textareaEl.value;
    if (!ta) return;
    const start = ta.selectionStart;
    const {line, before, after} = getLineContext(start);

    if (line.startsWith(prefix)) {
        editText.value = before + line.substring(prefix.length) + after;
        setCursorAfterEdit(start - prefix.length);
    } else {
        editText.value = before + prefix + line + after;
        setCursorAfterEdit(start + prefix.length);
    }
}

function changeIndent(direction: number) {
    pushUndo();
    const ta = textareaEl.value;
    if (!ta) return;
    const start = ta.selectionStart;
    const {lineStart, line, before, after} = getLineContext(start);
    const indent = "  ";

    if (direction > 0) {
        editText.value = before + indent + line + after;
        setCursorAfterEdit(start + indent.length);
    } else if (line.startsWith(indent)) {
        editText.value = before + line.substring(indent.length) + after;
        setCursorAfterEdit(Math.max(lineStart, start - indent.length));
    }
}

async function insertBibleLink() {
    const ta = textareaEl.value;
    if (!ta) return;
    const selStart = ta.selectionStart;
    const selEnd = ta.selectionEnd;
    let text: string | null = ta.value.substring(selStart, selEnd);
    let error = "";
    let parsed = "";

    while (parsed === "" && text !== null) {
        text = await inputText.value?.inputText(text, error) ?? null;
        if (text !== null) {
            parsed = await android.parseRef(text);
            if (parsed === "") {
                parsed = parse(text);
            }
            if (parsed === "") {
                error = strings.invalidReference;
            } else {
                error = "";
            }
        }
    }
    if (text !== null) {
        pushUndo();
        const linkText = ta.value.substring(selStart, selEnd) || text;
        const mdLink = `[${linkText}](osis://?osis=${parsed})`;
        const before = ta.value.substring(0, selStart);
        const after = ta.value.substring(selEnd);
        editText.value = before + mdLink + after;
        setCursorAfterEdit(selStart + mdLink.length);
    } else {
        ta.focus();
    }
}

function closeEditor() {
    save();
    emit("close");
}

function triggerAi() {
    if (!props.noteEditorContext) return;
    save();
    android.noteEditorLlmAction(
        props.noteEditorContext.entityType,
        props.noteEditorContext.entityId,
        editText.value,
        props.contentTypeName
    );
    emit("close");
}

function handleKeyDown(e: KeyboardEvent) {
    if (e.key === "Escape") {
        closeEditor();
        e.stopPropagation();
        return;
    }

    if ((e.ctrlKey || e.metaKey) && e.key === "z" && !e.shiftKey) {
        e.preventDefault();
        undo();
        return;
    }

    if ((e.ctrlKey || e.metaKey) && (e.key === "y" || (e.key === "z" && e.shiftKey))) {
        e.preventDefault();
        redo();
        return;
    }

    if ((e.ctrlKey || e.metaKey) && e.key === "b") {
        e.preventDefault();
        wrapSelection("**", "**");
        return;
    }

    if ((e.ctrlKey || e.metaKey) && e.key === "i") {
        e.preventDefault();
        wrapSelection("*", "*");
        return;
    }

    if ((e.ctrlKey || e.metaKey) && e.key === "u") {
        e.preventDefault();
        wrapSelection("<u>", "</u>");
        return;
    }

    // While a word is composed, Enter accepts it and is no new line. WebKit ends the composition before this key and
    // marks it with the key code 229 only.
    if (e.key === "Enter" && !e.isComposing && e.keyCode !== 229) {
        const ta = textareaEl.value;
        if (!ta) return;
        const pos = ta.selectionStart;
        const lineStart = getLineStart(ta.value, pos);
        const currentLine = ta.value.substring(lineStart, pos);

        // Auto-continue unordered list
        const ulMatch = currentLine.match(/^(\s*)-\s/);
        if (ulMatch) {
            if (currentLine.trim() === "-") {
                e.preventDefault();
                pushUndo();
                editText.value = ta.value.substring(0, lineStart) + ta.value.substring(pos);
                setCursorAfterEdit(lineStart);
                return;
            }
            e.preventDefault();
            pushUndo();
            const prefix = ulMatch[1] + "- ";
            editText.value = ta.value.substring(0, pos) + "\n" + prefix + ta.value.substring(pos);
            setCursorAfterEdit(pos + 1 + prefix.length);
            return;
        }

        // Auto-continue ordered list
        const olMatch = currentLine.match(/^(\s*)(\d+)\.\s/);
        if (olMatch) {
            const num = parseInt(olMatch[2]);
            if (currentLine.trim() === `${num}.`) {
                e.preventDefault();
                pushUndo();
                editText.value = ta.value.substring(0, lineStart) + ta.value.substring(pos);
                setCursorAfterEdit(lineStart);
                return;
            }
            e.preventDefault();
            pushUndo();
            const prefix = olMatch[1] + `${num + 1}. `;
            editText.value = ta.value.substring(0, pos) + "\n" + prefix + ta.value.substring(pos);
            setCursorAfterEdit(pos + 1 + prefix.length);
            return;
        }
    }
}

function scrollToCursor() {
    const ta = textareaEl.value;
    const bar = actionbarEl.value;
    if (!ta || !bar || document.activeElement !== ta) return;
    scrollEditorToolbarIntoView(bar, appSettings.topOffset, appSettings.bottomOffset, appSettings.disableAnimations, appSettings.activeWindow);
}

// When the on-screen keyboard opens/closes, the visual viewport changes and the editor
// toolbar may end up hidden behind the keyboard. Scroll to keep cursor and toolbar visible.
function onViewportResize() {
    scrollToCursor();
    placeOpenMenu();
}

// A scroll of any ancestor (the editor container, the modal, the document) moves the toggle
// button; the fixed menu follows it.
function onAnyScroll() {
    placeOpenMenu();
}

function onDocumentClick(e: MouseEvent) {
    const target = e.target as Node;
    const wrappers = [headingWrapperEl.value, textStyleWrapperEl.value, indentWrapperEl.value];
    if (!wrappers.some(w => w?.contains(target))) {
        closeAllMenus();
    }
}

onMounted(() => {
    const ta = textareaEl.value;
    if (ta) {
        if (props.atStart) ta.setSelectionRange(0, 0);
        // The cursor of a note is at its end: after a tap the focus does not jump there. In a box of its own, such as
        // the bookmark's window, only the box scrolls.
        ta.focus({preventScroll: props.atStart || (props.tapped && !isInsideOwnScrollBox(ta))});
    }
    autoResize();
    // Opened with the edit button: no keyboard may open to resize the view, so the toolbar is shown at once.
    if (!props.tapped && !props.atStart) scrollToCursor();
    editorMode.value++;
    window.visualViewport?.addEventListener("resize", onViewportResize);
    document.addEventListener("click", onDocumentClick, true);
    document.addEventListener("scroll", onAnyScroll, true);
    window.addEventListener("resize", onViewportResize);
});

onBeforeUnmount(() => {
    window.visualViewport?.removeEventListener("resize", onViewportResize);
    document.removeEventListener("click", onDocumentClick, true);
    document.removeEventListener("scroll", onAnyScroll, true);
    window.removeEventListener("resize", onViewportResize);
});

onUnmounted(() => {
    editorMode.value--;
});

const {sprintf} = useCommon();
</script>

<style lang="scss">
@use "@/lib/pell/pell.scss" as pell;
@use "@/common.scss" as *;
@use "@/editor-common.scss";

.md-popup-wrapper {
  position: relative;
  display: inline-block;
}

.md-popup-menu {
  // Fixed, placed by placeOpenMenu(): an absolute menu is clipped by the scrolling editor
  // container of the compact bookmark panel (#4094).
  position: fixed;
  display: flex;
  flex-direction: column;
  background-color: var(--background-color);
  border: 1px solid hsla(0, 0%, 0%, 0.2);
  border-radius: 3px;
  z-index: 10;

  .night & {
    border-color: hsla(0, 0%, 100%, 0.2);
  }
}

.md-popup-option {
  background: transparent;
  border: none;
  color: inherit;
  padding: 10px 16px;
  font-size: 14px;
  font-weight: bold;
  cursor: pointer;
  text-align: left;
  white-space: nowrap;

  &:hover {
    background-color: hsla(0, 0%, 0%, 0.1);
  }

  .night &:hover {
    background-color: hsla(0, 0%, 100%, 0.1);
  }
}

.md-content {
  display: block;
  min-height: 1em;
  padding: 0 7px 5px 7px;
  z-index: 1;
  position: relative;
  box-sizing: border-box;
  width: 100%;
  border: none;
  outline: none;
  resize: none;
  overflow: hidden;
  overflow-wrap: break-word;
  word-break: break-word;
  font-family: inherit;
  font-size: inherit;
  color: inherit;
  background-color: var(--background-color);
}

.md-content:focus {
  outline: none;
}
</style>
