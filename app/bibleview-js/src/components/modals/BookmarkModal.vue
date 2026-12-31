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
  <ModalDialog v-if="showBookmark && bookmark" @close="closeBookmark" wide :locate-top="locateTop" :edit="!infoShown && !readOnly">
    <template #title-div>
      <div class="bookmark-title">
        <div class="overlay"/>
        <div class="title-labels">
          <LabelList single-line handle-touch in-bookmark :bookmark-id="bookmark.id" ref="labelList"/>
        </div>
        <div class="title-text one-liner">
          <template v-if="customIcon">
            <FontAwesomeIcon :icon="customIcon" size="xs" style="padding-inline-end: 5px"/>
          </template>
          <template v-if="isBibleBookmark(bookmark)">{{ bookmark.verseRangeAbbreviated }}</template>
          <q v-if="bookmark.text"><i>{{ bookmark.text }}</i></q>
        </div>
      </div>
    </template>

    <template #extra-buttons>
      <div v-if="!readOnly || bookmarkNotes" class="modal-action-button" @click="toggleInfo" @mousedown="toggleInfo" @touchstart="toggleInfo">
        <template v-if="infoShown">
          <FontAwesomeIcon icon="edit"/>
        </template>
        <template v-else>
          <FontAwesomeIcon icon="info-circle"/>
        </template>
      </div>
    </template>

    <EditableText
        v-if="!infoShown"
        :key="bookmark?.id"
        ref="noteEditor"
        constraint-display-height
        :text="bookmarkNotes || ''"
        :content-type="bookmark?.notesContentType"
        :note-editor-context="bookmark ? { entityType: 'BOOKMARK_NOTE', entityId: bookmark.id } : null"
        v-on="{save: noteSaver(bookmark)}"
        :show-placeholder="!readOnly"
        :read-only="readOnly"
        :edit-directly="editDirectly"
    >
      {{ strings.editBookmarkPlaceholder }}
    </EditableText>
    <div v-if="infoShown" class="info">
      <BookmarkButtons
          :bookmark="bookmark"
          in-bookmark-modal
          @close-bookmark="cancelPendingOpen(); showBookmark = false"
      />
      <div class="bible-text">
        <BookmarkText expanded :bookmark="bookmark"/>
      </div>
      <div class="links">
        <div
            v-if="isBibleBookmark(bookmark)"
            class="link-line"
        >
          <span class="link-icon"><FontAwesomeIcon icon="file-alt"/></span>
          <a :href="`my-notes://?ordinal=${bookmark.originalOrdinalRange[0]}&v11n=${bookmark.v11n}`">{{
              strings.openMyNotes
            }}</a>
        </div>
        <div v-for="label in labels.filter(l => l.isRealLabel)" :key="`label-${bookmark.id}-${label.id}`"
             class="link-line">
          <span class="link-icon" :style="appSettings.pureMonochromeMode ? undefined : `color: ${adjustedColor(label.color).string()};`"><FontAwesomeIcon
              icon="file-alt"/></span>
          <a :href="`journal://?id=${label.id}&entryId=${bookmark.id}`">{{
              sprintf(strings.openStudyPad, label.name)
            }}</a>
        </div>
      </div>
      <div class="info-text">
        <div class="separator"/>
        <div v-if="bookmark.bookName">
          <span v-html="sprintf(strings.bookmarkAccurate, originalBookLink)"/>
        </div>
        <div v-else>
          <span v-html="sprintf(strings.bookmarkInaccurate, originalBookLink)"/>
        </div>
        <div v-if="bookmark.createdAt !== bookmark.lastUpdatedOn">
          {{ sprintf(strings.lastUpdatedOn, formatTimestamp(bookmark.lastUpdatedOn)) }}<br/>
        </div>
        {{ sprintf(strings.createdAt, formatTimestamp(bookmark.createdAt)) }}<br/>
      </div>
    </div>
  </ModalDialog>
</template>

<script lang="ts" setup>
import ModalDialog from "@/components/modals/ModalDialog.vue";
import {setupEventBusListener} from "@/eventbus";
import {computed, inject, nextTick, onBeforeUnmount, provide, ref, shallowRef, watch} from "vue";
import {useCommon} from "@/composables";
import {FontAwesomeIcon} from "@fortawesome/vue-fontawesome";
import EditableText from "@/components/EditableText.vue";
import LabelList from "@/components/LabelList.vue";
import BookmarkText from "@/components/BookmarkText.vue";
import BookmarkButtons from "@/components/BookmarkButtons.vue";
import {clickWaiter, isInDialogs, setupDocumentEventListener} from "@/utils";
import {sortBy} from "lodash";
import {androidKey, globalBookmarksKey, locateTopKey} from "@/types/constants";
import {BaseBookmark, TextContentType} from "@/types/client-objects";
import {isAiDocMarker, isBibleBookmark, isGenericBookmark, resolveIcon} from "@/composables/bookmarks";
import {isAddonBookmark} from "@/composables/addon";

