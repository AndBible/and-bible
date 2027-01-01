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
  <div v-show="hasTree" class="kg-tree-frame">
    <!-- A drag that scrolls the tree sideways must not turn the page too; a tree that fits leaves the swipe to the app. -->
    <div ref="scroller" class="kg-tree-scroll" :data-own-gestures="sidesWithMore.length > 0 ? '' : undefined" @scroll.passive="lookAtEdges">
      <!-- Its width in pixels changes when the size of the text does. The zoom does not move it. -->
      <div ref="ruler" class="kg-tree-ruler" aria-hidden="true"/>
      <div ref="canvas" class="kg-tree-canvas" :style="{width: em(layout.width), height: em(layout.height), fontSize: `${zoom}em`}">
        <svg class="kg-tree-lines" aria-hidden="true" :viewBox="`0 0 ${layout.width} ${layout.height}`">
          <path v-for="(path, index) in paths" :key="index" :d="path.d" :class="path.style"/>
          <circle v-for="(joint, index) in layout.joints" :key="`joint${index}`" :cx="joint.x" :cy="joint.y" r="2.5"/>
          <circle v-for="(ring, index) in layout.rings" :key="`ring${index}`" class="kg-ring" :cx="ring.x" :cy="ring.y" r="3"/>
        </svg>
        <ul class="kg-tree-people" :aria-label="sprintf(strings.kgTreeOf, page.focus.name)">
          <li
              v-for="box in boxes"
              :key="box.key"
              class="kg-tree-box"
              :class="{'kg-tree-focus': box.isFocus, 'kg-tree-partner': box.isPartner, 'kg-tree-group': box.group, 'kg-has-above': box.marks.some(mark => mark.side === 'above'), 'kg-has-below': box.marks.some(mark => mark.side === 'below')}"
              :aria-current="box.isFocus ? 'true' : undefined"
              :style="{'--x': em(box.x), top: em(box.y), width: em(box.w), height: em(box.h)}"
          >
            <button v-if="box.group" type="button" class="kg-tree-name" :aria-label="box.label" :title="box.title" @click.stop="openGroup(box, $event)">
              <bdi dir="auto">{{ box.name }}</bdi>
            </button>
            <a v-else class="kg-tree-name" :href="box.href" :aria-label="box.label" :title="box.title"><bdi dir="auto">{{ box.name }}</bdi></a>
            <!-- The label of a group has its marks already. -->
            <span v-for="mark in box.marks" :key="mark.side" :aria-hidden="box.group ? 'true' : undefined" class="kg-tree-mark" :class="`kg-tree-${mark.side}`">
              <span class="kg-tree-word">
                <bdi v-if="mark.roles" class="kg-tree-roles" dir="auto">{{ mark.roles }}</bdi>
                <template v-if="mark.doubt">{{ mark.roles ? mark.gap : "" }}<span class="kg-uncertain"><bdi dir="auto">{{ mark.doubt }}</bdi></span></template>
              </span>
            </span>
          </li>
        </ul>
      </div>
    </div>
    <!-- There is more at this side. An arrow says it too, for screens that show no shades. -->
    <div v-for="side in sidesWithMore" :key="side" class="kg-tree-more" :class="`kg-tree-more-${side}`" aria-hidden="true">
      <span :style="{top: em(focusMiddle * zoom)}"><FontAwesomeIcon :icon="side === 'left' ? faChevronLeft : faChevronRight"/></span>
    </div>
  </div>
  <div v-if="legend.length > 0" class="kg-tree-legend">
    <div v-for="line in legend" :key="line.text">
      <svg v-if="line.styles.length > 0" aria-hidden="true" viewBox="0 0 40 8">
        <path v-for="style in line.styles" :key="style" d="M1 4H39" :class="style"/>
        <circle v-if="line.hasRing" class="kg-ring" cx="8" cy="4" r="3"/>
      </svg>
      {{ line.text }}
    </div>
  </div>
  <p v-if="layout.omitted > 0" class="kg-tree-omitted">{{ strings.kgTreeOmitted }}</p>
