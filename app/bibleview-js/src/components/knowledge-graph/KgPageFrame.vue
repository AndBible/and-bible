<!--
  - Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
  <article class="kg-page" :class="{'kg-compact': compact}">
    <div class="kg-columns" :class="{'kg-two-columns': !compact && $slots.right}">
      <div>
        <header>
          <slot name="above"/>
          <div class="kg-kind"><FontAwesomeIcon :icon="icon"/> {{ kind }}</div>
          <h2><bdi dir="auto">{{ title }}</bdi><template v-if="titleMark">{{ " " }}<span
              class="kg-uncertain">{{ titleMark }}</span></template></h2>
          <slot name="names"/>
        </header>
        <slot/>
      </div>
      <div v-if="$slots.right"><slot name="right"/></div>
    </div>
    <KgSources v-if="sources.length > 0" :sources="sources"/>
  </article>
</template>

<script setup lang="ts">
import {FontAwesomeIcon} from "@fortawesome/vue-fontawesome";
import {IconDefinition} from "@fortawesome/fontawesome-svg-core";
import KgSources from "@/components/knowledge-graph/KgSources.vue";
import {KgSource} from "@/types/knowledge-graph";

withDefaults(defineProps<{
    icon: IconDefinition
    kind: string
    title: string
    /** A word beside the title that puts it in doubt. */
    titleMark?: string
    sources?: KgSource[]
    compact?: boolean
}>(), {sources: () => [], compact: false});
</script>

<!-- The look of all pages of the knowledge graph. Not scoped: the parts of a page are components of their own. -->
<style lang="scss">
@use "@/common.scss" as *;

