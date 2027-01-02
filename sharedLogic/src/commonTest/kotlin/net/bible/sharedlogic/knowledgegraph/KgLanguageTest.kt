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

import net.bible.sharedlogic.platform.AddonCredit
import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import net.bible.sharedlogic.platform.KnowledgeGraphLanguageAddon
import okio.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A graph with language modules. */
class KgLanguageTest {
    private val files = KgTestFiles()

    @AfterTest fun tearDown() = files.delete()

    private fun addon(path: Path, lang: String = "xx", target: String = "Graph", initials: String = "Graph$lang") =
        KnowledgeGraphLanguageAddon(initials, path.toString(), lang, target)

    private fun name(entity: String, name: String, kind: String = "primary") = "INSERT INTO name VALUES ('$entity', '$kind', '$name')"
    private fun text(entity: String, text: String, kind: String = "summary") = "INSERT INTO text VALUES ('$entity', '$kind', '$text')"

    private fun module(vararg sql: String, lang: String = "xx", file: String = "$lang.sqlite3") =
        addon(files.languageDatabase(file, mapOf("lang" to lang), sql = sql.toList()), lang)

    private fun graph(vararg languages: KnowledgeGraphLanguageAddon, build: KgTestGraph.() -> Unit) =
        KgTestGraph().apply(build).open(files, languages = languages.toList())

    private fun KnowledgeGraph.nameOf(key: String, lang: String) = entityPage(key, lang).name

    /** `a` has everything in English and in the module, `b` only in English. */
    private val small: KgTestGraph.() -> Unit = {
        entity("person:a", "Ann")
        entity("person:b", "Ben")
        name("person:a", "Annie", kind = "alias", source = 2)
        name("person:a", "the Old", kind = "title", source = 2)
        name("person:a", "חנה", lang = "he", strong = "H1", source = 3)
        text("person:a", "Summary.", source = 4)
        text("person:a", "Description.", kind = "description", source = 5)
        text("person:b", "Of Ben.", source = 6)
        relation("person:a", "partner", "person:b", note = "A note.", source = 7)
    }

    private val smallModule get() = module(
        name("person:a", "Xann"), name("person:a", "xold", "title"), name("person:a", "Xannie", "alias"), name("person:a", "other", "nickname"),
        text("person:a", "Xummary."), text("person:a", "Xescription.", "description"),
        "INSERT INTO relation_note VALUES ('person:a', 'partner', 'person:b', 'A xote.')",
    )

    @Test fun textsOfTheModuleAreUsed() {
        val graph = graph(smallModule, build = small)
        val a = graph.entityPage("person:a", "xx")
        assertEquals(listOf("Xann", "Xummary.", "Xescription."), listOf(a.name, a.summary, a.description))
        assertEquals(listOf(KgName("Xannie", "xx", "alias", null), KgName("xold", "xx", "title", null)), a.aliases)
        assertEquals(listOf("חנה"), a.originalNames.map { it.name }, "the original language stays")
        val partner = a.section("family.partners")!!.items.single()
        assertEquals(KgRef("person:b", "person", "Ben", "Of Ben."), partner.ref, "not translated")
        assertEquals("A xote.", partner.note)
        val ofB = graph.entityPage("person:b", "xx").section("family.partners")!!.items.single()
        assertEquals(KgRef("person:a", "person", "Xann", "Xummary.") to "A xote.", ofB.ref to ofB.note)
        assertEquals(listOf(ofB), graph.rows(KgKey.Entity("person:b"), "family.partners", 0, 5, "xx"))
    }

    @Test fun namesAreThoseOfThePages() {
        val graph = graph(smallModule) { small(); entity("person:c", name = null) }
        val keys = listOf("person:a", "person:b", "person:c", "person:gone", "person:a")
        assertEquals(mapOf("person:a" to "Xann", "person:b" to "Ben"), graph.names(keys, "xx"), "c has no name")
        assertEquals(mapOf("person:a" to "Ann", "person:b" to "Ben"), graph.names(keys, "fi"))
        assertEquals(emptyMap(), graph.names(emptyList(), "xx"))
        val many = (1..1200).map { "person:n$it" } + "person:a"
        assertEquals(mapOf("person:a" to "Xann"), graph.names(many, "xx"), "more than one query names")
    }