</template>

<script setup lang="ts">
import {computed, nextTick, onBeforeUnmount, onMounted, ref, watch} from "vue";
import {FontAwesomeIcon} from "@fortawesome/vue-fontawesome";
import {faChevronLeft, faChevronRight, faMagnifyingGlassMinus, faMagnifyingGlassPlus} from "@fortawesome/free-solid-svg-icons";
import {KgTreePage} from "@/types/knowledge-graph";
import {useKgLabels} from "@/composables/knowledge-graph";
import {kgLink} from "@/utils/knowledge-graph";
import {layoutTree, TreeBox, TreeGroup, TreeMark} from "@/utils/kg-tree-layout";

const props = defineProps<{ page: KgTreePage, busy: boolean }>();

const {strings, sprintf, roleLabel} = useKgLabels();

const MIN_ZOOM = 0.4;
const MAX_ZOOM = 2;
const ZOOM_STEP = 1.25;
/** How much smaller than the text around it the tree may be when it opens, to fit into the window. */
const MIN_FIT = 0.85;

const em = (units: number) => `${units / 16}em`;

const scroller = ref<HTMLElement>();
const canvas = ref<HTMLElement>();
const ruler = ref<HTMLElement>();
/** The width of the window in the units of the layout; not known before it is measured. */
const room = ref(Infinity);
/** The groups that the reader has opened. */
const opened = ref<ReadonlySet<string>>(new Set());
/** Who was visible before the reader asked for more: nobody of them is folded away by that. */
const kept = ref<ReadonlySet<string>>(new Set());

const hasTree = computed(() => props.page.links.length > 0);

const names = computed(() => new Map(props.page.people.map(person => [person.ref?.key, person.ref?.name])));
const nameOf = (key: string) => names.value.get(key) ?? key;

/** "some legal" in a group of whom not all are. */
const ofSome = (word: string, some?: boolean) => some ? sprintf(strings.kgTreeSome, word) : word;

/** "legal (Joseph)" when it has to be said whose a word is. */
const said = (word: string, of: string | null) => of === null ? word : sprintf(strings.kgTreeRoleOf, word, nameOf(of));

/** [text] is all of it; the others are what stands at the box, where a group does not say whose what is of some is. */

function wordsOf(mark: TreeMark) {
    const words = (isShort: boolean) => {
        const say = (word: string, of: string | null, some?: boolean) => ofSome(isShort && some ? word : said(word, of), some);
        const roles = mark.roles.map(({role, of, some}) => say(roleLabel(role), of, some));
        return {
            roles: [...new Set(roles)].join(", "),
            doubt: mark.uncertain ? say(strings.kgCertainty_uncertain, mark.uncertainOf, mark.some) : "",
        };
    };
    const {roles, doubt} = words(false);
    // Or else a doubt of all would read as one of those who have the role.
    const gap = mark.some || mark.roles.some(role => role.some) ? ", " : " ";
    return {...words(true), gap, text: [roles, doubt].filter(Boolean).join(gap)};
}

const groupText = ({word, people}: TreeGroup) => sprintf(
    {sons: strings.kgTreeSons, daughters: strings.kgTreeDaughters, children: strings.kgTreeChildren}[word], people.length);

const layout = computed(() => layoutTree(props.page, {
    room: room.value / MIN_FIT, opened: opened.value, kept: kept.value, groupText, markText: mark => {
        const {roles, doubt, gap} = wordsOf(mark);
        return [roles, doubt].filter(Boolean).join(gap);
    },
}));

const fittingZoom = computed(() => Math.max(MIN_FIT, Math.min(1, room.value / layout.value.width)));
/** What the reader has chosen. */
const ownZoom = ref<number | null>(null);
const zoom = computed(() => ownZoom.value ?? fittingZoom.value);

