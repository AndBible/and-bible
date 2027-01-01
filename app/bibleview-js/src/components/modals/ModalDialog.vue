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
  <teleport to="#modals">
    <div v-if="blocking" @click.stop="$emit('close')" class="modal-backdrop"/>
    <div :class="{blocking}">
      <div
          ref="modal"
          @click.stop
          class="modal-content"
          :class="{blocking, wide, edit, limit, low, 'very-low': veryLow}"
      >
        <div ref="header" class="modal-header">
          <slot name="title-div">
            <div class="title">
              <slot name="title"/>
            </div>
          </slot>
          <div class="modal-toolbar">
            <slot name="buttons">
              <slot name="extra-buttons"/>
              <button class="modal-action-button right" @touchstart.stop @click.stop="$emit('close')">
                <FontAwesomeIcon icon="times"/>
              </button>
            </slot>
          </div>
        </div>
        <div ref="body" class="modal-body" :class="{'above-footer': $slots.footer}" @click.stop>
          <slot v-if="ready"/>
        </div>
        <div v-if="$slots.footer" class="modal-footer">
          <div class="modal-footer-buttons">
            <slot name="footer"/>
          </div>
        </div>
      </div>
    </div>
  </teleport>
</template>
<script setup lang="ts">
import {computed, inject, nextTick, onMounted, onUnmounted, ref, shallowRef, watch} from "vue";
import {useCommon} from "@/composables";
import {draggableElement, setupDocumentEventListener, setupWindowEventListener,} from "@/utils";
import {FontAwesomeIcon} from "@fortawesome/vue-fontawesome";
import {modalKey} from "@/types/constants";

const emit = defineEmits(["close"]);
const props = withDefaults(
    defineProps<{
        blocking?: boolean
        wide?: boolean
        edit?: boolean
        locateTop?: boolean
        limit?: boolean
    }>(),
    {
        blocking: false,
        wide: false,
        edit: false,
        locateTop: false,
        limit: false
    }
);

const modal = shallowRef<HTMLElement | null>(null);
const header = ref(null);
const ready = ref(false);

/** Below this height (px) the header, the margins and an editor's toolbar leave no room for the text. */
const LOW_VIEW = 180;
/** What is visible of the view: its height without the toolbars and window buttons on top of it. */
const visibleHeight = ref(Infinity);
/** A phone on its side with the on-screen keyboard (#4436): a one-line header and hardly any margins. */
const low = computed(() => visibleHeight.value < LOW_VIEW);
/** Not even that leaves a line of text (it grows with the font size) next to an editor's toolbar: the toolbar goes. */
const veryLow = computed(() => low.value && visibleHeight.value < 70 + 1.6 * (config.fontSize ?? 16) * (appSettings.fontSizeMultiplier ?? 1));

function viewHeight() {
    // Height times scale: the page can be pinch-zoomed on iOS, and fixed boxes do not follow the zoom.
    const vv = window.visualViewport;
    return vv?.height ? Math.round(vv.height * vv.scale) : window.innerHeight;
}

async function resetPosition(horizontal = false) {
    visibleHeight.value = viewHeight() - appSettings.topOffset - appSettings.bottomOffset;
    await nextTick();
    const m = modal.value;
    if (!m) return;
    if (horizontal) {
        m.style.left = `var(--modal-left)`;
    }

    if (props.locateTop) {
        m.style.top = `calc(var(--top-offset) + var(--modal-top))`;
    } else {
        // From the viewport's height, not by pinning the bottom and reading offsetTop: while iOS shrinks the web view for the
        // keyboard, fixed boxes are still laid out against an older, taller viewport (#4436).
        const margin = parseFloat(getComputedStyle(m).getPropertyValue("--modal-top")) || 0;
        const top = viewHeight() - appSettings.bottomOffset - margin - m.offsetHeight;
        // Whatever does not fit is cut off at the bottom: the header has the close button.
        m.style.top = `${Math.max(top, appSettings.topOffset)}px`;
    }
    await nextTick();
    height.value = m.clientHeight;
}

const {register} = inject(modalKey)!;
register({blocking: props.blocking, close: () => emit("close")});

setupWindowEventListener("resize", () => resetPosition(true));
// Esc closes the popup on key-up; marking the key-down used keeps the host from also treating it as Back (#4203).
setupDocumentEventListener("keydown", (event: KeyboardEvent) => {
    if (event.key === "Escape") event.preventDefault();
});
setupDocumentEventListener("keyup", (event: KeyboardEvent) => {
    if (event.key === "Escape") {
        emit("close");
    }
});

const height = ref(0);

const observer = new ResizeObserver(() => {
    resetPosition();
});

const body = ref<HTMLElement | null>(null);

onMounted(async () => {
    await resetPosition(true)
    const m = modal.value!
    draggableElement(m, header.value!);
    observer.observe(m);
    ready.value = true;
    body.value!.focus();
});

