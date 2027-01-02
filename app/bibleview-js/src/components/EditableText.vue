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
  <div :style="parentStyle" class="editable-text">
    <div class="editor-container" :class="{constraintDisplayHeight}" v-if="editMode">
      <MarkdownEditor v-if="editorType === 'MARKDOWN'" :text="editText || ''" :tapped="tapped" :at-start="cursorAtStart" :note-editor-context="noteEditorContext" :content-type-name="editorType" @save="textChanged" @close="editMode = false"/>
      <HtmlEditor v-else :text="editText || ''" :osis="contentType === 'OSIS'" :note-editor-context="noteEditorContext" :content-type-name="editorType" :caret="tappedCaret" :tapped="tapped" :at-start="cursorAtStart" @save="textChanged" @close="editMode = false"/>
      <!-- Takes a tap that lands just below a toolbar button, so that it does not interrupt the writing (#4398). An
           element of its own, not padding of the toolbar: Chromium moves a touch on the toolbar to the nearest button. -->
      <div class="below-toolbar" @mousedown.prevent @click.stop/>
    </div>
    <template v-else>
      <div v-if="editText" class="notes-display" :class="[{constraintDisplayHeight}, isMarkdown ? 'markdown-notes' : '']" @click="handleClicks">
        <div ref="displayedText" v-html="displayHtml"/>
      </div>
      <div class="placeholder" v-else-if="showPlaceholder && !exportMode" @click="handleClicks">
        <slot>
          {{ strings.editTextPlaceholder }}
        </slot>
      </div>
    </template>
  </div>
</template>

<script lang="ts">
export interface NoteEditorContext {
    entityType: string
    entityId: string
}

let cancelOpen = () => {}
</script>

<script lang="ts" setup>
import {computed, inject, nextTick, ref, watch} from "vue";
import HtmlEditor from "@/components/HtmlEditor.vue";
import MarkdownEditor from "@/components/MarkdownEditor.vue";
import {useCommon} from "@/composables";
import {appSettingsKey, exportModeKey} from "@/types/constants";
import {Nullable} from "@/types/common";
import {TextContentType} from "@/types/client-objects";
import {Marked} from "marked";
import DOMPurify from "dompurify";
import {PURIFY_CONFIG} from "@/composables/slot-html-content";
import {NoteCaret, noteCaretAt} from "@/composables/note-caret";

const markdownParser = new Marked({breaks: true, gfm: true});

const emit = defineEmits(["closed", "save", "opened"]);
const props = withDefaults(defineProps<{
    editDirectly?: boolean
    showPlaceholder?: boolean
    text: Nullable<string>
    /** OSIS: only a My Documents page. */
    contentType?: Nullable<TextContentType | "OSIS">
    maxEditorHeight?: string
    constraintDisplayHeight?: boolean
    disableClickToEdit?: boolean
    /** Read-only content (add-on collections): never enters edit mode by click. */
    readOnly?: boolean
    noteEditorContext?: NoteEditorContext | null
    /** A whole page, not a note: it opens with the cursor at its start. */
    cursorAtStart?: boolean
}>(), {
    editDirectly: false,
    showPlaceholder: false,
    text: null,
    contentType: null,
    maxEditorHeight: "inherit",
    constraintDisplayHeight: false,
    disableClickToEdit: false,
    readOnly: false,
    noteEditorContext: null,
    cursorAtStart: false
})

const appSettings = inject(appSettingsKey)!;
/** The content type of [editText] when it was typed here; null when it is the text of the props. */
const typedType = ref<Nullable<TextContentType>>(null);
const isMarkdown = computed(() =>
    (typedType.value ?? props.contentType ?? appSettings.notesContentType) === "MARKDOWN"
);

const displayHtml = computed(() => {
    if (!editText.value) return "";
    if (isMarkdown.value) {
        return DOMPurify.sanitize(markdownParser.parse(editText.value) as string, PURIFY_CONFIG);
    }
    // Also HTML can come from an AI model (#4422).
    return DOMPurify.sanitize(editText.value, PURIFY_CONFIG);
});

const editMode = ref<boolean>(props.editDirectly);
const parentStyle = ref(`--max-height: ${props.maxEditorHeight}; font-family: var(--font-family); --bold-shadow: var(--font-bold-shadow); font-size: var(--font-size);`);
const editText = ref(props.text);
const displayedText = ref<HTMLElement | null>(null);
/** Where the displayed note was tapped to open the editor (#4461). */
const tappedCaret = ref<NoteCaret | null>(null);
const tapped = ref(false);
const exportMode = inject(exportModeKey, ref(false));
/** What the open editor started from, or saved last. A text that comes from outside meanwhile is not in the editor. */
let madeFrom = "";
/**
 * What the open editor writes. It stays the same until the editor is opened again: the content type of a note goes away
 * when the note is emptied (#4400), and another one can come from the setting or from another device.
 */
const editorType = ref<TextContentType>("HTML");

function cancelFunc() {
    editMode.value = false;
}

watch(editMode, (mode, oldValue) => {
    if (!mode) {
        tappedCaret.value = null;
        tapped.value = false;
        emit("closed", editText.value);
    }
    else {
        madeFrom = editText.value || "";
        editorType.value = isMarkdown.value ? "MARKDOWN" : "HTML";
        emit("opened")
        if (cancelFunc !== cancelOpen) {
            cancelOpen()
        }
        cancelOpen = cancelFunc
    }
}, {immediate: true})
watch(() => props.text, t => {
    editText.value = t;
    typedType.value = null;
})
// The same text in another type (an AI edit, #4422). A text typed here that native has not told back keeps its own type.
watch(() => props.contentType, () => {
    if (editText.value === props.text) typedType.value = null;
})

watch(exportMode, mode => {
    if (mode) {
        editMode.value = false;
    }
});

function textChanged(newText: string) {
    editText.value = newText
    typedType.value = editorType.value;
    emit("save", newText, madeFrom, editorType.value);
    madeFrom = newText;
}

// AndBible internal URLs in "scheme://..." form — routed through the WebView's
// shouldOverrideUrlLoading (via window.location.assign) so that openLink(uri)
// parses query-parameter URLs like "osis://?osis=Gen.1.1&v11n=KJV". The simple
// scheme:key form (e.g. "osis:Gen.1.1" from AI content) keeps using
// openExternalLink, which routes via linkControl.loadApplicationUrl.
const INTERNAL_SCHEMES = /^(?:sword|osis|strongs|morphology|my-notes|journal|ab-w|ab-kg|ab-find-all|ab-error|epub-ref|multi|download):\/\//i;

function handleClicks(event: MouseEvent) {
    const link = (event.target as HTMLElement).closest("a") as HTMLAnchorElement | null;
    if (link) {
        event.preventDefault();
        event.stopPropagation();
        const href = link.getAttribute("href");
        if (href) {
            if (INTERNAL_SCHEMES.test(href)) {
                window.location.assign(href);
            } else {
                window.android.openExternalLink(href);
            }
        }
        return;
    }
    if (!props.disableClickToEdit && !props.readOnly) {
        tappedCaret.value = displayedText.value && noteCaretAt(displayedText.value, event.clientX, event.clientY);
        tapped.value = true;
        editMode.value = true;
        // A Markdown editor is two lines high until it has measured its text: on the shorter page the browser scrolls up.
        // An HTML editor goes back to the tapped place itself (placeNoteCaret).
        const {scrollY} = window;
        nextTick(() => {
            if (editorType.value === "MARKDOWN" && window.scrollY !== scrollY) window.scrollTo({top: scrollY, behavior: "instant"});
        });
    }
}

const {strings} = useCommon();
defineExpose({editMode});
</script>

<style lang="scss" scoped>
@use "@/common.scss" as *;

.notes-display {
  //  width: 100%;
  margin-bottom: 8pt;
  padding: 1px 7px 10px 7px;

  &.constraintDisplayHeight {
    @extend .visible-scrollbar;
    overflow-y: auto;
    // Keep scrolling of a long note inside the display area; don't chain to the
    // Bible document behind the (non-blocking) modal.
    overscroll-behavior: contain;
    max-height: calc(var(--max-height) - 17px);
  }
}

.placeholder {
  opacity: 0.5;
  .monochrome & {
    opacity: 1;
  }
}

.below-toolbar {
  height: var(--below-toolbar-height);
}

.editor-container {
  // From the centre of a 27 px button to the end of this space is 25.5 px: the lower half of a 48 px touch target.
  --below-toolbar-height: 12px;
  max-width: 100%;
  padding-top: 8pt;
  padding-inline-start: 0;

  &.constraintDisplayHeight {
    padding-top: 0;
    // Here the space is taken from the text, and a very low view (landscape with the keyboard) has none to spare.
    // The same limit as for the space above the buttons in editor-common.scss.
    @media not all and (min-height: 260px) {
      --below-toolbar-height: 0px;
    }
    // Bound the focused field itself, not just its parent. Android WebView can scroll the
    // Bible document when revealing the caret in a field that extends outside the viewport.
    // Long text scrolls inside the field, leaving room for the entire formatting toolbar.
    :deep(.edit-area), :deep(.html-editor) {
      display: flex;
      flex-direction: column;
      max-height: calc(var(--max-height) - var(--below-toolbar-height));
      min-height: 0;
    }

    :deep(.edit-area > .md-content), :deep(.html-editor > .pell-content) {
      min-height: 0;
      overflow-y: auto;
      overscroll-behavior: contain;
    }

    :deep(.pell-actionbar) {
      flex-shrink: 0;
    }

    // Every pixel is for the text in a low view (ModalDialog, #4436).
    .low & :deep(.pell-content) {
      margin-top: 0;
    }

    .very-low & :deep(.pell-actionbar) {
      display: none;
    }

    .very-low & :deep(.saved-notice) {
      bottom: 0;
    }
  }
}

.edit-button {
  @extend .journal-button;
  position: absolute;
  height: 20pt;
  width: 20pt;

  [dir=ltr] & {
    right: 0;
  }

  [dir=rtl] & {
    left: 0;
  }

  top: 0;
}

.editable-text {
  position: relative;
  color: var(--text-color);
  background-color: var(--background-color);
}
</style>
<style lang="scss">
@use "@/lib/markdown-render" as md;

div.pell-content, .pell-content div, .notes-display:not(.markdown-notes) div {
  margin-top: 5px;
}

.editable-text ul, ol, blockquote {
  margin-top: 5pt;
  margin-bottom: 5pt;
  margin-left: 0 !important;
  padding-left: 15pt !important;

  & ul, ol {
    margin-top: 0;
    margin-bottom: 0;
  }
}

.editable-text ul {
  padding-left: 12pt !important;
}

.editable-text .placeholder {
  padding: 15px;
}

.markdown-notes {
  @include md.markdown-content;
  // Override shared padding with !important for EditableText context
  ul, ol { padding-left: 1.5em !important; }
  blockquote { padding-left: 1em !important; }
}

.night .markdown-notes {
  @include md.markdown-content-night;
}

.monochrome .markdown-notes {
  @include md.markdown-content-monochrome;
}

.monochrome.night .markdown-notes {
  @include md.markdown-content-monochrome-night;
}
</style>
