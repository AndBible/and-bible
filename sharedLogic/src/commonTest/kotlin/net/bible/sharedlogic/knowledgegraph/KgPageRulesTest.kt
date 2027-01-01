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

import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Rules of the pages that the shared fixture has no data for. */
class KgPageRulesTest {
    private val files = KgTestFiles()

    @AfterTest fun tearDown() = files.delete()

    private fun graph(build: KgTestGraph.() -> Unit) = KgTestGraph().apply(build).open(files)

    private fun KgPage.Entity.verses(section: String) = section(section)?.items.orEmpty().map { it.verses?.osis }

    @Test fun aLongSectionIsCutAndRowsGivesTheRest() {
        val graph = graph {
            entity("group:g")
            for (i in 1..12) {
                entity("person:$i", "Name ${i + 10}")
                relation("person:$i", "member-of", "group:g", source = if (i == 12) 7 else 1)
            }
            text("person:12", "Twelfth", source = 8)
        }
        val key = KgKey.Entity("group:g")
        val section = assertNotNull(graph.entityPage("group:g").section("members"))
        assertEquals((1..10).map { "person:$it" }, section.keys())
        assertEquals(12, section.total)
        val rest = graph.rows(key, "members", 10, 10, "en")
        assertEquals(listOf("person:11" to null, "person:12" to "Twelfth"), rest.map { it.ref?.key to it.ref?.summary })
        assertEquals(section.items, graph.rows(key, "members", 0, 10, "en"))
        assertEquals(section.items + rest, graph.rows(key, "members", 0, Int.MAX_VALUE, "en"))
        assertEquals(section.items.subList(3, 5), graph.rows(key, "members", 3, 2, "en"))
        assertEquals(listOf("s1", "s7", "s8"), graph.entityPage("group:g").sources.map { it.key }, "also those of rows not on the page")
    }

    @Test fun rowsGivesNothingForWhatIsNotThere() {
        val graph = graph {
            entity("group:g")
            entity("person:a")
            relation("person:a", "member-of", "group:g")
            mention(1001001, "group:g")
        }
        val key = KgKey.Entity("group:g")
        for (section in listOf("members", "mentions")) {
            assertEquals(1, graph.rows(key, section, 0, 1, "en").size)
            for ((offset, limit) in listOf(-1 to 5, 0 to 0, 0 to -1, 1 to 5, Int.MAX_VALUE to Int.MAX_VALUE, Int.MIN_VALUE to 5)) {
                assertEquals(emptyList(), graph.rows(key, section, offset, limit, "en"), "$section $offset $limit")
            }
        }
        assertEquals(emptyList(), graph.rows(key, "nothing", 0, 5, "en"))
        assertEquals(emptyList(), graph.rows(key, "memberOf", 0, 5, "en"))
        assertEquals(emptyList(), graph.rows(KgKey.Entity("group:x"), "members", 0, 5, "en"))
        assertEquals(emptyList(), graph.rows(KgKey.Choice(1001001, "none"), "candidates", 0, 5, "en"))
    }

    @Test fun mentionsAreOneRowPerVerseAndCountedPerBook() {
        val graph = graph {
            entity("person:a")
            for (verse in 1..11) mention(1001000 + verse, "person:a", kind = "pronoun")
            mention(1001002, "person:a", kind = "alias", certainty = "uncertain")
            mention(1001003, "person:a", kind = "subject", certainty = "uncertain")
            mention(1001004, "person:a", kind = "nickname")
            mention(1001012, "person:a", certainty = "alternative")
            mention(40002003, "person:a", source = 4)
            mention(40002003, "person:a", kind = "title", strong = "G1", certainty = "guess")
            mention(40002001, "person:a", certainty = "guess")
            for (verse in listOf(0, 1, 1001000, 1000001, 82001001, 999999999)) mention(verse, "person:a")
        }
        val page = graph.entityPage("person:a")
        assertEquals(listOf(KgBookCount("Gen", 11, 0), KgBookCount("Matt", 2, 11)), page.mentionBooks)
        assertEquals(13, page.section("mentions")?.total)
        assertEquals((1..10).map { "Gen.1.$it" }, page.verses("mentions"))
        assertEquals(listOf("referred", null, "referred", "referred"), page.section("mentions")!!.items.take(4).map { it.role })
        val matthew = graph.rows(KgKey.Entity("person:a"), "mentions", page.mentionBooks[1].offset, 5, "en")
        assertEquals(listOf("Matt.2.1" to "uncertain", "Matt.2.3" to "stated"), matthew.map { it.verses?.osis to it.certainty })
        assertEquals(listOf("s1", "s4"), page.sources.map { it.key })
    }

    @Test fun siblingsShareAnAdoptedParent() {
        val graph = graph {
            for (name in listOf("e", "f", "f2", "m", "m2", "full", "half", "open", "by-mother", "stored", "doubt", "not", "far")) entity("person:$name")
            fun parents(child: String, father: String?, mother: String?, seq: Int? = null, certainty: String = "stated") {
                if (father != null) relation("person:$child", "father", "person:$father", seq = seq, certainty = certainty)
                if (mother != null) relation("person:$child", "mother", "person:$mother")
            }
            parents("e", "f", "m", seq = 2)
            parents("full", "f", "m", seq = 4)
            parents("half", "f", "m2", seq = 3)
            parents("open", "f", null)
            parents("by-mother", "f2", "m")
            parents("doubt", "f", "m2", seq = 1, certainty = "uncertain")
            parents("not", "f", "m2", certainty = "alternative")
            parents("stored", "f", "m2", seq = 5)
            relation("person:stored", "sibling", "person:e", certainty = "inferred")
            relation("person:e", "half-sibling", "person:far")
        }
        val siblings = graph.entityPage("person:e").section("family.siblings")
        assertEquals(
            listOf(
                Triple("person:doubt", "half-sibling", "uncertain"),
                Triple("person:half", "half-sibling", "stated"),
                Triple("person:full", null, "stated"),
                Triple("person:stored", null, "inferred"),
                Triple("person:by-mother", "half-sibling", "stated"),
                Triple("person:far", "half-sibling", "stated"),
                Triple("person:open", null, "stated"),
            ),
            siblings!!.items.map { Triple(it.ref?.key, it.role, it.certainty) },
        )
    }