    /** A page is both in the language of the app and with the verses as the reader's Bible has them, and so are its other rows. */
    @Test fun aTranslatedPageHasItsVersesNamed() {
        val graph = graph(smallModule) { small(); passage("person:a", 19003001, 19003001) }
        val names = KgVerseNames(ofRange = { "verse ${it.getOsisRef()}" }, ofBook = { it.osis }, ofBookInFull = { it.osis })
        val key = KgKey.Entity("person:a")
        val page = assertIs<KgPage.Entity>(graph.page(key, "xx", names))
        assertEquals("Xann", page.name)
        val passages = page.sections.single { section -> section.items.any { it.verses != null } }
        assertEquals("verse Ps.3.1", passages.items.single().verses?.name)
        assertEquals(passages.items, graph.rows(key, passages.id, 0, 5, "xx", names))
        assertEquals("A xote.", graph.rows(key, "family.partners", 0, 5, "xx", names).single().note)
    }

    private val credit = AddonCredit("Graph: X", "CC BY", "By the translators")
    private val creditedSource = KgSource("module:Graphxx", "Graph: X", "CC BY", null, "By the translators")

    private fun KnowledgeGraph.sources(key: KgKey, lang: String = "xx"): List<KgSource> = when (val page = page(key, lang)) {
        is KgPage.Entity -> page.sources
        is KgPage.Verses -> page.sources
        is KgPage.Choice -> page.sources
        is KgPage.Word -> page.sources
        is KgPage.Start -> page.sources
        is KgPage.Tree -> page.sources
        is KgPage.Map -> page.sources
        is KgPage.Timeline -> page.sources
        else -> error("$page")
    }

    /** What the licences ask for: the sources of the texts that were translated, and the translation itself. */
    @Test fun aTranslationHasTheSourcesOfWhatItReplacesAndThatOfItself() {
        val graph = graph(smallModule.copy(credit = credit), build = small)
        for (key in listOf("person:a", "person:b")) {
            assertEquals(graph.entityPage(key, "en").sources + creditedSource, graph.entityPage(key, "xx").sources, key)
        }
        assertEquals((1..7).map { "s$it" } + "module:Graphxx", graph.entityPage("person:a", "xx").sources.map { it.key })
    }

    /** Each text of the module alone, and a page of every kind. */
    @Test fun theModuleIsASourceOfThePagesThatShowAnythingFromIt() {
        val build: KgTestGraph.() -> Unit = {
            small()
            entity("theme:t", "Theme")
            lexeme("theme:t", "H7")
            entity("person:alone", "Al")
            entity("place:p", "Place")
            location("place:p", 900, "Hill", lat = 1, lon = 2)
            relation("person:a", "father", "person:alone", certainty = "alternative", note = "Some say so.")
            mention(1001001, "person:a", "H1")
            mention(1001001, "person:b", "H1")
        }
        fun credited(sql: String, vararg keys: String): List<String> {
            files.fs.delete(files.root / "graph.sqlite3")
            val graph = graph(module(sql, file = "${files.fs.list(files.root).size}.sqlite3").copy(credit = credit), build = build)
            return keys.filter { creditedSource in graph.sources(KgKey.parse(it)!!) }.also {
                for (key in keys) assertFalse(creditedSource in graph.sources(KgKey.parse(key)!!, "en"), "$key in English")
            }
        }
        val a = "entity/person:a"
        val b = "entity/person:b"
        val alone = "entity/person:alone"
        val verse = "verse/1001001-1001001"
        val choice = "choice/1001001/H1"
        val place = "entity/place:p"
        val all = arrayOf(a, b, alone, place, verse, choice, "word/H7", "start")
        assertEquals(listOf(a, b, verse, choice), credited(name("person:a", "Xann"), *all))
        assertEquals(listOf(a, b, verse, choice), credited(text("person:a", "Xummary."), *all))
        assertEquals(listOf(a), credited(text("person:a", "Xescription.", "description"), *all))
        assertEquals(listOf(a), credited(name("person:a", "Xannie", "alias"), *all))
        assertEquals(listOf("word/H7", "start"), credited(name("theme:t", "Xheme"), *all))
        assertEquals(listOf(place), credited("INSERT INTO label VALUES ('place:p', 1, 2, 'Xhill')", *all))
        assertEquals(listOf(), credited("INSERT INTO label VALUES ('place:p', 1, 3, 'Xhill')", *all), "no such position")
        assertEquals(listOf(a, b), credited("INSERT INTO relation_note VALUES ('person:a', 'partner', 'person:b', 'x')", *all))
        assertEquals(listOf(a), credited("INSERT INTO relation_note VALUES ('person:a', 'father', 'person:alone', 'x')", a, b), "another reading")
        assertEquals(listOf(), credited(name("person:gone", "x"), *all))
        assertEquals(listOf(), credited(name("person:a", "x", "nickname"), *all), "not shown")
    }

