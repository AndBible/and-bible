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
<!-- The drawing of a map. Nothing outside this file knows about the map library. -->
<template>
  <div class="kg-map kg-map-colours" :style="{height}">
    <p v-if="failed" class="kg-failed">{{ strings.kgLoadFailed }}</p>
    <template v-else>
      <!-- Leaflet needs left to right, and gets an element of its own: it adds classes that Vue must not remove. -->
      <div
          ref="container" class="kg-map-canvas" dir="ltr" data-own-gestures tabindex="0" role="group"
          :aria-label="label" @click.stop @keydown="onKey" @touchstart.passive="onTouch"
      />
      <div class="kg-map-controls">
        <button
            v-for="control in controls" :key="control.label" type="button" :aria-label="control.label"
            :aria-disabled="control.disabled" @click.stop="control.press"
        >
          <FontAwesomeIcon :icon="control.icon"/>
        </button>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import type {LayerGroup, Map as LeafletMap, Marker} from "leaflet";
import {computed, nextTick, onMounted, onUnmounted, ref, watch} from "vue";
import {FontAwesomeIcon} from "@fortawesome/vue-fontawesome";
import {faExpand, faMinus, faPlus} from "@fortawesome/free-solid-svg-icons";
import {useCommon} from "@/composables";
import {KgLeg, KgMarker} from "@/types/knowledge-graph";
import {baseShapes, boundsOf, hasPosition, labelsThatFit, legLines, neighboursOf} from "@/utils/kg-map";

const props = defineProps<{
    /** The places to show. */
    markers: KgMarker[]
    /** The lines to draw. */
    legs: KgLeg[]
    /** The stop numbers of places, by key, when they are shown. */
    numbers: Map<string, number[]> | null
    /** Other positions of the chosen place. */
    candidates: {lat: number, lon: number, label: string}[]
    selected: string | null
    /** The accessible name. */
    label: string
}>();

const emit = defineEmits<{
    /** The places that a press can mean, the pressed one first; none for a press beside them. */
    select: [keys: string[]]
    showAll: []
}>();

const {android, appSettings, calculatedConfig, strings} = useCommon();

const MIN_ZOOM = 3;
const MAX_ZOOM = 11;
/** In pixels: places closer together than this cannot be told apart by a finger. */
const PRESS_DISTANCE = 22;
const PAN_STEP = 80;
/** A line shorter than this has no room for an arrowhead. */
const MIN_ARROW_LINE = 30;
const ARROW_AT = 0.6;
/** How much of a wheel movement makes one step of zoom; a pinch of a trackpad comes in many small ones. */
const WHEEL_STEP = 50;

const height = computed(() => {
    const page = calculatedConfig?.value?.pageHeight ?? window.innerHeight;
    return `min(max(${Math.round(page * 0.6)}px, 12em), ${Math.round(page * 0.75)}px, 40em)`;
});

const container = ref<HTMLElement>();
const failed = ref(false);
const zoom = ref<number>();

const still = appSettings.disableAnimations || appSettings.einkMode;
const viewOptions = still ? {animate: false} : {};
/** In pixels: room for the names, which stand to the right of their marks, and for the buttons there. */
const FIT_PADDING: {paddingTopLeft: [number, number], paddingBottomRight: [number, number]} =
    {paddingTopLeft: [12, 12], paddingBottomRight: [56, 12]};

interface Place {
    marker: Marker
    element: HTMLElement
    name: HTMLElement
    mark: HTMLElement
}

let L: typeof import("leaflet");
let map: LeafletMap | undefined;
let lines: LayerGroup;
let candidateMarks: LayerGroup;
let observer: ResizeObserver | undefined;
const places = new Map<string, Place>();
let arrows: {marker: Marker, from: [number, number], to: [number, number]}[] = [];
/** Until the user moves the map, it stays fitted to the places. */
let moved = false;
let disposed = false;
let wheel = 0;

const located = () => props.markers.filter(hasPosition);

const hasSize = () => !!container.value && container.value.clientWidth > 0 && container.value.clientHeight > 0;