    /** The fathers `f`, `f2` and `f3` are one person, `f4` is perhaps the same and `f5` is not. */
    @Test fun parentsThatAreTheSamePersonMakeNoHalfSibling() {
        val graph = graph {
            for (name in listOf("e", "m", "f", "f2", "f3", "f4", "f5", "same", "perhaps", "half")) entity("person:$name")
            relation("person:f", "same-as", "person:f2")
            relation("person:f3", "same-as", "person:f2", certainty = "uncertain")
            relation("person:f", "possibly-same-as", "person:f4")
            relation("person:f", "same-as", "person:f5", certainty = "alternative")
            for ((child, father) in listOf("e" to "f", "same" to "f3", "perhaps" to "f4", "half" to "f5")) {
                relation("person:$child", "father", "person:$father")
                relation("person:$child", "mother", "person:m")
            }
        }
        fun siblings(name: String) = graph.entityPage("person:$name").section("family.siblings").keysAndRoles()
        assertEquals(listOf("person:half" to "half-sibling", "person:perhaps" to "half-sibling", "person:same" to null), siblings("e"))
        assertEquals(listOf("person:e" to null, "person:half" to "half-sibling", "person:perhaps" to "half-sibling"), siblings("same"))
    }

    /** The less certain reading of the father is the same person too. */
    @Test fun anyParentThatIsTheSamePersonMakesNoHalfSibling() {
        val graph = graph {
            for (name in listOf("e", "b", "m", "x", "f", "f2")) entity("person:$name")
            for (child in listOf("e", "b")) relation("person:$child", "mother", "person:m")
            relation("person:e", "father", "person:x")
            relation("person:e", "father", "person:f", certainty = "uncertain")
            relation("person:b", "father", "person:f2")
            relation("person:f", "same-as", "person:f2")
        }
        for ((one, other) in listOf("e" to "b", "b" to "e")) {
            assertEquals(listOf<Pair<String?, String?>>("person:$other" to null),
                graph.entityPage("person:$one").section("family.siblings").keysAndRoles())
        }
    }

    /** What makes `b` a full sibling is that the two fathers are one person, which only the sources 4 and 5 say. */
    @Test fun theSourcesOfAParentsNamesAreShown() {
        fun sources(link: String) = KgTestGraph().apply {
            for (name in listOf("e", "b", "m", "f", "f2", "f3", "f9")) entity("person:$name")
            for (child in listOf("e", "b")) relation("person:$child", "mother", "person:m")
            relation("person:e", "father", "person:f")
            relation("person:b", "father", "person:f3", source = 6)
            relation("person:f2", link, "person:f", source = 4)
            relation("person:f2", link, "person:f3", source = 5)
            relation("person:f3", link, "person:f9", source = 7) // says nothing about the two
        }.open(files, "$link.sqlite3").entityPage("person:e").let { page -> page.section("family.siblings").keysAndRoles() to page.sources.map { it.key } }
        assertEquals(listOf<Pair<String?, String?>>("person:b" to null) to listOf("s1", "s4", "s5", "s6"), sources("same-as"))
        assertEquals(listOf<Pair<String?, String?>>("person:b" to "half-sibling") to listOf("s1", "s6"), sources("possibly-same-as"))
    }

    /** The only parent that they have in common has two names. */
    @Test fun aParentWithTwoNamesMakesSiblings() {
        val graph = graph {
            for (name in listOf("e", "b", "doubt", "c", "half", "m1", "m2", "f", "f2", "f3", "f4")) entity("person:$name")
            relation("person:f", "same-as", "person:f2", source = 4)
            relation("person:f3", "same-as", "person:f", certainty = "uncertain", source = 5)
            relation("person:f", "possibly-same-as", "person:f4")
            relation("person:e", "father", "person:f")
            relation("person:e", "mother", "person:m1")
            relation("person:b", "father", "person:f2", seq = 2)
            relation("person:doubt", "father", "person:f3", seq = 1)
            relation("person:c", "father", "person:f4")
            relation("person:half", "father", "person:f2", seq = 3)
            relation("person:half", "mother", "person:m2")
        }
        fun siblings(name: String) = graph.entityPage("person:$name").section("family.siblings")?.items.orEmpty()
            .map { Triple(it.ref?.key, it.role, it.certainty) }
        assertEquals(listOf(
            Triple("person:doubt", null, "uncertain"), Triple("person:b", null, "stated"), Triple("person:half", "half-sibling", "stated"),
        ), siblings("e"))
        assertEquals(listOf(
            Triple("person:doubt", null, "uncertain"), Triple("person:half", null, "stated"), Triple("person:e", null, "stated"),
        ), siblings("b"))
        assertEquals(emptyList(), siblings("c"))
        assertEquals(listOf("s1", "s4", "s5"), graph.entityPage("person:e").sources.map { it.key })
    }

