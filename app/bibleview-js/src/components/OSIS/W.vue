<!--
  - Copyright (c) 2020-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
  <template v-if="showStrongsSeparately">
    <template v-if="(showStrongs && lemma && hasLemma) && (config.showMorphology && morph)">
      <span :class="{'has-strongs': !!lemma}"><slot/></span><span class="w-base skip-offset">&nbsp;<a :class="{isHighlighted}" class="strongs highlight-transition" :href="formatLink(lemma, morph)" @click.prevent="goToLink($event, formatLink(lemma, morph))">{{formatName(lemma)}}</a>/<a :class="{isHighlighted}" class="morph highlight-transition" :href="formatLink(lemma, morph)" @click.prevent="goToLink($event, formatLink(lemma, morph))">{{formatName(morph)}}</a></span>
    </template>
    <template v-else-if="(showStrongs && lemma && hasLemma) && (!config.showMorphology || !morph)">
      <span :class="{'has-strongs': !!lemma}"><slot/></span><span class="w-base skip-offset">&nbsp;<a class="strongs highlight-transition" :class="{isHighlighted}" :href="formatLink(lemma, morph)" @click.prevent="goToLink($event, formatLink(lemma, morph))">{{formatName(lemma)}}</a></span>
    </template>
    <template v-else-if="(!showStrongs || !hasLemma) && (config.showMorphology && morph)">
      <span :class="{'has-strongs': !!lemma}"><slot/></span><span class="w-base skip-offset">&nbsp;<a class="morph highlight-transition" :href="formatLink(lemma, morph)" :class="{isHighlighted}" @click.prevent="goToLink($event, formatLink(lemma, morph))">{{formatName(morph)}}</a></span>
    </template>
    <template v-else><span :class="{'has-strongs': !!lemma}"><slot/></span></template>
  </template>
  <template v-else>
    <span v-if="(showStrongsHidden && hasLemma) || (showStrongsHidden && config.showMorphology && morph)" :class="{isHighlighted, 'has-strongs': !!lemma}"  class="highlight-transition" @click="goToLink($event, formatLink(lemma, morph))"><slot/></span>
    <span v-else-if="(showStrongs && hasLemma) || (showStrongs && config.showMorphology && morph)" :class="{isHighlighted, 'has-strongs': !!lemma, 'strongs-unsure': isUnsure}"  class="highlight-transition link-style" @click="goToLink($event, formatLink(lemma, morph))"><slot/></span>
    <span v-else :class="{'has-strongs': !!lemma}"><slot/></span>
  </template>
</template>

<script setup lang="ts">
import {checkUnsupportedProps, useCommon} from "@/composables";
import {addEventFunction, EventPriorities} from "@/utils";
import {computed, inject, ref, toRaw} from "vue";
import {strongsModes} from "@/composables/config";
import {exportModeKey, ordinalHighlightKey, osisFragmentKey, verseInfoKey} from "@/types/constants";
import {useVerseWord} from "@/composables/verse-words";
import {parseLemma, parseLemmaItems, strongsLinkArgs, strongsText, withoutRepeatedStrongs} from "@/utils/strongs-lemma";

const props = defineProps<{
    lemma?: string // examples: strong:H8064 lemma.TR:XXXXX, strong:H01961 strong.unsure:H01961 strong.alt:H0935
    morph?: string // examples: strongMorph:TH8792, robinson:V-IAI-3S, oshm:HC/Vqw3ms
    src?: string
    n?: string
    type?: string
    subType?: string
}>();

checkUnsupportedProps(props, "n")
checkUnsupportedProps(props, "src")
checkUnsupportedProps(props, "type", ["x-split"])
checkUnsupportedProps(props, "subType")
const {strings, config, appSettings} = useCommon();
const isHighlighted = ref(false);
const {addCustom, resetHighlights} = inject(ordinalHighlightKey)!;

// OSHB has words like lemma="l", a preposition without a number: nothing to show or link.
const hasLemma = computed(() => !!props.lemma && parseLemmaItems(props.lemma).length > 0);
const isUnsure = computed(() => !!props.lemma && parseLemma(props.lemma).numbers.some(n => n.unsure));

function formatName(string: string): string {
    return parseLemmaItems(string)
        .filter(({raw}) => !raw.startsWith("lemma.TR:"))
        .map(({raw, strongs}) => strongs
            ? strongsText(strongs, appSettings.strongsNumbering)
            // The first letter of a morphology code belongs to it: oshm:HVqp3ms, robinson:HEB.
            : /^(oshm|robinson):/i.test(raw)
                ? raw.slice(raw.indexOf(":") + 1).trim()
                : raw.match(/([^ :]+:)[HG0 ]*([^:]+) *$/)![2].trim())
        .join(",")
}

