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
  Events in the order of time, under the Bible books that tell of them. A long timeline comes in parts: what is later is
  read when the reader gets near the end, what is earlier (when the page opened at an event) when asked, so that the top
  of the page with its links can be reached.
-->
<template>
  <KgPageFrame class="kg-timeline-page" :icon="faTimeline" :kind="strings.kgTimeline" :title="title" :sources="page.sources">
    <p>
      <a v-if="page.scope" class="kg-open-page" :href="kgLink('entity/' + page.scope.key)">{{ strings.kgOpenPage }}</a>
      <a v-else class="kg-open-page" :href="kgLink('start')">{{ strings.kgOpenStart }}</a>
    </p>
    <div v-if="page.scope" class="kg-views">
      <a :href="allEventsLink"><FontAwesomeIcon :icon="faTimeline"/>{{ strings.kgTimelineShowAll }}</a>
    </div>
    <p v-if="page.total === 0">{{ strings.kgTimelineEmpty }}</p>
    <template v-else>
      <p v-if="page.chronology" class="kg-muted kg-chronology">{{ sprintf(strings.kgYearsAreEstimates, chronologyLabel(page.chronology)) }}</p>
      <div ref="list" class="kg-timeline kg-section">
        <div v-if="earlier.more" class="kg-earlier"><KgTimelineMore :end="earlier" :text="strings.kgTimelineEarlier" @more="showEarlier"/></div>
        <section v-for="(group, index) in groups" :key="index - firstGroup">
          <h3 v-if="group.bookName"><bdi dir="auto">{{ group.bookName }}</bdi></h3>
          <!-- The role: without markers, WebKit does not take it for a list. -->
          <ul role="list">
            <li
              v-for="item in group.items" :id="isAnchor(item) ? 'kg-timeline-anchor' : undefined" :key="timelineItemKey(item)"
              class="kg-event" :class="{'kg-anchor': isAnchor(item), 'kg-open-to-doubt': isTimeDoubtful(item) || isPartDoubtful(item)}"
              :data-opens-here="isAnchor(item) ? '' : undefined"
            >
              <span class="kg-rail" aria-hidden="true"><span class="kg-dot"/></span>
              <div class="kg-event-text">
                <a :href="kgLink('entity/' + item.ref.key)" :aria-current="isAnchor(item) ? 'true' : undefined"><bdi dir="auto">{{ item.ref.name }}</bdi></a>
                <template v-if="item.kind !== 'event'">{{ " " }}<span class="kg-role kg-muted">{{ item.kind === "birth" ? strings.kgSection_time_birth : strings.kgSection_time_death }}</span></template>
                <template v-if="isPartDoubtful(item)">{{ " " }}<span class="kg-uncertain">{{ partUncertain }}</span></template>
                <!-- A doubt about the time belongs to this line: beside the name it would be one about the event. -->
                <div v-if="years(item) || isTimeDoubtful(item) || item.passage" class="kg-when">
                  <KgUncertainYear v-if="years(item) && isTimeDoubtful(item)" :year="years(item)!" :chronology="page.chronology"/>
                  <span v-else-if="years(item)" class="kg-year">{{ years(item) }}</span>
                  <span v-else-if="isTimeDoubtful(item)" class="kg-uncertain">{{ strings.kgTimelineTimeUncertain }}</span>
                  {{ " " }}
                  <a v-if="item.passage" class="kg-passage" :href="kgVerseLink(item.passage)"><bdi dir="auto">{{ item.passage.name }}</bdi></a>
                </div>
              </div>
            </li>
          </ul>
        </section>
        <div v-if="later.more" ref="laterEnd" class="kg-later"><KgTimelineMore :end="later" :text="strings.kgTimelineLater" @more="showLater"/></div>
      </div>
    </template>
  </KgPageFrame>
</template>

<script setup lang="ts">
import {computed, nextTick, onBeforeUnmount, onMounted, ref} from "vue";
import {FontAwesomeIcon} from "@fortawesome/vue-fontawesome";
import {faTimeline} from "@fortawesome/free-solid-svg-icons";
import KgPageFrame from "@/components/knowledge-graph/KgPageFrame.vue";
import KgTimelineMore from "@/components/knowledge-graph/KgTimelineMore.vue";
import KgUncertainYear from "@/components/knowledge-graph/KgUncertainYear.vue";
import {KgTimelineItem, KgTimelinePage} from "@/types/knowledge-graph";
import {useKgTimelineItems} from "@/composables/kg-timeline";
import {kgVerseLink, useKgLabels} from "@/composables/knowledge-graph";
import {groupByBook, timelineItemKey} from "@/utils/kg-timeline";
import {kgLink} from "@/utils/knowledge-graph";

const props = defineProps<{ page: KgTimelinePage, pageKey: string }>();

const {strings, sprintf, estimate, chronologyLabel} = useKgLabels();
const {items, earlier, later, loadEarlier, loadLater} = useKgTimelineItems(props.page, props.pageKey);

const title = computed(() => props.page.scope ? sprintf(strings.kgTimelineOf, props.page.scope.name) : strings.kgGraphName);

const groups = computed(() => groupByBook(items.value));
/**
 * Groups are told apart by their distance from this one, so that those on the page stay when others come before them.
 * It is the one of an item with a book: items without one can join a group that comes before them.
 */
const firstItem = props.page.items.find(({book}) => book !== null) ?? props.page.items[0];
const firstGroup = computed(() => groups.value.findIndex(group => group.items.includes(firstItem)));