    /** A shorter way between two names that is less certain does not make the sibling less certain. */
    @Test fun theMostCertainWayBetweenTwoNamesCounts() {
        val graph = graph {
            for (name in listOf("e", "b", "f", "f2", "f3")) entity("person:$name")
            relation("person:f", "same-as", "person:f3", certainty = "uncertain", source = 6)
            relation("person:f", "same-as", "person:f2", certainty = "inferred", source = 4)
            relation("person:f2", "same-as", "person:f3", source = 5)
            relation("person:e", "father", "person:f")
            relation("person:b", "father", "person:f3")
        }
        val page = graph.entityPage("person:e")
        assertEquals(listOf("person:b" to "inferred"), page.section("family.siblings")!!.items.map { it.ref?.key to it.certainty })
        assertEquals(listOf("s1", "s4", "s5"), page.sources.map { it.key })
    }

    /** `a` and `b` are both known to be the father of `e`, and only the name `b` leads to `c` without a doubt. */
    @Test fun theNamesOfEveryParentCount() {
        val graph = graph {
            for (name in listOf("e", "x", "a", "b", "c")) entity("person:$name")
            relation("person:e", "father", "person:a")
            relation("person:e", "father", "person:b")
            relation("person:a", "same-as", "person:b", certainty = "uncertain", source = 4)
            relation("person:b", "same-as", "person:c", source = 5)
            relation("person:x", "father", "person:c")
        }
        val page = graph.entityPage("person:e")
        assertEquals(listOf("person:x" to "stated"), page.section("family.siblings")!!.items.map { it.ref?.key to it.certainty })
        assertEquals(listOf("s1", "s5"), page.sources.map { it.key })
    }

    /** One shared parent is certain, so they are siblings whatever the other one is. */
    @Test fun theMostCertainSharedParentCounts() {
        val graph = graph {
            for (name in listOf("a", "b", "f", "m")) entity("person:$name")
            for (child in listOf("a", "b")) {
                relation("person:$child", "father", "person:f", certainty = "uncertain")
                relation("person:$child", "mother", "person:m", certainty = "inferred")
            }
        }
        assertEquals(listOf("inferred"), graph.entityPage("person:a").section("family.siblings")!!.items.map { it.certainty })
    }

    /** Jacob adopted the sons of his son Joseph. */
    @Test fun onlyParentsByBirthMakeSiblings() {
        val graph = graph {
            for (name in listOf("jacob", "joseph", "ephraim", "manasseh", "judah")) entity("person:$name")
            relation("person:joseph", "father", "person:jacob", seq = 11)
            relation("person:judah", "father", "person:jacob", seq = 4)
            for ((name, seq) in listOf("manasseh" to 1, "ephraim" to 2)) {
                relation("person:$name", "father", "person:joseph", seq = seq)
                relation("person:$name", "father", "person:jacob", role = "adoptive")
            }
        }
        fun siblings(name: String) = graph.entityPage("person:$name").section("family.siblings").keysAndRoles()
        assertEquals(listOf<Pair<String?, String?>>("person:manasseh" to null), siblings("ephraim"))
        assertEquals(listOf<Pair<String?, String?>>("person:ephraim" to null), siblings("manasseh"))
        assertEquals(listOf<Pair<String?, String?>>("person:judah" to null), siblings("joseph"))
        assertEquals(listOf<Pair<String?, String?>>("person:joseph" to null), siblings("judah"))
    }

    @Test fun aLegalFatherDecidesNothingAboutTheMothersOtherChildren() {
        val graph = graph {
            for (name in listOf("a", "b", "c", "joseph", "mary", "other")) entity("person:$name")
            relation("person:a", "father", "person:joseph", role = "legal")
            relation("person:b", "father", "person:joseph")
            relation("person:c", "father", "person:other")
            for (name in listOf("a", "b", "c")) relation("person:$name", "mother", "person:mary")
        }
        fun siblings(name: String) = graph.entityPage("person:$name").section("family.siblings").keysAndRoles()
        assertEquals(listOf<Pair<String?, String?>>("person:b" to null, "person:c" to null), siblings("a"))
        assertEquals(listOf("person:a" to null, "person:c" to "half-sibling"), siblings("b"))
    }

    /** Whatever the data says, a parent or a child is not shown as a brother. */
    @Test fun aParentOrChildIsNoDerivedSibling() {
        val graph = graph {
            for (name in listOf("e", "parent", "child", "brother", "p")) entity("person:$name")
            for (name in listOf("e", "parent", "child", "brother")) relation("person:$name", "father", "person:p")
            relation("person:e", "father", "person:parent", role = "step")
            relation("person:child", "father", "person:e", role = "legal")
        }
        assertEquals(listOf<String?>("person:brother"), graph.entityPage("person:e").section("family.siblings").keys())
    }

    /** Some take the brothers of Jesus for his cousins. */
    @Test fun anotherReadingOfASiblingAsARelativeIsANoteOnTheSibling() {
        val graph = graph {
            for (name in listOf("e", "derived", "stored", "far", "m")) entity("person:$name")
            relation("person:e", "mother", "person:m")
            relation("person:derived", "mother", "person:m")
            relation("person:e", "sibling", "person:stored")
            for (name in listOf("derived", "stored", "far")) {
                relation("person:$name", "relative", "person:e", role = "cousin", certainty = "alternative", note = "A cousin: $name.",
                    source = 4)
            }
        }
        val e = graph.entityPage("person:e")
        val siblings = e.section("family.siblings")!!
        assertEquals(listOf("person:derived" to "A cousin: derived.", "person:stored" to "A cousin: stored."),
            siblings.items.map { it.ref?.key to it.note })
        assertEquals(emptyList(), siblings.notes)
        assertEquals(listOf("A cousin: far."), e.section("family.kin")!!.notes)
        val derived = graph.entityPage("person:derived")
        assertEquals("A cousin: derived.", derived.section("family.siblings")!!.items.single().note)
        assertNull(derived.section("family.kin"))
        assertEquals(listOf("s1", "s4"), derived.sources.map { it.key })
    }