onUnmounted(() => {
    observer.disconnect();
});

const {appSettings, config} = useCommon()

watch(() => [appSettings.bottomOffset, appSettings.topOffset], () => resetPosition());

defineExpose({height});
</script>

<style scoped lang="scss">
@use "@/common.scss" as *;

$border-radius: 8pt;
$border-radius2: $border-radius - 1.5pt;

.modal-content {
  font-family: sans-serif;
  font-size: 12pt;
  z-index: 5;

  .blocking & {
    z-index: 15;
  }

  position: fixed;
  background-color: $modal-content-background-color;
  padding: 0;
  border: 1px solid #888;
  box-shadow: 0 4px 8px 0 rgba(0, 0, 0, 0.2), 0 6px 20px 0 rgba(0, 0, 0, 0.19);
  animation-name: animatetop;
  animation-duration: 0.2s;
  .noAnimation & {
    animation: none;
    box-shadow: none;
  }

  .night & {
    background-color: $modal-content-background-color-night;
    color: #bdbdbd;
  }

  .monochrome.night & {
    border-color: white;
  }

  border-radius: $border-radius;
  width: var(--modal-width);

  --modal-left: calc((100% - var(--modal-width)) / 2);
  --modal-width: calc(min(80%, var(--text-max-width)));
  --modal-top: 30px;

  &.wide {
    --modal-width: calc(min(var(--text-max-width) + 20px, 100% - 60px));
    --modal-top: 25px;
  }

  &.low {
    --modal-top: 3px;
  }
}

@keyframes animatetop {
  from {
    opacity: 0
  }
  to {
    opacity: 1
  }
}

.title {
  padding-top: 5pt;
  margin-top: 2pt;
}

.modal-header {
  display: flex;
  justify-content: space-between;
  padding: 0.1em;
  padding-left: 0.5em;
  background-color: $modal-header-background-color;
  --header-backround: #{$modal-header-background-color};
  color: $modal-header-foreground-color;
  font-weight: bold;
  border-radius: $border-radius2 $border-radius2 0 0;

  .night & {
    background-color: $night-modal-header-background-color;
    --header-backround: #{$night-modal-header-background-color};
    color: $night-modal-header-foreground-color;
  }
  .monochrome.night & {
    color: white;
  }
}

.modal-toolbar {
  align-self: flex-end;
  display: flex;
}

.low {
  .modal-header {
    box-sizing: border-box;
    height: 30px;
    align-items: center;
    padding-top: 0;
    padding-bottom: 0;
  }

  .modal-toolbar {
    align-self: stretch;
    align-items: stretch;

    :deep(.modal-action-button) {
      align-self: stretch;
      display: flex;
      align-items: center;
      padding-top: 0;
      padding-bottom: 0;
    }
  }

  .title {
    padding-top: 0;
    margin-top: 0;
  }
}

.modal-body {
  --max-height: calc(100vh - var(--top-offset) - var(--bottom-offset) - 100px);

  .limit & {
    --max-height: min(calc(100vh - var(--top-offset) - var(--bottom-offset) - 100px), 165px);
  }

  //min-height: 60pt;
  padding: 5px 5px;
  margin: 5pt 5pt;

  // The header of one line (30px), the margin below and the borders.
  .low & {
    --max-height: calc(100vh - var(--top-offset) - var(--bottom-offset) - 35px);
  }

  .low &.above-footer {
    margin-top: 0;
    margin-bottom: 0;
    padding-top: 2px;
    padding-bottom: 2px;
  }

  .edit & {
    padding: 0 0;
    margin: 0 0;
  }

  .night & {
    background-color: $modal-content-background-color-night;
  }
}

.modal-footer {
  border-radius: 0 0 $border-radius2 $border-radius2;
  display: flex;
  flex-direction: row;
  justify-content: space-around;
  padding-top: 2px;
  padding-bottom: 2px;

  .low & {
    padding-top: 0;
    padding-bottom: 0;
  }

  background-color: var(--ab-secondary-container, #acacac);
  color: var(--ab-on-secondary-container, white);

  .monochrome & {
    background-color: white;
    color: black;
    border-top: 1px solid black;
  }
  .night & {
    background-color: var(--ab-secondary-container, #454545);
    color: var(--ab-on-secondary-container, #bdbdbd);
  }
  .monochrome.night & {
    background-color: black;
    color: white;
    border-top: 1px solid white;
    color: black;
  }
}


// Pure mode must win over night and noAnimation without changing BW.
@each $theme, $ink, $paper in (".pureMonochrome", black, white), (".pureMonochrome.night", white, black) {
  #{$theme} {
    .modal-content, .modal-header, .modal-body, .modal-footer {
      background-color: $paper;
      color: $ink;
      border-color: $ink;
    }
    .modal-content { box-shadow: none; animation: none; }
    .modal-header { --header-backround: #{$paper}; border-bottom: 1px solid $ink; }
  }
}

</style>