function fitView(options: {animate?: boolean} = viewOptions) {
    const bounds = boundsOf(located());
    if (map && bounds && hasSize()) map.fitBounds(bounds, {...FIT_PADDING, ...options});
}

/** Back to all places that are shown, also after the user has moved the map. */
function fit() {
    moved = false;
    fitView();
}

/** Brings the place [key] into the map. */
function reveal(key: string) {
    const place = places.get(key);
    if (map && place && !map.getBounds().contains(place.marker.getLatLng())) {
        map.panTo(place.marker.getLatLng(), viewOptions);
    }
}

defineExpose({fit, reveal});

function element(tag: string, className: string, text?: string): HTMLElement {
    const result = document.createElement(tag);
    result.className = className;
    if (text !== undefined) result.textContent = text;
    return result;
}

/** A mark with a name beside it; all texts are given as text, never as HTML. */
function addPlace(marker: KgMarker): Place {
    const {key, name} = marker.ref;
    const root = element("div", "kg-map-place");
    root.setAttribute("data-key", key);
    const mark = element("span", "kg-map-mark");
    const label = element("span", "kg-map-name");
    const numbers = element("span", "kg-map-numbers");
    const bdi = element("bdi", "", name);
    bdi.setAttribute("dir", "auto");
    label.append(numbers, bdi);
    root.append(mark, label);

    const leaflet = L.marker([marker.lat, marker.lon], {
        icon: L.divIcon({html: root, className: "kg-map-marker", iconSize: [30, 30]}),
        keyboard: false,
    });
    leaflet.on("click", () => press(key));
    leaflet.addTo(map!);
    return {marker: leaflet, element: root, name: label, mark};
}

function press(key: string) {
    const points = [...places].map(([placeKey, {marker}]) => {
        const {x, y} = map!.latLngToContainerPoint(marker.getLatLng());
        return {key: placeKey, x, y};
    });
    const index = points.findIndex(point => point.key === key);
    emit("select", [key, ...neighboursOf(points, index, PRESS_DISTANCE).map(point => point.key)]);
}

/** Only places that come or go are added and removed: a finger may be on one of the others. */
function updatePlaces() {
    if (!map) return;
    const markers = located();
    const keys = new Set(markers.map(({ref}) => ref.key));
    for (const [key, {marker}] of places) {
        if (keys.has(key)) continue;
        marker.remove();
        places.delete(key);
    }
    for (const marker of markers) {
        const {key} = marker.ref;
        const place = places.get(key) ?? addPlace(marker);
        places.set(key, place);
        const selected = key === props.selected;
        place.element.classList.toggle("kg-hollow", marker.hollow);
        place.element.classList.toggle("kg-selected", selected);
        const numbers = props.numbers?.get(key);
        place.name.firstChild!.textContent = numbers ? `${numbers.join(", ")} ` : "";
        place.marker.setZIndexOffset(selected ? 10000 : 0);
    }
    showNames();
}

/** Hides the names that would cover each other or a mark. The more important name wins. */
function showNames() {
    const rank = ({ref}: KgMarker) => ref.key === props.selected ? 0 : props.numbers?.has(ref.key) || onLine(ref.key) ? 1 : 2;
    const ordered = [...located()]
        .sort((a, b) => rank(a) - rank(b) || b.score - a.score)
        .flatMap(({ref}) => places.get(ref.key) ?? []);
    const box = (e: HTMLElement) => e.getBoundingClientRect();
    const fits = labelsThatFit([...ordered.map(({mark}) => box(mark)), ...ordered.map(({name}) => box(name))]);
    ordered.forEach(({name}, index) => name.style.visibility = fits[ordered.length + index] ? "" : "hidden");
}

const onLine = (key: string) => props.legs.some(leg => leg.stops.some(stop => stop.place === key));

