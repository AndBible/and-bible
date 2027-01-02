/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */

package net.bible.sharedlogic.knowledgegraph

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Maps. Those of the shared fixture are in `map*.json`, which `KgPageJsonTest` checks. */
class KgMapQueryTest {
    private val files = KgTestFiles()

    @AfterTest fun tearDown() = files.delete()

    private val all = mapOf<String, String?>("features" to "locations,routes,times")
    private fun graph(features: Map<String, String?> = all, build: KgTestGraph.() -> Unit) =
        KgTestGraph().apply(build).open(files, name = "graph${count++}.sqlite3", meta = features)
    private var count = 0

    private fun KnowledgeGraph.map(key: String) = page(KgKey.Map(KgScope.Entity(key)), "en") as KgPage.Map
    private fun KnowledgeGraph.map(first: Int, last: Int = first) = page(KgKey.Map(KgScope.Verses(first, last)), "en") as KgPage.Map
    private val KgPage.Map.places get() = markers.map { it.ref.name }
    private val KgRoute.ways get() = legs.map { leg -> leg.event?.name to leg.stops.map { it.place.substringAfter(':') } }

    /** A place with one good position. */
    private fun KgTestGraph.places(vararg names: String) = names.forEach { entity("place:$it"); location("place:$it", 900, null) }
    private fun KgTestGraph.journey(name: String, vararg stops: String) {
        entity("event:$name")
        stops.forEachIndexed { i, place -> relation("event:$name", "location", "place:$place", seq = i + 1) }
    }

    @Test fun aPlaceHasItsBestPositionAndTheOthersBesideIt() {
        val map = graph {
            entity("place:ur")
            location("place:ur", 200, "Third", lat = 3)
            location("place:ur", 800, "First", lat = 1, lon = 46.1)
            location("place:ur", 300, null, lat = 2)
            location("place:ur", 999, "Nowhere", lat = 91)
        }.map("place:ur")
        val marker = map.markers.single()
        assertEquals(listOf<Any?>(1.0, 46.1, 800, "First", false, "stated"), marker.run { listOf(lat, lon, score, label, hollow, certainty) })
        assertEquals(listOf(KgCandidate(2.0, 2.5, 300, null), KgCandidate(3.0, 2.5, 200, "Third")), marker.candidates)
        assertEquals("ur" to "place:ur", map.title to map.scope?.key)
        assertNull(map.verses)
    }

    @Test fun doubtInThePositionOrInTheRelationMakesAMarkerHollow() {
        val map = graph {
            entity("person:p")
            for ((name, score, certainty) in listOf(Triple("sure", 500, "inferred"), Triple("low", 499, "stated"), Triple("unsure", 900, "uncertain"))) {
                entity("place:$name"); location("place:$name", score, null, certainty = certainty)
            }
            places("guess", "both")
            relation("person:p", "born-in", "place:sure")
            relation("person:p", "lived-in", "place:low")
            relation("person:p", "lived-in", "place:unsure")
            relation("person:p", "died-in", "place:guess", certainty = "uncertain")
            relation("person:p", "died-in", "place:both", certainty = "uncertain")
            relation("person:p", "lived-in", "place:both")
            entity("place:twice"); location("place:twice", 100, null, certainty = "uncertain")
            relation("person:p", "died-in", "place:twice", certainty = "uncertain")
        }.map("person:p")
        assertEquals(
            listOf(Triple("both", false, "stated"), Triple("guess", true, "uncertain"), Triple("low", true, "stated"),
                Triple("sure", false, "inferred"), Triple("twice", true, "uncertain"), Triple("unsure", true, "uncertain")),
            map.markers.map { Triple(it.ref.name, it.hollow, it.certainty) },
        )
        // Each doubt for itself: the certainty alone does not say which one it is.
        assertEquals(listOf("low", "twice", "unsure"), map.markers.filter { it.positionUncertain }.map { it.ref.name })
        assertEquals(listOf("guess", "twice"), map.markers.filter { it.placeUncertain }.map { it.ref.name })
    }