    /** As the sources of the graph itself: also those of the rows that are not on the page yet. */
    @Test fun aTranslationInALaterRowCountsToo() {
        val graph = graph(module(text("person:z", "Xummary.")).copy(credit = credit)) {
            entity("group:g")
            for (key in 'a'..'z') {
                entity("person:$key")
                relation("person:$key", "member-of", "group:g")
            }
        }
        val page = graph.entityPage("group:g", "xx")
        assertFalse("person:z" in page.section("members").keys())
        assertEquals(creditedSource, page.sources.last())
    }

    @Test fun aModuleThatFailsIsNoSource() {
        val graph = graph(smallModule.copy(credit = credit), build = small)
        files.fs.delete(files.root / "xx.sqlite3")
        assertEquals(graph.entityPage("person:a", "en"), graph.entityPage("person:a", "xx"))
    }

    @Test fun otherLanguagesAreAsWithoutTheModule() {
        val without = KgTestGraph().apply(small).open(files, "without.sqlite3")
        val graph = graph(smallModule, build = small)
        for (lang in listOf("en", "he", "x", "xxx", "")) for (key in listOf("person:a", "person:b")) {
            assertEquals(without.entityPage(key, lang), graph.entityPage(key, lang), "$key $lang")
        }
        assertEquals(emptyList(), graph.search("Xann", emptySet(), "en", 10))
    }

    @Test fun theModuleComesBeforeTheGraphAndTheLanguageBeforeEnglish() {
        val graph = graph(module(name("person:a", "of the module"))) {
            for (key in listOf("a", "b", "c")) entity("person:$key", "$key in English")
            for (key in listOf("a", "b")) name("person:$key", "$key of the graph", lang = "xx")
            name("person:a", "a of the region", lang = "xx-YY")
        }
        assertEquals(listOf("of the module", "b of the graph", "c in English"),
            listOf("a", "b", "c").map { graph.nameOf("person:$it", "xx-YY") })
    }

    /** An alias is no display name. */
    @Test fun anAliasAloneIsAnAliasOnly() {
        val graph = graph(module(name("person:a", "Xannie", "alias")), build = small)
        val a = graph.entityPage("person:a", "xx")
        assertEquals("Ann", a.name)
        assertEquals(listOf("Xannie"), a.aliases.map { it.name })
    }

    @Test fun rowsInTheOrderOfNamesAreInThatOfTheTranslatedOnes() {
        val graph = graph(module(name("person:b", "Zorro"), name("person:c", "Aaron"))) {
            for (key in listOf("e", "b", "c", "d")) entity("person:$key")
            for (key in listOf("b", "c", "d")) relation("person:e", "partner", "person:$key")
        }
        fun partners(lang: String) = graph.entityPage("person:e", lang).section("family.partners").keys()
        assertEquals(listOf<String?>("person:c", "person:d", "person:b"), partners("xx"))
        assertEquals(listOf<String?>("person:b", "person:c", "person:d"), partners("en"))
    }