function arrowIcon(angle: number) {
    const ns = "http://www.w3.org/2000/svg";
    const svg = document.createElementNS(ns, "svg");
    svg.setAttribute("viewBox", "-6 -6 12 12");
    svg.style.transform = `rotate(${angle}deg)`;
    const path = document.createElementNS(ns, "path");
    path.setAttribute("d", "M-4 -5L6 0L-4 5Z");
    svg.appendChild(path);
    return L.divIcon({html: svg as unknown as HTMLElement, className: "kg-map-arrow", iconSize: [14, 14]});
}

function updateLines() {
    if (!map) return;
    lines.clearLayers();
    arrows = [];
    const markers = new Map(props.markers.map(marker => [marker.ref.key, marker]));
    for (const leg of props.legs) {
        for (const {points: [from, to], dashed} of legLines(leg, markers)) {
            const className = dashed ? "kg-route kg-route-doubtful" : "kg-route";
            lines.addLayer(L.polyline([from, to], {className, interactive: false}));
            // Straight in the projection, so the place and the direction are the same at every zoom.
            const a = map.project(from, 0);
            const b = map.project(to, 0);
            const at = map.unproject(a.add(b.subtract(a).multiplyBy(ARROW_AT)), 0);
            const angle = Math.atan2(b.y - a.y, b.x - a.x) * 180 / Math.PI;
            const marker = L.marker(at, {icon: arrowIcon(angle), interactive: false, keyboard: false});
            lines.addLayer(marker);
            arrows.push({marker, from, to});
        }
    }
    showArrows();
}

function showArrows() {
    for (const {marker, from, to} of arrows) {
        const length = map!.project(from).distanceTo(map!.project(to));
        const icon = marker.getElement();
        if (icon) icon.style.display = length < MIN_ARROW_LINE ? "none" : "";
    }
}

function updateCandidates() {
    if (!map) return;
    candidateMarks.clearLayers();
    for (const {lat, lon, label} of props.candidates) {
        const root = element("div", "kg-map-candidate");
        const name = element("span", "kg-map-name");
        const bdi = element("bdi", "", label);
        bdi.setAttribute("dir", "auto");
        name.append(bdi);
        root.append(element("span", "kg-map-mark"), name);
        // Interactive, so that a press on it is not a press on the sea.
        const icon = L.divIcon({html: root, className: "kg-map-marker", iconSize: [30, 30]});
        candidateMarks.addLayer(L.marker([lat, lon], {icon, keyboard: false}));
    }
    const out = props.candidates.filter(({lat, lon}) => !map!.getBounds().contains([lat, lon]));
    if (out.length > 0 && hasSize()) {
        moved = true;
        const bounds = map.getBounds().extend(L.latLngBounds(out.map(({lat, lon}) => [lat, lon])));
        map.fitBounds(bounds, {...FIT_PADDING, ...viewOptions});
    }
}

async function drawBaseMap() {
    try {
        // Large: only the layers that are made of it are kept.
        const baseMap = await android.kgBaseMap();
        if (disposed || !baseMap) return;
        for (const {layer, closed, parts} of baseShapes(baseMap)) {
            const options = {pane: "kgBase", interactive: false, className: `kg-${layer}`};
            (closed ? L.polygon(parts, options) : L.polyline(parts, options)).addTo(map!);
        }
    } catch (e) {
        console.warn("The base map could not be drawn", e);
    }
}

function createMap(at: HTMLElement) {
    map = L.map(at, {
        attributionControl: false,
        zoomControl: false,
        keyboard: false,
        scrollWheelZoom: false,
        minZoom: MIN_ZOOM,
        maxZoom: MAX_ZOOM,
        zoomSnap: 0.5,
        worldCopyJump: false,
        ...(still ? {zoomAnimation: false, fadeAnimation: false, markerZoomAnimation: false, inertia: false} : {}),
    });
    // Leaflet wants a view before anything else; the places come when the element has a size.
    const first = located()[0];
    map.setView([first.lat, first.lon], 5, {animate: false});
    map.createPane("kgBase").style.zIndex = "200";
    map.getPane("markerPane")!.setAttribute("aria-hidden", "true");
    fitView({animate: false});
    lines = L.layerGroup().addTo(map);
    candidateMarks = L.layerGroup().addTo(map);

    map.on("click", () => emit("select", []));
    map.on("dragstart dblclick", () => moved = true);
    map.on("zoomend", () => {
        zoom.value = map!.getZoom();
        showArrows();
        showNames();
    });
    zoom.value = map.getZoom();
    at.addEventListener("wheel", onWheel, {passive: false});

    // The page can be hidden when it opens, and its height follows the window.
    if (typeof ResizeObserver !== "undefined") {
        observer = new ResizeObserver(() => {
            map!.invalidateSize({animate: false});
            if (!moved) fitView({animate: false});
            showArrows();
            showNames();
        });
        observer.observe(at);
    }
}