    @Test fun yearsWithoutAChronologyHaveThatOfTheModule() {
        val graph = KgTestGraph().apply {
            entity("event:e")
            time("event:e", 1, year = 5)
        }.open(files, meta = mapOf("chronology" to "the-system"))
        assertEquals("the-system", graph.entityPage("event:e").section("time")!!.items.single().extra["chronology"])
        val without = KgTestGraph().apply {
            entity("event:e")
            time("event:e", 1, year = 5)
        }.open(files, "without.sqlite3")
        assertEquals(setOf("yearFrom", "yearTo"), without.entityPage("event:e").section("time")!!.items.single().extra.keys)
    }

    /** A file can leave out the NOT NULL of the format. It is not known whether such years are the adopted ones. */
    @Test fun yearsWithoutACertaintyAreIgnored() {
        val table = KgTestFiles.TABLES.getValue("time").let { sql -> sql.replace("certainty TEXT NOT NULL", "certainty TEXT").also { check(it != sql) } }
        val path = files.database("nulls.sqlite3", tables = mapOf("time" to table), sql = listOf(
            "CREATE INDEX time_entity ON time(entity)",
            "INSERT INTO entity VALUES (1, 'person:a', 'person', NULL)",
            "INSERT INTO time VALUES (1, 'birth', 1, 5, 5, NULL, NULL, 1), (1, 'death', 2, 9, 9, NULL, 'stated', 1)",
        ))
        val graph = KnowledgeGraphService { listOf(KnowledgeGraphAddon("Graph", path.toString())) }.also { assertTrue(it.refresh()) }
        val time = graph.entityPage("person:a").section("time")!!
        assertEquals(listOf<String?>("death"), time.items.map { it.role })
        assertEquals(emptyList(), time.otherYears)
    }

    private fun KgSection?.otherYears() = this?.otherYears.orEmpty().map { Triple(it.role, it.yearFrom to it.yearTo, it.chronology) }

    /** The chronology of the module is that of the adopted years only. */
    @Test fun yearsOfOtherChronologiesAreRemarksBesideTheAdoptedOnes() {
        val graph = KgTestGraph().apply {
            entity("person:a")
            time("person:a", 1, year = -60, kind = "birth")
            time("person:a", 1, year = -80, kind = "birth", certainty = "alternative", chronology = "other", source = 4)
            time("person:a", 1, year = -80, kind = "birth", certainty = "alternative", chronology = "other", source = 5)
            time("person:a", 1, year = -90, kind = "birth", certainty = "alternative")
            time("person:a", 9, kind = "death", certainty = "alternative", chronology = "without years", source = 6)
            time("person:a", 9, year = 3, kind = "death", certainty = "alternative", chronology = "other")
            time("person:a", 9, year = 7, kind = "death")
        }.open(files, meta = mapOf("chronology" to "the-system"))
        val page = graph.entityPage("person:a")
        val section = page.section("time")!!
        assertEquals(listOf("birth" to "-60", "death" to "7"), section.items.map { it.role to it.extra["yearFrom"] })
        assertEquals(2, section.total)
        assertEquals(
            listOf(Triple("birth", -90L to -90L, null), Triple("birth", -80L to -80L, "other"), Triple("death", 3L to 3L, "other")),
            section.otherYears(),
        )
        assertEquals(listOf("s1", "s4", "s5"), page.sources.map { it.key })
    }

    /** As with the notes of a section: what nobody adopts is no row, but it is not hidden either. */
    @Test fun yearsThatAreOnlyAlternativeAreASectionWithoutRows() {
        val graph = graph {
            for (key in listOf("event:without-years", "person:without-rows")) entity(key)
            time("event:without-years", 1)
            time("event:without-years", 1, year = -80, certainty = "alternative", chronology = "other")
            time("person:without-rows", 1, year = -80, kind = "death", certainty = "alternative", chronology = "other", source = 4)
        }
        for ((key, role) in listOf("event:without-years" to "event", "person:without-rows" to "death")) {
            val section = assertNotNull(graph.entityPage(key).section("time"), key)
            assertEquals(emptyList(), section.items)
            assertEquals(0, section.total)
            assertEquals(listOf(Triple(role, -80L to -80L, "other")), section.otherYears())
            assertEquals(emptyList(), graph.rows(KgKey.Entity(key), "time", 0, 10, "en"))
        }
        assertEquals(listOf("s1", "s4"), graph.entityPage("person:without-rows").sources.map { it.key })
    }

    /** The place in time, here the other way round than the years, is not in the JSON and does not count. */
    @Test fun otherYearsAreLimitedForEachRoleAndInTheOrderOfTheYears() {
        val page = graph {
            entity("person:a")
            for (year in 1..60) {
                time("person:a", 100 - year, year, kind = "birth", certainty = "alternative", source = if (year > 50) 4 else 1)
            }
            time("person:a", 200, 90, kind = "death", certainty = "alternative", source = 5)
        }.entityPage("person:a")
        assertEquals((1L..50L).toList() + 90L, page.section("time").otherYears().map { it.second.first })
        assertEquals(listOf("s1", "s5"), page.sources.map { it.key })
    }

    @Test fun aSelectionWithoutVersesHasAPage() {
        val graph = graph { entity("person:a") }
        val key = assertNotNull(KgKey.parse(KgKey.NoVerses.toString()))
        assertEquals(KgPage.NoVerses, graph.page(key, "en"))
        assertEquals("""{"type":"no-verses"}""", graph.page(key, "en").toJson())
        assertEquals(emptyList(), graph.rows(key, "named", 0, 10, "en"))
        assertEquals(KgPage.Unavailable("no-verses"), KnowledgeGraphService { emptyList() }.page(key, "en"))
    }