const anchorItem = props.page.items.find(({ref}) => ref.key === props.page.anchor);
const isAnchor = (item: KgTimelineItem) => item === anchorItem;

const isTimeDoubtful = ({timeCertainty}: KgTimelineItem) => timeCertainty === "uncertain";
const isPartDoubtful = ({partCertainty}: KgTimelineItem) => partCertainty === "uncertain";
const partUncertain = props.page.scope?.type === "place" ? strings.kgTimelinePlaceUncertain : strings.kgTimelinePartUncertain;

/** The chronology is said once for all, so not here. */
const years = ({yearFrom, yearTo}: KgTimelineItem) =>
    yearFrom === null || yearTo === null ? null : estimate(yearFrom, yearTo, null);

/** At the same event, or else the first one: births and deaths are not among all events. */
const allEventsLink = computed(() => {
    const events = props.page.items.filter(({kind}) => kind === "event");
    const event = events.find(item => item === anchorItem) ?? events[0];
    return kgLink(event ? `timeline/all@${event.ref.key}` : "timeline/all");
});

const list = ref<HTMLElement | null>(null);
const laterEnd = ref<HTMLElement | null>(null);

/** Moves the focus from the button of [end] to the event with the index [index]: that is where the reader goes on. */
function focusEvent(index: number) {
    list.value?.querySelectorAll<HTMLElement>(".kg-event")[index]?.querySelector("a")?.focus({preventScroll: true});
}

const hasFocus = (end: string) => list.value?.querySelector(end)?.contains(document.activeElement) ?? false;

const listBottom = () => list.value?.getBoundingClientRect().bottom ?? 0;

/** What the reader sees stays where it is, and the earlier events are above it. */
async function showEarlier() {
    let focused = false, bottom = 0;
    const added = await loadEarlier(() => {
        focused = hasFocus(".kg-earlier");
        bottom = listBottom();
    });
    await nextTick();
    if (added === 0 || !list.value) return;
    const moved = listBottom() - bottom;
    if (moved !== 0) window.scrollBy(0, moved);
    if (focused) focusEvent(added - 1);
}

async function showLater() {
    if (later.loading) return;
    let focused = false, count = 0;
    const added = await loadLater(() => {
        focused = hasFocus(".kg-later");
        count = items.value.length;
    });
    await nextTick();
    if (added > 0 && focused) focusEvent(count);
    watchEnd();
}

// Near is one screen below. Above is near however far: the page has empty space at its end, and the End key goes there.
// Where there is no observer, the button is there.
const observer = typeof IntersectionObserver === "undefined" ? null : new IntersectionObserver(entries => {
    if (entries.some(entry => entry.isIntersecting) && !later.failed) showLater();
}, {rootMargin: "1000000px 0px 100% 0px"});

/** The observer tells of a change, and at the beginning. The end can still be near after a part has come: begin again. */
function watchEnd() {
    observer?.disconnect();
    if (laterEnd.value) observer?.observe(laterEnd.value);
}

onMounted(watchEnd);
onBeforeUnmount(() => observer?.disconnect());
</script>

<style lang="scss">
.kg-page .kg-timeline {
  section + section {
    margin-top: 0.6em;
  }
  .kg-event {
    display: flex;
  }
  // A line through all events, with a dot for each. Hollow when its time or its place in this list is open to doubt.
  .kg-rail {
    --kg-rail-line: 1px solid var(--kg-line);
    flex: none;
    display: flex;
    flex-direction: column;
    align-items: center;
    width: 0.7em;
    margin-inline-end: 0.7em;
    &::before, &::after {
      content: "";
      border-inline-start: var(--kg-rail-line);
    }
    &::before {
      height: 0.6em;
    }
    &::after {
      flex: 1;
    }
  }
  .kg-dot {
    box-sizing: border-box;
    flex: none;
    width: 0.6em;
    height: 0.6em;
    border: 2px solid currentColor;
    border-radius: 50%;
    background: currentColor;
  }
  .kg-open-to-doubt .kg-dot {
    background: none;
  }
  .kg-event-text {
    flex: 1;
    min-width: 0;
    padding: 0.2em 0 0.5em;
  }
  // The event at which the page was opened: a frame and bold text.
  .kg-anchor {
    > .kg-event-text {
      margin-bottom: 0.4em;
      padding: 0.2em 0.5em 0.4em;
      border: 2px solid currentColor;
      border-radius: 0.3em;
      > a {
        font-weight: bold;
      }
    }
  }
  // Its frame stays whole at the end of a line, and clear of the one on the next line.
  .kg-uncertain {
    display: inline-block;
  }
  // The text about an uncertain year has a line of its own, below the year and the passage.
  .kg-when {
    display: flex;
    flex-wrap: wrap;
    align-items: baseline;
    font-size: var(--kg-small);
    > * {
      min-width: 0;
    }
    > :not(.kg-passage):not(.kg-doubt-text) {
      margin-inline-end: 0.6em;
    }
    > .kg-uncertain {
      font-size: inherit; // the line is small already
    }
  }
  // Above the touch area of the marks of uncertain years.
  .kg-event-text a {
    position: relative;
    z-index: 1;
  }
  .kg-earlier {
    margin-bottom: 0.5em;
  }
}
// What is below the events. If the browser kept one of these in its place when events come above it, the end of the list
// would stay near and all of the timeline be read at once. The empty end of the page is in BibleView.vue.
.kg-timeline-page {
  .kg-later, .kg-sources {
    overflow-anchor: none;
  }
}
.kg-page .kg-chronology {
  font-size: var(--kg-small);
}
</style>
