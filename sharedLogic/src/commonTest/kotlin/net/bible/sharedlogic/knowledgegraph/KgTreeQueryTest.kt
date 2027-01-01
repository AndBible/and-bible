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

/** Family trees. That of the shared fixture is in `tree.json`, which `KgPageJsonTest` checks. */
class KgTreeQueryTest {
    private val files = KgTestFiles()

    @AfterTest fun tearDown() = files.delete()

    private fun graph(build: KgTestGraph.() -> Unit) = KgTestGraph().apply(build).open(files)
    private fun KnowledgeGraph.tree(name: String, up: Int = 2, down: Int = 1, siblings: Boolean = false) =
        tree("person:$name", up, down, siblings, "en") as KgPage.Tree

    private val KgPage.Tree.names get() = people.map { it.ref.name }

    /** "child>father", "a=b" for partners, "a~b" for siblings, "a>>b" for a far ancestor. */
    private val KgPage.Tree.drawn get() = links.map { link ->
        val sign = mapOf("parent" to ">", "partner" to "=", "sibling" to "~", "ancestor" to ">>").getValue(link.kind)
        link.from.substringAfter(':') + sign + link.to.substringAfter(':')
    }

    private fun KgTestGraph.people(vararg names: String) = names.forEach { entity("person:$it") }
    private fun KgTestGraph.father(child: String, father: String, seq: Int? = null, certainty: String = "stated", role: String? = null) =
        relation("person:$child", "father", "person:$father", role, seq, certainty)
    private fun KgTestGraph.mother(child: String, mother: String, seq: Int? = null) =
        relation("person:$child", "mother", "person:$mother", seq = seq)

    @Test fun generationsAreAsAskedForAndTellWhenThereAreMore() {
        val graph = graph {
            people("a", "b", "c", "d", "e", "f")
            listOf("b" to "a", "c" to "b", "d" to "c", "e" to "d", "f" to "e").forEach { (child, father) -> father(child, father) }
        }
        val first = graph.page(KgKey.Tree("person:d"), "en") as KgPage.Tree
        assertEquals(listOf("d", "c", "b", "e"), first.names)
        assertEquals(listOf("d>c", "c>b", "e>d"), first.drawn)
        assertEquals(listOf<Any>(2, 1, true, true), listOf(first.up, first.down, first.moreUp, first.moreDown))

        val all = graph.tree("d", up = 3, down = 2)
        assertEquals(listOf("d", "c", "b", "a", "e", "f"), all.names)
        assertFalse(all.moreUp || all.moreDown)

        val alone = graph.tree("d", up = 0, down = -1)
        assertEquals(listOf("d"), alone.names)
        assertEquals(listOf<Any>(0, 0, true, true), listOf(alone.up, alone.down, alone.moreUp, alone.moreDown))
    }

    @Test fun childrenAreInTheOrderOfBirthAndTheirOtherParentsAreThere() {
        val tree = graph {
            people("man", "wife", "other", "x", "y", "z")
            relation("person:wife", "partner", "person:man")
            relation("person:man", "partner", "person:wife", "betrothed", certainty = "uncertain")
            father("x", "man", 3); father("y", "man", 1); father("z", "man")
            mother("y", "wife"); mother("x", "other")
        }.tree("man")
        assertEquals(listOf("man", "wife", "y", "x", "z", "other"), tree.names)
        // No relation between the man and the other mother is given, and none is made up.
        assertEquals(listOf("y>man", "y>wife", "x>man", "x>other", "z>man", "man=wife"), tree.drawn)
        assertEquals(listOf(1L, null, 3L, null, null, null), tree.links.map { it.seq })
        assertEquals(null to "stated", tree.links.last().run { role to certainty })
    }

    @Test fun aCircleOfFathersEnds() {
        val graph = graph {
            people("a", "b")
            father("a", "b"); father("b", "a")
        }
        val tree = graph.tree("a", up = 50, down = 50)
        assertEquals(listOf("a", "b"), tree.names)
        assertEquals(listOf("a>b", "b>a"), tree.drawn)
        assertFalse(tree.moreUp || tree.moreDown)
    }

    /** Lot and his daughters, and Abraham and Sarah. */
    @Test fun relativesWhoArePartnersAreThereOnce() {
        val graph = graph {
            people("lot", "daughter", "moab", "terah", "abraham", "sarah")
            father("daughter", "lot"); father("moab", "lot"); mother("moab", "daughter")
            father("abraham", "terah"); father("sarah", "terah")
            relation("person:abraham", "partner", "person:sarah")
        }
        val lot = graph.tree("lot")
        assertEquals(listOf("lot", "daughter", "moab"), lot.names)
        assertEquals(listOf("daughter>lot", "moab>lot", "moab>daughter"), lot.drawn)

        val abraham = graph.tree("abraham", siblings = true)
        assertEquals(listOf("abraham", "terah", "sarah"), abraham.names)
        assertEquals(listOf("abraham>terah", "sarah>terah", "abraham=sarah", "abraham~sarah"), abraham.drawn)
    }

    @Test fun siblingsComeOnRequest() {
        val graph = graph {
            people("me", "brother", "half", "father", "mother")
            father("me", "father"); father("brother", "father")
            relation("person:half", "half-sibling", "person:me", certainty = "uncertain")
        }
        val without = graph.tree("me")
        assertTrue(without.hasSiblings)
        assertEquals(listOf("me", "father"), without.names)
        val with = graph.tree("me", siblings = true)
        assertEquals(setOf("me", "father", "brother", "half"), with.names.toSet())
        assertEquals(
            setOf(Triple("person:brother", null, "stated"), Triple("person:half", "half-sibling", "uncertain")),
            with.links.filter { it.kind == "sibling" }.mapTo(HashSet()) { Triple(it.to, it.role, it.certainty) },
        )
        assertFalse(graph.tree("mother").hasSiblings)
    }