    @Test fun aChildIsOneRowInTheOrderOfBirth() {
        val graph = graph {
            for (name in listOf("p", "a", "b", "c", "d")) entity("person:$name")
            relation("person:a", "father", "person:p")
            relation("person:b", "father", "person:p", role = "legal", seq = 2, certainty = "uncertain")
            relation("person:b", "father", "person:p", role = "adoptive", seq = 3)
            relation("person:c", "mother", "person:p", seq = 1)
            relation("person:d", "father", "person:p", seq = 10)
        }
        assertEquals(
            listOf("person:c" to null, "person:b" to "adoptive", "person:d" to null, "person:a" to null),
            graph.entityPage("person:p").section("family.children").keysAndRoles(),
        )
    }

    @Test fun symmetricRelationsAreReadFromBothEnds() {
        val graph = graph {
            for (key in listOf("person:a", "person:b", "person:c", "place:x", "place:y", "theme:s", "theme:t", "theme:u")) entity(key)
            relation("person:a", "relative", "person:b", role = "cousin")
            relation("person:b", "ancestor", "person:c")
            relation("person:a", "possibly-same-as", "person:b")
            relation("person:c", "same-as", "person:b")
            relation("place:x", "near", "place:y")
            relation("theme:s", "related", "theme:t")
            relation("theme:s", "contrast", "theme:u")
        }
        val b = graph.entityPage("person:b")
        assertEquals(listOf("person:a" to "cousin", "person:c" to "ancestor"), b.section("family.kin").keysAndRoles())
        assertEquals(listOf("person:c" to "same-as", "person:a" to "possibly-same-as"), b.section("sameAs").keysAndRoles())
        assertEquals(listOf<Pair<String?, String?>>("person:b" to "descendant"), graph.entityPage("person:c").section("family.kin").keysAndRoles())
        for ((from, to) in listOf("place:x" to "place:y", "place:y" to "place:x")) {
            assertEquals(listOf<Pair<String?, String?>>(to to "near"), graph.entityPage(from).section("related").keysAndRoles())
        }
        assertEquals(listOf<Pair<String?, String?>>("theme:s" to null), graph.entityPage("theme:t").section("related").keysAndRoles())
        assertEquals(listOf<String?>("theme:s"), graph.entityPage("theme:u").section("contrast").keys())
    }

    @Test fun lifeIsInTheOrderOfALife() {
        val graph = graph {
            for (key in listOf("person:a", "place:x", "place:y", "place:z")) entity(key)
            relation("person:a", "died-in", "place:x")
            relation("person:a", "lived-in", "place:z")
            relation("person:a", "lived-in", "place:x")
            relation("person:a", "born-in", "place:y")
        }
        assertEquals(
            listOf("place:y" to "born-in", "place:x" to "lived-in", "place:z" to "lived-in", "place:x" to "died-in"),
            graph.entityPage("person:a").section("places").keysAndRoles(),
        )
        assertEquals(listOf("person:a" to "lived-in", "person:a" to "died-in"), graph.entityPage("place:x").section("people").keysAndRoles())
    }

    @Test fun eventsWithoutATimeFollowInTheOrderOfTheBible() {
        val graph = graph {
            entity("person:a")
            for (name in listOf("a", "b", "c", "d", "e")) {
                entity("event:$name")
                relation("event:$name", "participant", "person:a", role = "role-$name")
            }
            relation("event:e", "participant", "person:a", role = "second")
            passage("event:a", 2001001, 2001002)
            passage("event:b", 1009001, 1009001)
            passage("event:b", 1002001, 1002002)
            passage("event:b", 1001001, 1001001, kind = "secondary")
            passage("event:d", 1005001, 1005001)
            time("event:d", 20)
            time("event:e", 10)
            time("event:a", 5, certainty = "alternative")
        }
        val events = graph.entityPage("person:a").section("events")!!
        assertEquals(listOf("event:e", "event:d", "event:b", "event:a", "event:c"), events.keys())
        assertEquals(listOf(null, "Gen.5.1", "Gen.2.1-Gen.2.2", "Exod.1.1-Exod.1.2", null), events.items.map { it.verses?.osis })
        assertEquals("role-e", events.items.first().role)
    }

    @Test fun beforeAndAfterAreTheNearestInTimeButNotPartsOrWholes() {
        val graph = graph {
            for (name in listOf("e", "whole", "part", "leg", "early", "near1", "near2", "late", "free")) entity("event:$name")
            relation("event:e", "part-of", "event:whole")
            relation("event:part", "part-of", "event:e")
            relation("event:leg", "part-of", "event:part")
            time("event:e", 50, certainty = "inferred")
            time("event:whole", 49)
            time("event:part", 51)
            time("event:leg", 52)
            time("event:early", 10)
            time("event:near1", 40, certainty = "uncertain")
            time("event:near2", 40, source = 6)
            time("event:late", 90, source = 7)
        }
        val page = graph.entityPage("event:e")
        assertEquals(listOf("event:near1" to "uncertain", "event:near2" to "inferred"),
            page.section("before")!!.items.map { it.ref?.key to it.certainty })
        assertEquals(listOf<String?>("event:late"), page.section("after").keys())
        assertEquals(listOf("s1", "s6", "s7"), page.sources.map { it.key })
        assertNull(graph.entityPage("event:early").section("before"))
        assertNull(graph.entityPage("event:free").section("after"))
    }

    @Test fun aStatedOrderReplacesTheTimeInItsDirectionOnly() {
        val graph = graph {
            for (name in listOf("a", "b", "c", "far")) entity("event:$name")
            time("event:a", 1)
            time("event:b", 2)
            time("event:c", 3)
            relation("event:b", "precedes", "event:far")
        }
        val page = graph.entityPage("event:b")
        assertEquals(listOf<String?>("event:a"), page.section("before").keys())
        assertEquals(listOf<String?>("event:far"), page.section("after").keys())
        assertEquals(listOf<String?>("event:b"), graph.entityPage("event:far").section("before").keys())
    }