    @Test fun aJourneyIsOneWayWithItsStopsInOrder() {
        val map = graph {
            places("a", "b"); entity("place:lost")
            entity("event:trip")
            relation("event:trip", "location", "place:b", "destination", 4, "uncertain")
            relation("event:trip", "location", "place:a", "origin", 1)
            relation("event:trip", "location", "place:lost", "waypoint", 2)
            relation("event:trip", "location", "place:a", "waypoint", 3)
            relation("event:trip", "location", "place:b", "destination", 5, certainty = "alternative")
        }.map("event:trip")
        val leg = map.routes.single().legs.single()
        assertNull(leg.event)
        assertEquals(
            listOf(KgStop("place:a", "origin", false), KgStop("place:lost", "waypoint", false), KgStop("place:a", "waypoint", false),
                KgStop("place:b", "destination", true)),
            leg.stops,
        )
        assertEquals(listOf("a", "b"), map.places)
        assertEquals(listOf("place:lost"), map.notLocated.map { it.key })
    }

    @Test fun aJourneyWithPartsHasThemAsLegsInTheirOrder() {
        val graph = graph {
            places("a", "b", "c", "d")
            entity("event:journey")
            journey("z-first", "a", "b"); journey("y-second", "b", "c"); journey("inner", "c", "d")
            entity("event:rest"); entity("event:middle"); relation("event:rest", "location", "place:d")
            relation("event:y-second", "part-of", "event:journey", seq = 2)
            relation("event:z-first", "part-of", "event:journey", seq = 1)
            // A part of a part, and a part without a way.
            relation("event:middle", "part-of", "event:journey", seq = 3)
            relation("event:inner", "part-of", "event:middle")
            relation("event:rest", "part-of", "event:journey", seq = 4)
        }
        val route = graph.map("event:journey").routes.single()
        assertEquals("journey", route.event.name)
        assertEquals(listOf<Pair<String?, List<String>>>("z-first" to listOf("a", "b"), "y-second" to listOf("b", "c"), "inner" to listOf("c", "d")), route.ways)
        assertEquals(listOf<Pair<String?, List<String>>>(null to listOf("c", "d")), graph.map("event:inner").routes.single().ways)
    }

    @Test fun someoneOnAJourneyAndOnALegOfItHasOneRoute() {
        val map = graph {
            entity("person:p"); places("a", "b", "c", "home")
            entity("event:journey"); journey("leg1", "a", "b"); journey("leg2", "b", "c"); journey("earlier", "home", "a")
            relation("event:leg1", "part-of", "event:journey", seq = 1); relation("event:leg2", "part-of", "event:journey", seq = 2)
            for (event in listOf("leg1", "journey", "earlier")) relation("event:$event", "participant", "person:p")
            time("event:journey", 20); time("event:earlier", 10)
            relation("person:p", "lived-in", "place:home")
        }.map("person:p")
        assertEquals(listOf("earlier", "journey"), map.routes.map { it.event.name })
        assertEquals(2, map.routes.last().legs.size)
        assertEquals(listOf("a", "b", "c", "home"), map.places)
    }

    @Test fun aPlaceIsAsSureAsTheSurestWayByWhichItIsHere() {
        val graph = graph {
            entity("person:p"); places("a", "b", "c", "d", "home"); entity("event:journey")
            journey("leg1", "a", "b"); journey("leg2", "c", "d")
            relation("event:leg1", "part-of", "event:journey", seq = 1, certainty = "uncertain", source = 3)
            relation("event:leg2", "part-of", "event:journey", seq = 2)
            relation("event:journey", "participant", "person:p", certainty = "uncertain")
            relation("event:leg2", "participant", "person:p")
        }
        fun KgPage.Map.hollow() = markers.filter { it.hollow }.map { it.ref.name }
        val journey = graph.map("event:journey")
        assertEquals(listOf("a", "b"), journey.hollow())
        assertEquals(listOf("s1", "s3"), journey.sources.map { it.key })
        assertEquals(listOf("a", "b"), graph.map("person:p").hollow())
    }

    private val KgPage.Map.doubts get() = routes.map { route -> Triple(route.event.name, route.certainty, route.legs.map { it.certainty }) }

    @Test fun aJourneyThatSomeoneWasPerhapsOnIsUncertainAlsoBetweenPlacesThatAreCertain() {
        val map = graph {
            entity("person:p"); places("a", "b"); journey("trip", "a", "b")
            relation("event:trip", "participant", "person:p", certainty = "uncertain")
            relation("person:p", "lived-in", "place:a"); relation("person:p", "lived-in", "place:b")
        }.map("person:p")
        assertEquals(listOf(Triple<String?, String, List<String>>("trip", "uncertain", listOf("uncertain"))), map.doubts)
        assertEquals(listOf("stated", "stated"), map.markers.map { it.certainty })
        assertEquals(listOf(false, false), map.routes.single().legs.single().stops.map { it.uncertain })
    }