    @Test fun rowsForWhatTheGraphDoesNotHaveAreIgnored() {
        val graph = graph(module(
            name("person:gone", "Xone"), name("person:a", "Xann"), text("person:gone", "Gone."),
            "INSERT INTO relation_note VALUES ('person:a', 'partner', 'person:gone', 'x'), ('person:b', 'partner', 'person:a', 'x'), " +
                "('person:a', 'father', 'person:b', 'x')",
        ), build = small)
        assertEquals(KgPage.NotFound("entity/person:gone"), graph.page(KgKey.Entity("person:gone"), "xx"))
        assertEquals(listOf("person:a"), graph.search("x", emptySet(), "xx", 10).map { it.key })
        assertEquals("A note.", graph.entityPage("person:a", "xx").section("family.partners")!!.items.single().note)
    }

    @Test fun searchFindsBothTheTranslatedNamesAndTheOthers() {
        val graph = graph(smallModule, build = small)
        fun found(query: String, lang: String = "xx-YY") = graph.search(query, emptySet(), lang, 10).map { it.key to it.name }
        for (query in listOf("xann", "Xannie", "xold", "ann", "old")) assertEquals(listOf("person:a" to "Xann"), found(query), query)
        assertEquals(emptyList(), found("other"), "a name of an unknown kind")
        assertEquals(listOf("person:b" to "Ben", "person:a" to "Xann"), found(""))
    }

    @Test fun theLanguageOfAnAliasIsATag() {
        val path = files.languageDatabase("xx.sqlite3", mapOf("lang" to "xx_YY"), sql = listOf(name("person:a", "Xannie", "alias")))
        assertEquals("xx-YY", graph(addon(path, "xx_YY"), build = small).entityPage("person:a", "xx-YY").aliases.single().lang)
    }

    /** Each of them credits the module only when it shows something from it. */
    @Test fun theViewsAreTranslatedAndCreditTheModule() {
        val build: KgTestGraph.() -> Unit = {
            small()
            relation("person:b", "father", "person:a", certainty = "alternative", note = "Some say so.", source = 8)
            entity("place:p", "Place"); location("place:p", 900, "Hill", lat = 1, lon = 2); location("place:p", 100, "Valley", lat = 3, lon = 4)
            entity("event:e", "Event"); time("event:e", 1); relation("event:e", "participant", "person:a")
        }
        val meta = mapOf<String, String?>("features" to "locations,routes,times")
        fun graph(vararg sql: String): KnowledgeGraph {
            val number = files.fs.list(files.root).size
            val module = module(*sql, file = "module$number.sqlite3").copy(credit = credit)
            return KgTestGraph().apply(build).open(files, "graph$number.sqlite3", meta, listOf(module))
        }
        val tree = KgKey.Tree("person:a")
        val map = KgKey.Map(KgScope.Entity("place:p"))
        val timeline = KgKey.Timeline(KgScope.Entity("person:a"))
        fun credited(sql: String) = graph(sql).let { graph -> listOf(tree, map, timeline).filter { creditedSource in graph.sources(it) } }
        assertEquals(listOf<KgKey>(tree, timeline), credited(name("person:a", "Xann")))
        assertEquals(listOf<KgKey>(tree), credited(text("person:b", "Xof Ben.")))
        assertEquals(listOf<KgKey>(tree), credited("INSERT INTO relation_note VALUES ('person:b', 'father', 'person:a', 'Xome say so.')"))
        assertEquals(listOf<KgKey>(map), credited("INSERT INTO label VALUES ('place:p', 3, 4, 'Xvalley')"))
        assertEquals(listOf<KgKey>(timeline), credited(name("event:e", "Xevent")))
        assertEquals(emptyList(), credited(name("person:unknown", "X") + ", ('place:p', 'alias', 'X')"))

        val graph = graph(
            name("person:a", "Xann"), name("event:e", "Xevent"), "INSERT INTO label VALUES ('place:p', 3, 4, 'Xvalley')",
            "INSERT INTO relation_note VALUES ('person:b', 'father', 'person:a', 'Xome say so.')",
        )
        val people = graph.tree("person:a", 1, 1, true, "xx") as KgPage.Tree
        assertEquals(listOf("Xann", "Ben") to listOf("A note.", "Xome say so."), people.run { this.people.map { it.ref.name } to notes })
        assertEquals("Hill" to "Xvalley", (graph.page(map, "xx") as KgPage.Map).markers.single().run { label to candidates.single().label })
        assertEquals(listOf("Xevent"), graph.timelineRows(KgScope.All, 0, 5, "xx").map { it.ref.name })
    }

