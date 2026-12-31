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
  <AreYouSure ref="areYouSureDelete">
    <template #title>
      {{ strings.removeStudyPadConfirmationTitle }}
    </template>
    {{ strings.doYouWantToDeleteEntry }}
  </AreYouSure>
  <div class="entry" :class="{editMode}">
    <div class="menu" :class="{isText: journalEntry.type === 'journal'}">
      <ButtonRow :show-drag-handle="!padReadOnly" v-if="!exportMode">
        <div v-if="!padReadOnly" class="journal-button" @click="addNewEntryAfter">
          <FontAwesomeIcon icon="plus-circle"/>
        </div>
        <div  v-if="!entryReadOnly && (!journalText || props.disableClickToEdit)" class="journal-button" @click="editMode = true">
          <FontAwesomeIcon icon="edit"/>
        </div>

        <div v-if="!padReadOnly && journalEntry.indentLevel > 0" class="journal-button" @click.stop="indent(-1)">
          <FontAwesomeIcon icon="outdent"/>
        </div>

        <div v-if="!padReadOnly && journalEntry.indentLevel < 2" class="journal-button" @click.stop="indent(1)">
          <FontAwesomeIcon icon="indent"/>
        </div>

        <div v-if="isBookmark(journalEntry)" class="journal-button"
             @click="changeExpanded(!bookmarkEntry.expandContent)">
          <FontAwesomeIcon :icon="bookmarkEntry.expandContent ? 'compress-arrows-alt' : 'expand-arrows-alt'"/>
        </div>
        <div v-if="!deleteHidden" class="journal-button" @click="deleteEntry">
          <FontAwesomeIcon icon="trash"/>
        </div>
        <div v-if="isBookmark(journalEntry)" class="journal-button" @click.stop="editBookmark">
          <FontAwesomeIcon icon="info-circle"/>
        </div>
      </ButtonRow>
    </div>
    <template v-if="journalEntry.type==='bookmark'">
      <b><a :href="bibleUrl">{{
          bookmarkEntry.bookInitials ? sprintf(strings.multiDocumentLink, bookmarkEntry.verseRangeAbbreviated, bookmarkEntry.bookAbbreviation) : bookmarkEntry.verseRangeAbbreviated
        }}</a></b>&nbsp;
      <BookmarkText :expanded="bookmarkEntry.expandContent" :bookmark="bookmarkEntry"/>
      <div v-if="(bookmarkEntry.hasNote || editMode) && bookmarkEntry.expandContent" class="note-separator"/>
    </template>
    <template v-if="journalEntry.type==='generic-bookmark'">
      <b><a :href="genericUrl">{{ genericBookmarkEntry.bookAbbreviation }}: {{ genericBookmarkEntry.keyName }}</a></b>&nbsp;
      <BookmarkText :expanded="bookmarkEntry.expandContent" :bookmark="bookmarkEntry"/>
      <div v-if="(bookmarkEntry.hasNote || editMode) && bookmarkEntry.expandContent" class="note-separator"/>
    </template>
    <div :class="{'studypad-text-entry': journalEntry.type === 'journal', notes: journalEntry.type === 'bookmark'}">
      <EditableText
          ref="editor"
          :show-placeholder="journalEntry.type === 'journal'"
          :edit-directly="textEntry.new ?? false"
          :text="journalText"
          :content-type="journalContentType"
          :note-editor-context="studyPadNoteEditorContext"
          :disable-click-to-edit="props.disableClickToEdit"
          :read-only="entryReadOnly"
          @opened="$emit('edit-opened')"
          @save="journalTextChanged"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import BookmarkText from "@/components/BookmarkText.vue";
import EditableText from "@/components/EditableText.vue";
import ButtonRow from "@/components/ButtonRow.vue";
import {emit as ebEmit} from "@/eventbus";
import {computed, inject, ref} from "vue";
import AreYouSure from "@/components/modals/AreYouSure.vue";
import {androidKey, exportModeKey} from "@/types/constants";
import {FontAwesomeIcon} from "@fortawesome/vue-fontawesome";
import {useCommon} from "@/composables";
import {formatExportLink, isBottomHalfClicked} from "@/utils";
import {
    BaseStudyPadBookmarkItem,
    Label,
    StudyPadBibleBookmarkItem,
    StudyPadGenericBookmarkItem,
    StudyPadItem,
    StudyPadTextItem,
    TextContentType
} from "@/types/client-objects";
import {AreYouSureButton} from "@/types/common";
import {isAddonBookmark, readOnlyStudyPad} from "@/composables/addon";

const emit = defineEmits(['edit-opened', 'add'])
const props = withDefaults(defineProps<{
    journalEntry: StudyPadItem
    label: Label,
    disableClickToEdit?: boolean
}>(), {
    disableClickToEdit: true
});

const bookmarkEntry = computed(() => props.journalEntry as StudyPadBibleBookmarkItem)
const genericBookmarkEntry = computed(() => props.journalEntry as StudyPadGenericBookmarkItem)
const textEntry = computed(() => props.journalEntry as StudyPadTextItem)

// Add-on StudyPad: layout, text entries and bookmark rows are all read-only (an add-on StudyPad holds only add-on
// rows). Expand/collapse is per-device state and stays.
const padReadOnly = computed(() => readOnlyStudyPad(props.label));
const entryReadOnly = computed(() =>
    padReadOnly.value || (props.journalEntry.type !== "journal" && isAddonBookmark(props.journalEntry)));