    @Test fun aLegIsAsUncertainAsTheWeakestStepFromItToTheJourney() {
        val map = graph {
            places("a", "b", "c", "d"); entity("event:journey"); entity("event:middle")
            journey("leg1", "a", "b"); journey("leg2", "b", "c"); journey("leg3", "c", "d")
            relation("event:leg1", "part-of", "event:journey", seq = 1)
            relation("event:middle", "part-of", "event:journey", seq = 2, certainty = "uncertain")
            relation("event:leg2", "part-of", "event:middle")
            relation("event:leg3", "part-of", "event:journey", seq = 3, certainty = "inferred")
        }.map("event:journey")
        assertEquals(listOf(Triple<String?, String, List<String>>("journey", "stated", listOf("stated", "uncertain", "inferred"))), map.doubts)
    }

    @Test fun aLegWithAReasonOfItsOwnIsAsSureAsThat() {
        val map = graph {
            entity("person:p"); places("a", "b", "c"); entity("event:journey"); journey("leg1", "a", "b"); journey("leg2", "b", "c")
            relation("event:leg1", "part-of", "event:journey", seq = 1); relation("event:leg2", "part-of", "event:journey", seq = 2)
            relation("event:journey", "participant", "person:p", certainty = "uncertain")
            relation("event:leg2", "participant", "person:p", certainty = "inferred")
        }.map("person:p")
        assertEquals(listOf(Triple<String?, String, List<String>>("journey", "uncertain", listOf("uncertain", "inferred"))), map.doubts)
    }

    @Test fun aLegThatIsAPartInTwoWaysIsAsSureAsTheSurestOfThem() {
        val map = graph {
            places("a", "b"); entity("event:journey"); entity("event:middle"); journey("leg", "a", "b")
            relation("event:middle", "part-of", "event:journey", seq = 1, certainty = "uncertain")
            relation("event:leg", "part-of", "event:middle"); relation("event:leg", "part-of", "event:journey", seq = 2)
        }.map("event:journey")
        assertEquals(listOf(Triple<String?, String, List<String>>("journey", "stated", listOf("stated"))), map.doubts)
    }

    /** That someone was on a leg says nothing of whether it is a part of the journey. */
    @Test fun aLegThatIsPerhapsNoPartOfTheJourneyIsUncertainWhateverReasonOfItsOwnItHas() {
        val graph = graph {
            entity("person:p"); places("a", "b"); entity("event:journey"); journey("leg", "a", "b")
            relation("event:leg", "part-of", "event:journey", certainty = "uncertain")
            for (event in listOf("journey", "leg")) {
                relation("event:$event", "participant", "person:p"); passage("event:$event", 44013010, 44013012)
            }
        }
        for (map in listOf(graph.map("person:p"), graph.map(44013001, 44013052))) {
            assertEquals(listOf(Triple<String?, String, List<String>>("journey", "stated", listOf("uncertain"))), map.doubts, map.title)
            assertEquals(listOf("stated", "stated"), map.markers.map { it.certainty }, map.title)
        }
    }

    @Test fun aDoubtfulStepOfTheJourneyCountsAlsoAboveALegWithAReasonOfItsOwn() {
        val map = graph {
            entity("person:p"); places("a", "b"); entity("event:journey"); entity("event:middle"); journey("leg", "a", "b")
            relation("event:middle", "part-of", "event:journey", certainty = "uncertain"); relation("event:leg", "part-of", "event:middle")
            for (event in listOf("journey", "leg")) relation("event:$event", "participant", "person:p")
        }.map("person:p")
        assertEquals(listOf(Triple<String?, String, List<String>>("journey", "stated", listOf("uncertain"))), map.doubts)
    }

