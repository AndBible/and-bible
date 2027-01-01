<!--
  - Copyright (c) 2027 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
<!--
  The drawing of a family tree: boxes over lines, in a box that scrolls sideways, with zoom.
  The layout counts in units of 1/16 em, so everything follows the size of the text.
-->
<template>
  <div class="kg-tree-tools" :aria-busy="busy">
    <slot name="tools"/>
    <template v-if="hasTree">
      <button type="button" :aria-label="strings.kgTreeZoomOut" :title="strings.kgTreeZoomOut" :aria-disabled="zoom <= MIN_ZOOM" @click.stop="zoomBy(1 / ZOOM_STEP)">
        <FontAwesomeIcon :icon="faMagnifyingGlassMinus"/>
      </button>
      <button type="button" :aria-label="strings.kgTreeZoomIn" :title="strings.kgTreeZoomIn" :aria-disabled="zoom >= MAX_ZOOM" @click.stop="zoomBy(ZOOM_STEP)">
        <FontAwesomeIcon :icon="faMagnifyingGlassPlus"/>
      </button>
    </template>
  </div>
  <div v-show="hasTree" ref="scroller" class="kg-tree-scroll">
    <!-- Its width in pixels changes when the size of the text does. The zoom does not move it. -->
    <div ref="ruler" class="kg-tree-ruler" aria-hidden="true"/>
    <div ref="canvas" class="kg-tree-canvas" :style="{width: em(layout.width), height: em(layout.height), fontSize: `${zoom}em`}">
      <svg class="kg-tree-lines" aria-hidden="true" :viewBox="`0 0 ${layout.width} ${layout.height}`">
        <path v-for="(path, index) in paths" :key="index" :d="path.d" :class="{'kg-dashed': path.dashed, 'kg-dotted': path.dotted}"/>
        <path v-for="(d, index) in arrows" :key="`arrow${index}`" :d="d" class="kg-arrow"/>
        <circle v-for="(joint, index) in layout.joints" :key="`joint${index}`" :cx="joint.x" :cy="joint.y" r="2.5"/>
      </svg>
      <ul class="kg-tree-people" :aria-label="sprintf(strings.kgTreeOf, page.focus.name)">
        <li
            v-for="box in boxes"
            :key="box.key"
            class="kg-tree-box"
            :class="{'kg-tree-focus': box.isFocus}"
            :aria-current="box.isFocus ? 'true' : undefined"
            :style="{'--x': em(box.x), top: em(box.y), width: em(box.w), height: em(box.h)}"
        >
          <span v-if="box.isFocus" class="kg-tree-name" :title="box.name"><bdi dir="auto">{{ box.name }}</bdi></span>
          <a v-else class="kg-tree-name" :href="kgLink('tree/' + box.key)" :title="box.name"><bdi dir="auto">{{ box.name }}</bdi></a>
          <a class="kg-tree-open" :href="kgLink('entity/' + box.key)" :aria-label="box.open" :title="box.open">
            <svg aria-hidden="true" :viewBox="`0 0 ${pageIcon.width} ${pageIcon.height}`"><path :d="pageIcon.path"/></svg>
          </a>
          <span v-for="mark in box.marks" :key="mark.side" class="kg-tree-mark" :class="`kg-tree-${mark.side}`">
            <span class="kg-tree-word" :title="mark.title">
              <bdi v-if="mark.roles" class="kg-tree-roles" dir="auto">{{ mark.roles }}</bdi>
              <template v-if="mark.doubt">{{ " " }}<span class="kg-uncertain"><bdi dir="auto">{{ mark.doubt }}</bdi></span></template>
            </span>
          </span>
        </li>
      </ul>
    </div>
  </div>
  <div v-if="legend.length > 0" class="kg-tree-legend">
    <div v-for="line in legend" :key="line.style">
      <svg aria-hidden="true" viewBox="0 0 40 8">
        <path d="M1 4H39" :class="line.style === 'kg-arrow' ? undefined : line.style"/>
        <path v-if="line.style === 'kg-arrow'" d="M39 4L32 0.5V7.5Z" class="kg-arrow"/>
      </svg>
      {{ line.text }}
    </div>
  </div>
</template>

<script setup lang="ts">
import {computed, nextTick, onBeforeUnmount, onMounted, ref, watch} from "vue";
import {FontAwesomeIcon} from "@fortawesome/vue-fontawesome";
import {faFileLines, faMagnifyingGlassMinus, faMagnifyingGlassPlus} from "@fortawesome/free-solid-svg-icons";
import {KgTreePage} from "@/types/knowledge-graph";
import {useKgLabels} from "@/composables/knowledge-graph";
import {kgLink} from "@/utils/knowledge-graph";
import {BOX_W, GAP_X, layoutTree, TreeMark, TreePoint, TreeRole} from "@/utils/kg-tree-layout";