function zoomBy(delta: number) {
    moved = true;
    map?.setZoom(map.getZoom() + delta, viewOptions);
}

/** Without Ctrl the wheel scrolls the page; a pinch of a trackpad comes as a wheel with Ctrl. */
function onWheel(event: WheelEvent) {
    if (!event.ctrlKey) return;
    event.preventDefault();
    wheel -= event.deltaY;
    if (Math.abs(wheel) < WHEEL_STEP) return;
    const delta = Math.sign(wheel) * 0.5;
    wheel = 0;
    moved = true;
    map!.setZoomAround(map!.mouseEventToContainerPoint(event), map!.getZoom() + delta, viewOptions);
}

/** Two fingers zoom: from then on the map is the user's. */
function onTouch(event: TouchEvent) {
    if (event.touches.length > 1) moved = true;
}

const PAN: Record<string, [number, number]> = {
    ArrowUp: [0, -PAN_STEP], ArrowDown: [0, PAN_STEP], ArrowLeft: [-PAN_STEP, 0], ArrowRight: [PAN_STEP, 0],
};

/** The keys of the map itself; they are not for the page. */
function onKey(event: KeyboardEvent) {
    if (!map || event.target !== container.value || event.ctrlKey || event.metaKey || event.altKey) return;
    if (Object.prototype.hasOwnProperty.call(PAN, event.key)) {
        moved = true;
        map.panBy(PAN[event.key], viewOptions);
    } else if (event.key === "+" || event.key === "-") {
        zoomBy(event.key === "+" ? 1 : -1);
    } else return;
    event.preventDefault();
    event.stopPropagation();
}

const controls = computed(() => [
    {
        label: strings.kgMapZoomIn, icon: faPlus, press: () => zoomBy(1),
        disabled: zoom.value !== undefined && zoom.value >= MAX_ZOOM,
    },
    {
        label: strings.kgMapZoomOut, icon: faMinus, press: () => zoomBy(-1),
        disabled: zoom.value !== undefined && zoom.value <= MIN_ZOOM,
    },
    {
        label: strings.kgMapShowAll, icon: faExpand, disabled: false,
        press: async () => {
            emit("showAll");
            // Only then are all places among the props.
            await nextTick();
            fit();
        },
    },
]);

onMounted(async () => {
    try {
        L = (await import("@/components/knowledge-graph/kg-leaflet")).default;
        if (disposed) return;
        createMap(container.value!);
    } catch (e) {
        console.warn("The map library could not be loaded", e);
        failed.value = true;
        return;
    }
    updateLines();
    updatePlaces();
    updateCandidates();
    await drawBaseMap();
});

// After the DOM: the names are measured.
watch(() => props.legs, updateLines, {flush: "post"});
watch(() => [props.markers, props.numbers, props.selected], updatePlaces, {flush: "post"});
watch(() => props.candidates, updateCandidates, {flush: "post"});

onUnmounted(() => {
    disposed = true;
    observer?.disconnect();
    // Leaflet ends a zoom animation with a timer that `remove` leaves running, and that then fails.
    if (map) (map as unknown as {_animatingZoom: boolean})._animatingZoom = false;
    map?.remove();
    map = undefined;
});
</script>

<style lang="scss">
@use "@/components/knowledge-graph/kg-map.scss";