    @Test fun theLegsOfAPartWithAReasonOfItsOwnAreAsSureAsThat() {
        val map = graph {
            entity("person:p"); places("a", "b"); entity("event:journey"); entity("event:middle"); journey("leg", "a", "b")
            relation("event:middle", "part-of", "event:journey"); relation("event:leg", "part-of", "event:middle", certainty = "inferred")
            relation("event:journey", "participant", "person:p", certainty = "uncertain"); relation("event:middle", "participant", "person:p")
        }.map("person:p")
        assertEquals(listOf(Triple<String?, String, List<String>>("journey", "uncertain", listOf("inferred"))), map.doubts)
    }

    @Test fun aLegBelowAPartIsAsSureAsTheSurestWayToThatPartAlsoWhenItIsLonger() {
        val map = graph {
            places("a", "b"); journey("leg", "a", "b")
            for (event in listOf("journey", "first", "second", "part")) entity("event:$event")
            relation("event:part", "part-of", "event:journey", certainty = "uncertain")
            relation("event:first", "part-of", "event:journey"); relation("event:second", "part-of", "event:first")
            relation("event:part", "part-of", "event:second"); relation("event:leg", "part-of", "event:part")
        }.map("event:journey")
        assertEquals(listOf(Triple<String?, String, List<String>>("journey", "stated", listOf("stated"))), map.doubts)
        assertEquals(listOf("stated", "stated"), map.markers.map { it.certainty })
    }

    @Test fun aJourneyThatDoesNotFitLeavesRoomForTheNext() {
        val map = graph {
            entity("person:p"); places("a", "b"); journey("first", "a", "b"); journey("last", "b", "a")
            journey("long", *Array(999) { if (it % 2 == 0) "a" else "b" })
            for ((i, name) in listOf("first", "long", "last").withIndex()) {
                time("event:$name", i); relation("event:$name", "participant", "person:p")
            }
        }.map("person:p")
        assertEquals(listOf<String?>("first", "last"), map.routes.map { it.event.name })
    }

    @Test fun aJourneyThatIsCutLeavesRoomForTheNext() {
        val map = graph {
            entity("person:p"); places("a", "b"); entity("event:long"); journey("short", "a", "b")
            journey("leg1", "a", "b"); journey("leg2", *Array(999) { if (it % 2 == 0) "a" else "b" })
            relation("event:leg1", "part-of", "event:long", seq = 1); relation("event:leg2", "part-of", "event:long", seq = 2)
            for ((i, name) in listOf("long", "short").withIndex()) { time("event:$name", i); relation("event:$name", "participant", "person:p") }
        }.map("person:p")
        assertEquals(listOf("long" to listOf("leg1"), "short" to listOf(null)), map.routes.map { route -> route.event.name to route.legs.map { it.event?.name } })
    }

    @Test fun aJourneyThatVersesPerhapsTellOfIsUncertain() {
        val map = graph {
            places("a", "b"); journey("trip", "a", "b"); passage("event:trip", 44013010, 44013012, certainty = "uncertain")
            mention(44013010, "place:a"); mention(44013011, "place:b")
        }.map(44013001, 44013052)
        assertEquals(listOf(Triple<String?, String, List<String>>("trip", "uncertain", listOf("uncertain"))), map.doubts)
        assertEquals(listOf(false, false), map.markers.map { it.hollow })
    }

    @Test fun journeysThatShareAllTheirPartsAllHaveThem() {
        val map = graph {
            entity("person:p"); places("a", "b", "c"); journey("leg1", "a", "b"); journey("leg2", "b", "c")
            for ((i, name) in listOf("one", "two").withIndex()) {
                entity("event:$name"); time("event:$name", i); relation("event:$name", "participant", "person:p")
                relation("event:leg1", "part-of", "event:$name", seq = 1); relation("event:leg2", "part-of", "event:$name", seq = 2)
            }
        }.map("person:p")
        val ways = listOf<Pair<String?, List<String>>>("leg1" to listOf("a", "b"), "leg2" to listOf("b", "c"))
        assertEquals(listOf("one" to ways, "two" to ways), map.routes.map { it.event.name to it.ways })
    }

    @Test fun aPartThatIsCertainInOneJourneyHasCertainPlacesAndEachJourneyItsOwnDoubt() {
        val map = graph {
            entity("person:p"); places("a", "b"); journey("leg", "a", "b")
            for ((i, name) in listOf("one", "two").withIndex()) {
                entity("event:$name"); time("event:$name", i); relation("event:$name", "participant", "person:p")
            }
            relation("event:leg", "part-of", "event:one", certainty = "uncertain"); relation("event:leg", "part-of", "event:two")
        }.map("person:p")
        assertEquals(listOf("stated", "stated"), map.markers.map { it.certainty })
        assertEquals(
            listOf(Triple<String?, String, List<String>>("one", "stated", listOf("uncertain")), Triple<String?, String, List<String>>("two", "stated", listOf("stated"))),
            map.doubts,
        )
    }