const boxes = computed(() => (hasTree.value ? layout.value.boxes : []).map(box => {
    const marks = (["above", "below"] as const).map(side => ({side, ...wordsOf(box[side])})).filter(mark => mark.text !== "");
    if (box.group) {
        const name = groupText(box.group);
        const label = [name, ...marks.map(mark => mark.text)].join(", ");
        return {...box, name, marks, label, title: label, href: undefined};
    }
    const name = nameOf(box.key);
    // The person in the middle is there already, so a press leads to the page.
    const label = sprintf(box.isFocus ? strings.kgOpenPageOf : strings.kgTreeOf, name);
    return {
        ...box, name, label, marks, title: [label, ...marks.map(mark => mark.text)].join(", "),
        href: kgLink(`${box.isFocus ? "entity" : "tree"}/${box.key}`),
    };
}));

const focusMiddle = computed(() => {
    const focus = layout.value.boxes.find(box => box.isFocus);
    return focus ? focus.y + focus.h / 2 : 0;
});

type Lines = typeof layout.value.lines;

const pathOf = (lines: Lines) =>
    lines.map(({points}) => points.map(({x, y}, i) => `${i === 0 ? "M" : "L"}${x} ${y}`).join("")).join("");

const byNet = <T extends { net: number }>(list: T[]) => {
    const nets = new Map<number, T[]>();
    for (const item of list) {
        if (!nets.has(item.net)) nets.set(item.net, []);
        nets.get(item.net)!.push(item);
    }
    return nets;
};

/**
 * The lines of partners are double: a wide one, and a narrow one that empties its middle. Each couple has its own two,
 * one couple after the other, or else all would look joined where they cross. There the upper one has a gap around it:
 * a square, as it is so short. Each other style is one path.
 */
const paths = computed(() => {
    const {lines, bridges} = layout.value;
    const gaps = byNet(bridges);
    const couples = [...byNet(lines.filter(line => line.kind === "partner"))].sort(([a], [b]) => a - b).flatMap(([net, own]) => [
        {style: "kg-gap", d: (gaps.get(net) ?? []).map(({x, y}) => `M${x} ${y}h0.01`).join("")},
        {style: "kg-double", d: pathOf(own.filter(line => !line.dashed))},
        {style: "kg-double kg-dashed", d: pathOf(own.filter(line => line.dashed))},
        {style: "kg-inside", d: pathOf(own)},
    ]);
    const others = lines.filter(line => line.kind !== "partner");
    return [
        ...couples,
        {style: "kg-plain", d: pathOf(others.filter(line => !line.dashed && !line.dotted))},
        {style: "kg-dashed", d: pathOf(others.filter(line => line.dashed))},
        {style: "kg-dotted", d: pathOf(others.filter(line => line.dotted))},
    ].filter(path => path.d !== "");
});

const legend = computed(() => {
    const has = (word: string) => paths.value.some(path => path.style.includes(word));
    const {rings, boxes: all} = layout.value;
    const hasSome = all.some(({above}) => above.some || above.roles.some(role => role.some));
    return [
        {styles: ["kg-double", "kg-inside"], text: strings.kgTreeDouble, shown: has("kg-double")},
        {styles: ["kg-plain"], hasRing: true, text: strings.kgTreeRing, shown: rings.length > 0},
        {styles: ["kg-dashed"], text: strings.kgTreeDashed, shown: has("kg-dashed")},
        {styles: ["kg-dotted"], text: strings.kgTreeDotted, shown: has("kg-dotted")},
        {styles: [], text: strings.kgTreeSomeMeans, shown: hasSome},
    ].filter(line => line.shown);
});

// Size

/** The size of the text around the tree, in pixels. */
const textSize = () => parseFloat(getComputedStyle(scroller.value!).fontSize) || 16;
/** What the tree was last measured with. Nothing before it has been visible. */
let measured: { width: number, size: number } | null = null;