const props = defineProps<{ page: KgTreePage, busy: boolean }>();

const {strings, sprintf, roleLabel} = useKgLabels();

// Drawn by hand: an icon component in each of 500 boxes is slow.
const [iconWidth, iconHeight, , , iconPath] = faFileLines.icon;
const pageIcon = {width: iconWidth, height: iconHeight, path: iconPath as string};

const MIN_ZOOM = 0.4;
const MAX_ZOOM = 2;
const ZOOM_STEP = 1.25;
/** The most of the width that one box takes when the page opens. */
const MAX_BOX_SHARE = 0.8;

const em = (units: number) => `${units / 16}em`;

const scroller = ref<HTMLElement>();
const canvas = ref<HTMLElement>();
const ruler = ref<HTMLElement>();
const zoom = ref(1);
const maxPerRow = ref(6);

const hasTree = computed(() => props.page.links.length > 0);
const layout = computed(() => layoutTree(props.page, {maxPerRow: maxPerRow.value}));

const names = computed(() => new Map(props.page.people.map(person => [person.ref?.key, person.ref?.name])));
const nameOf = (key: string) => names.value.get(key) ?? key;

/** "legal (Joseph)" when it has to be said whose a word is. */
const said = (word: string, of: string | null) => of === null ? word : sprintf(strings.kgTreeRoleOf, word, nameOf(of));

const roleText = ({role, of}: TreeRole) => said(roleLabel(role), of);

function markOf(side: "above" | "below", mark: TreeMark) {
    if (mark.roles.length === 0 && !mark.uncertain) return [];
    const roles = mark.roles.map(roleText).join(", ");
    const doubt = mark.uncertain ? said(strings.kgCertainty_uncertain, mark.uncertainOf) : "";
    return [{side, roles, doubt, title: [roles, doubt].filter(Boolean).join(" ")}];
}
const boxes = computed(() => (hasTree.value ? layout.value.boxes : []).map(box => {
    const name = nameOf(box.key);
    return {
        ...box, name, open: sprintf(strings.kgOpenPageOf, name),
        marks: [...markOf("above", box.above), ...markOf("below", box.below)],
    };
}));

const pathOf = (points: TreePoint[]) => points.map(({x, y}, i) => `${i === 0 ? "M" : "L"}${x} ${y}`).join("");
const paths = computed(() => [
    ...layout.value.trunks.map(({points, dashed}) => ({d: pathOf(points), dashed, dotted: false})),
    ...layout.value.lines.map(({points, dashed, dotted}) => ({d: pathOf(points), dashed, dotted})),
]);

/** The heads of the lines that point from a parent to a child. */
const arrows = computed(() => layout.value.lines.filter(line => line.arrow).map(({points}) => {
    const [from, tip] = points.slice(-2);
    const length = Math.hypot(tip.x - from.x, tip.y - from.y) || 1;
    const back = {x: (tip.x - from.x) / length * 7, y: (tip.y - from.y) / length * 7};
    const corner = (side: number) =>
        ({x: tip.x - back.x - side * back.y / 2, y: tip.y - back.y + side * back.x / 2});
    return `${pathOf([corner(1), tip, corner(-1)])}Z`;
}));

const legend = computed(() => [
    {style: "kg-dashed", text: strings.kgTreeDashed, shown: paths.value.some(path => path.dashed)},
    {style: "kg-dotted", text: strings.kgTreeDotted, shown: paths.value.some(path => path.dotted)},
    {style: "kg-arrow", text: strings.kgTreeArrow, shown: arrows.value.length > 0},
].filter(line => line.shown));

// Size

/** The size of the text around the tree, in pixels. */
const textSize = () => parseFloat(getComputedStyle(scroller.value!).fontSize) || 16;
/** What the tree was last measured with. Nothing before it has been visible. */
let measured: { width: number, size: number } | null = null;

const cellsIn = (width: number, size: number) =>
    Math.floor((width / size * 16 + GAP_X) / (BOX_W + GAP_X));

const initialZoom = (width: number, size: number) =>
    Math.max(MIN_ZOOM, Math.min(1, MAX_BOX_SHARE * width / (BOX_W / 16 * size)));