    @Test fun aJourneyCanPassAPlaceTwice() {
        val graph = graph {
            for (key in listOf("event:e", "place:x", "place:y")) entity(key)
            relation("event:e", "location", "place:x", role = "waypoint", seq = 3)
            relation("event:e", "location", "place:y", role = "waypoint", seq = 2)
            relation("event:e", "location", "place:x", role = "waypoint", seq = 1)
        }
        assertEquals(listOf<String?>("place:x", "place:y", "place:x"), graph.entityPage("event:e").section("location").keys())
        assertEquals(1, graph.entityPage("place:x").section("events")?.total)
    }

    @Test fun themePathsLeadFromEveryTopAndEndInCircles() {
        val graph = graph {
            for (name in listOf("t", "a", "b", "top1", "top2", "c1", "c2", "c3")) entity("theme:$name")
            relation("theme:t", "broader", "theme:b")
            relation("theme:t", "broader", "theme:a", source = 3)
            relation("theme:a", "broader", "theme:top2")
            relation("theme:a", "broader", "theme:top1")
            relation("theme:b", "broader", "theme:top1", certainty = "alternative")
            relation("theme:c1", "broader", "theme:c2")
            relation("theme:c2", "broader", "theme:c3")
            relation("theme:c3", "broader", "theme:c2")
            relation("theme:c3", "broader", "theme:c3")
        }
        fun paths(key: String) = graph.entityPage(key).themePaths.map { path -> path.joinToString(" ") { it.key.substringAfter(':') } }
        assertEquals(listOf("top1 a", "top2 a", "b"), paths("theme:t"))
        assertEquals(listOf("c3 c2"), paths("theme:c1"))
        assertEquals(listOf("c3"), paths("theme:c2"))
        assertEquals(emptyList(), paths("theme:top1"))
        val start = graph.page(KgKey.Start, "en") as KgPage.Start
        assertEquals(listOf<String?>("theme:b", "theme:top1", "theme:top2"), start.sections.single().keys())
    }

    @Test fun thereAreAtMostTenThemePaths() {
        val graph = graph {
            // Every level doubles the ways up.
            for (level in 0..12) for (side in listOf("l", "r")) entity("theme:$level$side")
            for (level in 0..11) for (from in listOf("l", "r")) for (to in listOf("l", "r")) {
                relation("theme:$level$from", "broader", "theme:${level + 1}$to")
            }
        }
        val paths = graph.entityPage("theme:0l").themePaths
        assertEquals(10, paths.distinct().size)
        assertTrue(paths.all { it.size == 12 })
    }

    @Test fun anotherReadingIsANoteAndNeverARow() {
        val graph = graph {
            for (key in listOf("person:a", "person:b", "person:c", "person:d", "event:e")) entity(key)
            relation("person:a", "father", "person:b", note = "Own note.")
            relation("person:a", "father", "person:c", certainty = "alternative", note = "Some say C.", source = 5)
            relation("person:a", "father", "person:d", certainty = "alternative", source = 6)
            relation("person:a", "relative", "person:d")
            relation("person:d", "relative", "person:a", role = "uncle", certainty = "alternative", note = "Or an uncle.")
            relation("event:e", "participant", "person:a")
            relation("event:e", "participant", "person:b")
            relation("event:e", "participant", "person:c", certainty = "alternative", note = "C was there.")
        }
        val a = graph.entityPage("person:a")
        assertEquals(listOf("person:b" to "Own note.\nSome say C."), a.section("family.father")!!.items.map { it.ref?.key to it.note })
        assertEquals(emptyList(), a.section("family.father")!!.notes)
        assertEquals(listOf("person:d" to "Or an uncle."), a.section("family.kin")!!.items.map { it.ref?.key to it.note })
        assertEquals(listOf("s1", "s5"), a.sources.map { it.key }, "a reading without a note is not on the page")

        assertEquals(listOf("person:a" to "Own note.\nSome say C."),
            graph.entityPage("person:b").section("family.children")!!.items.map { it.ref?.key to it.note })
        val c = graph.entityPage("person:c").section("family.children")!!
        assertEquals(Triple(emptyList(), 0, listOf("Some say C.")), Triple(c.items, c.total, c.notes))
        assertNull(graph.entityPage("person:d").section("family.children"))

        val participants = graph.entityPage("event:e").section("participants")!!
        assertEquals(listOf("person:a" to null, "person:b" to null), participants.items.map { it.ref?.key to it.note })
        assertEquals(listOf("C was there."), participants.notes)
        assertEquals("C was there.", a.section("events")!!.items.single().note)
    }

    @Test fun factsHaveTheirAlternativesAndTheUsersLanguage() {
        val graph = graph {
            entity("person:a")
            attribute("person:a", "role", "king", lang = "en")
            attribute("person:a", "role", "kuningas", lang = "fi")
            attribute("person:a", "role", "herra", lang = "fi", certainty = "guess")
            attribute("person:a", "tribe", "Levi", lang = "en")
            attribute("person:a", "age", "7")
            attribute("person:a", "age", "8", certainty = "alternative")
            attribute("person:a", "height", "2", certainty = "alternative")
        }
        fun facts(lang: String) = graph.entityPage("person:a", lang).facts
        assertEquals(
            listOf(
                KgFact("age", "7", "stated", listOf("8")), KgFact("role", "herra", "uncertain", emptyList()),
                KgFact("role", "kuningas", "stated", emptyList()), KgFact("tribe", "Levi", "stated", emptyList()),
            ),
            facts("fi"),
        )
        assertEquals(listOf("age", "role", "tribe"), facts("sv").map { it.key })
    }