    /** Two candidates can have the same name. */
    @Test fun aLabelIsThatOfThePositionWithItsCoordinates() {
        val graph = graph(module(
            "INSERT INTO label VALUES ('place:p', 1.25, 2.5, 'Xhill'), ('place:p', 9, 9, 'nowhere'), ('place:q', 3, 4, 'other place'), " +
                "('place:p', 5, 6, '')",
        )) {
            entity("place:p")
            location("place:p", 900, "Hill", lat = 1.25, lon = 2.5)
            location("place:p", 800, "Hill", lat = 3, lon = 4)
            location("place:p", 700, "Valley", lat = 5, lon = 6)
        }
        fun labels(lang: String) = graph.entityPage("place:p", lang).section("locations")!!.items.map { it.label }
        assertEquals(listOf<String?>("Xhill", "Hill", "Valley"), labels("xx"))
        assertEquals(listOf<String?>("Hill", "Hill", "Valley"), labels("en"))
    }

    @Test fun theModuleOfTheTagIsUsedElseThatOfTheLanguage() {
        fun named(lang: String) = module(name("person:a", lang), lang = lang)
        val graph = graph(named("xx"), named("xx-YY"), named("zz"), build = small)
        val wanted = mapOf("xx" to "xx", "xx-YY" to "xx-YY", "xx-QQ" to "xx", "XX-yy" to "xx-YY", "xx_YY" to "xx-YY", "zz-Hans-ZZ" to "zz",
            "x" to "Ann", "xxx" to "Ann", "qq" to "Ann")
        assertEquals(wanted, wanted.mapValues { (lang, _) -> graph.nameOf("person:a", lang) })
    }

    /** A tag is made shorter by one part at a time. */
    @Test fun theModuleOfTheScriptComesBeforeThatOfTheLanguage() {
        fun named(lang: String) = module(name("person:a", lang), lang = lang)
        val graph = graph(named("zh"), named("zh-Hant"), named("sr-Latn"), build = small)
        val wanted = mapOf("zh-Hant-TW" to "zh-Hant", "zh_hant_TW" to "zh-Hant", "zh-Hant" to "zh-Hant", "zh-Hans-CN" to "zh", "zh-TW" to "zh",
            "zh" to "zh", "zh-Hant-TW-u-ca-roc" to "zh-Hant", "sr-Latn-RS" to "sr-Latn", "sr-Cyrl-RS" to "Ann", "sr" to "Ann")
        assertEquals(wanted, wanted.mapValues { (lang, _) -> graph.nameOf("person:a", lang) })
    }

    /** As for the modules, in everything that the graph itself has in several languages. */
    @Test fun theTextsOfTheGraphInTheScriptComeBeforeThoseInTheLanguage() {
        val graph = graph {
            entity("person:a", "en")
            entity("person:b", "Ben")
            relation("person:a", "partner", "person:b", note = "en")
            for (lang in listOf("zh", "zh-Hant", "sr-Latn")) {
                name("person:a", lang, lang = lang)
                name("person:a", "$lang alias", lang = lang, kind = "alias")
                text("person:a", lang, lang = lang)
                attribute("person:a", "role", lang, lang = lang)
                insert("relation_note", 1, lang, lang)
            }
        }
        val wanted = mapOf("zh-Hant-TW" to "zh-Hant", "zh-Hans-CN" to "zh", "zh-TW" to "zh", "sr-Latn-RS" to "sr-Latn")
        for ((lang, best) in wanted) {
            val a = graph.entityPage("person:a", lang)
            assertEquals(List(5) { best }, listOf(a.name, a.aliases.single().lang, a.summary, a.facts.single().value,
                a.section("family.partners")!!.items.single().note), lang)
            assertEquals(listOf("person:a"), graph.search("$best alias", emptySet(), lang, 10).map { it.key })
        }
        assertEquals("en", graph.nameOf("person:a", "sr-Cyrl-RS"))
    }

    @Test fun aRegionIsNotUsedForTheLanguage() {
        val graph = graph(module(name("person:a", "x"), lang = "xx-YY"), build = small)
        assertEquals("Ann", graph.nameOf("person:a", "xx"))
    }