const showBookmark = ref(false);
const android = inject(androidKey)!;
const infoShown = ref(false);
const bookmarkId = ref<IdType | null>(null);
const labelList = ref<InstanceType<typeof LabelList> | null>(null);
const locateTop = ref(false);
provide(locateTopKey, locateTop);

const {bookmarkMap, bookmarkLabels} = inject(globalBookmarksKey)!;

const bookmark = computed<BaseBookmark | null>(() => {
    if (!bookmarkId.value) return null;
    return bookmarkMap.get(bookmarkId.value!)!;
});

const labels = computed(() => {
    if (!bookmark.value) return [];
    return sortBy(bookmark.value!.labels.map(l => bookmarkLabels.get(l)!), ["name"])
});

const primaryLabel = computed(() => {
    const primaryLabelId = bookmark.value?.primaryLabelId || bookmark.value?.labels[0];
    if (!primaryLabelId) return null;
    return bookmarkLabels.get(primaryLabelId);
});

const customIcon = computed(() => {
    if (!bookmark.value || !primaryLabel.value) return null;
    return resolveIcon(bookmark.value, primaryLabel.value);
});

const bookmarkNotes = computed(() => bookmark.value?.notes ?? null);
// An add-on collection bookmark is read-only: its note is shown, never edited, and its labels do not change.
const readOnly = computed(() => isAddonBookmark(bookmark.value));
const noteEditor = ref<InstanceType<typeof EditableText> | null>(null);

// While the note is edited, a tap outside the dialogs only ends the editing, which saves the text; the next one closes
// the note (#4367). Capture phase: the tap must not also open a link or select a verse behind the note.
// A mouse selection dragged out of the note ends in a click outside it, which is not a tap outside.
let pressedInDialogs = false;
setupDocumentEventListener("mousedown", (event: MouseEvent) => {
    pressedInDialogs = isInDialogs(event);
}, true);
setupDocumentEventListener("click", (event: MouseEvent) => {
    const dragged = pressedInDialogs;
    pressedInDialogs = false;
    if (!showBookmark.value || !noteEditor.value?.editMode) return;
    if (isInDialogs(event)) return;
    event.preventDefault();
    event.stopPropagation();
    if (!dragged) noteEditor.value.editMode = false;
}, true);

type BookmarkOpenIntent = {
    id: IdType;
    locateTop: boolean;
    openLabels: boolean;
    openInfo: boolean;
    openNotes: boolean;
};

// Native creation can publish the click before the bookmark. Keep only the latest intent.
const pendingOpen = shallowRef<BookmarkOpenIntent | null>(null);
let openGeneration = 0;

function cancelPendingOpen() {
    pendingOpen.value = null;
    openGeneration++;
}

function openPendingBookmark() {
    const intent = pendingOpen.value;
    if (!intent) return;
    const bm = bookmarkMap.get(intent.id);
    if (!bm) return;
    pendingOpen.value = null;
    if (isAiDocMarker(bm)) {
        window.android.openAiDocPage(bm.documentInitials, bm.pageKey);
        return;
    }
    bookmarkId.value = intent.id;
    const addon = isAddonBookmark(bm);
    infoShown.value = addon ? (intent.openInfo || !bm.notes) : !intent.openNotes && (intent.openInfo || !bm.notes);
    editDirectly.value = !addon && !infoShown.value && !bm.notes;
    locateTop.value = intent.locateTop;
    showBookmark.value = true;
    if (intent.openLabels && !intent.openNotes && !addon) {
        const generation = openGeneration;
        void nextTick(() => {
            if (generation === openGeneration && showBookmark.value) {
                labelList.value?.openActions();
            }
        });
    }
}

watch(() => pendingOpen.value && bookmarkMap.get(pendingOpen.value.id), openPendingBookmark);
onBeforeUnmount(cancelPendingOpen);
setupEventBusListener("close_modals", cancelPendingOpen);
setupEventBusListener("bookmark_clicked", (
    id: IdType,
    {locateTop = false, openLabels = false, openInfo = false, openNotes = false} = {}
) => {
    cancelPendingOpen();
    pendingOpen.value = {id, locateTop, openLabels, openInfo, openNotes};
    openPendingBookmark();
});

