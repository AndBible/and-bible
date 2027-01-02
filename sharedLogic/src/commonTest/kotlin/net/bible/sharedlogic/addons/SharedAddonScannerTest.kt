package net.bible.sharedlogic.addons

import net.bible.sharedlogic.platform.AddonCatalog
import net.bible.sharedlogic.platform.AddonCredit
import net.bible.sharedlogic.platform.knowledgeGraphLanguageAddon
import org.crosswire.jsword.book.sword.NullBackend
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.book.sword.SwordBookMetaData
import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import net.bible.sharedlogic.platform.KnowledgeGraphLanguageAddon
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SharedAddonScannerTest {
    private val fs = FakeFileSystem()

    private fun touch(path: String) {
        val p = path.toPath()
        fs.createDirectories(p.parent!!)
        fs.write(p) { writeUtf8("x") }
    }

    @Test fun planKeyIsTheFileNameWithoutExtensionAndPathIsResolvedAgainstTheBookLocation() {
        val book = fakeAddonBook("PlanMod", "/mods/plan", plans = listOf("myplan.properties", "sub/other.v2.properties"))
        val plans = SharedAddonScanner({ listOf(book) }, fs).readingPlans()
        assertEquals(setOf("myplan", "other.v2"), plans.keys)
        assertEquals("/mods/plan/myplan.properties".toPath(), plans.getValue("myplan").path)
        assertEquals("/mods/plan/sub/other.v2.properties".toPath(), plans.getValue("other.v2").path)
        assertEquals("sub/other.v2.properties", plans.getValue("other.v2").fileName)
        assertSame(book, plans.getValue("myplan").book)
    }

    @Test fun dateBasedFlagIsCaseInsensitiveTrueAndEverythingElseIsFalse() {
        fun flag(value: String?) = SharedAddonScanner(
            { listOf(fakeAddonBook("B", "/m", plans = listOf("p.properties"), dateBased = value)) }, fs,
        ).readingPlans().getValue("p").isDateBased
        assertTrue(flag("True")); assertTrue(flag("true")); assertTrue(flag("TRUE"))
        assertFalse(flag("False")); assertFalse(flag("yes")); assertFalse(flag(null))
    }

    @Test fun theLaterBookWinsWhenTwoBooksProvideTheSameCode() {
        val a = fakeAddonBook("A", "/a", plans = listOf("same.properties"))
        val b = fakeAddonBook("B", "/b", plans = listOf("same.properties"))
        assertSame(b, SharedAddonScanner({ listOf(a, b) }, fs).readingPlans().getValue("same").book)
    }

    @Test fun booksWithoutTheProvidesPropertiesContributeNothing() {
        val plain = fakeAddonBook("Plain", "/p")
        val scanner = SharedAddonScanner({ listOf(plain) }, fs)
        assertTrue(scanner.readingPlans().isEmpty())
        assertTrue(scanner.promptPacks().isEmpty())
    }

    @Test fun promptPackPathIsResolvedAgainstTheLocationAndOnlyReadableFilesAreListed() {
        touch("/mods/ok/prompts/pack.csv")
        val ok = fakeAddonBook("Ok", "/mods/ok", prompts = "prompts/pack.csv")
        val missing = fakeAddonBook("Missing", "/mods/missing", prompts = "pack.csv")
        fs.createDirectories("/mods/dir/pack.csv".toPath()) // a directory is not a readable pack
        val dir = fakeAddonBook("Dir", "/mods/dir", prompts = "pack.csv")
        val packs = SharedAddonScanner({ listOf(ok, missing, dir) }, fs).promptPacks()
        assertEquals(listOf("Ok"), packs.map { it.moduleName })
        assertEquals("/mods/ok/prompts/pack.csv", packs.single().path)
    }

    @Test fun collectionsResolveTheDeclaredFileRejectUnsafePathsAndKeepMissingFiles() {
        touch("/mods/ok/db/manna.sqlite3")
        touch("/mods/nover/c.db")
        touch("/outside.db")
        val ok = fakeAddonBook("Manna", "/mods/ok", labels = listOf("db/manna.sqlite3", "other.db"), version = "1.2")
        val nover = fakeAddonBook("NoVer", "/mods/nover", labels = listOf("c.db"))
        val abs = fakeAddonBook("Abs", "/mods/ok", labels = listOf("/outside.db"))
        val dotdot = fakeAddonBook("Dots", "/mods/ok", labels = listOf("../../outside.db"))
        val missing = fakeAddonBook("Gone", "/mods/ok", labels = listOf("gone.db"))
        val none = fakeAddonBook("None", "/mods/ok")
        val refs = SharedAddonScanner({ listOf(ok, nover, abs, dotdot, missing, none) }, fs).collections()
        // A missing file is still listed (the reconciler then keeps the earlier import); unsafe paths are not.
        assertEquals(listOf("Manna", "NoVer", "Gone"), refs.map { it.moduleInitials })
        assertEquals("/mods/ok/gone.db".toPath(), refs[2].file)
        assertEquals("/mods/ok/db/manna.sqlite3".toPath(), refs[0].file)
        assertEquals("1.2", refs[0].version)
        assertEquals(ok.name, refs[0].moduleName)
        assertEquals("0", refs[1].version)
    }

    @Test fun strongsAddonsNameTheirTargetAndFollowThePathRuleOfCollections() {
        touch("/mods/ok/and-bible/strongs.sqlite3")
        touch("/outside.db")
        fun addon(initials: String, path: String?, target: String?, vararg extra: Pair<String, String>) = FakeAddonBook(FakeAddonMetaData(
            initials, "/mods/ok", path?.let { mapOf("AndBibleProvidesStrongs" to listOf(it)) }.orEmpty(),
            listOfNotNull(target?.let { "AndBibleStrongsFor" to it }, *extra).toMap()))
        val refs = SharedAddonScanner({ listOf(
            addon("Full", "and-bible/strongs.sqlite3", "TargetBible", "Version" to "1.2"),
            addon("Short", "and-bible/strongs.sqlite3", "TargetBible"),
            addon("Dots", "../../outside.db", "TargetBible"),
            addon("Abs", "/outside.db", "TargetBible"),
            addon("NoTarget", "and-bible/strongs.sqlite3", null),
            addon("NoFile", null, "TargetBible"),
        ) }, fs).strongsAddons()
        val file = "/mods/ok/and-bible/strongs.sqlite3".toPath()
        assertEquals(listOf(
            net.bible.sharedlogic.platform.StrongsAddonRef("Full", "TargetBible", "1.2", file),
            net.bible.sharedlogic.platform.StrongsAddonRef("Short", "TargetBible", "0", file),
        ), refs)
    }

    @Test fun knowledgeGraphBasesFollowThePathRuleOfCollections() {
        touch("/mods/ok/and-bible/knowledge-graph.sqlite3")
        touch("/outside.db")
        fs.allowSymlinks = true
        fs.createSymlink("/mods/ok/link.db".toPath(), "/outside.db".toPath())
        fun addon(initials: String, vararg paths: String) = FakeAddonBook(FakeAddonMetaData(
            initials, "/mods/ok", if (paths.isEmpty()) emptyMap() else mapOf("AndBibleProvidesKnowledgeGraph" to paths.toList()), emptyMap()))
        val scanner = SharedAddonScanner({ listOf(
            addon("Graph", "and-bible/knowledge-graph.sqlite3", "other.sqlite3"),
            addon("Gone", "gone.sqlite3"),
            addon("Dots", "../../outside.db"),
            addon("Abs", "/outside.db"),
            addon("Link", "link.db"),
            addon("NoFile"),
        ) }, fs)
        val catalog: AddonCatalog = SharedAddonCatalog(scanner, SharedPromptPackSource(scanner), SharedCollectionPackSource(scanner))
        assertEquals(listOf(
            KnowledgeGraphAddon("Graph", "/mods/ok/and-bible/knowledge-graph.sqlite3".toPath().toString()),
            KnowledgeGraphAddon("Gone", "/mods/ok/gone.sqlite3".toPath().toString()),
        ), catalog.knowledgeGraphBases)
        assertEquals(emptyList(), catalog.knowledgeGraphLanguages)
    }

    @Test fun aKnowledgeGraphMapPathFollowsThePathRuleAndNeverDropsTheGraph() {
        touch("/mods/ok/graph.db")
        touch("/mods/ok/and-bible/basemap.geojson")
        touch("/outside.geojson")
        fs.allowSymlinks = true
        fs.createSymlink("/mods/ok/link.geojson".toPath(), "/outside.geojson".toPath())
        fun addon(initials: String, vararg maps: String) = FakeAddonBook(FakeAddonMetaData(
            initials, "/mods/ok",
            mapOf("AndBibleProvidesKnowledgeGraph" to listOf("graph.db")) +
                if (maps.isEmpty()) emptyMap() else mapOf("AndBibleProvidesKnowledgeGraphMap" to maps.toList()),
            emptyMap(),
        ))
        val bases = SharedAddonScanner({ listOf(
            addon("Map", "and-bible/basemap.geojson", "other.geojson"),
            addon("NoKey"),
            addon("Gone", "gone.geojson"),
            addon("Dots", "../../outside.geojson"),
            addon("Link", "link.geojson"),
        ) }, fs).knowledgeGraphBases()
        assertEquals(listOf(
            "Map" to "/mods/ok/and-bible/basemap.geojson".toPath().toString(),
            "NoKey" to null,
            "Gone" to "/mods/ok/gone.geojson".toPath().toString(),
            "Dots" to null,
            "Link" to null,
        ), bases.map { it.initials to it.baseMap })
    }

    @Test fun knowledgeGraphLanguagesNameTheirGraphAndLanguage() {
        touch("/mods/fi/and-bible/fi.sqlite3")
        fun addon(initials: String, path: String?, target: String? = "Graph", lang: String? = "fi") = FakeAddonBook(FakeAddonMetaData(
            initials, "/mods/fi", if (path == null) emptyMap() else mapOf("AndBibleProvidesKnowledgeGraphLanguage" to listOf(path, "second.db")),
            listOfNotNull(target?.let { "AndBibleKnowledgeGraphFor" to it }, lang?.let { "Lang" to it }).toMap()))
        val scanner = SharedAddonScanner({ listOf(
            addon("Fi", "and-bible/fi.sqlite3"),
            addon("Gone", "gone.sqlite3", target = " graph ", lang = "pt-BR"),
            addon("Dots", "../outside.db"),
            addon("NoTarget", "and-bible/fi.sqlite3", target = null),
            addon("BlankTarget", "and-bible/fi.sqlite3", target = " "),
            addon("NoLang", "and-bible/fi.sqlite3", lang = null),
            addon("NoFile", null),
        ) }, fs)
        val catalog: AddonCatalog = SharedAddonCatalog(scanner, SharedPromptPackSource(scanner), SharedCollectionPackSource(scanner))
        assertEquals(listOf(
            KnowledgeGraphLanguageAddon("Fi", "/mods/fi/and-bible/fi.sqlite3".toPath().toString(), "fi", "Graph"),
            KnowledgeGraphLanguageAddon("Gone", "/mods/fi/gone.sqlite3".toPath().toString(), "pt-BR", "graph"),
        ), catalog.knowledgeGraphLanguages)
        assertEquals(emptyList(), catalog.knowledgeGraphBases)
    }

    /** The conf is anyone's text. */
    @Test fun theCreditOfAKnowledgeGraphLanguageIsThatOfItsConf() {
        touch("/mods/fi/fi.sqlite3")
        fun credit(vararg conf: Pair<String, String>) = SharedAddonScanner({ listOf(FakeAddonBook(FakeAddonMetaData(
            "Fi", "/mods/fi", mapOf("AndBibleProvidesKnowledgeGraphLanguage" to listOf("fi.sqlite3")),
            mapOf("AndBibleKnowledgeGraphFor" to "Graph", "Lang" to "fi") + conf,
        ))) }, fs).knowledgeGraphLanguages().single().credit
        assertEquals(AddonCredit("Fi", "", ""), credit())
        assertEquals(AddonCredit("Fi", "", ""), credit("Description" to " ", "DistributionLicense" to " ", "ShortCopyright" to " "))
        assertEquals(AddonCredit("Graph: Finnish", "CC BY", "Short"), credit("Description" to " Graph: Finnish ",
            "DistributionLicense" to "CC BY", "ShortCopyright" to "Short", "Copyright" to "Long"))
        assertEquals("Long", credit("ShortCopyright" to "", "Copyright" to "Long").attribution)
        val endless = "x" + "\uD83D\uDE00".repeat(100_000)
        val cut = credit("Description" to endless, "DistributionLicense" to endless, "Copyright" to endless)
        for (text in listOf(cut.title, cut.licence, cut.attribution)) {
            assertTrue(text.length in 500..2000 && endless.startsWith(text) && !text.last().isHighSurrogate(), "${text.length}")
        }
    }

    /** The metadata of an installed module has default values for some keys, a licence among them: they are not what the conf says. */
    @Test fun aCreditIsNeverADefaultValueOfTheMetadata() {
        fun credit(vararg conf: String): AddonCredit {
            val lines = listOf("[Fi]", "ModDrv=RawGenBook", "Category=And Bible", "Lang=fi",
                "AndBibleProvidesKnowledgeGraphLanguage=fi.sqlite3", "AndBibleKnowledgeGraphFor=Graph") + conf
            val book = SwordBook(SwordBookMetaData(lines.joinToString("\n").encodeToByteArray(), "fi.conf"), NullBackend())
            return book.knowledgeGraphLanguageAddon { it }!!.credit
        }
        assertEquals(AddonCredit("Fi", licence = "", attribution = ""), credit())
        assertEquals(AddonCredit("Graph: Finnish", "CC BY", "Short"),
            credit("Description=Graph: Finnish", "DistributionLicense=CC BY", "ShortCopyright=Short", "Copyright=Long"))
        assertEquals(AddonCredit("Fi", "Public Domain", "Long"), credit("DistributionLicense=Public Domain", "Copyright=Long"))
    }

    /** A thread that lists the books while one is installed must not put its old list back after the caches were cleared. */
    @Test fun aListReadBeforeTheCachesWereClearedIsNotKept() {
        var installed = listOf(fakeAddonBook("Old", "/a", plans = listOf("old.properties")))
        var onQuery = {}
        val scanner = SharedAddonScanner({ installed.also { onQuery() } }, fs)
        onQuery = {
            onQuery = {}
            installed = listOf(fakeAddonBook("New", "/a", plans = listOf("new.properties")))
            scanner.clearCaches()
        }
        scanner.readingPlans()
        assertEquals(setOf("new"), scanner.readingPlans().keys)
    }

    /** A collection module that needs a newer app (`AndBibleMinimumVersion`) is not offered by the platform's add-on filter. */
    @Test fun collectionNeedingANewerAppIsHidden() {
        touch("/mods/ok/m.db")
        touch("/mods/new/n.db")
        val ok = fakeAddonBook("Ok", "/mods/ok", labels = listOf("m.db"))
        val newer = FakeAddonBook(FakeAddonMetaData("Newer", "/mods/new", mapOf("AndBibleProvidesLabels" to listOf("n.db")),
            mapOf("AndBibleMinimumVersion" to "5000")))
        val filter = net.bible.service.sword.AndBibleAddonFilter { 1000 }
        assertEquals(listOf("Ok"), SharedAddonScanner({ listOf(ok, newer).filter { filter.test(it) } }, fs).collections().map { it.moduleInitials })
        val updated = net.bible.service.sword.AndBibleAddonFilter { 5000 }
        assertEquals(listOf("Ok", "Newer"), SharedAddonScanner({ listOf(ok, newer).filter { updated.test(it) } }, fs).collections().map { it.moduleInitials })
    }

    /** One broken conf must not take the other installed add-ons down with it. */
    @Test fun anAddonWithAMalformedMinimumVersionIsHiddenWithoutAnException() {
        val filter = net.bible.service.sword.AndBibleAddonFilter { 1000 }
        for (minimum in listOf("beta", "1.5", "", "99999999999999999999")) {
            val broken = FakeAddonBook(FakeAddonMetaData("Broken", "/mods/b", emptyMap(), mapOf("AndBibleMinimumVersion" to minimum)))
            assertEquals(false, filter.test(broken), minimum)
        }
    }

    @Test fun collectionSourceReadsLiveAndFiresReloadedFromCatalogClearCaches() {
        touch("/mods/ok/m.db")
        val scanner = SharedAddonScanner({ listOf(fakeAddonBook("M", "/mods/ok", labels = listOf("m.db"))) }, fs)
        val source = SharedCollectionPackSource(scanner)
        val catalog = SharedAddonCatalog(scanner, SharedPromptPackSource(scanner), source)
        var fired = 0
        source.reloaded.subscribe { fired++ }
        assertEquals(1, source.collections().size)
        catalog.clearCaches()
        assertEquals(1, fired)
    }

    @Test fun booksAreQueriedOnceUntilCachesAreCleared() {
        var calls = 0
        val scanner = SharedAddonScanner({ calls++; listOf(fakeAddonBook("A", "/a", plans = listOf("p.properties"))) }, fs)
        scanner.readingPlans(); scanner.readingPlans(); scanner.promptPacks()
        assertEquals(1, calls)
        scanner.clearCaches()
        scanner.readingPlans()
        assertEquals(2, calls)
    }

    @Test fun fontsAreServedFromTheSameCachedBookListAsEveryOtherView() {
        var calls = 0
        val scanner = SharedAddonScanner({ calls++; listOf(fakeAddonBook("A", "/a", plans = listOf("p.properties"))) }, fs)
        repeat(3) { scanner.fonts() }
        scanner.readingPlans()
        assertEquals(1, calls, "repeated font scans must not re-query the installed books")
        scanner.clearCaches()
        scanner.fonts()
        assertEquals(2, calls)
    }

    @Test fun catalogClearCachesRequeriesBooksAndFiresPromptReloadedOnce() {
        var installed = listOf(fakeAddonBook("A", "/a", plans = listOf("one.properties")))
        val scanner = SharedAddonScanner({ installed }, fs)
        val promptSource = SharedPromptPackSource(scanner)
        val catalog = SharedAddonCatalog(scanner, promptSource, SharedCollectionPackSource(scanner))
        var fired = 0
        promptSource.reloaded.subscribe { fired++ }
        assertEquals(setOf("one"), catalog.readingPlans.keys)

        installed = listOf(fakeAddonBook("A", "/a", plans = listOf("two.properties")))
        assertEquals(setOf("one"), catalog.readingPlans.keys) // still cached
        assertEquals(0, fired)
        catalog.clearCaches()
        assertEquals(setOf("two"), catalog.readingPlans.keys)
        assertEquals(1, fired)
    }

    @Test fun backgroundInventoryResolvesModuleTokensAndRejectsMissingFiles() {
        touch("/mods/photo/images/leaf.jpg")
        val photo = FakeAddonBook(FakeAddonMetaData("Photo", "/mods/photo",
            mapOf("AndBibleProvidesBackgroundImage" to listOf("Leaf;images/leaf.jpg", "Ignored;other.jpg")), emptyMap()))
        val missing = FakeAddonBook(FakeAddonMetaData("Missing", "/mods/missing",
            mapOf("AndBibleProvidesBackgroundImage" to listOf("Absent;none.jpg")), emptyMap()))
        val inventory = SharedAddonScanner({ listOf(photo, missing) }, fs).backgroundImages()
        assertEquals(setOf("Photo"), inventory.keys)
        assertEquals("Leaf", inventory.getValue("Photo").name)
        assertEquals("/mods/photo/images/leaf.jpg".toPath(), inventory.getValue("Photo").path)
    }

    @Test fun backgroundInventorySkipsInvalidLocationAndKeepsHealthyImages() {
        touch("/mods/healthy/leaf.png")
        val healthy = FakeAddonBook(FakeAddonMetaData("Healthy", "/mods/healthy",
            mapOf("AndBibleProvidesBackgroundImage" to listOf("Leaf;leaf.png")), emptyMap()))
        val invalid = FakeAddonBook(FakeAddonMetaData("Invalid", null,
            mapOf("AndBibleProvidesBackgroundImage" to listOf("Broken;broken.png")), emptyMap()))
        invalid.bookMetaData.location = org.crosswire.common.util.KUri("file:/bad%00path/")
        assertEquals(setOf("Healthy"), SharedAddonScanner({ listOf(invalid, healthy) }, fs).backgroundImages().keys)
    }

    @Test fun backgroundInventorySkipsInvalidStoredPathsAndKeepsHealthyImages() {
        touch("/mods/healthy/leaf.png")
        fun image(initials: String, location: String, filename: String) = FakeAddonBook(
            FakeAddonMetaData(initials, location,
                mapOf("AndBibleProvidesBackgroundImage" to listOf("Image;$filename")), emptyMap())
        )
        val healthy = image("Healthy", "/mods/healthy", "leaf.png")
        val invalid = image("Invalid", "/mods/bad", "bad\u0000.png")
        val missing = image("Missing", "/mods/missing", "absent.png")
        val unreadable = object : okio.ForwardingFileSystem(fs) {
            override fun metadataOrNull(path: okio.Path): okio.FileMetadata? {
                require('\u0000' !in path.toString()) { "Invalid stored image path" }
                return super.metadataOrNull(path)
            }
        }
        val inventory = SharedAddonScanner({ listOf(invalid, missing, healthy) }, unreadable).backgroundImages()
        assertEquals(setOf("Healthy"), inventory.keys)
    }

    @Test fun backgroundInventoryRejectsNonFileLocations() {
        touch("/mods/healthy/leaf.png")
        val metadata = FakeAddonMetaData("Remote", "/mods/healthy",
            mapOf("AndBibleProvidesBackgroundImage" to listOf("Leaf;leaf.png")), emptyMap())
        metadata.location = org.crosswire.common.util.KUri("https://example.invalid/mods/healthy")
        assertTrue(SharedAddonScanner({ listOf(FakeAddonBook(metadata)) }, fs).backgroundImages().isEmpty())
    }

    @Test fun fontCatalogRejectsMalformedMissingAndEscapingFilesAndUsesTheLastFamily() {
        touch("/mods/a/one.ttf")
        touch("/mods/b/two.ttf")
        touch("/outside.ttf")
        fs.allowSymlinks = true
        fs.createSymlink("/mods/a/link.ttf".toPath(), "/outside.ttf".toPath())
        val a = FakeAddonBook(FakeAddonMetaData("A", "/mods/a", mapOf("AndBibleProvidesFont" to listOf(
            "Study;one.ttf", "Malformed", ";one.ttf", "Missing;absent.ttf", "Outside;../../outside.ttf", "Link;link.ttf",
        )), emptyMap()))
        val b = FakeAddonBook(FakeAddonMetaData("B", "/mods/b", mapOf("AndBibleProvidesFont" to listOf("Study;two.ttf")), emptyMap()))
        var installed = listOf(a)
        val scanner = SharedAddonScanner({ installed }, fs)
        assertEquals(listOf(net.bible.sharedlogic.platform.AddonFont("A", "Study", "one.ttf", "/mods/a/one.ttf")), scanner.fonts())
        installed = listOf(a, b)
        scanner.clearCaches()
        assertEquals(listOf(net.bible.sharedlogic.platform.AddonFont("B", "Study", "two.ttf", "/mods/b/two.ttf")), scanner.fonts())
        fs.delete("/mods/b/two.ttf".toPath())
        assertEquals(listOf(net.bible.sharedlogic.platform.AddonFont("A", "Study", "one.ttf", "/mods/a/one.ttf")), scanner.fonts())
    }

    @Test fun promptPackSourceReadsTheScannerLive() {
        touch("/m/p.csv")
        val source = SharedPromptPackSource(SharedAddonScanner({ listOf(fakeAddonBook("M", "/m", prompts = "p.csv")) }, fs))
        assertEquals(listOf(net.bible.sharedlogic.platform.PromptPackRef("M", "/m/p.csv")), source.packs)
    }
}