.kg-page {
  --kg-gap: 0.9em;        // between a section and the line above it
  --kg-row-gap: 0.35em;   // between rows
  // Every width is in em: the text can be very large on a small screen. There are no container queries in the oldest
  // WebView, so the layouts below choose by max() and wrapping.
  --kg-label-width: 7.1em; // with the space after it
  --kg-value-width: 11em;  // when there is less for the value than this, it goes below its label
  --kg-column-width: 17.5em;
  --kg-line: rgba(var(--accent-rgb), 0.35);
  --kg-chip: rgba(var(--accent-rgb), 0.1);
  --kg-small: 0.85em;
  --kg-muted: 0.7;

  .monochrome & {
    --kg-line: black;
    --kg-chip: transparent;
    --kg-muted: 1;
  }
  .monochrome.night & {
    --kg-line: white;
  }

  line-height: 1.4;
  text-align: start;
  overflow-wrap: break-word;
  overflow-wrap: anywhere; // also where the width comes from the longest word
  padding-bottom: 1em;

  &.kg-compact {
    --kg-gap: 0.6em;
    padding-bottom: 0.3em;
  }

  p {
    margin: 0.5em 0 0;
  }

  ul, ol {
    margin: 0;
    padding: 0;
    list-style: none;
  }

  // Headings

  .kg-kind, .kg-path {
    font-size: var(--kg-small);
  }
  .kg-path + .kg-kind {
    margin-top: 0.3em;
  }
  .kg-kind, .kg-muted, .kg-label {
    opacity: var(--kg-muted);
  }
  h2 {
    font-size: 1.4em;
    line-height: 1.25;
    margin: 0;
    .kg-uncertain {
      font-weight: normal;
    }
  }
  &.kg-compact h2 {
    font-size: 1.2em;
  }
  h3 {
    font-size: 1em;
    font-weight: bold;
    margin: 0 0 0.4em;
  }

  // Sections

  .kg-section {
    margin-top: var(--kg-gap);
    padding-top: var(--kg-gap);
    border-top: 1px solid var(--kg-line);
  }
  .kg-about {
    margin-top: 0.6em;
  }
  .kg-grid {
    display: flex;
    flex-wrap: wrap;
    align-items: flex-start;
    margin-bottom: calc(-1 * var(--kg-row-gap));
    // Label and value fill a line together, or else each has its own.
    > * {
      box-sizing: border-box;
      min-width: 0;
      flex: 1 1 max(100% - var(--kg-label-width) - 0.1em, var(--kg-value-width));
      padding-bottom: var(--kg-row-gap);
    }
    > .kg-label {
      // The whole line when the value is on the next one, otherwise the label's own width.
      flex: 0 0 max(var(--kg-label-width), min(100%, (var(--kg-label-width) + var(--kg-value-width) - 100%) * 999));
      max-width: 100%;
      padding-inline-end: 0.6em;
      padding-bottom: 0;
    }
  }

  // Rows

  .kg-list > li {
    margin-top: var(--kg-row-gap);
    &:first-child {
      margin-top: 0;
    }
  }
  ol.kg-list {
    list-style: decimal;
    padding-inline-start: 2.1em !important; // EditableText.vue has an !important one for every ol
    margin: 0 !important;
  }
  .kg-inline > li {
    display: inline;
    &.kg-own-line {
      display: block;
    }
  }
  .kg-chips {
    display: flex;
    flex-wrap: wrap;
    align-items: baseline;
    gap: 0.5em;
    > li > .kg-item > a:first-child {
      display: inline-block;
      padding: 0.15em 0.6em;
      border: 1px solid var(--kg-line);
      border-radius: $button-border-radius;
      background: var(--kg-chip);
      color: inherit;
      text-decoration: none;
    }
  }
  .kg-verses, .kg-role, .kg-summary, .kg-note, .kg-uncertain, .kg-more, .kg-count, .kg-sources {
    font-size: var(--kg-small);
  }
  .kg-inline > li > .kg-item > .kg-verses:first-child {
    font-size: inherit;
  }
  .kg-summary, .kg-note {
    display: block;
    opacity: var(--kg-muted);
  }
  .kg-note {
    border-inline-start: 2px solid var(--kg-line);
    padding-inline-start: 0.6em;
    margin: 0.2em 0;
  }
  // Recognised by its frame and its word, not by a colour.
  .kg-uncertain {
    border: 1px dashed currentColor;
    border-radius: 0.3em;
    padding: 0 0.3em;
    opacity: var(--kg-muted);
  }

  // Links to other views. A frame and an icon tell them apart from text, not a colour.

  .kg-views {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5em;
    margin-top: 0.6em;
    > a {
      box-sizing: border-box;
      max-width: 100%;
      min-width: 0;
      padding: 0.3em 0.6em;
      border: 1px solid var(--kg-line);
      border-radius: $button-border-radius;
      background: var(--kg-chip);
      color: inherit;
      text-decoration: none;
      > svg {
        margin-inline-end: 0.4em;
      }
    }
  }

  // What can be pressed

  button {
    font: inherit;
    color: inherit;
    background: none;
    border: none;
    padding: 0.3em 0;
    margin: 0;
    text-align: start;
    cursor: pointer;
    &:disabled {
      opacity: var(--kg-muted);
      text-decoration: none;
    }
  }
  .kg-more {
    display: block;
    text-decoration: underline;
  }
  .kg-failed {
    font-size: var(--kg-small);
    margin-top: var(--kg-row-gap);
  }
  .kg-fold {
    display: block;
    width: 100%;
    > svg {
      width: 1em;
      margin-inline-end: 0.4em;
      [dir=rtl] &.kg-closed {
        transform: scaleX(-1);
      }
    }
  }
  h3 > .kg-fold {
    font-weight: bold;
    padding: 0;
  }
  .kg-count {
    font-weight: normal;
    opacity: var(--kg-muted);
  }

  // Two columns when both have room. The first section on the right needs its line only when it is below the left
  // column: all is moved up by the height of that line and cut off there, and the left column moved down again.
  .kg-two-columns {
    --kg-line-height: calc(2 * var(--kg-gap) + 1px);
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, max(var(--kg-column-width), 50% - 1em)), 1fr));
    column-gap: 2em;
    margin-top: calc(-1 * var(--kg-line-height));
    clip-path: inset(calc(var(--kg-line-height) - 0.3em) -1em -1em -1em); // room for the outline of a focused link
    > * {
      min-width: 0;
    }
    > :first-child {
      padding-top: var(--kg-line-height);
    }
  }
}
</style>