function closeBookmark() {
    cancelPendingOpen();
    // An editor that goes away saves its unsaved text itself (noteSaver). Saving bookmarkNotes here could write an older
    // text over it: that is what native last sent back, which lags behind the edits.
    showBookmark.value = false;
}

const {adjustedColor, strings, sprintf, formatTimestamp, appSettings} = useCommon();

/**
 * The save handler of the editor rendered for [target]. An editor also saves when it goes away, and by then
 * [bookmark] can be another one, or none: clear_document closes the note and clears the bookmarks in one tick. So the
 * handler is made in the render, for that render's bookmark. Native skips a bookmark deleted meanwhile.
 */
function noteSaver(target: BaseBookmark) {
    return (text: string, madeFrom: string, contentType: TextContentType) => android.saveBookmarkNote(target, text, madeFrom, contentType);
}

const originalBookLink = computed<string>(() => {
    if (!bookmark.value) return ""
    const doc = bookmark.value!.bookInitials ? bookmark.value!.bookInitials : "";
    if(isBibleBookmark(bookmark.value)) {
        const bibleUrl = encodeURI(`osis://?osis=${doc}:${bookmark.value!.osisRef}&v11n=${bookmark.value!.v11n}`)
        return `<a href="${bibleUrl}">${bookmark.value!.bookName || strings.defaultBook}</a>`;
    } else if(isGenericBookmark(bookmark.value)) {
        const ordinal = bookmark.value.ordinalRange?.[0] ?? 0;
        const docUrl = encodeURI(`osis://?osis=${bookmark.value!.key}&doc=${doc}&ordinal=${ordinal}`)
        return `<a href="${docUrl}">${bookmark.value!.bookName || strings.defaultBook}</a>`;
    } else {
        throw new Error("Illegal type")
    }
})

const editDirectly = ref(false);

const {waitForClick} = clickWaiter();

async function toggleInfo(event: MouseEvent | TouchEvent) {
    if (!await waitForClick(event)) return;
    infoShown.value = !infoShown.value
    editDirectly.value = !readOnly.value && !infoShown.value && !bookmarkNotes.value;
}
</script>

<style scoped lang="scss">
@use "@/common.scss" as *;

.bookmark-title {
  width: calc(100% - 80px);
  padding-top: 2px;
}

.title-labels {
  overflow-x: auto;
}

.title-text {
  cursor: default;
  font-weight: normal;
  padding-top: 2px;
}

// One line: the labels, then the verse.
.low .bookmark-title {
  display: flex;
  align-items: center;
  gap: 6px;
  padding-top: 0;

  .title-labels {
    flex: 0 1 auto;
    max-width: 50%;
  }

  .title-text {
    flex: 1 1 0;
    min-width: 0;
    padding-top: 0;
  }
}

.modal-toolbar {
  align-self: flex-end;
  display: flex;
}

.link-icon {
  padding: 2px;
  padding-inline-end: 4px;
  color: $icon-grey;
}

.info-text {
  font-size: 85%;
}

.info {
  @extend .visible-scrollbar;
  font-size: 90%;
  overflow-y: auto;

  max-height: calc(var(--max-height) - 25pt);
}

.links {
  padding-top: 10pt;
  padding-bottom: 5pt;

  .link-line {
    padding: 4px;
  }
}

.bible-text {
  text-indent: 5pt;
  font-style: italic;
}

.overlay {
  position: absolute;
  background: linear-gradient(90deg, rgba(0, 0, 0, 0), $modal-header-background-color 75%, $modal-header-background-color 100%);

  .night & {
    background: linear-gradient(90deg, rgba(0, 0, 0, 0), $night-modal-header-background-color 75%, $night-modal-header-background-color 100%);
  }

  [dir=ltr] & {
    right: 80px;
  }

  [dir=rtl] & {
    left: 80px;
  }

  top: 0;
  width: 20px;
  height: 2em;

  // The height of the low header (ModalDialog).
  .low & {
    height: 30px;
  }
}

// Include the document link rendered with v-html outside .links as well as StudyPad links.
.pureMonochrome .info :deep(a),
.pureMonochrome .info .link-icon {
  color: black;
}
.pureMonochrome.night .info :deep(a),
.pureMonochrome.night .info .link-icon {
  color: white;
}

// The title's edge cover must match ModalDialog's paper, not the legacy header fade.
.pureMonochrome .bookmark-title .overlay {
  background: white;
}
.pureMonochrome.night .bookmark-title .overlay {
  background: black;
}
</style>