    @Test fun textsAreInTheBestLanguageThereIs() {
        val graph = graph {
            entity("person:a", "John")
            name("person:a", "Joao", lang = "pt")
            name("person:a", "Joao do Brasil", lang = "pt-BR", kind = "alias")
            name("person:a", "Joaozinho", lang = "pt", kind = "alias")
            name("person:a", "Johnny", kind = "alias")
            name("person:a", "The Baptist", kind = "title")
            text("person:a", "A man")
            text("person:a", "Um homem", lang = "pt")
            text("person:a", "Long", kind = "description")
            entity("person:b", null)
            name("person:b", "Bee", kind = "alias")
        }
        fun texts(lang: String) = graph.entityPage("person:a", lang).let { page -> listOf(page.name, page.summary) + page.aliases.map { it.name } }
        assertEquals(listOf("Joao", "Um homem", "Joao do Brasil"), texts("pt-BR"))
        assertEquals(listOf("Joao", "Um homem", "Joaozinho"), texts("pt"))
        assertEquals(listOf("John", "A man", "Johnny", "The Baptist"), texts("fi"))
        assertEquals(texts("fi"), texts(""))
        assertEquals("Long", graph.entityPage("person:a", "pt").description)
        assertEquals("person:b", graph.entityPage("person:b").name)
        assertNull(graph.entityPage("person:b").summary)
    }

    @Test fun originalNamesArePrimaryFirst() {
        val graph = graph {
            entity("person:a")
            name("person:a", "g", lang = "grc", strong = "G0012")
            name("person:a", "t", lang = "he", kind = "title")
            name("person:a", "h", lang = "he", strong = "x")
            name("person:a", "s", lang = "arc", kind = "alias")
            name("person:a", "z", lang = "he", kind = "nickname")
        }
        assertEquals(
            listOf(KgName("h", "he", "primary", null), KgName("g", "grc", "primary", "G12"), KgName("s", "arc", "alias", null),
                KgName("t", "he", "title", null)),
            graph.entityPage("person:a").originalNames,
        )
    }

    @Test fun rowsOutsideTheFormatAreIgnored() {
        val graph = graph {
            entity("person:a")
            entity("relic:r")
            entity("place:p")
            relation("person:a", "owes", "place:p")
            relation("person:a", "lived-in", "relic:r")
            relation("person:a", "relative", "person:a")
            passage("person:a", 1001002, 1001001)
            passage("person:a", 1001001, 2001001)
            passage("person:a", 82001001, 82001001)
            passage("person:a", 1001001, 1001001, kind = "tertiary")
            passage("person:a", 1001001, 1001001, certainty = "alternative")
            location("place:p", 5, "No such place", lat = 91)
            location("place:p", 5, "Rejected", certainty = "alternative")
            lexeme("person:a", "nonsense")
            time("person:a", 1, year = 5, kind = "coronation")
            time("person:a", 1, kind = "birth")
        }
        assertEquals(emptyList(), graph.entityPage("person:a").sections)
        assertEquals(emptyList(), graph.entityPage("place:p").sections)
        assertEquals(KgPage.NotFound("entity/relic:r"), graph.page(KgKey.Entity("relic:r"), "en"))
    }

    @Test fun textsWithoutAnEndAreNotRead() {
        val long = "x".repeat(100_000)
        val graph = graph {
            entity("person:a", long)
            name("person:a", "A", lang = "fi")
            text("person:a", long)
            entity("person:$long")
            relation("person:$long", "father", "person:a")
            attribute("person:a", "role", long)
        }
        val page = graph.entityPage("person:a")
        assertEquals(listOf("person:a", null, emptyList<KgFact>(), emptyList<KgSection>()), listOf(page.name, page.summary, page.facts, page.sections))
    }

    @Test fun onlyAWebAddressIsALinkToASource() {
        val graph = graph {
            entity("person:a")
            name("person:a", "B", kind = "alias", source = 10)
            insert("source", 10, "bad", "Bad", "CC0", "javascript:alert(1)", "Bad")
        }
        assertEquals(listOf("https://example.org/1", null), graph.entityPage("person:a").sources.map { it.url })
    }

    @Test fun versePageGivesTheStrongestPassage() {
        val graph = graph {
            for (key in listOf("theme:t", "person:p")) entity(key)
            passage("theme:t", 1001001, 1001009, kind = "secondary")
            passage("theme:t", 1001005, 1001006, certainty = "uncertain", source = 2)
            passage("theme:t", 1001004, 1001007, certainty = "uncertain", source = 3)
            passage("theme:t", 1001009, 1001010, source = 4)
            mention(1001005, "person:p", kind = "pronoun", certainty = "inferred")
            mention(1001006, "person:p", certainty = "uncertain")
        }
        val page = graph.page(KgKey.Verses(1001005, 1001006), "en") as KgPage.Verses
        assertEquals(listOf("named", "themes"), page.sections.map { it.id })
        val theme = page.sections[1].items.single()
        assertEquals(Triple("Gen.1.4-Gen.1.7", "primary", "uncertain"), Triple(theme.verses?.osis, theme.role, theme.certainty))
        assertEquals("uncertain", page.sections[0].items.single().certainty, "the pronoun does not make the name certain")
        assertEquals(listOf("s1", "s2", "s3"), page.sources.map { it.key })
        assertEquals("Gen.1.5-Gen.1.6", page.verses.osis)
    }

