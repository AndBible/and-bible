<!--
  - Copyright (c) 2021-2022 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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
  <ModalDialog v-if="show" @close="cancel" blocking locate-top>
    <template #title>
      <slot/>
    </template>
    <template #extra-buttons>
      <slot name="buttons"/>
    </template>
    <slot name="content">
      <input class="text-input" ref="inputElement" :placeholder="strings.inputPlaceholder" v-model="text" @keydown.enter="onEnter"/>
      <div v-if="error" class="error">{{ error }}</div>
    </slot>
    <template #footer>
      <button class="button" @click="cancel">{{ strings.cancel }}</button>
      <button class="button" @click="ok">{{ strings.ok }}</button>
    </template>
  </ModalDialog>
</template>

<script lang="ts" setup>
import ModalDialog from "@/components/modals/ModalDialog.vue";
import {ref} from "vue";
import {useCommon} from "@/composables";
import {Deferred, waitUntilRefValue} from "@/utils";

const text = ref("");
const error = ref("");
const show = ref(false);
const inputElement = ref<HTMLElement | null>(null);
let promise: Deferred<string> | null = null;

async function inputText(initialValue = "", _error = ""): Promise<string | null> {
    text.value = initialValue;
    error.value = _error;
    show.value = true;
    promise = new Deferred<string>();
    await waitUntilRefValue(inputElement)
    inputElement.value!.focus();
    const result = await promise.wait()
    show.value = false;
    return result || null;
}

function ok() {
    promise!.resolve(text.value);
}

function onEnter(event: KeyboardEvent) {
    // This Enter only confirms the word of an input method; Safari marks it with the key code alone.
    if (event.isComposing || event.keyCode === 229) return;
    // The key must not also make a new line in the editor, which gets the focus back.
    event.preventDefault();
    // Still held down from the button that opened the dialog.
    if (!event.repeat) ok();
}

function cancel() {
    promise!.resolve();
}

const {strings} = useCommon();

defineExpose({inputText, setText: (v: string) => text.value = v});
</script>

<style scoped lang="scss">
.text-input {
    padding: 5pt;
    margin: 5pt;
}

.error {
    color: red;
}

// Leaves room for the buttons between the toolbar and the on-screen keyboard (ModalDialog, #4436).
.low {
    .text-input {
        margin-top: 0;
        margin-bottom: 0;
    }

    .error {
        display: inline-block;
    }
}
</style>