function measure() {
    const width = scroller.value!.clientWidth;
    const size = textSize();
    // Hidden, or nothing has changed: then the reader's place is kept.
    if (width <= 0 || (measured?.width === width && measured.size === size)) return;
    // Only at first, or else the zoom of the reader would be lost.
    if (!measured) zoom.value = initialZoom(width, size);
    measured = {width, size};
    maxPerRow.value = Math.min(6, Math.max(2, cellsIn(width, size)));
    centreFocus();
}

let observer: ResizeObserver | null = null;
let measureFrame = 0;

// Not at once: measuring changes the size of what is observed, which the browser reports as an error.
function measureNextFrame() {
    cancelAnimationFrame(measureFrame);
    measureFrame = requestAnimationFrame(measure);
}

/** Tells when the tree becomes visible, and when the window or the text changes size. */
function watchSize() {
    // Every supported WebView has it; jsdom, where other tests mount this page, does not.
    if (!window.ResizeObserver) return;
    observer = new ResizeObserver(measureNextFrame);
    observer.observe(scroller.value!);
    observer.observe(ruler.value!);
}

// Scrolling

const centreX = (element: Element) => {
    const {left, width} = element.getBoundingClientRect();
    return left + width / 2;
};

/** Sideways only, and as a difference, which works in both directions of text. */
async function centreFocus() {
    await nextTick();
    const focus = scroller.value?.querySelector("[aria-current=true]");
    if (focus) scroller.value!.scrollLeft += centreX(focus) - centreX(scroller.value!);
}

/** Zooms so that what is at [x] of the window stays there. */
async function zoomTo(value: number, x = centreX(scroller.value!)) {
    const wanted = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, value));
    if (wanted === zoom.value) return;
    const before = canvas.value!.getBoundingClientRect();
    const share = before.width > 0 ? (x - before.left) / before.width : 0;
    zoom.value = wanted;
    await nextTick();
    const after = canvas.value!.getBoundingClientRect();
    scroller.value!.scrollLeft += after.left + share * after.width - x;
}

const zoomBy = (factor: number) => zoomTo(zoom.value * factor);

// Two fingers

let pinch: { distance: number, zoom: number } | null = null;
/** Where the fingers were last, until the next frame draws it. */
let pinched = {zoom: 1, x: 0};
let frame = 0;

function zoomNextFrame(value: number, x: number) {
    pinched = {zoom: value, x};
    frame ||= requestAnimationFrame(() => {
        frame = 0;
        zoomTo(pinched.zoom, pinched.x);
    });
}

const distanceOf = ({touches}: TouchEvent) =>
    Math.hypot(touches[0].clientX - touches[1].clientX, touches[0].clientY - touches[1].clientY);

function touchStart(event: TouchEvent) {
    pinch = event.touches.length === 2 ? {distance: distanceOf(event), zoom: zoom.value} : null;
}

function touchMove(event: TouchEvent) {
    if (!pinch || event.touches.length !== 2) return;
    // Or else the whole page is zoomed or scrolled.
    event.preventDefault();
    if (pinch.distance > 0) {
        const middle = (event.touches[0].clientX + event.touches[1].clientX) / 2;
        zoomNextFrame(pinch.zoom * distanceOf(event) / pinch.distance, middle);
    }
}

onMounted(() => {
    scroller.value!.addEventListener("touchstart", touchStart, {passive: false});
    scroller.value!.addEventListener("touchmove", touchMove, {passive: false});
    measure();
    watchSize();
});
onBeforeUnmount(() => {
    observer?.disconnect();
    cancelAnimationFrame(frame);
    cancelAnimationFrame(measureFrame);
});

watch(() => props.page, centreFocus);
</script>

<style scoped lang="scss">
@use "@/common.scss" as *;

.kg-tree-tools {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5em;
    margin-top: 0.6em;

    // Some buttons come from the parent, which a scoped rule would not reach.
    :deep(button) {
        max-width: 100%;
        padding: 0.3em 0.6em;
        border: 1px solid var(--kg-line);
        border-radius: $button-border-radius;
        background: var(--kg-chip);
    }
    // Not "disabled", which would take the focus of the keyboard away. Dashes show it without greys.
    :deep(button[aria-disabled=true]) {
        border-style: dashed;
        opacity: 0.5;
        cursor: default;
    }
    // A thicker frame, not a colour, tells that it is pressed.
    :deep(button[aria-pressed=true]) {
        border: 2px solid currentColor;
        padding: calc(0.3em - 1px) calc(0.6em - 1px);
        font-weight: bold;
    }
}