    @Test fun anAncestorWithUnknownGenerationsBetweenIsDrawnUntilTheyAreKnown() {
        val graph = graph {
            people("son", "father", "grandfather", "david", "noah", "descendant", "cousin")
            father("son", "father"); father("father", "grandfather"); father("grandfather", "david")
            relation("person:son", "ancestor", "person:david"); relation("person:father", "ancestor", "person:noah")
            relation("person:descendant", "ancestor", "person:son")
            relation("person:cousin", "relative", "person:son")
        }
        assertEquals(listOf("son>father", "son>>david"), graph.tree("son", up = 1).drawn.filter { "noah" !in it })
        // David, who is there for the one relation, is found to be the father of the last one.
        val known = listOf("son>father", "father>grandfather", "grandfather>david", "father>>noah")
        assertEquals(known, graph.tree("son").drawn)
        assertEquals(known, graph.tree("son", up = 3).drawn)
        // Not drawn, but listed.
        assertEquals(listOf("cousin" to null, "descendant" to "descendant"), graph.tree("son").kin.map { it.ref?.name to it.role })
        assertEquals(listOf("father", "noah", "son"), graph.tree("father", up = 0).names)
    }

    /** David is an ancestor by the father and by the mother, but only the father's generations are known. */
    @Test fun anAncestorByTwoWaysKeepsTheUnknownOne() {
        val graph = graph {
            people("son", "father", "mother", "david")
            father("son", "father"); mother("son", "mother"); father("father", "david")
            relation("person:mother", "ancestor", "person:david")
        }
        for (up in 1..3) {
            assertEquals(listOf("son>father", "son>mother", "father>david", "mother>>david"), graph.tree("son", up = up).drawn, "$up")
        }
    }

    @Test fun whoeverIsInTheTreeIsNotListedBelowIt() {
        val graph = graph {
            people("me", "wife", "child", "grandchild")
            relation("person:me", "partner", "person:wife"); relation("person:me", "relative", "person:wife")
            father("child", "me"); father("grandchild", "child"); relation("person:grandchild", "ancestor", "person:me")
        }
        assertEquals(listOf("grandchild"), graph.tree("me").kin.map { it.ref?.name })
        assertTrue(graph.tree("me", down = 2).kin.isEmpty())
    }

    @Test fun noMoreIsOfferedThanCanBeAskedFor() {
        val tree = graph {
            entity("person:p0")
            for (i in 1..210) { entity("person:p$i"); father("p${i - 1}", "p$i") }
        }.tree("p105", up = 1000, down = 1000)
        assertEquals(listOf<Any>(100, 100, 201, false, false), tree.run { listOf(up, down, people.size, moreUp, moreDown) })
    }

    @Test fun otherReadingsAreNotesOnly() {
        val tree = graph {
            people("man", "wife", "child", "reader", "stranger", "x")
            relation("person:child", "father", "person:man", note = "A remark.")
            relation("person:child", "mother", "person:wife")
            relation("person:child", "mother", "person:reader", certainty = "alternative", note = "Some say the reader.", source = 3)
            relation("person:man", "partner", "person:stranger", certainty = "alternative", note = "Some marry them.")
            relation("person:x", "mother", "person:wife", certainty = "alternative", note = "About someone else.")
        }.tree("man")
        assertEquals(listOf("man", "child", "wife"), tree.names)
        assertEquals(listOf("child>man", "child>wife"), tree.drawn)
        assertEquals(listOf("A remark.", "Some say the reader.", "Some marry them."), tree.notes)
        assertEquals(listOf("s1", "s3"), tree.sources.map { it.key })
    }

    @Test fun someoneWithoutFamilyIsAloneAndHasNoLink() {
        val graph = graph {
            people("alone", "kin", "parent", "child")
            relation("person:alone", "relative", "person:kin")
            father("child", "parent", certainty = "alternative")
        }
        val tree = graph.tree("alone")
        assertEquals(listOf("alone"), tree.names)
        assertTrue(tree.links.isEmpty() && !tree.moreUp && !tree.moreDown)
        for (name in listOf("alone", "parent", "child")) assertTrue(graph.entityPage("person:$name").views.isEmpty(), name)
        assertEquals(KgPage.NotFound("tree/person:nobody"), graph.page(KgKey.Tree("person:nobody"), "en"))
        assertEquals(KgPage.NotFound("tree/person:nobody"), graph.tree("person:nobody", 1, 1, true, "en"))
    }

    @Test fun everyoneWithADrawnRelationHasALink() {
        val graph = graph {
            people("father", "son", "brother", "wife", "far", "farther")
            father("son", "father"); relation("person:brother", "sibling", "person:son")
            relation("person:wife", "partner", "person:son"); relation("person:far", "ancestor", "person:farther")
        }
        for (name in listOf("father", "son", "brother", "wife", "far")) {
            assertEquals(listOf(KgViewLink("tree", "tree/person:$name")), graph.entityPage("person:$name").views, name)
        }
        // Its one relation would only be in the list below the tree.
        assertTrue(graph.entityPage("person:farther").views.isEmpty())
    }

    @Test fun aVeryLargeFamilyIsCut() {
        val tree = graph {
            people("man")
            for (i in 1..600) { people("c$i"); father("c$i", "man", i) }
        }.tree("man")
        assertEquals(500, tree.people.size)
        assertEquals(499, tree.links.size)
        assertFalse(tree.moreDown, "asking again would give nothing")
    }
}
