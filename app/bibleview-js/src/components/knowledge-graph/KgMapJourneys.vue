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
<!-- The journeys of a map as text: each with its parts and stops. -->
<template>
  <section v-for="(journey, r) in journeys" :key="journey.route.event.key" class="kg-section kg-map-journey">
    <div class="kg-map-heading">
      <h3><a :href="kgLink('entity/' + journey.route.event.key)"><bdi dir="auto">{{ journey.route.event.name }}</bdi></a></h3>
      <span v-if="journey.doubt" class="kg-uncertain">{{ journey.doubt }}</span>
      <button
          v-if="journey.canShowAlone" type="button" class="kg-map-button" :aria-pressed="isPressed(r, null)"
          :aria-label="`${strings.kgMapOnlyJourney}: ${journey.spokenName}`"
          @click.stop="$emit('choose', r, null)"
      >
        {{ strings.kgMapOnlyJourney }}
      </button>
    </div>
    <component :is="journey.listed ? 'ol' : 'div'">
      <component :is="journey.listed ? 'li' : 'div'" v-for="(part, l) in journey.parts" :key="l" :class="{'kg-map-leg': journey.listed}">
        <template v-if="journey.listed">
          <a v-if="part.event" :href="kgLink('entity/' + part.event.key)"><bdi dir="auto">{{ part.event.name }}</bdi></a>
          <template v-if="part.doubt">{{ " " }}<span class="kg-uncertain">{{ part.doubt }}</span></template>
          <div v-if="canChoose">
            <button
                type="button" class="kg-map-button" :aria-pressed="isPressed(r, l)"
                :aria-label="`${strings.kgMapOnlyPart}: ${part.spokenName}`" @click.stop="$emit('choose', r, l)"
            >
              {{ strings.kgMapOnlyPart }}
            </button>
          </div>
        </template>
        <KgFold
            v-if="journey.folds" :model-value="isOpen(`${r}/${l}`, part)" :title="strings.kgRoute"
            :count="String(part.stops.length)" @update:model-value="value => opened.set(`${r}/${l}`, value)"
        />
        <ul v-if="!journey.folds || isOpen(`${r}/${l}`, part)" class="kg-inline kg-map-stops">
          <li v-for="(stop, index) in part.stops" :key="index">
            <template v-if="index > 0">{{ " " }}<span class="kg-map-arrow-text">→</span>{{ " " }}</template>{{ stop.number }}{{ " " }}<a
                :href="kgLink('entity/' + stop.place)"><bdi dir="auto">{{ stop.name }}</bdi></a>
            <template v-if="stop.uncertain">{{ " " }}<span class="kg-uncertain">{{ strings.kgMapDoubtStop }}</span></template>
            <template v-if="!stop.located">{{ " " }}<span class="kg-muted">{{ strings.kgMapNoPosition }}</span></template>
          </li>
        </ul>
      </component>
    </component>
  </section>
</template>

<script setup lang="ts">
import {computed, reactive} from "vue";
import KgFold from "@/components/knowledge-graph/KgFold.vue";
import {useKgMapDoubt} from "@/composables/kg-map-doubt";
import {useKgLabels} from "@/composables/knowledge-graph";
import {KgLeg, KgMapPage, KgRef, KgRoute} from "@/types/knowledge-graph";
import {hasPosition, NameAddition, NumberedStop, numberStops} from "@/utils/kg-map";
import {kgLink} from "@/utils/knowledge-graph";

const props = defineProps<{
    page: KgMapPage
    /** What tells places with the same name apart, by key. */
    additions: ReadonlyMap<string, NameAddition>
    /** Whether there is a map to show a journey or part on. */
    canChoose: boolean
    /** What is shown alone: the indexes of a route and, for one part of it, of its leg. */
    chosen: {route: number, leg: number | null} | null
}>();

defineEmits<{ choose: [route: number, leg: number | null] }>();

const {strings} = useKgLabels();
const {routeDoubt, legDoubt} = useKgMapDoubt(props.page);

/** The legs that the reader has folded or unfolded. */
const opened = reactive(new Map<string, boolean>());
/** A leg with a stop that breaks its line starts unfolded: the reason has to be seen without a press. */
const isOpen = (key: string, {stops}: {stops: {uncertain: boolean, located: boolean}[]}) =>
    opened.get(key) ?? stops.some(stop => stop.uncertain || !stop.located);

const isPressed = (route: number, leg: number | null) => props.chosen?.route === route && props.chosen.leg === leg;

const journeys = computed(() => {
    const {routes, markers, notLocated} = props.page;
    const byKey = new Map(markers.map(marker => [marker.ref.key, marker]));
    const names = new Map([...notLocated, ...markers.map(marker => marker.ref)].map(({key, name}) => [key, name]));
    const nameOf = (place: string) => (names.get(place) ?? place) + (props.additions.get(place)?.text ?? "");
    const isShared = (events: KgRef[], {name}: KgRef) => events.filter(event => event.name === name).length > 1;
    const fromTo = (stops: NumberedStop[]) =>
        [stops[0], stops[stops.length - 1]].map(({stop, number}) => `${number} ${nameOf(stop.place)}`).join(" – ");
    // Buttons are read out without what is around them: what they are for must not be the same for two of them.
    function spokenJourney({event, legs}: KgRoute): string {
        if (!isShared(routes.map(route => route.event), event)) return event.name;
        const stops = numberStops(legs).flat();
        const about = event.summary || (stops.length > 0 && fromTo(stops));
        return about ? `${event.name}: ${about}` : event.name;
    }
    return routes.map(route => {
        const listed = route.legs.length > 1 || !!route.legs[0]?.event;
        const stops = new Set(route.legs.flatMap(leg => leg.stops.map(stop => stop.place)));
        const numbered = numberStops(route.legs);
        const journeyDoubt = routeDoubt(route);
        // A journey in one part without a name has nowhere else to say that the part is doubtful.
        const onlyLeg = !listed && route.legs[0] ? legDoubt(route, route.legs[0]) : null;
        const spokenName = spokenJourney(route);
        const eventOf = (leg: KgLeg) => leg.event ?? route.event;
        const elsewhere = routes.filter(other => other !== route).flatMap(({legs}) => legs.flatMap(leg => leg.event ?? []));
        function spokenLeg(leg: KgLeg, index: number): string {
            const names = [leg.event?.name ?? spokenName];
            if (leg.event && elsewhere.some(({name}) => name === leg.event?.name)) names.push(spokenName);
            if (isShared(route.legs.map(eventOf), eventOf(leg)) && leg.stops.length > 0) names.push(fromTo(numbered[index]));
            return names.join(": ");
        }
        return {
            route,
            spokenName,
            doubt: journeyDoubt ?? onlyLeg,
            canShowAlone: props.canChoose && (routes.length > 1 || markers.some(({ref}) => !stops.has(ref.key))),
            listed,
            folds: route.legs.length > 1,
            parts: route.legs.map((leg, l) => ({
                event: leg.event,
                spokenName: spokenLeg(leg, l),
                doubt: legDoubt(route, leg),
                stops: numbered[l].map(({stop, number}) => {
                    const marker = byKey.get(stop.place);
                    return {
                        number,
                        place: stop.place,
                        name: nameOf(stop.place),
                        uncertain: stop.uncertain,
                        located: !!marker && hasPosition(marker),
                    };
                }),
            })),
        };
    });
});
</script>