    @Test fun certaintyIsThatOfWhatTheRowSays() {
        val graph = graph {
            for (key in listOf("event:e", "place:p", "person:a", "person:b")) entity(key)
            for (key in listOf("event:e", "place:p")) {
                passage(key, 1001001, 1001009, kind = "reference")
                passage(key, 1001001, 1001002, kind = "secondary", certainty = "uncertain")
                passage(key, 1001003, 1001004, kind = "secondary", certainty = "inferred")
            }
            mention(1001001, "person:a", kind = "pronoun")
            mention(1001001, "person:a", kind = "alias", certainty = "uncertain")
            mention(1001001, "person:a", kind = "title", certainty = "inferred")
            mention(1001002, "person:a", kind = "pronoun")
            mention(1001002, "person:a", kind = "name", certainty = "uncertain")
            mention(1001003, "person:a", kind = "pronoun", certainty = "uncertain")
            mention(1001003, "person:a", kind = "subject")
            mention(1001001, "person:b", kind = "pronoun", certainty = "uncertain")
            mention(1001001, "person:b", kind = "subject", certainty = "inferred")
        }
        val page = graph.page(KgKey.Verses(1001001, 1001009), "en") as KgPage.Verses
        assertEquals(
            listOf("named" to "inferred", "referred" to "inferred", "events" to "inferred", "others" to "inferred"),
            page.sections.map { it.id to it.items.single().certainty },
        )
        assertEquals(
            listOf(null to "inferred", null to "uncertain", "referred" to "stated"),
            graph.entityPage("person:a").section("mentions")!!.items.map { it.role to it.certainty },
        )
    }

    /** Known parents add siblings, and must not change the order of those that are stored. */
    @Test fun storedSiblingsKeepTheirOrder() {
        for (withParent in listOf(false, true)) {
            val graph = KgTestGraph().apply {
                for (name in listOf("e", "a", "b", "c", "f")) entity("person:$name")
                relation("person:e", "sibling", "person:a", seq = 3)
                relation("person:b", "sibling", "person:e", seq = 1)
                relation("person:e", "sibling", "person:c", seq = 9)
                if (withParent) {
                    relation("person:e", "father", "person:f")
                    relation("person:c", "father", "person:f", seq = 2)
                }
            }.open(files, "$withParent.sqlite3")
            val expected = if (withParent) listOf("b", "c", "a") else listOf("b", "a", "c")
            assertEquals(expected.map { "person:$it" }, graph.entityPage("person:e").section("family.siblings").keys(), "$withParent")
        }
    }

    @Test fun aVersePageWithoutAnythingHasNoSections() {
        val graph = graph {
            entity("person:p")
            mention(1001005, "person:p")
        }
        for (key in listOf(KgKey.Verses(1002001, 1002001), KgKey.Verses(1001006, 1001004))) {
            val page = graph.page(key, "en") as KgPage.Verses
            assertEquals(emptyList(), page.sections)
            assertEquals(emptyList(), page.sources)
        }
        assertEquals(KgPage.NotFound("verse/5-6"), graph.page(KgKey.Verses(5, 6), "en"))
    }

    @Test fun aChoiceShowsWhereEachCandidateIs() {
        val graph = graph {
            for (key in listOf("person:b", "person:a", "person:only", "theme:t")) entity(key)
            mention(1002001, "person:a", "H1", source = 2)
            mention(1002001, "person:b", "H1", certainty = "uncertain")
            mention(1002001, "person:only", "H1", kind = "pronoun")
            mention(1001001, "person:a", "H7", kind = "subject", source = 3)
            mention(1001009, "person:a", "H8", kind = "alias")
            mention(1001009, "person:a", "H8")
            mention(1003001, "person:only", "H2", kind = "pronoun")
            lexeme("theme:t", "H3")
        }
        val page = graph.page(KgKey.Choice(1002001, "H01"), "en") as KgPage.Choice
        assertEquals("H1" to "Gen.2.1", page.strong to page.verses.osis)
        val section = page.sections.single()
        assertEquals("candidates", section.id)
        assertEquals(
            listOf(listOf("person:a", "stated", "Gen.1.9", "3"), listOf("person:b", "uncertain", "Gen.2.1", "1")),
            section.items.map { listOf(it.ref?.key, it.certainty, it.verses?.osis, it.extra["mentions"]) },
        )
        assertEquals(listOf("s1", "s2", "s3"), page.sources.map { it.key })
        assertEquals(section.items, graph.rows(KgKey.Choice(1002001, "H1"), "candidates", 0, 10, "en"))
        val referred = graph.page(KgKey.Choice(1003001, "H2"), "en") as KgPage.Choice
        assertEquals(listOf<String?>("person:only"), referred.sections.single().keys())
        assertNull(referred.sections.single().items.single().verses)
        for (key in listOf(KgKey.Choice(1002001, "H3"), KgKey.Choice(1002001, "H99"), KgKey.Choice(1002001, "x"))) {
            assertEquals(KgPage.NotFound(key.toString()), graph.page(key, "en"))
        }
    }

    @Test fun aWordPageHasWhatIsLinkedToTheWord() {
        val graph = graph {
            for (key in listOf("theme:t", "thing:a", "relic:r")) entity(key)
            for (key in listOf("theme:t", "thing:a", "relic:r")) lexeme(key, "H3", source = if (key == "theme:t") 5 else 1)
            lexeme("relic:r", "H4")
        }
        val page = graph.page(KgKey.Word("H3"), "en") as KgPage.Word
        assertEquals("entities", page.sections.single().id)
        assertEquals(listOf<String?>("thing:a", "theme:t"), page.sections.single().keys())
        assertEquals(listOf("s1", "s5"), page.sources.map { it.key })
        for (strong in listOf("H4", "H5", "x")) assertEquals(KgPage.NotFound("word/$strong"), graph.page(KgKey.Word(strong), "en"))
    }
}