.kg-tree-scroll {
    position: relative;
    overflow-x: auto;
    overflow-y: hidden;
    // Or else a drag past the end goes back in the history of the browser.
    overscroll-behavior-x: contain;
    touch-action: pan-x pan-y;
    margin-top: 0.6em;
}

.kg-tree-ruler {
    position: absolute;
    width: 10em;
    height: 1px;
    visibility: hidden;
    pointer-events: none;
}

// Centred when it is narrower than what is around it.
.kg-tree-canvas {
    position: relative;
    margin: 0 auto;
}

// The lines keep their thickness at every zoom.
.kg-tree-lines path,
.kg-tree-legend path {
    fill: none;
    stroke: currentColor;
    stroke-width: 1.5px;
    vector-effect: non-scaling-stroke;

    &.kg-dashed {
        stroke-dasharray: 5px 4px;
    }
    &.kg-dotted {
        stroke-width: 2.5px;
        stroke-linecap: round;
        stroke-dasharray: 0 6px;
    }
}

// Arrow heads and the dots of the joints are filled.
.kg-tree-lines path.kg-arrow,
.kg-tree-legend path.kg-arrow {
    fill: currentColor;
    stroke: none;
}

.kg-tree-lines circle {
    fill: currentColor;
}

.kg-tree-lines {
    position: absolute;
    top: 0;
    left: 0;
    width: 100%;
    height: 100%;
    opacity: var(--kg-muted);

    [dir=rtl] & {
        transform: scaleX(-1);
    }
}

// Old WebViews have no inset-inline-start, so the side is chosen here.
.kg-tree-box {
    display: flex;
    position: absolute;
    left: var(--x);
    box-sizing: border-box;
    border: 1px solid currentColor;
    border-radius: 0.4em;
    background: var(--background-color);

    [dir=rtl] & {
        left: auto;
        right: var(--x);
    }
}

.kg-tree-focus {
    border-width: 3px;
    font-weight: bold;

    // Marks are placed from the inside of the frame, and must not cover it.
    .kg-tree-above {
        margin-bottom: 3px;
    }
    .kg-tree-below {
        margin-top: 3px;
    }
}

.kg-tree-name {
    display: flex;
    flex: 1;
    min-width: 0;
    align-items: center;
    justify-content: center;
    overflow: hidden;
    padding: 0 0.1em;
    color: inherit;
    text-align: center;
    text-decoration: none;

    bdi {
        display: -webkit-box;
        -webkit-box-orient: vertical;
        -webkit-line-clamp: 3;
        overflow: hidden;
        max-height: 3.75em;
        font-size: 0.8em;
        // Less would cut the descenders of the last line.
        line-height: 1.25;
    }
}

.kg-tree-open {
    display: flex;
    flex: none;
    width: 1.4em;
    align-items: center;
    justify-content: center;
    border-inline-start: 1px solid var(--kg-line);
    color: inherit;

    svg {
        width: 0.75em;
        height: 1em;
        fill: currentColor;
        opacity: var(--kg-muted);
    }
}

// A word that stands on the line, just outside the box.
.kg-tree-mark {
    display: flex;
    position: absolute;
    left: -0.25em;
    right: -0.25em;
    justify-content: center;
    font-weight: normal;
    // The line must stay visible beside the word.
    pointer-events: none;
}

.kg-tree-above {
    bottom: 100%;
    margin-bottom: 1px;
}

.kg-tree-below {
    top: 100%;
    margin-top: 1px;
}

.kg-tree-word {
    display: flex;
    max-width: 100%;
    align-items: center;
    padding: 0 0.25em;
    background: var(--background-color);
    font-size: 0.7em;
    line-height: 1.35;
    white-space: nowrap;

    // So that the title can be seen; the rest of the mark lets presses through.
    pointer-events: auto;

    .kg-tree-roles {
        min-width: 0;
        overflow: hidden;
        text-overflow: ellipsis;
    }
    // The size of the word is set already.
    .kg-uncertain {
        min-width: 0;
        overflow: hidden;
        text-overflow: ellipsis;
        font-size: 1em;
        line-height: 1.2;
        margin-inline-start: 0.3em;
        &:first-child {
            margin-inline-start: 0;
        }
    }
}

.kg-tree-legend {
    margin-top: 0.4em;
    font-size: var(--kg-small);

    > div {
        display: flex;
        align-items: baseline;
    }
    svg {
        flex: none;
        width: 3em;
        height: 0.6em;
        margin-inline-end: 0.4em;
    }
}
</style>