    @Test fun ofTwoModulesForALanguageTheInitialsDecideAndAnUnusableOneIsSkipped() {
        fun named(initials: String, format: String = "1") = addon(files.languageDatabase("$initials.sqlite3", mapOf("format" to format),
            sql = listOf(name("person:a", initials))), initials = initials)
        val graph = graph(named("C"), named("B"), named("A", format = "2"), build = small)
        assertEquals("B", graph.nameOf("person:a", "xx"))
    }

    @Test fun aModuleForAnotherGraphOrLanguageIsIgnored() {
        fun used(target: String, metaTarget: String?, lang: String = "xx", metaLang: String? = "xx"): Boolean {
            val number = files.fs.list(files.root).size
            val path = files.languageDatabase("$number.sqlite3", mapOf("for" to metaTarget, "lang" to metaLang), sql = listOf(name("person:a", "x")))
            return KgTestGraph().apply(small).open(files, "graph$number.sqlite3", languages = listOf(addon(path, lang, target)))
                .nameOf("person:a", lang) == "x"
        }
        assertTrue(used("Graph", "Graph"))
        assertTrue(used("GRAPH", "graph"), "initials in any letter case")
        assertTrue(used("Graph", "Graph", lang = "xx-YY", metaLang = "xx-yy"))
        assertFalse(used("Other", "Other"))
        assertFalse(used("Other", "Graph"))
        assertFalse(used("Graph", "Other"))
        assertFalse(used("Graph", null))
        assertFalse(used("Graph", "Graph", metaLang = "zz"))
        assertFalse(used("Graph", "Graph", metaLang = null))
    }

    @Test fun aModuleWithoutItsGraphDoesNothing() {
        val service = KnowledgeGraphService(languages = { listOf(smallModule) }) { emptyList() }
        assertFalse(service.refresh())
        assertEquals(KgAvailability.Absent, service.availability.value)
        assertIs<KgPage.Unavailable>(service.page(KgKey.Entity("person:a"), "xx"))
        assertEquals(emptyList(), service.search("x", emptySet(), "xx", 10))
    }

    @Test fun aFailingListOfModulesDoesNotTakeTheGraph() {
        val path = files.database("graph.sqlite3").toString()
        val service = KnowledgeGraphService(languages = { error("broken module list") }) { listOf(KnowledgeGraphAddon("Graph", path)) }
        assertTrue(service.refresh())
        assertIs<KgAvailability.Available>(service.availability.value)
    }

    /** Without waiting for the news of its removal. */
    @Test fun aModuleWhoseFileIsGoneOrDamagedIsLeftOut() {
        val module = smallModule
        val path = files.root / "xx.sqlite3"
        val bytes = files.fs.read(path) { readByteArray() }
        val graph = graph(module, build = small)
        val english = graph.entityPage("person:a", "en")
        files.fs.delete(path)
        assertEquals(english, graph.entityPage("person:a", "xx"))
        files.fs.write(path) { write(bytes, 0, bytes.size / 2) }
        assertEquals(english, graph.entityPage("person:a", "xx"))
        files.fs.write(path) { write(bytes) }
        assertEquals("Xann", graph.nameOf("person:a", "xx"))
    }

    @Test fun textsWithoutAnEndAndEmptyOnesAreNotRead() {
        val long = "hex(zeroblob(1000000))"
        val graph = graph(module(
            "INSERT INTO name VALUES ('person:a', 'primary', $long), ('person:b', 'primary', ''), ('person:a', 'alias', $long), ($long, 'alias', 'Q')",
            "INSERT INTO text VALUES ('person:a', 'summary', $long), ('person:b', 'summary', '')",
            "INSERT INTO relation_note VALUES ('person:a', 'partner', 'person:b', $long), ('person:a', $long, 'person:b', 'x')",
        ), build = small)
        for (key in listOf("person:a", "person:b")) assertEquals(graph.entityPage(key, "en"), graph.entityPage(key, "xx"), key)
        assertEquals(emptyList(), graph.search("q", emptySet(), "xx", 10))
    }

