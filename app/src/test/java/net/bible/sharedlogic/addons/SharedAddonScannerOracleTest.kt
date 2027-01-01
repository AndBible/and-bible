package net.bible.sharedlogic.addons

import fi.sykero.kdom.Content
import net.bible.android.control.buildPlatformBindings
import net.bible.sharedlogic.platform.AddonBackgroundImage
import net.bible.sharedlogic.platform.AddonCatalog
import net.bible.sharedlogic.platform.BackgroundImageCatalog
import org.koin.dsl.koinApplication
import org.junit.Assert.assertSame
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.service.common.AndBibleAddons
import okio.Path.Companion.toOkioPath
import org.crosswire.common.util.KUri
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.basic.AbstractBook
import org.crosswire.jsword.book.basic.DefaultBookMetaData
import org.crosswire.jsword.book.sword.processing.RawTextToXmlProcessor
import org.crosswire.jsword.passage.Key
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Oracle: [SharedAddonScanner] (used on iOS) must answer exactly like `AndBibleAddons` (Android) on the same books.
 * The book list of `AndBibleAddons` is injected through its `_addons` cache, so no installed-book registry is involved.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class SharedAddonScannerOracleTest {
    @get:Rule val folder = TemporaryFolder()

    private class Meta(initials: String, location: File, private val multi: Map<String, List<String>>, single: Map<String, String>) :
        DefaultBookMetaData(null, initials, BookCategory.AND_BIBLE) {
        init {
            setInitials(initials)
            this.location = KUri(location.toURI().toString())
            single.forEach { (k, v) -> setProperty(k, v) }
        }
        override fun getValues(key: String?): Collection<String>? = multi[key] ?: super.getValues(key)
    }

    private class StubBook(meta: Meta) : AbstractBook(meta, null) {
        override fun getOsis(key: Key?, noOpRawTextProcessor: RawTextToXmlProcessor?): List<Content> = TODO()
        override fun getGlobalKeyList(): Key = TODO()
        override fun getValidKey(name: String?): Key = TODO()
        override fun getKey(name: String?): Key = TODO()
        override fun createEmptyKeyList(): Key = TODO()
        override fun getOsisIterator(key: Key?, allowEmpty: Boolean, allowGenTitles: Boolean): MutableIterator<Content> = TODO()
        override fun contains(key: Key?): Boolean = false
        override fun getRawText(key: Key?): String = TODO()
        override fun isWritable(): Boolean = false
        override fun setRawText(key: Key?, rawData: String?) {}
        override fun setAliasKey(alias: Key?, source: Key?) {}
    }

    private fun book(
        initials: String, dir: String, plans: List<String> = emptyList(), dateBased: String? = null,
        prompts: String? = null, createPrompts: Boolean = true,
        labels: String? = null, createLabels: Boolean = true, version: String? = null,
    ): Book {
        val location = folder.newFolder(dir)
        if (prompts != null && createPrompts) File(location, prompts).also { it.parentFile.mkdirs() }.writeText("x")
        if (labels != null && createLabels) File(location, labels).also { it.parentFile.mkdirs() }.writeText("x")
        val single = buildMap {
            version?.let { put("Version", it) }
            dateBased?.let { put("AndBibleReadingPlanDateBased", it) }
            prompts?.let { put("AndBibleProvidesPrompts", it) }
        }
        val multi = buildMap {
            if (plans.isNotEmpty()) put("AndBibleProvidesReadingPlan", plans)
            labels?.let { put("AndBibleProvidesLabels", listOf(it)) }
        }
        return StubBook(Meta(initials, location, multi, single))
    }

    private val addonsField = AndBibleAddons::class.java.getDeclaredField("_addons").apply { isAccessible = true }

    private val originalAddons = addonsField.get(AndBibleAddons)

    @After fun resetAddons() = addonsField.set(AndBibleAddons, originalAddons)

    private fun inject(books: List<Book>) = addonsField.set(AndBibleAddons, books)

    @Test fun readingPlansMatchAndroid() {
        val books = listOf(
            book("A", "a", plans = listOf("one.properties", "sub/two.v2.properties"), dateBased = "True"),
            book("B", "b", plans = listOf("three.properties"), dateBased = "yes"),
            book("C", "c", plans = listOf("one.properties")), // overrides A's "one"
            book("D", "d"),
            book("E", "e", plans = listOf("lower.properties"), dateBased = "true"),
            book("F", "f", plans = listOf("upper.properties"), dateBased = "TRUE"),
            book("G", "g", plans = listOf("/abs.properties", "/dir/abs2.properties")), // Android drops the leading '/'
        )
        inject(books)
        val android = AndBibleAddons.providedReadingPlans
        val shared = SharedAddonScanner({ books }).readingPlans()
        assertEquals(setOf("one", "two.v2", "three", "lower", "upper", "abs", "abs2"), android.keys)
        assertTrue(android.getValue("lower").isDateBased && android.getValue("upper").isDateBased)
        assertEquals(android.keys, shared.keys)
        for ((code, a) in android) {
            val s = shared.getValue(code)
            assertEquals(code, a.book.initials, s.book.initials)
            assertEquals(code, a.fileName, s.fileName)
            assertEquals(code, a.isDateBased, s.isDateBased)
            assertEquals(code, a.file.toOkioPath(), s.path)
        }
        assertTrue(shared.getValue("two.v2").isDateBased)
        assertEquals("C", shared.getValue("one").book.initials)
    }

    @Test fun androidBackgroundCatalogMapsReadableModulesThroughTheRealGraph() {
        val location = folder.newFolder("background-module")
        val image = File(location, "images/paper.png").apply {
            parentFile.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        inject(listOf(
            StubBook(Meta("PaperModule", location, mapOf(
                "AndBibleProvidesBackgroundImage" to listOf("Paper display name;images/paper.png")
            ), emptyMap())),
            StubBook(Meta("MissingImage", location, mapOf(
                "AndBibleProvidesBackgroundImage" to listOf("Missing;images/missing.png")
            ), emptyMap())),
            StubBook(Meta("NotAnImage", location, emptyMap(), emptyMap())),
        ))
        val app = koinApplication { allowOverride(false); modules(buildPlatformBindings()) }
        try {
            val catalog = app.koin.get<BackgroundImageCatalog>()
            assertSame("Both interfaces must share the actual Android add-on catalog", app.koin.get<AddonCatalog>(), catalog)
            assertEquals(
                mapOf("PaperModule" to AddonBackgroundImage("Paper display name", image.toOkioPath())),
                catalog.backgroundImages,
            )
        } finally {
            app.close()
        }
    }

    @Test fun promptPacksMatchAndroid() {
        val books = listOf(
            book("A", "a", prompts = "pack.csv"),
            book("B", "b", prompts = "deep/dir/p.csv"),
            book("Missing", "m", prompts = "gone.csv", createPrompts = false),
            book("None", "n"),
            book("Abs", "x", prompts = "/lead.csv"), // Android drops the leading '/'
        )
        inject(books)
        val android = AndBibleAddons.providedPromptPacks.map { it.moduleName to it.file.path }
        val shared = SharedAddonScanner({ books }).promptPacks().map { it.moduleName to it.path }
        assertEquals(listOf("A", "B", "Abs"), android.map { it.first })
        assertEquals(android, shared)
    }

    @Test fun strongsAddonsMatchAndroid() {
        fun addon(initials: String, dir: String, path: String, create: Boolean = true, vararg single: Pair<String, String>): Book {
            val location = folder.newFolder(dir)
            if (create) File(location, path).also { it.parentFile.mkdirs() }.writeText("x")
            return StubBook(Meta(initials, location, mapOf("AndBibleProvidesStrongs" to listOf(path)), mapOf(*single)))
        }
        val target = "AndBibleStrongsFor" to "TargetBible"
        val books = listOf(
            addon("Full", "a", "and-bible/strongs.sqlite3", true, target, "Version" to "1.2"),
            addon("Short", "b", "s.db", true, target),
            addon("Missing", "m", "gone.db", false, target),
            addon("Dots", "d", "../x.db", true, target),
            addon("Link", "l", "link.db", false, target),
            addon("NoTarget", "n", "s.db"),
            book("None", "o"),
        )
        java.nio.file.Files.createSymbolicLink(File(folder.root, "l/link.db").toPath(), File(folder.root, "x.db").toPath())
        inject(books)
        val android = AndBibleAddons.providedStrongs
        assertEquals(listOf("Full", "Short", "Missing"), android.map { it.initials })
        assertEquals(listOf("1.2", "0", "0"), android.map { it.version })
        assertEquals(android, SharedAddonScanner({ books }).strongsAddons())
        assertEquals(android, net.bible.android.platform.AndroidAddonCatalog().strongsAddons)
    }

    @Test fun knowledgeGraphBasesMatchAndroid() {
        fun addon(initials: String, dir: String, path: String, create: Boolean = true): Book {
            val location = folder.newFolder(dir)
            if (create) File(location, path).also { it.parentFile.mkdirs() }.writeText("x")
            return StubBook(Meta(initials, location, mapOf("AndBibleProvidesKnowledgeGraph" to listOf(path, "second.db")), emptyMap()))
        }
        val books = listOf(
            addon("Graph", "a", "and-bible/knowledge-graph.sqlite3"),
            addon("Missing", "m", "gone.db", create = false),
            addon("Dots", "d", "../x.db"),
            addon("Link", "l", "link.db", create = false),
            book("None", "o"),
        )
        java.nio.file.Files.createSymbolicLink(File(folder.root, "l/link.db").toPath(), File(folder.root, "x.db").toPath())
        inject(books)
        val android = net.bible.android.platform.AndroidAddonCatalog()
        assertEquals(
            listOf("Graph" to "a/and-bible/knowledge-graph.sqlite3", "Missing" to "m/gone.db"),
            android.knowledgeGraphBases.map { it.initials to File(it.file).relativeTo(folder.root.canonicalFile).path },
        )
        assertEquals(SharedAddonScanner({ books }).knowledgeGraphBases(), android.knowledgeGraphBases)
        assertEquals(emptyList<Any>(), android.knowledgeGraphLanguages)
    }

    @Test fun knowledgeGraphMapsMatchAndroid() {
        fun addon(initials: String, dir: String, map: String?, create: Boolean = true): Book {
            val location = folder.newFolder(dir)
            File(location, "graph.db").writeText("x")
            if (map != null && create) File(location, map).also { it.parentFile.mkdirs() }.writeText("x")
            val values = mapOf("AndBibleProvidesKnowledgeGraph" to listOf("graph.db")) +
                if (map == null) emptyMap() else mapOf("AndBibleProvidesKnowledgeGraphMap" to listOf(map, "second.geojson"))
            return StubBook(Meta(initials, location, values, emptyMap()))
        }
        val books = listOf(
            addon("Map", "a", "and-bible/basemap.geojson"),
            addon("NoKey", "n", null),
            addon("Missing", "m", "gone.geojson", create = false),
            addon("Dots", "d", "../x.geojson"),
            addon("Link", "l", "link.geojson", create = false),
        )
        java.nio.file.Files.createSymbolicLink(File(folder.root, "l/link.geojson").toPath(), File(folder.root, "x.geojson").toPath())
        inject(books)
        val android = net.bible.android.platform.AndroidAddonCatalog().knowledgeGraphBases
        assertEquals(
            listOf("Map" to "a/and-bible/basemap.geojson", "NoKey" to null, "Missing" to "m/gone.geojson", "Dots" to null, "Link" to null),
            android.map { it.initials to it.baseMap?.let { map -> File(map).relativeTo(folder.root.canonicalFile).path } },
        )
        assertEquals(SharedAddonScanner({ books }).knowledgeGraphBases(), android)
    }

    @Test fun knowledgeGraphLanguagesMatchAndroid() {
        fun addon(initials: String, dir: String, path: String, create: Boolean = true, vararg single: Pair<String, String>): Book {
            val location = folder.newFolder(dir)
            if (create) File(location, path).also { it.parentFile.mkdirs() }.writeText("x")
            return StubBook(Meta(initials, location, mapOf("AndBibleProvidesKnowledgeGraphLanguage" to listOf(path, "second.db")), single.toMap()))
        }
        val target = "AndBibleKnowledgeGraphFor" to "Graph"
        val books = listOf(
            addon("Fi", "a", "and-bible/fi.sqlite3", true, target, "Lang" to "fi"),
            addon("Missing", "m", "gone.db", false, target, "Lang" to "pt-BR"),
            addon("Dots", "d", "../x.db", true, target, "Lang" to "fi"),
            addon("NoTarget", "n", "fi.db", true, "Lang" to "fi"),
            book("None", "o"),
        )
        inject(books)
        val android = net.bible.android.platform.AndroidAddonCatalog()
        assertEquals(
            listOf(listOf("Fi", "a/and-bible/fi.sqlite3", "fi", "Graph"), listOf("Missing", "m/gone.db", "pt-BR", "Graph")),
            android.knowledgeGraphLanguages.map {
                listOf(it.initials, File(it.file).relativeTo(folder.root.canonicalFile).path, it.lang, it.forInitials)
            },
        )
        assertEquals(SharedAddonScanner({ books }).knowledgeGraphLanguages(), android.knowledgeGraphLanguages)
    }

    @Test fun collectionsMatchAndroid() {
        val books = listOf(
            book("A", "a", labels = "db/a.sqlite3", version = "1.2"),
            book("B", "b", labels = "b.db"),
            book("Missing", "m", labels = "gone.db", createLabels = false),
            book("Dots", "d", labels = "../x.db"),
            book("None", "n"),
        )
        File(folder.root, "x.db").writeText("x")
        inject(books)
        val android = AndBibleAddons.providedCollections.map { listOf(it.moduleInitials, it.moduleName, it.version, it.file.toString()) }
        val shared = SharedAddonScanner({ books }).collections().map { listOf(it.moduleInitials, it.moduleName, it.version, it.file.toString()) }
        assertEquals(listOf("A", "B", "Missing"), android.map { it[0] })
        assertEquals(android, shared)
    }
}