function measure() {
    const width = scroller.value!.clientWidth;
    const size = textSize();
    // Hidden, or nothing has changed: then the reader's place is kept.
    if (width <= 0 || (measured?.width === width && measured.size === size)) return;
    measured = {width, size};
    room.value = width / size * 16;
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

type Side = "left" | "right";
const sidesWithMore = ref<Side[]>([]);

/** At which sides the tree goes on. Told from where it is, as what scrollLeft counts differs in right to left text. */
function lookAtEdges() {
    const frame = scroller.value?.getBoundingClientRect();
    const tree = canvas.value?.getBoundingClientRect();
    if (!frame || !tree) return;
    const sides: Side[] = [];
    if (tree.left < frame.left - 1) sides.push("left");
    if (tree.right > frame.right + 1) sides.push("right");
    if (sides.join() !== sidesWithMore.value.join()) sidesWithMore.value = sides;
}

const middleOf = ({left, top, width, height}: DOMRect) => ({x: left + width / 2, y: top + height / 2});

/** The tree scrolls sideways in its own box, and up and down with the page. */
function scrollBy(x: number, y: number) {
    scroller.value!.scrollLeft += x;
    if (Math.abs(y) >= 1) window.scrollBy(0, y);
    lookAtEdges();
}

/** Sideways only, and as a difference, which works in both directions of text. */
async function centreFocus() {
    await nextTick();
    const focus = scroller.value?.querySelector("[aria-current=true]");
    if (!focus) return;
    scrollBy(middleOf(focus.getBoundingClientRect()).x - middleOf(scroller.value!.getBoundingClientRect()).x, 0);
}

/** The middle of what is visible of the tree. */
function visibleMiddle() {
    const {left, top, bottom, width} = scroller.value!.getBoundingClientRect();
    return {x: left + width / 2, y: (Math.max(0, top) + Math.min(window.innerHeight, bottom)) / 2};
}

/** Zooms so that what is at [x] and [y] of the window stays there. */
async function zoomTo(value: number, {x, y} = visibleMiddle()) {
    const wanted = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, value));
    if (wanted === zoom.value) return;
    const before = canvas.value!.getBoundingClientRect();
    const share = (distance: number, whole: number) => whole > 0 ? distance / whole : 0;
    const across = share(x - before.left, before.width);
    const down = share(y - before.top, before.height);
    ownZoom.value = wanted;
    await nextTick();
    const after = canvas.value!.getBoundingClientRect();
    scrollBy(after.left + across * after.width - x, after.top + down * after.height - y);
}

const zoomBy = (factor: number) => zoomTo(zoom.value * factor);

/** Shows the people of a group; the first of them comes to where the group was, and gets the focus of the keyboard. */
async function openGroup({key, group}: TreeBox, event: Event) {
    const before = middleOf((event.currentTarget as HTMLElement).getBoundingClientRect());
    opened.value = new Set([...opened.value, key]);
    await nextTick();
    const index = boxes.value.findIndex(box => box.key === group!.people[0]);
    const first = canvas.value?.querySelectorAll<HTMLElement>(".kg-tree-name")[index];
    if (!first) return;
    first.focus({preventScroll: true});
    const after = middleOf(first.getBoundingClientRect());
    scrollBy(after.x - before.x, after.y - before.y);
}

// Two fingers

let pinch: { distance: number, zoom: number } | null = null;
/** Where the fingers were last, until the next frame draws it. */
let pinched = {zoom: 1, x: 0, y: 0};
let frame = 0;