.kg-map {
  position: relative;
  // Below the toolbars and dialogs of the app: Leaflet uses z-indexes up to 1000.
  z-index: 0;
  margin-top: 0.6em;
  border: 1px solid var(--kg-coast);
  background: var(--kg-sea);
  color: var(--kg-ink);

  > .kg-failed {
    padding: 0.6em;
  }
  // Leaflet's styles are loaded later: these selectors have to be stronger than its own.
  .kg-map-canvas.leaflet-container {
    position: absolute;
    top: 0;
    right: 0;
    bottom: 0;
    left: 0;
    background: var(--kg-sea);
    font: inherit;
    user-select: none;
    -webkit-user-select: none;
  }

  path.kg-land {
    fill: var(--kg-land);
    fill-opacity: 1;
    stroke: var(--kg-coast);
    stroke-width: 1;
    stroke-opacity: 1;
  }
  path.kg-lake {
    fill: var(--kg-water);
    fill-opacity: 1;
    stroke: none;
  }
  path.kg-river {
    fill: none;
    stroke: var(--kg-water);
    stroke-width: 1.2;
    stroke-opacity: 1;
  }
  path.kg-route {
    fill: none;
    stroke: var(--kg-mark);
    stroke-width: 2.5;
    stroke-opacity: 1;
    &.kg-route-doubtful {
      stroke-dasharray: 5 7;
    }
  }

  .kg-map-arrow {
    pointer-events: none;
    > svg {
      display: block;
      width: 100%;
      height: 100%;
      fill: var(--kg-mark);
      stroke: var(--kg-mark-halo);
      stroke-width: 1;
    }
  }

  // The element of a marker is 30px square: what can be pressed.
  .kg-map-place, .kg-map-candidate {
    position: relative;
    width: 30px;
    height: 30px;
  }
  .kg-map-mark {
    box-sizing: border-box;
    position: absolute;
    top: 8px;
    left: 8px;
    width: 14px;
    height: 14px;
    border: 3px solid var(--kg-mark);
    border-radius: 50%;
    background: var(--kg-mark);
    box-shadow: 0 0 0 2px var(--kg-mark-halo);
  }
  .kg-hollow > .kg-map-mark {
    top: 7px;
    left: 7px;
    width: 16px;
    height: 16px;
    border: 2px dashed var(--kg-mark);
    background: var(--kg-mark-halo);
  }
  .kg-selected > .kg-map-mark {
    top: 5px;
    left: 5px;
    width: 20px;
    height: 20px;
    box-shadow: 0 0 0 2px var(--kg-mark-halo), 0 0 0 4px var(--kg-mark), 0 0 0 6px var(--kg-mark-halo);
  }
  .kg-map-candidate > .kg-map-mark {
    border: 2px solid var(--kg-mark);
    border-radius: 0;
    background: var(--kg-mark-halo);
  }
  .kg-map-name {
    position: absolute;
    top: 50%;
    left: 28px;
    transform: translateY(-50%);
    white-space: nowrap;
    font-size: 0.85em;
    line-height: 1.2;
    text-shadow: 0 0 2px var(--kg-mark-halo), 1px 1px 1px var(--kg-mark-halo), -1px -1px 1px var(--kg-mark-halo),
        1px -1px 1px var(--kg-mark-halo), -1px 1px 1px var(--kg-mark-halo);
  }
  .kg-selected > .kg-map-name {
    font-weight: bold;
  }

  .kg-map-controls {
    position: absolute;
    top: 0.4em;
    right: 0.4em;
    z-index: 1001;
    display: flex;
    flex-direction: column;

    > button {
      width: 40px;
      height: 40px;
      margin-bottom: 4px;
      padding: 0;
      text-align: center;
      font-size: 16px;
      color: var(--kg-ink);
      background: var(--kg-mark-halo);
      border: 1px solid var(--kg-ink);
      border-radius: 6px;
      &[aria-disabled=true] {
        border-style: dashed;
        > svg {
          opacity: 0.35;
        }
      }
    }
  }
  [dir=rtl] & .kg-map-controls {
    right: auto;
    left: 0.4em;
  }
}
</style>