    /** As [KgDatabaseValidationTest] does for the graph itself. */
    @Test fun aFileThatIsNotAsTheFormatSaysIsRefused() {
        val tables = KgTestFiles.LANGUAGE_TABLES
        val indexes = KgTestFiles.LANGUAGE_INDEXES
        assertEquals(setOf("meta", "name", "text", "relation_note", "label"), tables.keys)
        var number = 0
        fun isUsed(
            meta: Map<String, String?> = emptyMap(), changed: Map<String, String?> = emptyMap(), sql: List<String> = emptyList(),
            made: List<String> = indexes,
        ): Boolean {
            val path = files.languageDatabase("${number++}.sqlite3", meta, tables = changed, sql = sql, indexes = made)
            return KgDatabase.open(path.toString(), schema = KgSchema.LANGUAGE) != null
        }
        fun isUsedWith(table: String, from: String, to: String): Boolean {
            val sql = tables.getValue(table)
            check(from in sql)
            return isUsed(changed = mapOf(table to sql.replace(from, to)), sql = indexes.filter { " ON $table(" in it })
        }
        assertTrue(isUsed())
        assertTrue(isUsed(mapOf("more" to "x"), sql = listOf("CREATE TABLE more (x)", "ALTER TABLE name ADD COLUMN more TEXT")))
        for (format in listOf("2", "", null)) assertFalse(isUsed(mapOf("format" to format)), "format $format")
        assertFalse(isUsed(sql = listOf("CREATE VIEW v AS SELECT 1 AS x")))
        assertFalse(isUsed(sql = listOf("CREATE TRIGGER t AFTER INSERT ON name BEGIN DELETE FROM text; END")))
        assertFalse(isUsed(sql = listOf(name("person:a", "x"), "ANALYZE")))
        for (table in tables.keys - "meta") assertFalse(isUsed(changed = mapOf(table to null)), "no $table")
        assertFalse(isUsedWith("label", ", label TEXT NOT NULL", ""))
        assertFalse(isUsedWith("text", "text TEXT NOT NULL", "text TEXT AS ('x')"))
        assertTrue(isUsedWith("text", "TEXT", "text"))
        assertFalse(isUsedWith("text", ", PRIMARY KEY (entity, kind)) WITHOUT ROWID", ")"))
        assertFalse(isUsedWith("text", "(entity, kind)", "(kind, entity)"))
        assertFalse(isUsedWith("text", "entity TEXT NOT NULL", "entity TEXT NOT NULL COLLATE NOCASE"))
        assertFalse(isUsedWith("relation_note", ", PRIMARY KEY (subject, predicate, object)) WITHOUT ROWID", ")"))
        assertFalse(isUsedWith("name", "entity TEXT", "entity INTEGER"))
        assertTrue(isUsed(made = indexes.filter { "name_entity" in it }))
        assertFalse(isUsed(made = indexes.filter { "name_entity" !in it }))
        assertFalse(isUsed(made = listOf("CREATE INDEX name_entity ON name(entity COLLATE NOCASE)")))
        // SQLite does not use an index of another collation than that of the column.
        for ((table, key) in listOf("text" to "(entity, kind)", "relation_note" to "(subject, predicate, object)")) {
            val id = key.substring(1).substringBefore(',')
            val sql = tables.getValue(table).replace("$id TEXT NOT NULL", "$id TEXT NOT NULL COLLATE NOCASE")
                .replace("PRIMARY KEY ($id", "PRIMARY KEY ($id COLLATE BINARY")
            assertFalse(isUsed(changed = mapOf(table to sql)), sql)
        }
        assertFalse(isUsed(changed = mapOf("name" to tables.getValue("name").replace("entity TEXT NOT NULL", "entity TEXT NOT NULL COLLATE NOCASE")),
            sql = listOf("CREATE INDEX name_entity ON name(entity COLLATE BINARY)")))
        assertFalse(isUsed(sql = listOf("CREATE INDEX extra ON name(kind, name, entity)")))
        assertNull(KgDatabase.open(files.database("base.sqlite3").toString(), schema = KgSchema.LANGUAGE), "a graph is no language module")
        assertNull(KgDatabase.open(files.languageDatabase("language.sqlite3").toString()), "nor the other way round")
    }
}