const deleteHidden = computed(() => entryReadOnly.value);

const android = inject(androidKey)!;
const areYouSureDelete = ref<InstanceType<typeof AreYouSure> | null>(null);
const {strings, sprintf} = useCommon();
const editor = ref<InstanceType<typeof EditableText> | null>(null);

const exportMode = inject(exportModeKey, ref(false));

const editMode = computed<boolean>({
    get() {
        return !!editor.value && editor.value.editMode;
    },
    set(value) {
        editor.value!.editMode = value;
    }
});

function isBookmark(item: StudyPadItem): item is BaseStudyPadBookmarkItem {
    return ["bookmark", "generic-bookmark"].includes(item.type)
}

function journalTextChanged(newText: string, madeFrom: string, contentType: TextContentType) {
    if (isBookmark(props.journalEntry)) {
        android.saveBookmarkNote(props.journalEntry, newText, madeFrom, contentType);
    } else if (props.journalEntry.type === "journal") {
        android.updateStudyPadEntry(props.journalEntry, {text: newText}, madeFrom, contentType);
    }
}

const studyPadNoteEditorContext = computed(() => {
    if (isBookmark(props.journalEntry)) {
        return {entityType: 'BOOKMARK_NOTE', entityId: props.journalEntry.id};
    } else if (props.journalEntry.type === "journal") {
        return {entityType: 'STUDYPAD_TEXT', entityId: props.journalEntry.id};
    }
    return null;
});

const journalText = computed(() => {
    if (isBookmark(props.journalEntry))
        return (props.journalEntry as BaseStudyPadBookmarkItem).notes;
    else if (props.journalEntry.type === "journal")
        return (props.journalEntry as StudyPadTextItem).text;
    return null;
});

const journalContentType = computed(() => {
    if (isBookmark(props.journalEntry))
        return (props.journalEntry as BaseStudyPadBookmarkItem).notesContentType;
    else if (props.journalEntry.type === "journal")
        return (props.journalEntry as StudyPadTextItem).contentType;
    return null;
});

function editBookmark(event: MouseEvent) {
    ebEmit("bookmark_clicked", props.journalEntry.id, {openInfo: true, locateTop: isBottomHalfClicked(event)})
}

function addNewEntryAfter() {
    emit("add")
    android.createNewStudyPadEntry(props.label.id, props.journalEntry.type, props.journalEntry.id);
}

async function deleteEntry() {
    if (props.journalEntry.type === "journal") {
        const answer = await areYouSureDelete.value!.areYouSure();
        if (answer) android.deleteStudyPadEntry((props.journalEntry as StudyPadTextItem).id);
    } else if (isBookmark(props.journalEntry)) {
        const bookmarkItem = props.journalEntry
        let answer: "bookmark" | "only_label" | undefined;
        if (bookmarkItem.labels.length > 1) {
            const buttons: AreYouSureButton[] = [{
                title: strings.onlyLabel,
                result: "only_label",
                class: "warning",
            }, {
                title: strings.wholeBookmark,
                result: "bookmark",
                class: "warning",
            }];
            answer = await areYouSureDelete.value!.areYouSure(buttons);
        } else if (await areYouSureDelete.value!.areYouSure()) {
            answer = "bookmark"
        }
        if (answer === "only_label") {
            android.removeBookmarkLabel(props.journalEntry, props.label.id);
        } else if (answer === "bookmark") {
            android.removeBookmark(props.journalEntry);
        }
    }
}

function indent(change: number) {
    android.updateStudyPadEntry(props.journalEntry, {indentLevel: props.journalEntry.indentLevel + change})
}

function changeExpanded(newValue: boolean) {
    android.updateStudyPadEntry(props.journalEntry, {expandContent: newValue})
}

const bibleUrl = computed(
    () => {
        const bookmarkItem = props.journalEntry as StudyPadBibleBookmarkItem
        const osis = bookmarkItem.osisRef;

        if(exportMode.value) {
            return formatExportLink({ref: osis, v11n: bookmarkItem.v11n, doc: bookmarkItem.bookInitials});
        } else {
            return `osis://?osis=${osis}&v11n=${bookmarkItem.v11n}`;
        }
    }
);

const genericUrl = computed(
    () => {
        const bookmarkItem = props.journalEntry as StudyPadGenericBookmarkItem
        const doc = bookmarkItem.bookInitials;
        const osis = bookmarkItem.key;
        const ordinal = bookmarkItem.ordinalRange?.[0] ?? 0;

        if(exportMode.value) {
            return ""
        } else {
            return `osis://?osis=${osis}&doc=${doc}&ordinal=${ordinal}`;
        }
    }
);

defineExpose({editor});
</script>

<style scoped lang="scss">
@use "sass:color";
@use "@/common.scss" as *;

.notes {
  text-indent: 2pt;
  margin-top: 4pt;
}

.entry {
  border-width: 2px;
}

.editMode {
  border-radius: 5px;
  border-style: solid;
  border-color: rgba(0, 0, 255, 0.5);
  .monochrome & {
    border-color: black;
  }
  .monochrome.night & {
    border-color: white;
  }
}
</style>