const verseInfo = inject(verseInfoKey, null);
const osisFragment = inject(osisFragmentKey, null);
// Raw: the other words of the verse call these while they render, and must not subscribe to this one.
const rawProps = toRaw(props);
const rawAppSettings = toRaw(appSettings);
// The numbers that the word's own link has, which depends on the strongsNumbering setting.
const occurrenceOf = useVerseWord(
    () => parseLemma(rawProps.lemma ?? "").numbers
        .flatMap(n => strongsLinkArgs(n, rawAppSettings.strongsNumbering))
        .filter(arg => arg.startsWith("strong="))
        .map(arg => arg.slice("strong=".length)),
    () => `${rawAppSettings.strongsNumbering} ${rawProps.lemma}`,
    () => ({positions: rawProps.src?.split(" ").filter(Boolean) ?? [], isSplit: rawProps.type === "x-split"}),
);
// set_config gives a new object each time: as a computed, only a change renders the link again.
const hasKnowledgeGraph = computed(() => !!appSettings.knowledgeGraph?.available);

/** Which verse and which of its words was tapped, for the knowledge graph. */
function knowledgeGraphArgs(args: string[]): string[] {
    if (!hasKnowledgeGraph.value || !occurrenceOf) return [];
    const v11n = verseInfo!.v11n ?? osisFragment?.v11n;
    const numbers = args.filter(arg => arg.startsWith("strong=")).map(arg => arg.slice("strong=".length));
    if (!v11n || numbers.length === 0) return [];
    return [
        `kg-verse=${encodeURIComponent(verseInfo!.osisID)}`,
        `kg-v11n=${encodeURIComponent(v11n)}`,
        `kg-occ=${numbers.map(occurrenceOf).join(",")}`,
    ];
}

function formatLink(first?: string, second?: string): string {
    const linkBodies = [];

    function toArgs(string: string): string {
        const args = parseLemmaItems(string).flatMap(({raw, strongs}) => strongs
            ? strongsLinkArgs(strongs, appSettings.strongsNumbering)
            : [raw.trim().replace(/:/g, "=")]
        );
        return withoutRepeatedStrongs(args).map(s => s.replace(/ /g, "_")).join("&");
    }

    if (first && hasLemma.value) {
        linkBodies.push(toArgs(first))
    }
    if (second) {
        linkBodies.push(toArgs(second))
    }
    // Link format:
    // ab-w://?robinson=x&strong=y&strong=z, x and y have ' ' replaced to '_'.
    // appSettings.strongsNumbering selects the number, its dictionary form (strong.base:) or both.
    // An uncertain number adds, for each of its linked numbers y, strong-unsure=y and strong-alt=y.a for each alternative a.
    // Each of these strong parameters is there only once, also when the word repeats a number.
    // With the knowledge graph, last: kg-verse, kg-v11n and kg-occ (one number for each strong parameter, in order).
    const args = linkBodies.flatMap(body => body.split("&"));
    return "ab-w://?" + [...linkBodies, ...knowledgeGraphArgs(args)].join("&")
}

function goToLink(event: MouseEvent, url: string) {
    const priority = showStrongsSeparately.value ? EventPriorities.STRONGS_LINK : EventPriorities.STRONGS_DOTTED;
    addEventFunction(event, () => {
        window.location.assign(url)
        resetHighlights();
        isHighlighted.value = true;
        addCustom(() => isHighlighted.value = false);
    }, {priority, icon: "custom-morph", title: strings.strongsAndMorph, dottedStrongs: !showStrongsSeparately.value, hiddenStrongs:showStrongsHidden.value});
}

const exportMode = inject(exportModeKey, ref(false));
const showStrongs = computed(() => !exportMode.value);
const showStrongsHidden = computed(() => !exportMode.value && config.strongsMode == strongsModes.hidden);
const showStrongsSeparately = computed(() => !exportMode.value && config.strongsMode === strongsModes.links);

</script>

<style lang="scss">
@use "@/common.scss" as *;

.link-style {
  text-decoration: underline dotted;

  [lang=he] &, [lang=hbo] & {
    text-decoration-style: solid;
    text-decoration-color: hsla(var(--text-color-h), var(--text-color-s), var(--text-color-l), 0.5);
  }

  .monochrome & {
    text-decoration-color: gray;
  }
}

// Uncertain Strong's number. On colour themes only the colour of the dots tells it apart, in monochrome longer, darker dashes.
// An old WebView ignores the thickness: the dashes are then shorter.
.strongs-unsure.link-style {
  text-decoration-style: dotted;
  // A darker coral: coral itself is too pale for a thin line on a light page.
  text-decoration-color: #d2491e;

  .night & {
    text-decoration-color: coral;
  }

  .monochrome & {
    text-decoration-style: dashed;
    text-decoration-color: currentColor;
    text-decoration-thickness: 2px;
  }
}

.w-base {
  font-size: 0.9em;
  text-decoration: none;
  color: gray;

  .monochrome & {
    color: inherit;
  }
}

.strongs, .morph {
  color: coral;
  text-decoration: none;
  cursor: pointer;

  .monochrome & {
    color: inherit;
    font-style: italic;
  }
}
</style>