function zoomNextFrame(value: number, x: number, y: number) {
    pinched = {zoom: value, x, y};
    frame ||= requestAnimationFrame(() => {
        frame = 0;
        zoomTo(pinched.zoom, pinched);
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
        const [a, b] = [event.touches[0], event.touches[1]];
        zoomNextFrame(
            pinch.zoom * distanceOf(event) / pinch.distance, (a.clientX + b.clientX) / 2, (a.clientY + b.clientY) / 2);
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

/** Who has a box of their own in what is on the screen. Before it is measured nothing is. */
let visible: string[] = [];
watch(layout, ({boxes: all}) => {
    visible = measured ? all.filter(box => !box.group).map(box => box.key) : [];
}, {immediate: true, flush: "post"});

// Runs before the new page is drawn, so [visible] is still of the old one.
watch(() => props.page, (page, old) => {
    if (page.focus.key === old.focus.key) {
        kept.value = new Set([...kept.value, ...visible]);
    } else {
        kept.value = new Set();
        opened.value = new Set();
        ownZoom.value = null;
    }
    centreFocus();
});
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

.kg-tree-frame {
    position: relative;
    margin-top: 0.6em;
}

.kg-tree-scroll {
    position: relative;
    overflow-x: auto;
    overflow-y: hidden;
    // Or else a drag past the end goes back in the history of the browser.
    overscroll-behavior-x: contain;
    touch-action: pan-x pan-y;
}

.kg-tree-more {
    position: absolute;
    top: 0;
    bottom: 0;
    width: 2em;
    // What is under it can be pressed.
    pointer-events: none;

    span {
        display: flex;
        position: absolute;
        width: 1.3em;
        height: 1.3em;
        margin-top: -0.65em;
        align-items: center;
        justify-content: center;
        box-sizing: border-box;
        border: 1px solid currentColor;
        border-radius: 50%;
        background: var(--background-color);

        svg {
            height: 0.7em;
        }
    }
}

.kg-tree-more-left {
    left: 0;
    background: linear-gradient(to right, var(--background-color), transparent);

    span {
        left: 0;
    }
}

.kg-tree-more-right {
    right: 0;
    background: linear-gradient(to left, var(--background-color), transparent);

    span {
        right: 0;
    }
}

.kg-tree-ruler {
    position: absolute;
    width: 1em;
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
    // The square ends close the corners, where one piece ends and another begins.
    &.kg-plain {
        stroke-linecap: square;
    }
    &.kg-double {
        stroke-width: 5px;
        stroke-linecap: square;
    }
    &.kg-double.kg-dashed {
        stroke-dasharray: 2px 9px;
    }
    // Nothing but its square ends, which are as long as it is thick.
    &.kg-gap {
        stroke: var(--background-color);
        stroke-width: 9px;
        stroke-linecap: square;
    }
    &.kg-inside {
        stroke: var(--background-color);
        stroke-width: 2.5px;
        stroke-linecap: square;
    }
}

.kg-tree-lines circle {
    fill: currentColor;
}

.kg-tree-lines circle.kg-ring,
.kg-tree-legend circle.kg-ring {
    fill: var(--background-color);
    stroke: currentColor;
    stroke-width: 1.5px;
    vector-effect: non-scaling-stroke;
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

// Shapes, not colours, tell them from children and from single people.
.kg-tree-partner {
    border-radius: 1em;
}

.kg-tree-group {
    box-shadow: 2px 2px 0 var(--background-color), 3px 3px 0 currentColor;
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
    border: none;
    background: none;
    color: inherit;
    font: inherit;
    text-align: center;
    text-decoration: none;

    // Half of the least room to the next box, so that a small box is easy to press and no neighbour is pressed instead.
    &::after {
        content: "";
        position: absolute;
        top: -0.625em;
        right: -0.3em;
        bottom: -0.625em;
        left: -0.3em;
    }

    bdi {
        display: -webkit-box;
        -webkit-box-orient: vertical;
        -webkit-line-clamp: 3;
        overflow: hidden;
        max-height: 3.6em;
        font-size: 0.8em;
        line-height: 1.2;
        word-break: break-word;
    }
}

// A mark is a part of what can be pressed, and the rows leave room for it.
.kg-has-above .kg-tree-name::after {
    top: -1.25em;
}
.kg-has-below .kg-tree-name::after {
    bottom: -1.25em;
}

// A word that stands on the line, just outside the box.
.kg-tree-mark {
    display: flex;
    position: absolute;
    left: -0.3em;
    right: -0.3em;
    justify-content: center;
    font-weight: normal;
    // A press on it is for the box.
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
    padding: 0 0.2em;
    background: var(--background-color);
    font-size: 0.7em;
    line-height: 1.35;
    white-space: nowrap;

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

.kg-tree-omitted {
    margin: 0.4em 0 0;
    font-size: var(--kg-small);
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