    @Test fun anEventThatStaysInOnePlaceHasNoRoute() {
        val map = graph { places("a"); journey("stay", "a", "a") }.map("event:stay")
        assertEquals(listOf("a") to emptyList<KgRoute>(), map.run { places to routes })
    }

    @Test fun aCircleOfPartsEnds() {
        val map = graph {
            places("a", "b"); journey("x", "a", "b"); entity("event:y")
            relation("event:x", "part-of", "event:y"); relation("event:y", "part-of", "event:x")
        }.map("event:y")
        assertEquals(listOf<Pair<String?, List<String>>>("x" to listOf("a", "b")), map.routes.single().ways)
    }

    @Test fun versesHaveThePlacesTheyMentionAndThoseOfTheEventsToldThere() {
        val graph = graph {
            places("named", "referred", "a", "b", "elsewhere", "later"); entity("person:p")
            mention(44013004, "place:named", certainty = "uncertain"); mention(44013004, "place:named", kind = "pronoun")
            mention(44013005, "place:referred", kind = "pronoun"); mention(44013005, "person:p")
            mention(44014001, "place:elsewhere")
            journey("trip", "a", "b"); passage("event:trip", 44013010, 44014028)
            entity("event:recalled"); relation("event:recalled", "location", "place:later"); passage("event:recalled", 44013005, 44013005, "reference")
        }
        val map = graph.map(44013001, 44013052)
        assertEquals(listOf("a", "b", "named", "referred"), map.places)
        assertEquals(listOf("named"), map.markers.filter { it.hollow }.map { it.ref.name })
        assertEquals("trip", map.routes.single().event.name)
        assertEquals("Acts.13.1-Acts.13.52", map.title)
        assertNull(map.scope)

        fun views(first: Int, last: Int = first) = (graph.page(KgKey.Verses(first, last), "en") as KgPage.Verses).views
        val chapter = KgViewLink("map", "map/verse/44013001-44013052", "chapter")
        assertEquals(listOf(KgViewLink("map", "map/verse/44013004-44013005"), chapter), views(44013004, 44013005))
        assertEquals(listOf(chapter), views(44013001))
        assertEquals(listOf(chapter.copy(label = null)), views(44013001, 44013052))
        assertEquals(listOf(KgViewLink("map", "map/verse/44013005-44014001")), views(44013005, 44014001))
        assertTrue(views(1001001).isEmpty())
    }

    @Test fun withoutPositionsOrRoutesThereIsNoneOfThem() {
        val build: KgTestGraph.() -> Unit = {
            places("a", "b"); journey("trip", "a", "b"); mention(1001001, "place:a"); entity("place:lost")
        }
        val none = graph(mapOf("features" to "routes"), build)
        assertEquals(KgPage.Map(none.map("place:a").scope, null, "a", emptyList(), emptyList(), emptyList(), none.map("place:a").sources), none.map("place:a"))
        assertTrue(none.entityPage("place:a").views.isEmpty())
        assertTrue((none.page(KgKey.Verses(1001001, 1001001), "en") as KgPage.Verses).views.isEmpty())

        val noRoutes = graph(mapOf("features" to "locations"), build)
        assertEquals(listOf("a", "b") to emptyList<KgRoute>(), noRoutes.map("event:trip").run { places to routes })

        val complete = graph(build = build)
        assertEquals(listOf(KgViewLink("map", "map/entity/event:trip")), complete.entityPage("event:trip").views)
        assertTrue(complete.entityPage("place:lost").views.isEmpty())
        assertEquals(listOf("place:lost"), complete.map("place:lost").notLocated.map { it.key })
        for (key in listOf(KgKey.Map(KgScope.All), KgKey.Map(KgScope.Entity("place:x")), KgKey.Map(KgScope.Verses(1, 2)), KgKey.Map(KgScope.Verses(1001002, 1001001)))) {
            assertIs<KgPage.NotFound>(complete.page(key, "en"), "$key")
        }
    }
}
