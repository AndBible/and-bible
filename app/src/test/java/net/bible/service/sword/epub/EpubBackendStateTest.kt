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

package net.bible.service.sword.epub

import fi.sykero.kdom.input.KdomBuilder
import fi.sykero.kdom.query.findAll
import net.bible.service.common.XmlQueries
import okio.Path.Companion.toOkioPath
import okio.buffer
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import net.bible.android.control.page.contentJson
import net.bible.service.download.doesNotExist
import net.bible.test.testCoreStrings
import net.bible.android.platform.AndroidAppEnvironment
import net.bible.android.SharedConstants
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.BibleApplication.Companion.application
import org.crosswire.jsword.book.sword.SwordBookPathJvm
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Regression tests for the crash where the reading-progress feature (added in 5.1.1105,
 * widely shipped in 5.1.1108) read *every* fragment of an EPUB via [EpubBackendState.totalCharacters].
 * When the fragment database and the optimized fragment files were out of sync — a fragment row
 * present but its `optimized/NNN.xhtml.gz` file missing — the unguarded read threw
 * FileNotFoundException and crashed the whole app on document load (i.e. on startup, since the
 * last-viewed document is restored). Reported in OSTicket #3364 and #3365.
 *
 * These build a real minimal EPUB, let [EpubBackendState] optimize it, then delete a fragment
 * file to reproduce the inconsistency and assert the reader degrades gracefully instead of throwing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class EpubBackendStateTest {
    private lateinit var epubRoot: File
    private lateinit var originalDownloadDir: File
    private val createdDbFilenames = mutableListOf<String>()
    private val ownership = EpubFixtureOwnership()

    @Before
    fun setUp() {
        originalDownloadDir = SwordBookPathJvm.getSwordDownloadDir()
        SwordBookPathJvm.setDownloadDir(SharedConstants.modulesDir)
        epubRoot = File(SharedConstants.modulesDir, "epub").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        try {
            ownership.cleanUp(epubRoot, createdDbFilenames)
        } finally {
            SwordBookPathJvm.setDownloadDir(originalDownloadDir)
        }
    }

    private fun chapterXhtml(title: String, body: String): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml">
          <head><title>$title</title></head>
          <body><p>$body</p></body>
        </html>
    """.trimIndent()

    /** Build a minimal two-chapter EPUB directory and return it. */
    internal fun buildEpub(name: String): File {
        val epubDir = File(epubRoot, name)
        File(epubDir, "META-INF").mkdirs()
        File(epubDir, "META-INF/container.xml").writeText(
            """
            <?xml version="1.0"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles>
                <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
              </rootfiles>
            </container>
            """.trimIndent()
        )
        val oebps = File(epubDir, "OEBPS").apply { mkdirs() }
        File(oebps, "content.opf").writeText(
            """
            <?xml version="1.0"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="id">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>Test Tabletalk</dc:title>
                <dc:language>en</dc:language>
              </metadata>
              <manifest>
                <item id="toc" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="ch2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine>
                <itemref idref="ch1"/>
                <itemref idref="ch2"/>
              </spine>
            </package>
            """.trimIndent()
        )
        File(oebps, "toc.ncx").writeText("""
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
              <navMap>
                <navPoint id="one" playOrder="1"><navLabel><text>Chapter One</text></navLabel><content src="ch1.xhtml"/></navPoint>
                <navPoint id="two" playOrder="2"><navLabel><text>Chapter Two</text></navLabel><content src="ch2.xhtml"/></navPoint>
              </navMap>
            </ncx>
        """.trimIndent())
        // Plain prose (no bible references) so anchor building does not need module registration.
        File(oebps, "ch1.xhtml").writeText(chapterXhtml("Chapter One", "This is the first chapter with some readable content."))
        File(oebps, "ch2.xhtml").writeText(chapterXhtml("Chapter Two", "This is the second chapter with more readable content."))
        createdDbFilenames.add("epub-${epubInitials(name)}.sqlite3")
        return epubDir
    }

    @Test
    fun startupDiscoveryRetainsEpubFilesWithoutReportingANewInstall() {
        val dir = buildEpub("issue-4036-startup.epub")
        val books = org.crosswire.jsword.book.Books.installed()
        val initials = epubInitials(dir.name)
        val origins = mutableListOf<Boolean>()
        val listener = object : org.crosswire.jsword.book.BooksListener {
            override fun bookAdded(ev: org.crosswire.jsword.book.BooksEvent) {
                if (ev.book?.initials == initials) origins += ev.startupDiscovery
            }
            override fun bookRemoved(ev: org.crosswire.jsword.book.BooksEvent) = Unit
        }
        books.addBooksListener(listener)
        fun unregister() {
            books.getBook(initials)?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
        }
        try {
            repeat(2) {
                addManuallyInstalledEpubBooks(testCoreStrings(), AndroidAppEnvironment(application), startupDiscovery = true)
                val book = books.getBook(initials)!!
                assertTrue(book.getRawText(book.epubBackend!!.state.keys.first()).contains("first chapter"))
                unregister()
            }
            addManuallyInstalledEpubBooks(testCoreStrings(), AndroidAppEnvironment(application))
            assertEquals("only startup discovery skips install semantics", listOf(true, true, false), origins)
        } finally {
            books.removeBooksListener(listener)
            unregister()
        }
    }

    private fun newState(dir: File) = openState(dir)

    /** Opens a state on a fixture-built EPUB directory; [tearDown] retires it before deleting its files. */
    internal fun openState(
        dir: File,
        strings: net.bible.sharedcore.platform.CoreStrings = testCoreStrings(),
        env: net.bible.sharedcore.platform.AppEnvironment = AndroidAppEnvironment(application),
    ): EpubBackendState = ownership.track(EpubBackendState(dir.toOkioPath(), strings, env))

    /** #3568: exercise the real installer optimizer with many files and references, without a private attachment. */
    @Test
    fun largeReferenceHeavyEpubOptimizesEveryChapter() = runTest {
        val dir = buildEpub("issue-3568-large")
        val oebps = File(dir, "OEBPS")
        val chapterCount = 24
        fun linksInChapter(chapter: Int) = if (chapter == 1) 8192 else 256
        val manifest = (1..chapterCount).joinToString("\n") {
            "<item id=\"ch$it\" href=\"ch$it.xhtml\" media-type=\"application/xhtml+xml\"/>"
        }
        val spine = (1..chapterCount).joinToString("\n") { "<itemref idref=\"ch$it\"/>" }
        File(oebps, "content.opf").writeText("""
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>Reference-heavy EPUB</dc:title><dc:language>en</dc:language>
              </metadata>
              <manifest>$manifest</manifest><spine>$spine</spine>
            </package>
        """.trimIndent())
        for (chapter in 1..chapterCount) {
            val next = chapter % chapterCount + 1
            val references = buildString {
                repeat(linksInChapter(chapter)) { link ->
                    append("<a href=\"ch$next.xhtml#target\" id=\"link$link\"/>")
                    append("<img src=\"images/picture.png\"/>")
                    append("<svg:image xlink:href=\"images/picture.svg\"/>")
                }
            }
            File(oebps, "ch$chapter.xhtml").writeText("""
                <html xmlns="http://www.w3.org/1999/xhtml"
                      xmlns:svg="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink">
                  <head><title>Chapter $chapter</title></head>
                  <body><p id="target">Chapter $chapter has readable prose.</p>$references<a href="https://example.org/"/></body>
                </html>
            """.trimIndent())
        }
        val state = newState(dir)
        try {
            val keys = state.keys
            assertEquals(chapterCount, keys.size)
            for (chapter in 1..chapterCount) {
                val key = requireNotNull(state.getKey("ch$chapter", "target"))
                val linksPerChapter = linksInChapter(chapter)
                val text = state.read(key)
                val doc = KdomBuilder().build("<html xmlns=\"http://www.w3.org/1999/xhtml\">$text</html>")
                val refs = doc.findAll("epubRef", xhtmlNamespace)
                assertEquals(linksPerChapter, refs.size)
                assertTrue(refs.all { it.getAttributeValue("to-key") == "ch${chapter % chapterCount + 1}" })
                assertTrue(refs.all { it.getAttributeValue("to-id") == "target" })
                assertEquals(1, doc.findAll("epubA", xhtmlNamespace).size)
                assertEquals(linksPerChapter, XmlQueries.imgs(doc.rootElement, xhtmlNamespace).count {
                    it.getAttributeValue("src") == "/epub/images/picture.png"
                })
                assertEquals(linksPerChapter, XmlQueries.svgImagesWithHref(doc.rootElement, svgNamespace, xlinkNamespace).count {
                    it.getAttributeValue("href", xlinkNamespace) == "/epub/images/picture.svg"
                })
            }
        } finally {
            state.close()
        }
    }

    @Test
    fun dotDotInContainerFullPathStillRelativizesResources() {
        val dir = buildEpub("dotdot-fullpath")
        File(dir, "sub").mkdirs()
        File(dir, "META-INF/container.xml").writeText(File(dir, "META-INF/container.xml").readText()
            .replace("OEBPS/content.opf", "sub/../OEBPS/content.opf"))
        File(dir, "OEBPS/ch1.xhtml").writeText(
            chapterXhtml("Chapter One", "Picture.").replace("</p>", "<img src=\"pic.png\"/></p>"))
        val state = newState(dir)
        // Construction optimizes (and relativizes) every chapter; it threw with an un-normalized root folder.
        assertTrue(state.read(state.keys.first()).contains("src=\"/epub/pic.png\""))
    }

    /** Issue #3591: a manifest item whose file is absent from the archive must not abort opening the book. */
    @Test
    fun manifestItemWithoutFileDoesNotCrashOpening() = runTest {
        val dir = buildEpub("issue-3591-missing-chapter")
        File(dir, "OEBPS/ch2.xhtml").delete()
        val state = newState(dir)
        assertTrue(state.read(state.keys.first()).contains("first chapter"))
        assertEquals(1, state.keys.size)
        state.tocKeys()
        state.totalCharacters()
    }

    /** Issue #3591 (original trace): a stylesheet linked by a chapter but missing on disk must be skipped. */
    /** M2 (#3998): the boundary is the whole EPUB directory, not the OPF folder; M1: openResource shares it. */
    @Test
    fun resourcesOutsideTheOpfFolderButInsideTheEpubAreServedAndSymlinksOutOfItAreRefused() = runTest {
        val dir = buildEpub("opf-subfolder-boundary")
        File(dir, "css").mkdirs()
        File(dir, "css/x.css").writeText("p { margin: 2px; }")
        File(dir, "img").mkdirs()
        File(dir, "img/pic.png").writeText("png")
        File(dir, "OEBPS/ch1.xhtml").writeText(
            chapterXhtml("Chapter One", "Styled.").replace("</head>",
                "<link rel=\"stylesheet\" type=\"text/css\" href=\"../css/x.css\"/>" +
                "<link rel=\"stylesheet\" type=\"text/css\" href=\"leak.css\"/></head>"))
        val outside = File(epubRoot, "outside-secret.css").apply { writeText("p { color: secret; }") }
        java.nio.file.Files.createSymbolicLink(File(dir, "OEBPS/leak.css").toPath(), outside.toPath())
        java.nio.file.Files.createSymbolicLink(File(dir, "OEBPS/leak.png").toPath(), outside.toPath())
        val state = newState(dir)
        val css = state.styleSheetContent(state.keys.first())
        assertTrue(css, css.contains("margin: 2px"))
        assertFalse(css, css.contains("secret"))
        assertEquals("png", state.openResource("../img/pic.png")!!.buffer().use { it.readUtf8() })
        assertNull("a symlink leaving the EPUB is refused", state.openResource("leak.png"))
        assertNull(state.openResource("missing.png"))
    }

    @Test
    fun missingStyleSheetIsSkippedWhenReadingStyles() = runTest {
        val dir = buildEpub("issue-3591-missing-css")
        File(dir, "OEBPS/ch1.xhtml").writeText(
            chapterXhtml("Chapter One", "Styled.").replace("</head>",
                "<link rel=\"stylesheet\" type=\"text/css\" href=\"present.css\"/>" +
                "<link rel=\"stylesheet\" type=\"text/css\" href=\"gone.css\"/></head>"))
        File(dir, "OEBPS/present.css").writeText("p { margin: 1px; }")
        val state = newState(dir)
        val css = state.styleSheetContent(state.keys.first())
        assertTrue(css, css.contains("margin: 1px"))
    }

    @Test
    fun manifestAndSpineAcceptMixedOpfAndNoNamespaceButExcludeForeignElements() {
        val opf = fi.sykero.kdom.Namespace.getNamespace("opf", "http://www.idpf.org/2007/opf")
        val doc = KdomBuilder().build("""
            <package xmlns="http://www.idpf.org/2007/opf" xmlns:opf="http://www.idpf.org/2007/opf" xmlns:foreign="urn:foreign">
              <manifest><item id="a"/><item xmlns="" id="b"/><foreign:item id="bad"/></manifest>
              <manifest xmlns=""><item id="c"/><opf:item id="d"/></manifest>
              <foreign:manifest><item id="bad-parent"/></foreign:manifest>
              <spine><itemref idref="a"/><itemref xmlns="" idref="b"/><foreign:itemref idref="bad"/></spine>
              <spine xmlns=""><itemref idref="c"/><opf:itemref idref="d"/></spine>
              <foreign:spine><itemref idref="bad-parent"/></foreign:spine>
            </package>
        """.trimIndent())
        assertEquals(listOf("a", "b", "c", "d"), XmlQueries.manifestItems(doc, opf).map { it.getAttributeValue("id") })
        assertEquals(listOf("a", "b", "c", "d"), XmlQueries.spineItemrefs(doc, opf).map { it.getAttributeValue("idref") })
    }

    @Test fun noNamespacePackageOptimizesSpineInOrder() {
        val dir = buildEpub("no-namespace-package")
        val opf = File(dir, "OEBPS/content.opf")
        opf.writeText(opf.readText().replace(" xmlns=\"http://www.idpf.org/2007/opf\"", ""))
        val state = newState(dir)
        assertEquals(2, state.keys.size)
        assertTrue(state.read(state.keys[0]).contains("first chapter"))
        assertTrue(state.read(state.keys[1]).contains("second chapter"))
    }

    @Test fun noNamespaceTocManifestItemIsDiscovered() = runTest {
        val dir = buildEpub("no-namespace-toc")
        val opf = File(dir, "OEBPS/content.opf")
        opf.writeText(opf.readText().replace("<manifest>", "<manifest xmlns=\"\">") )
        val toc = newState(dir).tocKeys()
        assertEquals(listOf("Chapter One", "Chapter Two"), toc.map { it.getName() })
    }

    private fun tocFixture(name: String, entries: String?): File {
        val dir = buildEpub(name)
        val opf = File(dir, "OEBPS/content.opf")
        if (entries == null) {
            opf.writeText(opf.readText().replace("<item id=\"toc\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>", ""))
        } else {
            File(dir, "OEBPS/toc.ncx").writeText("""
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap>$entries</navMap></ncx>
            """.trimIndent())
        }
        return dir
    }

    private fun navPoint(label: String, src: String) =
        "<navPoint><navLabel><text>$label</text></navLabel><content src=\"$src\"/></navPoint>"

    private suspend fun assertSpineFallback(state: EpubBackendState) {
        val toc = state.tocKeys()
        assertEquals(2, toc.size)
        assertTrue(state.read((toc[0] as net.bible.service.sword.BookAndKey).key).contains("first chapter"))
        assertTrue(state.read((toc[1] as net.bible.service.sword.BookAndKey).key).contains("second chapter"))
    }

    @Test fun absentTocFallsBackToSpineOrder() = runTest {
        val state = newState(tocFixture("toc-absent", null))
        assertSpineFallback(state)
        assertEquals(listOf("Chapter One", "Chapter Two"), state.tocKeys().map { it.getName() })
    }

    @Test fun tocBeforeRegistrationDoesNotCacheKeysWithoutTheirBook() = runTest {
        val state = newState(tocFixture("toc-registration", null))
        val before = state.tocKeys().map { it as net.bible.service.sword.BookAndKey }
        assertTrue(before.all { it.document == null })
        val book = org.crosswire.jsword.book.sword.SwordGenBook(state.getBookMetaData(), EpubBackend(state, state.getBookMetaData()))
        val books = org.crosswire.jsword.book.Books.installed()
        try {
            books.addBook(book)
            val after = state.tocKeys().map { it as net.bible.service.sword.BookAndKey }
            assertEquals(2, after.size)
            assertTrue("TOC entries must resolve their book after registration", after.all { it.document === book })
        } finally {
            books.removeBook(book)
        }
    }

    @Test fun imageOnlyLinearDocumentsRemainReachableWithoutAToc() = runTest {
        val dir = tocFixture("image-only-fallback", null)
        for (chapter in 1..2) {
            File(dir, "OEBPS/ch$chapter.xhtml").writeText(chapterXhtml("Image $chapter", "<img src=\"page$chapter.png\"/>"))
        }
        val state = newState(dir)
        val toc = state.tocKeys().map { it as net.bible.service.sword.BookAndKey }
        assertEquals(listOf("Image 1", "Image 2"), toc.map { it.getName() })
        assertTrue(state.read(toc[0].key).contains("page1.png"))
        assertTrue(state.read(toc[1].key).contains("page2.png"))
    }

    @Test fun storedChapterTitlesCollapseWhitespaceAndSeparateLineBreaks() = runTest {
        val dir = tocFixture("title-whitespace", null)
        File(dir, "OEBPS/ch1.xhtml").writeText(chapterXhtml("Ignored", "<h2>  First&#10;&#9;<span>chapter</span><br/>subtitle  </h2>Prose."))
        File(dir, "OEBPS/ch2.xhtml").writeText(chapterXhtml("  Second&#10;&#9; chapter  ", "More prose."))
        val state = newState(dir)
        assertEquals(listOf("First chapter subtitle", "Second chapter"), state.tocKeys().map { it.getName() })
        assertEquals(listOf("First chapter subtitle", "Second chapter"), state.keys.map { it.getName() })
    }

    @Test fun partialTocKeepsKnownLabelAndUsesDocumentTitleForMissingLabel() = runTest {
        val state = newState(tocFixture("toc-partial-labels", navPoint("First chapter", "ch1.xhtml")))
        assertEquals(listOf("First chapter", "Chapter Two"), state.tocKeys().map { it.getName() })
    }

    @Test fun missingDeclaredNcxFallsBackToSpineOrder() = runTest {
        val dir = buildEpub("toc-missing-file")
        assertTrue(File(dir, "OEBPS/toc.ncx").delete())
        assertSpineFallback(newState(dir))
    }

    @Test fun missingNavLabelStillAllowsSpineFallback() = runTest {
        val dir = tocFixture("toc-missing-label", "<navPoint><content src=\"ch1.xhtml\"/></navPoint>")
        val state = newState(dir)
        assertSpineFallback(state)
        assertEquals(listOf("Chapter One", "Chapter Two"), state.tocKeys().map { it.getName() })
    }

    @Test fun missingTocTargetStillAllowsSpineFallback() = runTest {
        val dir = tocFixture("toc-missing-target", "<navPoint><navLabel><text>Invalid</text></navLabel><content/></navPoint>")
        assertSpineFallback(newState(dir))
    }

    @Test fun coverOnlyTocFallsBackToSpineOrder() = runTest {
        assertSpineFallback(newState(tocFixture("toc-cover", navPoint("Cover", "cover.xhtml"))))
    }

    @Test fun partialTocFallsBackToSpineOrder() = runTest {
        assertSpineFallback(newState(tocFixture("toc-partial", navPoint("Chapter One", "ch1.xhtml"))))
    }

    @Test fun noNamespaceSpineWithEmptyNonlinearCoverAndCoverOnlyTocOpensChapters() = runTest {
        val dir = tocFixture("toc-empty-cover-mixed-spine", navPoint("Cover", "cover.xhtml"))
        val opf = File(dir, "OEBPS/content.opf")
        opf.writeText(opf.readText()
            .replace("<item id=\"ch1\"", "<item id=\"cover\" href=\"cover.xhtml\" media-type=\"application/xhtml+xml\"/><item id=\"ch1\"")
            .replace("<itemref idref=\"ch1\"/>", "<itemref xmlns=\"\" idref=\"cover\" linear=\"no\"/><itemref xmlns=\"\" idref=\"ch1\"/>")
            .replace("<itemref idref=\"ch2\"/>", "<itemref xmlns=\"\" idref=\"ch2\"/>"))
        File(dir, "OEBPS/cover.xhtml").writeText(chapterXhtml("Cover", ""))
        val state = newState(dir)
        val contents = state.tocKeys().map { state.read((it as net.bible.service.sword.BookAndKey).key) }
        val first = contents.indexOfFirst { it.contains("first chapter") }
        val second = contents.indexOfFirst { it.contains("second chapter") }
        assertTrue("both readable chapters must appear in spine order", first >= 0 && second > first)
    }

    @Test fun completeTocPreservesLabelsOrderAndAnchors() = runTest {
        val dir = tocFixture("toc-complete-anchors", navPoint("Second", "ch2.xhtml#target") + navPoint("First", "ch1.xhtml"))
        val chapter = File(dir, "OEBPS/ch2.xhtml")
        chapter.writeText(chapter.readText().replace("<p>", "<p id=\"target\">"))
        val toc = newState(dir).tocKeys().map { it as net.bible.service.sword.BookAndKey }
        assertEquals(listOf("Second", "First"), toc.map { it.getName() })
        assertEquals(listOf("target", null), toc.map { it.htmlId })
    }

    @Test fun tocKeepsLabelsAnchorsAndOrderWithUncoveredNonlinearAndTextlessItems() = runTest {
        val dir = tocFixture("toc-frontmatter", navPoint("Second", "ch2.xhtml#target") + navPoint("First", "ch1.xhtml"))
        val opf = File(dir, "OEBPS/content.opf")
        opf.writeText(opf.readText().replace("</manifest>", """
            <item id="cover" href="cover.xhtml" media-type="application/xhtml+xml"/>
            <item id="copyright" href="copyright.xhtml" media-type="application/xhtml+xml"/>
            <item id="blank" href="blank.xhtml" media-type="application/xhtml+xml"/></manifest>
        """.trimIndent()).replace("<spine>", """
            <spine><itemref idref="cover" linear="no"/><itemref idref="copyright" linear="no"/><itemref idref="blank"/>
        """.trimIndent()))
        File(dir, "OEBPS/cover.xhtml").writeText(chapterXhtml("Cover", ""))
        File(dir, "OEBPS/copyright.xhtml").writeText(chapterXhtml("Copyright", "Copyright notice."))
        File(dir, "OEBPS/blank.xhtml").writeText(chapterXhtml("Blank", ""))
        val chapter = File(dir, "OEBPS/ch2.xhtml")
        chapter.writeText(chapter.readText().replace("<p>", "<p id=\"target\">"))
        val toc = newState(dir).tocKeys().map { it as net.bible.service.sword.BookAndKey }
        assertEquals(listOf("Second", "First"), toc.map { it.getName() })
        assertEquals(listOf("target", null), toc.map { it.htmlId })
    }

    @Test fun partialTocAddsMissingChaptersWithoutReplacingExistingEntries() = runTest {
        val dir = tocFixture("toc-partial-anchored", navPoint("Second section", "ch2.xhtml#target"))
        val chapter = File(dir, "OEBPS/ch2.xhtml")
        chapter.writeText(chapter.readText().replace("<p>", "<p id=\"target\">"))
        val state = newState(dir)
        val toc = state.tocKeys().map { it as net.bible.service.sword.BookAndKey }
        assertEquals(listOf("Chapter One", "Second section"), toc.map { it.getName() })
        assertEquals(listOf(null, "target"), toc.map { it.htmlId })
        assertTrue(state.read(toc[0].key).contains("first chapter"))
    }

    @Test fun partialTocInsertsMiddleChapterAtItsSpinePosition() = runTest {
        val dir = tocFixture("toc-middle", navPoint("First", "ch1.xhtml") + navPoint("Third", "ch3.xhtml"))
        val opf = File(dir, "OEBPS/content.opf")
        opf.writeText(opf.readText()
            .replace("</manifest>", "<item id=\"ch3\" href=\"ch3.xhtml\" media-type=\"application/xhtml+xml\"/></manifest>")
            .replace("</spine>", "<itemref idref=\"ch3\"/></spine>"))
        File(dir, "OEBPS/ch3.xhtml").writeText(chapterXhtml("Chapter Three", "Third chapter prose."))
        assertEquals(listOf("First", "Chapter Two", "Third"), newState(dir).tocKeys().map { it.getName() })
    }

    @Test fun repeatedSpineDocumentIsListedOnce() = runTest {
        val dir = tocFixture("toc-repeated-spine", null)
        val opf = File(dir, "OEBPS/content.opf")
        opf.writeText(opf.readText().replace("</spine>", "<itemref idref=\"ch1\"/></spine>"))
        assertEquals(listOf("Chapter One", "Chapter Two"), newState(dir).tocKeys().map { it.getName() })
    }

    @Test fun legacyFragmentsKeepNavigationWithoutReadingTheirFiles() = runTest {
        val dir = tocFixture("legacy-navigation", null)
        val initial = newState(dir)
        val path = application.getDatabasePath(initial.appDbFilename).absolutePath
        initial.close()
        net.bible.service.db.openSqlite(path).use { db ->
            db.prepare("ALTER TABLE EpubFragment DROP COLUMN title").use { it.step() }
            db.prepare("ALTER TABLE EpubFragment DROP COLUMN hasText").use { it.step() }
            db.prepare("PRAGMA user_version=2").use { it.step() }
        }
        File(dir, "optimized").listFiles()!!.filter { it.name.endsWith(".xhtml.gz") }.forEach { it.writeText("corrupt") }
        val state = newState(dir)
        assertEquals(2, state.tocKeys().size)
        assertTrue(state.tocKeys().all { it.getName() == testCoreStrings().namelessTitle })
    }

    @Test fun fallbackListsSplitSpineDocumentOnceAtItsFirstFragment() = runTest {
        val dir = tocFixture("toc-split", null)
        File(dir, "OEBPS/ch1.xhtml").writeText("""
            <html xmlns="http://www.w3.org/1999/xhtml"><head><title>Long chapter</title></head><body>
            ${(1..1200).joinToString("") { "<p id=\"paragraph-$it\">Short paragraph $it.</p>" }}
            </body></html>
        """.trimIndent())
        val state = newState(dir)
        assertTrue("fixture must actually split a chapter", state.keys.size > 2)
        val toc = state.tocKeys().map { it as net.bible.service.sword.BookAndKey }
        assertEquals(2, toc.size)
        assertEquals(state.keys.first().getOsisRef(), toc.first().key.getOsisRef())
        assertEquals(listOf("Long chapter", "Chapter Two"), toc.map { it.getName() })
    }

    @Test fun fallbackTitleSurvivesReopeningAndGetKeyUsesTheSameTitle() = runTest {
        val dir = tocFixture("toc-title", null)
        File(dir, "OEBPS/ch1.xhtml").writeText("""
            <html xmlns="http://www.w3.org/1999/xhtml"><head><title> </title></head>
            <body><h2>A real heading</h2><p>Readable prose.</p></body></html>
        """.trimIndent())
        File(dir, "OEBPS/ch2.xhtml").writeText(chapterXhtml("", "Readable prose without a heading."))
        newState(dir).close()
        val state = newState(dir)
        val names = listOf("A real heading", testCoreStrings().namelessTitle)
        assertEquals(names, state.tocKeys().map { it.getName() })
        assertEquals(names, listOf(state.getKey("ch1", "")!!.getName(), state.getKey("ch2", "")!!.getName()))
    }

    @Test fun headingIsPreferredOverBookWideTitleAndKeysNeverReadFragments() = runTest {
        val dir = tocFixture("stored-titles", null)
        File(dir, "OEBPS/ch1.xhtml").writeText(chapterXhtml("Test Tabletalk", "<h2>Chapter heading</h2>Readable prose."))
        File(dir, "OEBPS/ch2.xhtml").writeText(chapterXhtml("Test Tabletalk", "Second chapter prose."))
        val first = newState(dir)
        first.close()
        File(dir, "optimized").listFiles()!!.filter { it.name.endsWith(".xhtml.gz") }.forEach {
            it.writeText("corrupt fragment")
        }
        val state = newState(dir)
        val expected = listOf("Chapter heading", testCoreStrings().namelessTitle)
        assertEquals(expected, state.keys.map { it.getName() })
        assertEquals(expected, state.tocKeys().map { it.getName() })
        assertEquals("Chapter heading", state.getKey("ch1", "")!!.getName())
    }

    @Test fun headingIsPreferredOverDistinctDocumentTitle() = runTest {
        val dir = tocFixture("heading-over-title", null)
        File(dir, "OEBPS/ch1.xhtml").writeText(chapterXhtml("Document title", "<h2>Body heading</h2>Readable prose."))
        assertEquals("Body heading", newState(dir).tocKeys().first().getName())
    }

    @Test fun corruptInstalledGzipDoesNotReplaceAValidOpenAppDatabase() {
        val dir = buildEpub("corrupt-gzip-valid-db")
        val first = newState(dir)
        val gzip = File(dir, "optimized.sqlite3.gz")
        gzip.writeText("not gzip")
        val state = newState(dir)
        assertEquals(2, state.keys.size)
        assertTrue(state.read(state.keys.first()).contains("first chapter"))
        assertTrue(first.read(first.keys.first()).contains("first chapter"))
        assertTrue(dir.exists())
    }

    @Test fun corruptInstalledGzipWithoutAppDatabaseNeverDeletesTheBook() {
        val dir = buildEpub("corrupt-gzip-no-db")
        newState(dir).close()
        application.deleteDatabase("epub-${epubInitials(dir.name)}.sqlite3")
        File(dir, "optimized.sqlite3.gz").writeText("not gzip")
        runCatching { addEpubBook(dir.toOkioPath(), testCoreStrings(), AndroidAppEnvironment(application)) }
        assertTrue("read failures must not delete installed books", dir.exists())
        assertTrue(File(dir, "optimized").isDirectory)
    }

    @Test fun reopeningUnchangedInstalledGzPreservesDerivedCharacterCache() = runTest {
        val dir = buildEpub("gz-preserves-meta")
        val first = newState(dir)
        assertEquals(107, first.totalCharacters())
        val filename = first.appDbFilename
        first.close()
        newState(dir)
        val db = getEpubDatabase(filename)
        try {
            assertEquals("derived text count must survive reopening the same installed book", 107, db.epubDao().getMeta()?.totalCharacters)
        } finally {
            db.close()
        }
    }

    @Test fun reinstallDropsStaleAppDatabaseBeforeUsingNewOptimization() = runTest {
        val name = "reinstall-stale-cache"
        val dir = buildEpub(name)
        val old = newState(dir)
        old.close()
        val archive = epubArchive(name, "quartz")
        try {
            assertTrue(committer().commitEpub(archive, name))
            val book = org.crosswire.jsword.book.Books.installed().getBook(epubInitials(name))!!
            val replacement = book.epubBackend!!.state
            assertTrue(replacement.keys.all { replacement.read(it).isNotEmpty() })
            assertTrue(replacement.read(replacement.keys.first()).contains("quartz"))
            assertFalse(replacement.read(replacement.keys.first()).contains("first chapter"))
        } finally {
            archive.delete()
        }
    }

    @Test fun opfQueriesIgnoreNestedAndForeignPackages() {
        val ns = fi.sykero.kdom.Namespace.getNamespace("opf", "http://www.idpf.org/2007/opf")
        val doc = KdomBuilder().build("""
            <package xmlns="${ns.uri}" xmlns:f="urn:foreign">
              <manifest><item id="good"/><manifest><item id="nested"/></manifest></manifest>
              <spine><itemref idref="good"/></spine>
              <metadata><manifest><item id="metadata"/></manifest><spine><itemref idref="metadata"/></spine></metadata>
              <f:package><manifest><item id="foreign"/></manifest></f:package>
            </package>
        """.trimIndent())
        assertEquals(listOf("good"), XmlQueries.manifestItems(doc, ns).map { it.getAttributeValue("id") })
        assertEquals(listOf("good"), XmlQueries.spineItemrefs(doc, ns).map { it.getAttributeValue("idref") })
        val foreign = KdomBuilder().build("""<package xmlns="urn:foreign"><manifest xmlns="${ns.uri}"><item id="bad"/></manifest></package>""")
        assertTrue(XmlQueries.manifestItems(foreign, ns).isEmpty())
    }

    @Test fun installedEmptyOptimizationWithSourcesIsRebuilt() {
        val dir = buildEpub("empty-optimized-recovery")
        val opf = File(dir, "OEBPS/content.opf")
        val original = opf.readText()
        opf.writeText(original.replace("<itemref idref=\"ch1\"/>", "").replace("<itemref idref=\"ch2\"/>", ""))
        val broken = newState(dir)
        assertTrue(broken.keys.isEmpty())
        broken.close()
        assertTrue(File(dir, "OEBPS/ch1.xhtml").exists())
        opf.writeText(original)
        val repaired = newState(dir)
        assertEquals(2, repaired.keys.size)
        assertTrue(repaired.read(repaired.keys[0]).contains("first chapter"))
        assertTrue(repaired.read(repaired.keys[1]).contains("second chapter"))
    }

    @Test fun suspendQueriesReadGeneratedXhtmlAndToc() = runTest {
        val state = newState(buildEpub("suspend-queries"))
        // BVA text includes the sentence splitter's separator space (107, not prose length 104).
        assertEquals(107, state.totalCharacters())
        assertEquals(107, state.totalCharacters()) // cached read
        assertEquals(listOf("Chapter One", "Chapter Two"), state.tocKeys().map { it.getName() })
        assertEquals(state.keys.map { it.getOsisRef() }, state.tocKeys().map { (it as net.bible.service.sword.BookAndKey).key.getOsisRef() })
    }

    @Test
    fun indexBuildUsesAppScopeAfterCallerCancellationAndIndexesRealXhtml() = runTest {
        val state = newState(buildEpub("app-index"))
        val book = org.crosswire.jsword.book.sword.SwordGenBook(state.getBookMetaData(), EpubBackend(state, state.getBookMetaData()))
        val books = org.crosswire.jsword.book.Books.installed()
        val appJob = kotlinx.coroutines.SupervisorJob()
        val appScope = net.bible.sharedcore.platform.AppCoroutineScope(appJob + kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val callerJob = kotlinx.coroutines.Job()
        try {
            books.addBook(book)
            kotlinx.coroutines.CoroutineScope(callerJob + kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)).launch {
                net.bible.service.sword.SwordDocumentFacade.ensureIndexCreation(book, appScope)
                net.bible.service.sword.SwordDocumentFacade.ensureIndexCreation(book, appScope)
            }
            callerJob.cancel()
            assertEquals(org.crosswire.jsword.index.IndexStatus.SCHEDULED, book.indexStatus)
            advanceUntilIdle()
            appJob.children.forEach { it.join() }
            assertEquals(org.crosswire.jsword.index.IndexStatus.DONE, book.indexStatus)
            val document = net.bible.android.control.page.OsisDocument(
                net.bible.android.misc.OsisFragment(net.bible.service.sword.SwordContentFacade.readOsisFragment(book, state.keys[1], strings = net.bible.test.testCoreStrings()), state.keys[1], book),
                book, state.keys[1],
            )
            val serialized = document.contentJson()
            assertTrue(serialized.contains("'readingProgress': ${net.bible.android.control.page.ReadingProgressInfo.forEpub(state.fragmentOffset(state.keys[1]), state.bookOrdinalSpan(), 107).asJson}"))
            assertTrue(state.fragmentOffset(state.keys[1]) > 0)
            assertEquals(0, state.fragmentOffset(state.keys.first()))
            assertEquals(state.keys.first().getOsisRef(), state.getKey("ch1", "")?.getOsisRef())
            assertEquals(null, state.getKey("absent", ""))
            val hits = state.search("first")
            assertEquals(1, hits.size)
            assertEquals(state.keys.first().getOsisRef(), hits.single().key.key.getOsisRef())
            assertTrue(hits.single().text.contains("<b>first</b>"))
            state.buildSearchIndex() // existing index still reports DONE
            assertEquals(org.crosswire.jsword.index.IndexStatus.DONE, book.indexStatus)
        } finally {
            callerJob.cancel()
            appJob.cancel()
            books.removeBook(book)
        }
    }

    /** #4352: the text of an automatically linked Bible reference is part of the searchable and counted text. */
    @Test
    fun indexAndCharacterCountIncludeTextInsideBibleReferenceLinks() = runTest {
        val dir = buildEpub("reference-index")
        File(dir, "OEBPS/ch1.xhtml").writeText(chapterXhtml("Chapter One", "See Acts 8:18 when the believers came."))
        val state = newState(dir)
        assertTrue("fixture must contain a reference link", state.read(state.keys.first()).contains("<reference"))
        state.buildSearchIndex()
        listOf("Acts", "\"8:18\"").forEach { query ->
            val hit = state.search(query).single()
            val text = hit.text.replace("<b>", "").replace("</b>", "")
            assertTrue("$query: $text", text.contains("See Acts 8:18 when the believers came."))
        }
        assertEquals(
            "See Acts 8:18 when the believers came.".length +
                "This is the second chapter with more readable content.".length,
            state.totalCharacters(),
        )
    }

    /**
     * #2632: the FTS table is created before its rows are written, so table existence alone must not
     * report the index as built while the build is scheduled or running.
     */
    @Test
    fun indexIsNotReportedDoneWhileItsBuildIsScheduledOrRunning() = runTest {
        val state = newState(buildEpub("in-progress-index"))
        val seenWhileBuilding = mutableListOf<Boolean>()
        val listener = object : org.crosswire.common.progress.WorkListener {
            override fun workProgressed(ev: org.crosswire.common.progress.WorkEvent) {
                if (!ev.job.isFinished && state.getBookMetaData().indexStatus == org.crosswire.jsword.index.IndexStatus.CREATING) {
                    seenWhileBuilding += state.isIndexed
                }
            }
            override fun workStateChanged(ev: org.crosswire.common.progress.WorkEvent) = Unit
        }
        org.crosswire.common.progress.JobManager.addWorkListener(listener)
        try {
            state.buildSearchIndex()
        } finally {
            org.crosswire.common.progress.JobManager.removeWorkListener(listener)
        }
        assertTrue("the build must have reported progress", seenWhileBuilding.isNotEmpty())
        assertEquals(listOf(false), seenWhileBuilding.distinct())
        assertTrue(state.isIndexed)

        // A queued rebuild over an existing table is not a finished index either.
        state.getBookMetaData().indexStatus = org.crosswire.jsword.index.IndexStatus.SCHEDULED
        assertFalse(state.isIndexed)
        state.getBookMetaData().indexStatus = org.crosswire.jsword.index.IndexStatus.DONE
        assertTrue(state.isIndexed)
    }

    /**
     * #3876: a process killed after the FTS table was created but before it was filled left a table, and table
     * existence was the completion signal, so the next start reported the empty index as DONE.
     */
    @Test
    fun anIndexBuildKilledBeforeItFinishedIsUndoneAfterRestartAndIsRebuiltCleanly() = runTest {
        val dir = buildEpub("killed-index")
        newState(dir) // creates the search database file
        val searchFile = dir.walkTopDown().single { it.name.endsWith("-search.sqlite3") }
        // What a killed build leaves behind: the table created, a partial fill, no completion.
        EpubSearch(searchFile.toOkioPath()).apply { createTable(); addContent(1L, listOf(EpubSearchRow(1, "leftover partial"))); close() }

        val restarted = newState(dir)
        assertEquals(org.crosswire.jsword.index.IndexStatus.UNDONE, restarted.getBookMetaData().indexStatus)
        assertFalse(restarted.isIndexed)

        restarted.buildSearchIndex()
        assertEquals(org.crosswire.jsword.index.IndexStatus.DONE, restarted.getBookMetaData().indexStatus)
        assertEquals(1, restarted.search("first").size)
        assertEquals(0, restarted.search("leftover").size)
        assertEquals(org.crosswire.jsword.index.IndexStatus.DONE, newState(dir).getBookMetaData().indexStatus)
    }

    @Test
    fun failedIndexBuildResetsStatusForRetry() = runTest {
        val dir = buildEpub("failed-index")
        val state = newState(dir)
        optimizedDirOf(dir).listFiles { f -> f.name.endsWith(".xhtml.gz") }!!.first().writeText("not gzip")
        state.buildSearchIndex()
        assertEquals(org.crosswire.jsword.index.IndexStatus.UNDONE, state.getBookMetaData().indexStatus)
    }

    @Test
    fun cancelledIndexCannotBeReopenedAsDoneAndRetryIndexesBothChapters() = runTest {
        val dir = buildEpub("cancel-retry")
        var buildJob: kotlinx.coroutines.Job? = null
        var cancel = true
        val strings = object : net.bible.sharedcore.platform.CoreStrings by testCoreStrings() {
            override fun creatingIndexFor(name: String): String {
                if (cancel) buildJob!!.cancel()
                return name
            }
        }
        val state = openState(dir, strings)
        buildJob = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { state.buildSearchIndex() }
        try {
            buildJob.start()
            buildJob.join()
            assertFalse(state.isIndexed)
            val reopened = newState(dir)
            assertEquals(org.crosswire.jsword.index.IndexStatus.UNDONE, reopened.getBookMetaData().indexStatus)
            cancel = false
            state.buildSearchIndex()
            assertEquals(1, state.search("first").size)
            assertEquals(1, state.search("second").size)
            assertEquals(org.crosswire.jsword.index.IndexStatus.DONE, newState(dir).getBookMetaData().indexStatus)
        } finally {
            buildJob.cancel()
        }
    }

    private fun committer(strings: net.bible.sharedcore.platform.CoreStrings = testCoreStrings()) =
        net.bible.service.installzip.DefaultInstallCommitter(
            org.koin.java.KoinJavaComponent.get(net.bible.android.control.backup.BackupControl::class.java),
            strings, AndroidAppEnvironment(application),
            clearAddonCaches = { net.bible.service.common.AndBibleAddons.clearCaches() },
        )

    private fun epubArchive(name: String, token: String): File {
        val source = buildEpub("source-$name-$token")
        File(source, "OEBPS/ch1.xhtml").writeText(chapterXhtml("Chapter One", "The $token river crosses the valley."))
        return File.createTempFile("ep3-", ".epub").also { archive ->
            java.util.zip.ZipOutputStream(archive.outputStream()).use { zip ->
                source.walkTopDown().filter { it.isFile }.forEach { file ->
                    zip.putNextEntry(java.util.zip.ZipEntry(file.relativeTo(source).invariantSeparatorsPath))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            source.deleteRecursively()
            archive.deleteOnExit()
        }
    }

    private suspend fun assertReplacementContent(state: EpubBackendState, name: String) {
        assertTrue(state.read(state.keys.first()).contains("quartz"))
        assertFalse(state.read(state.keys.first()).contains("quiet"))
        state.buildSearchIndex()
        assertEquals(1, state.search("quartz").size)
        assertTrue(state.search("quiet").isEmpty())
        val disk = EpubSearch(File(epubRoot, "$name/epub-${epubInitials(name)}-search.sqlite3").toOkioPath())
        try {
            assertEquals(1, disk.search("quartz").size)
            assertTrue(disk.search("quiet").isEmpty())
        } finally {
            disk.close()
        }
    }

    @Test
    fun moduleArchiveReplacementRefreshesContentWithoutRestart() = moduleArchiveReplacement(styles = false)

    @Test
    fun moduleArchiveReplacementRefreshesStyleSheetsWithoutRestart() = moduleArchiveReplacement(styles = true)

    private fun moduleArchiveReplacement(styles: Boolean) = kotlinx.coroutines.runBlocking<Unit> {
        val name = "archive-replace-$styles.epub"
        val books = org.crosswire.jsword.book.Books.installed()
        val strings = testCoreStrings()
        val koin = org.koin.core.context.GlobalContext.get()
        val backup = net.bible.android.control.backup.BackupControl(
            dialogs = koin.get(), strings = strings, env = AndroidAppEnvironment(application),
            settings = koin.get(), windowControl = koin.get(), cloudSync = koin.get(),
            notifier = koin.get(), dirs = koin.get(),
        )
        val archives = mutableListOf<File>()
        fun archive(token: String): File {
            val source = buildEpub("source-$name-$token")
            File(source, "OEBPS/ch1.xhtml").writeText(chapterXhtml("Chapter One", "The $token river crosses the valley.")
                .replace("</head>", "<link rel=\"stylesheet\" type=\"text/css\" href=\"$token.css\"/></head>"))
            File(source, "OEBPS/$token.css").writeText("p { font-family: $token; }")
            newState(source).close()
            return File.createTempFile("epub-replacement-", ".abmd.zip").also { archive ->
                archives.add(archive)
                java.util.zip.ZipOutputStream(archive.outputStream()).use { zip ->
                    source.walkTopDown().filter { it.isFile }.forEach { file ->
                        zip.putNextEntry(java.util.zip.ZipEntry("epub/$name/${file.relativeTo(source).invariantSeparatorsPath}"))
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
                source.deleteRecursively()
            }
        }
        fun rendered(): String {
            val book = books.getBook(epubInitials(name))!!
            return xml(net.bible.service.sword.SwordContentFacade.readOsisFragment(book, book.epubBackend!!.state.keys.first(), strings))
        }
        fun css(): String {
            val book = books.getBook(epubInitials(name))!!
            val key = book.epubBackend!!.state.keys.first().getOsisRef()
            return net.bible.android.view.activity.page.BibleView.ModuleStylesAssetHandler()
                .handle("epub/${book.initials}/$key/style.css").data.use { it.readBytes().toString(Charsets.UTF_8) }
        }
        createdDbFilenames.add("epub-${epubInitials(name)}.sqlite3")
        try {
            assertTrue(backup.installModuleArchive(archive("quiet").toOkioPath(), epubInitials(name)))
            assertTrue(rendered().contains("quiet"))
            assertEquals("p { font-family: quiet; }", css())
            val page = generalBookPage().apply { onlySetCurrentDocument(books.getBook(epubInitials(name))) }
            val unsafeArchive = File.createTempFile("epub-unsafe-", ".abmd.zip").also { archives.add(it) }
            java.util.zip.ZipOutputStream(unsafeArchive.outputStream()).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("epub/$name/OEBPS/quiet.css"))
                zip.write("p { font-family: broken; }".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(java.util.zip.ZipEntry("../unsafe"))
                zip.write(byteArrayOf(1))
                zip.closeEntry()
            }
            assertFalse(backup.installModuleArchive(unsafeArchive.toOkioPath(), epubInitials(name)))
            assertTrue("failed extraction preserves the opened document", rendered().contains("quiet"))
            assertEquals("failed extraction preserves the stylesheet", "p { font-family: quiet; }", css())
            assertTrue(backup.installModuleArchive(archive("quartz").toOkioPath(), epubInitials(name)))
            assertFalse("replacement removes obsolete stylesheet files", File(epubRoot, "$name/OEBPS/quiet.css").exists())
            assertTrue("archive staging must be cleaned", SharedConstants.modulesDir.listFiles()!!.none { it.name.startsWith(".epub-install-") })
            if (styles) {
                assertEquals("replacement CSS must use the new stylesheet mapping", "p { font-family: quartz; }", css())
            } else {
                val content = rendered()
                assertTrue("replacement content must not come from the old render cache: $content", content.contains("quartz"))
                assertFalse(content.contains("quiet"))
            }
            val current = page.currentDocument!!
            assertTrue("the active page resolves the replacement", current.getRawText(current.epubBackend!!.state.keys.first()).contains("quartz"))
        } finally {
            books.getBook(epubInitials(name))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
            net.bible.service.sword.SwordContentFacade.clearCaches()
            archives.forEach { it.delete() }
        }
    }

    /**
     * A corrupt replacement must leave the working EPUB installed and readable, and must not stop a second EPUB of
     * the same archive from being published.
     */
    @Test
    fun corruptArchiveReplacementKeepsOldEpubAndStillPublishesTheNext() = kotlinx.coroutines.runBlocking<Unit> {
        val keep = "archive-keep.epub"
        val second = "archive-second.epub"
        val books = org.crosswire.jsword.book.Books.installed()
        val strings = testCoreStrings()
        val koin = org.koin.core.context.GlobalContext.get()
        val backup = net.bible.android.control.backup.BackupControl(
            dialogs = koin.get(), strings = strings, env = AndroidAppEnvironment(application),
            settings = koin.get(), windowControl = koin.get(), cloudSync = koin.get(),
            notifier = koin.get(), dirs = koin.get(),
        )
        val archives = mutableListOf<File>()
        fun goodFiles(name: String, token: String): List<Pair<String, ByteArray>> {
            val source = buildEpub("source-$name-$token")
            File(source, "OEBPS/ch1.xhtml").writeText(chapterXhtml("Chapter One", "The $token river crosses the valley."))
            newState(source).close()
            return source.walkTopDown().filter { it.isFile }
                .map { "epub/$name/${it.relativeTo(source).invariantSeparatorsPath}" to it.readBytes() }.toList()
                .also { source.deleteRecursively() }
        }
        fun archive(entries: List<Pair<String, ByteArray>>) = File.createTempFile("epub-corrupt-", ".abmd.zip").also { archive ->
            archives.add(archive)
            java.util.zip.ZipOutputStream(archive.outputStream()).use { zip ->
                for ((n, bytes) in entries) { zip.putNextEntry(java.util.zip.ZipEntry(n)); zip.write(bytes); zip.closeEntry() }
            }
        }
        fun text(name: String): String {
            val book = books.getBook(epubInitials(name))!!
            return book.getRawText(book.epubBackend!!.state.keys.first())
        }
        createdDbFilenames.add("epub-${epubInitials(keep)}.sqlite3")
        createdDbFilenames.add("epub-${epubInitials(second)}.sqlite3")
        try {
            assertTrue(backup.installModuleArchive(archive(goodFiles(keep, "quiet")).toOkioPath(), epubInitials(keep)))
            assertTrue(text(keep).contains("quiet"))
            val corrupt = listOf("epub/$keep/META-INF/container.xml" to "<not xml".toByteArray())
            assertFalse(backup.installModuleArchive(archive(corrupt + goodFiles(second, "quartz")).toOkioPath(), epubInitials(second)))
            assertTrue("the working EPUB must survive a corrupt replacement", text(keep).contains("quiet"))
            assertTrue("the next EPUB of the archive must still be published", text(second).contains("quartz"))
            assertTrue("no staging or aside trees", SharedConstants.modulesDir.listFiles()!!.none { it.name.startsWith(".epub-") })
        } finally {
            for (n in listOf(keep, second)) books.getBook(epubInitials(n))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
            net.bible.service.sword.SwordContentFacade.clearCaches()
            archives.forEach { it.delete() }
        }
    }

    /**
     * #3005 review: a module archive install cancelled before its EPUB is published must end cancelled; the per-EPUB
     * failure collection must not turn the cancellation into an ordinary install failure.
     */
    @Test
    fun cancelledArchiveInstallPropagatesTheCancellationFromTheEpubPublish() = kotlinx.coroutines.runBlocking<Unit> {
        val name = "archive-cancelled.epub"
        val koin = org.koin.core.context.GlobalContext.get()
        val backup = koin.get<net.bible.android.control.backup.BackupControl>()
        val archive = File.createTempFile("epub-cancelled-", ".abmd.zip").also { archive ->
            java.util.zip.ZipOutputStream(archive.outputStream()).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("epub/$name/META-INF/container.xml")); zip.write("<x/>".toByteArray()); zip.closeEntry()
            }
            archive.deleteOnExit()
        }
        val install = async(kotlinx.coroutines.Dispatchers.IO) {
            val self = coroutineContext[kotlinx.coroutines.Job]!!
            // Cancelled while the archive is read: the first suspension point is the EPUB publish.
            backup.extractAndRegisterModuleArchive(newSource = { self.cancel(); okio.FileSystem.SYSTEM.source(archive.toOkioPath()) })
        }
        val thrown = runCatching { install.await() }.exceptionOrNull()
        assertTrue("the install must end cancelled, got $thrown", thrown is kotlinx.coroutines.CancellationException)
        assertFalse("nothing is published", File(epubRoot, name).exists())
        assertTrue("no staging or aside trees", SharedConstants.modulesDir.listFiles()!!.none { it.name.startsWith(".epub-") })
    }

    /** #3005: a corrupt direct replacement must roll back to the working EPUB instead of deleting it first. */
    @Test
    fun corruptDirectReplacementKeepsTheOldEpub() = kotlinx.coroutines.runBlocking<Unit> {
        val name = "ep3-direct-rollback.epub"
        val books = org.crosswire.jsword.book.Books.installed()
        createdDbFilenames.add("epub-${epubInitials(name)}.sqlite3")
        val corrupt = File.createTempFile("ep3-corrupt-", ".epub").also { archive ->
            java.util.zip.ZipOutputStream(archive.outputStream()).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("META-INF/container.xml")); zip.write("<not xml".toByteArray()); zip.closeEntry()
            }
            archive.deleteOnExit()
        }
        try {
            assertTrue(committer().commitEpub(epubArchive(name, "quiet"), name))
            books.getBook(epubInitials(name))!!.epubBackend!!.state.buildSearchIndex()
            assertFalse("a corrupt replacement is reported as a failure", committer().commitEpub(corrupt, name))
            val book = books.getBook(epubInitials(name))
            assertTrue("the working EPUB must stay registered", book != null)
            assertTrue("the working EPUB must stay readable", book!!.getRawText(book.epubBackend!!.state.keys.first()).contains("quiet"))
            // #3005 review: the app database is dropped before the swap, but the optimized DB (gz) and the search
            // index live in the module folder, so the restored module keeps both.
            val state = book.epubBackend!!.state
            assertTrue("the restored EPUB keeps its search index", state.isIndexed)
            assertEquals(1, state.search("quiet").size)
            assertTrue("no staging or aside trees", SharedConstants.modulesDir.listFiles()!!.none { it.name.startsWith(".epub-") })
        } finally {
            books.getBook(epubInitials(name))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
            net.bible.service.sword.SwordContentFacade.clearCaches()
        }
    }

    /** Skips the test where read-only folders do not apply (e.g. root): `setWritable(false)` then succeeds but blocks nothing. */
    private fun assumeReadOnlyFoldersBlockWrites() {
        val probe = java.nio.file.Files.createTempDirectory("readonly-probe").toFile()
        try {
            probe.setWritable(false)
            org.junit.Assume.assumeFalse("needs a user that read-only folders apply to", File(probe, "probe").mkdir())
        } finally {
            probe.setWritable(true)
            probe.deleteRecursively()
        }
    }

    /** A successful replacement must not be rolled back if deleting the obsolete old tree fails. */
    @Test
    fun successfulReplacementCommitsBeforeOldTreeCleanup() = kotlinx.coroutines.runBlocking<Unit> {
        assumeReadOnlyFoldersBlockWrites()
        val name = "ep3-cleanup-failure.epub"
        val books = org.crosswire.jsword.book.Books.installed()
        createdDbFilenames.add("epub-${epubInitials(name)}.sqlite3")
        val listener = object : org.crosswire.jsword.book.BooksListener {
            override fun bookRemoved(ev: org.crosswire.jsword.book.BooksEvent) {}
            override fun bookAdded(ev: org.crosswire.jsword.book.BooksEvent) {
                if (ev.book?.initials != epubInitials(name)) return
                SharedConstants.modulesDir.listFiles()!!.filter { it.name.startsWith(".epub-old-") }.forEach { aside ->
                    aside.walkTopDown().filter { it.isDirectory }.forEach { check(it.setWritable(false)) }
                }
            }
        }
        try {
            assertTrue(committer().commitEpub(epubArchive(name, "quiet"), name))
            val replacement = epubArchive(name, "quartz")
            books.addBooksListener(listener)
            try {
                assertTrue(committer().commitEpub(replacement, name))
            } finally {
                books.removeBooksListener(listener)
            }
            assertTrue("cleanup left the old files on disk",
                SharedConstants.modulesDir.listFiles()!!.any { it.name.startsWith(".epub-") })
            SharedConstants.modulesDir.walkTopDown().filter { it.isDirectory }.forEach { it.setWritable(true) }
            Class.forName("net.bible.service.sword.epub.EpubReplaceKt")
                .getDeclaredMethod("sweepStaleEpubStagingDirs", okio.Path::class.java)
                .invoke(null, SharedConstants.modulesDir.toOkioPath())
            val book = books.getBook(epubInitials(name))!!
            assertTrue("the successful replacement stays readable",
                book.getRawText(book.epubBackend!!.state.keys.first()).contains("quartz"))
            assertTrue("the successful replacement stays on disk",
                File(epubRoot, "$name/optimized").listFiles()!!.isNotEmpty())
            assertTrue("no staging or aside trees", SharedConstants.modulesDir.listFiles()!!.none { it.name.startsWith(".epub-") })
        } finally {
            SharedConstants.modulesDir.walkTopDown().filter { it.isDirectory }.forEach { it.setWritable(true) }
            books.getBook(epubInitials(name))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
            SharedConstants.modulesDir.listFiles()!!.filter { it.name.startsWith(".epub-") }.forEach { it.deleteRecursively() }
            net.bible.service.sword.SwordContentFacade.clearCaches()
        }
    }

    /** #3914: neither a failed rollback nor a later startup sweep may discard the only working copy. */
    @Test
    fun failedRegistrationAndRemovalKeepTheOldEpubThroughSweep() = kotlinx.coroutines.runBlocking<Unit> {
        assumeReadOnlyFoldersBlockWrites()
        val name = "ep3-double-failure.epub"
        val books = org.crosswire.jsword.book.Books.installed()
        val dir = File(epubRoot, name)
        createdDbFilenames.add("epub-${epubInitials(name)}.sqlite3")
        val listener = object : org.crosswire.jsword.book.BooksListener {
            override fun bookRemoved(ev: org.crosswire.jsword.book.BooksEvent) {}
            override fun bookAdded(ev: org.crosswire.jsword.book.BooksEvent) {
                if (ev.book?.initials != epubInitials(name)) return
                // Fail registration after the new tree is in place. Its files cannot be deleted, and its parent
                // prevents restoreEpubAside from moving it to trash, so rollback must leave the old tree aside.
                dir.walkTopDown().filter { it.isDirectory }.forEach { check(it.setWritable(false)) }
                check(epubRoot.setWritable(false))
                throw java.io.IOException("registration failed with an unwritable module folder")
            }
        }
        try {
            assertTrue(committer().commitEpub(epubArchive(name, "quiet"), name))
            val replacement = epubArchive(name, "quartz")
            books.addBooksListener(listener)
            try {
                assertFalse("registration fails", committer().commitEpub(replacement, name))
            } finally {
                books.removeBooksListener(listener)
            }
            assertTrue("the failed delete left new files", dir.exists())
            assertEquals("the failed rollback kept the old tree aside", 1,
                SharedConstants.modulesDir.listFiles()!!.count { it.name.startsWith(".epub-old-") })

            // Sweep once while recovery still cannot move the new folder, then again after storage recovers.
            Class.forName("net.bible.service.sword.epub.EpubReplaceKt")
                .getDeclaredMethod("sweepStaleEpubStagingDirs", okio.Path::class.java)
                .invoke(null, SharedConstants.modulesDir.toOkioPath())
            assertEquals("a failed sweep must preserve the old tree for the next recovery attempt", 1,
                SharedConstants.modulesDir.listFiles()!!.count { it.name.startsWith(".epub-old-") })
            epubRoot.setWritable(true)
            dir.walkTopDown().filter { it.isDirectory }.forEach { it.setWritable(true) }
            addManuallyInstalledEpubBooks(testCoreStrings(), AndroidAppEnvironment(application))

            val book = books.getBook(epubInitials(name))
            assertTrue("startup recovers the old EPUB", book != null)
            assertTrue("the old EPUB remains readable after the sweep",
                book!!.getRawText(book.epubBackend!!.state.keys.first()).contains("quiet"))
            assertTrue("no staging or aside trees", SharedConstants.modulesDir.listFiles()!!.none { it.name.startsWith(".epub-") })
        } finally {
            epubRoot.setWritable(true)
            SharedConstants.modulesDir.walkTopDown().filter { it.isDirectory }.forEach { it.setWritable(true) }
            books.getBook(epubInitials(name))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
            SharedConstants.modulesDir.listFiles()!!.filter { it.name.startsWith(".epub-") }.forEach { it.deleteRecursively() }
            net.bible.service.sword.SwordContentFacade.clearCaches()
        }
    }

    /** #3005 review: a replacement that fails before the old module was moved aside re-registers the old module. */
    @Test
    fun replacementFailingToSetTheOldEpubAsideKeepsItRegistered() = kotlinx.coroutines.runBlocking<Unit> {
        val name = "ep3-aside-fails.epub"
        val books = org.crosswire.jsword.book.Books.installed()
        createdDbFilenames.add("epub-${epubInitials(name)}.sqlite3")
        try {
            assertTrue(committer().commitEpub(epubArchive(name, "quiet"), name))
            val replacement = epubArchive(name, "quartz")
            // The module folder cannot be renamed out of a read-only parent: the move aside fails.
            assertTrue(epubRoot.setWritable(false))
            org.junit.Assume.assumeFalse("needs a user that read-only folders apply to", File(epubRoot, "probe").mkdir())
            try {
                assertFalse("the failed replacement is reported", committer().commitEpub(replacement, name))
            } finally {
                epubRoot.setWritable(true)
            }
            val book = books.getBook(epubInitials(name))
            assertTrue("the old EPUB is registered again", book != null)
            assertTrue("the old EPUB stays readable", book!!.getRawText(book.epubBackend!!.state.keys.first()).contains("quiet"))
            assertTrue("no staging or aside trees", SharedConstants.modulesDir.listFiles()!!.none { it.name.startsWith(".epub-") })
        } finally {
            books.getBook(epubInitials(name))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
            net.bible.service.sword.SwordContentFacade.clearCaches()
        }
    }

    @Test
    fun sameNameCommitReplacesOpenedReaderAndPersistedSearchIndex() = kotlinx.coroutines.runBlocking<Unit> {
        val name = "ep3-replace.epub"
        val books = org.crosswire.jsword.book.Books.installed()
        createdDbFilenames.add("epub-${epubInitials(name)}.sqlite3")
        try {
            assertTrue(committer().commitEpub(epubArchive(name, "quiet"), name))
            val oldBook = books.getBook(epubInitials(name))!!
            val old = oldBook.epubBackend!!.state
            val page = net.bible.android.control.page.CurrentPageManager(
                org.mockito.Mockito.mock(net.bible.android.control.versification.BibleTraverser::class.java),
                org.mockito.Mockito.mock(net.bible.android.control.bookmark.BookmarkControl::class.java),
                org.mockito.Mockito.mock(net.bible.android.control.page.window.WindowControl::class.java),
            ).currentGeneralBook
            page.onlySetCurrentDocument(oldBook)
            old.buildSearchIndex()
            assertEquals(1, old.search("quiet").size)
            assertTrue(old.read(old.keys.first()).contains("quiet"))
            assertTrue(committer().commitEpub(epubArchive(name, "quartz"), name))
            val fresh = books.getBook(epubInitials(name))!!.epubBackend!!.state
            // Content is the primary contract, not merely a different object identity.
            assertTrue("active page renders replacement without restart", page.currentDocument!!.getRawText(fresh.keys.first()).contains("quartz"))
            assertReplacementContent(fresh, name)
            org.junit.Assert.assertNotSame(old, fresh)
            org.junit.Assert.assertThrows(IllegalStateException::class.java) { old.read(old.get(0)) }
        } finally {
            books.getBook(epubInitials(name))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
        }
    }

    @Test
    fun replacementWaitsForAppOwnedIndexBeforeUnlinkingFiles() = kotlinx.coroutines.runBlocking<Unit> {
        val name = "ep3-overlap.epub"
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val removed = java.util.concurrent.CountDownLatch(1)
        val strings = object : net.bible.sharedcore.platform.CoreStrings by testCoreStrings() {
            override fun creatingIndexFor(name: String): String {
                entered.countDown()
                check(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                return name
            }
        }
        val books = org.crosswire.jsword.book.Books.installed()
        val listener = object : org.crosswire.jsword.book.BooksListener {
            override fun bookAdded(ev: org.crosswire.jsword.book.BooksEvent) {}
            override fun bookRemoved(ev: org.crosswire.jsword.book.BooksEvent) { removed.countDown() }
        }
        val appJob = kotlinx.coroutines.SupervisorJob()
        val appScope = net.bible.sharedcore.platform.AppCoroutineScope(appJob + kotlinx.coroutines.Dispatchers.IO)
        var replacement: kotlinx.coroutines.Deferred<Boolean>? = null
        createdDbFilenames.add("epub-${epubInitials(name)}.sqlite3")
        try {
            assertTrue(committer(strings).commitEpub(epubArchive(name, "quiet"), name))
            val oldBook = books.getBook(epubInitials(name))!!
            val old = oldBook.epubBackend!!.state
            net.bible.service.sword.SwordDocumentFacade.ensureIndexCreation(oldBook, appScope)
            assertTrue("real app-owned build entered", entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val archive = epubArchive(name, "quartz")
            books.addBooksListener(listener)
            replacement = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                committer().commitEpub(archive, name)
            }
            assertTrue("replacement retires registered book", removed.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertFalse("replacement must wait for active producer", replacement.isCompleted)
            assertTrue("old fragments remain until producer exits", old.fragDir.toFile().listFiles()!!.isNotEmpty())
            release.countDown()
            assertTrue(replacement.await())
            appJob.children.forEach { it.join() }
            assertReplacementContent(books.getBook(epubInitials(name))!!.epubBackend!!.state, name)
            assertFalse("old producer cannot publish replacement completion", old.isIndexed)
        } finally {
            release.countDown()
            replacement?.await()
            appJob.cancel()
            appJob.join()
            books.removeBooksListener(listener)
            books.getBook(epubInitials(name))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
        }
    }

    @Test
    fun overlappingCommitAndDiscoveryCannotBypassRetiringOwner() = kotlinx.coroutines.runBlocking<Unit> {
        val name = "ep3-multiple.epub"
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val removed = java.util.concurrent.CountDownLatch(1)
        val books = org.crosswire.jsword.book.Books.installed()
        val strings = object : net.bible.sharedcore.platform.CoreStrings by testCoreStrings() {
            override fun creatingIndexFor(name: String): String {
                entered.countDown()
                check(release.await(15, java.util.concurrent.TimeUnit.SECONDS))
                return name
            }
        }
        val listener = object : org.crosswire.jsword.book.BooksListener {
            override fun bookAdded(ev: org.crosswire.jsword.book.BooksEvent) {}
            override fun bookRemoved(ev: org.crosswire.jsword.book.BooksEvent) { removed.countDown() }
        }
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val tasks = mutableListOf<kotlinx.coroutines.Job>()
        createdDbFilenames.add("epub-${epubInitials(name)}.sqlite3")
        try {
            assertTrue(committer(strings).commitEpub(epubArchive(name, "quiet"), name))
            val oldBook = books.getBook(epubInitials(name))!!
            net.bible.service.sword.SwordDocumentFacade.ensureIndexCreation(oldBook,
                net.bible.sharedcore.platform.AppCoroutineScope(scope.coroutineContext))
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val b = epubArchive(name, "quartz")
            val c = epubArchive(name, "cobalt")
            books.addBooksListener(listener)
            val first = scope.async { committer().commitEpub(b, name) }.also { tasks.add(it) }
            assertTrue(removed.await(5, java.util.concurrent.TimeUnit.SECONDS))
            // Discovery is synchronous: it must skip a module whose replacement owns the path.
            addEpubBook(File(epubRoot, name).toOkioPath(), testCoreStrings(), AndroidAppEnvironment(application))
            assertEquals("discovery must not republish retiring A", null, books.getBook(epubInitials(name)))
            val second = scope.async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                committer().commitEpub(c, name)
            }.also { tasks.add(it) }
            assertFalse("second replacement waits for first path owner", second.isCompleted)
            release.countDown()
            assertTrue(first.await())
            assertTrue(second.await())
            val final = books.getBook(epubInitials(name))!!.epubBackend!!.state
            assertTrue(final.read(final.keys.first()).contains("cobalt"))
            final.buildSearchIndex()
            assertEquals(1, final.search("cobalt").size)
            assertTrue(final.search("quiet").isEmpty())
            assertTrue(final.search("quartz").isEmpty())
        } finally {
            release.countDown()
            tasks.forEach { it.join() }
            scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
            scope.coroutineContext[kotlinx.coroutines.Job]!!.join()
            books.removeBooksListener(listener)
            books.getBook(epubInitials(name))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
        }
    }

    @Test
    fun resourceResponseRetainsOriginalBytesWhileReplacementWaitsForStreamClose() = kotlinx.coroutines.runBlocking<Unit> {
        val name = "ep3-asset.epub"
        val books = org.crosswire.jsword.book.Books.installed()
        val removed = java.util.concurrent.CountDownLatch(1)
        val listener = object : org.crosswire.jsword.book.BooksListener {
            override fun bookAdded(ev: org.crosswire.jsword.book.BooksEvent) {}
            override fun bookRemoved(ev: org.crosswire.jsword.book.BooksEvent) { removed.countDown() }
        }
        var replacement: kotlinx.coroutines.Deferred<Boolean>? = null
        var stream: java.io.InputStream? = null
        createdDbFilenames.add("epub-${epubInitials(name)}.sqlite3")
        try {
            assertTrue(committer().commitEpub(epubArchive(name, "quiet"), name))
            File(epubRoot, "$name/OEBPS/asset.txt").writeText("quiet asset")
            val response = net.bible.android.view.activity.page.BibleView.ModuleStylesAssetHandler()
                .handle("epub/${epubInitials(name)}/asset.txt")
            stream = response.data
            assertEquals('q'.code, stream.read())
            books.addBooksListener(listener)
            val b = epubArchive(name, "quartz")
            replacement = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                committer().commitEpub(b, name)
            }
            assertTrue(removed.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertFalse("replacement must retain active asset stream", replacement.isCompleted)
            assertTrue("asset must remain linked until stream closes", File(epubRoot, "$name/OEBPS/asset.txt").exists())
            assertEquals("uiet asset", stream.readBytes().toString(Charsets.UTF_8))
            stream.close()
            assertTrue(replacement.await())
        } finally {
            stream?.close()
            replacement?.await()
            books.removeBooksListener(listener)
            books.getBook(epubInitials(name))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
        }
    }

    /** A registered EPUB book whose render is held after raw read and OSIS processing, before the caller caches it. */
    private class HeldRenderBook(
        state: EpubBackendState,
        private val processed: java.util.concurrent.CountDownLatch,
        private val release: java.util.concurrent.CountDownLatch,
    ) : org.crosswire.jsword.book.sword.SwordGenBook(state.getBookMetaData(), EpubBackend(state, state.getBookMetaData())) {
        override fun getOsisIterator(key: org.crosswire.jsword.passage.Key?, allowEmpty: Boolean, allowGenTitles: Boolean): MutableIterator<fi.sykero.kdom.Content> {
            val result = super.getOsisIterator(key, allowEmpty, allowGenTitles)
            processed.countDown()
            check(release.await(15, java.util.concurrent.TimeUnit.SECONDS))
            return result
        }
    }

    private fun xml(element: fi.sykero.kdom.Element) = fi.sykero.kdom.output.XMLOutputter().outputString(element)

    @Test
    fun lateRenderOfReplacedEpubNeverPublishesIntoReplacementCache() = kotlinx.coroutines.runBlocking<Unit> {
        val name = "ep3-render-cache.epub"
        val books = org.crosswire.jsword.book.Books.installed()
        val processed = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val strings = testCoreStrings()
        val oldState = newState(buildEpub(name))
        val oldBook = HeldRenderBook(oldState, processed, release)
        val oldKey = oldState.keys.first()
        var late: kotlinx.coroutines.Deferred<fi.sykero.kdom.Element>? = null
        net.bible.service.sword.SwordContentFacade.clearCaches()
        try {
            books.addBook(oldBook)
            late = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                net.bible.service.sword.SwordContentFacade.readOsisFragment(oldBook, oldKey, strings)
            }
            assertTrue("A processed its fragment and is held before cache publication",
                processed.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(committer().commitEpub(epubArchive(name, "quartz"), name))
            val fresh = books.getBook(epubInitials(name))!!
            val freshKey = fresh.epubBackend!!.state.keys.first()
            assertEquals("same initials and key share a cache slot", oldKey.getOsisRef(), freshKey.getOsisRef())
            release.countDown()
            assertTrue("the late A caller still receives A's own content", xml(late.await()).contains("first chapter"))
            val rendered = xml(net.bible.service.sword.SwordContentFacade.readOsisFragment(fresh, freshKey, strings))
            assertFalse("B must never be served A's late result: $rendered", rendered.contains("first chapter"))
            assertTrue(rendered, rendered.contains("quartz"))
        } finally {
            release.countDown()
            runCatching { late?.await() }
            net.bible.service.sword.SwordContentFacade.clearCaches()
            books.getBook(epubInitials(name))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
        }
    }

    private fun generalBookPage() = net.bible.android.control.page.CurrentPageManager(
        org.mockito.Mockito.mock(net.bible.android.control.versification.BibleTraverser::class.java),
        org.mockito.Mockito.mock(net.bible.android.control.bookmark.BookmarkControl::class.java),
        org.mockito.Mockito.mock(net.bible.android.control.page.window.WindowControl::class.java),
    ).currentGeneralBook

    private inline fun <T> withDefaultGeneralBook(initials: String, block: () -> T): T {
        val settings: net.bible.sharedcore.platform.AppSettings = org.koin.java.KoinJavaComponent.get(net.bible.sharedcore.platform.AppSettings::class.java)
        val key = "default-${org.crosswire.jsword.book.BookCategory.GENERAL_BOOK.name}"
        val saved = settings.getString(key, null)
        settings.setString(key, initials)
        try { return block() } finally { settings.setString(key, saved) }
    }

    @Test
    fun activePageKeepsEpubThroughReplacementGapAndResolvesReplacement() = kotlinx.coroutines.runBlocking<Unit> {
        val name = "ep3-gap.epub"
        val otherName = "ep3-gap-other.epub"
        val books = org.crosswire.jsword.book.Books.installed()
        val removed = java.util.concurrent.CountDownLatch(1)
        val listener = object : org.crosswire.jsword.book.BooksListener {
            override fun bookAdded(ev: org.crosswire.jsword.book.BooksEvent) {}
            override fun bookRemoved(ev: org.crosswire.jsword.book.BooksEvent) { removed.countDown() }
        }
        var replacement: kotlinx.coroutines.Deferred<Boolean>? = null
        var stream: java.io.InputStream? = null
        createdDbFilenames.add("epub-${epubInitials(name)}.sqlite3")
        createdDbFilenames.add("epub-${epubInitials(otherName)}.sqlite3")
        try {
            assertTrue(committer().commitEpub(epubArchive(name, "quiet"), name))
            assertTrue(committer().commitEpub(epubArchive(otherName, "cobalt"), otherName))
            val other = books.getBook(epubInitials(otherName))!!
            withDefaultGeneralBook(other.initials) {
                val oldBook = books.getBook(epubInitials(name))!!
                val page = generalBookPage()
                page.onlySetCurrentDocument(oldBook)
                File(epubRoot, "$name/OEBPS/asset.txt").writeText("quiet asset")
                stream = oldBook.epubBackend!!.openResource("asset.txt")!!.buffer().inputStream()
                books.addBooksListener(listener)
                val b = epubArchive(name, "quartz")
                replacement = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                    committer().commitEpub(b, name)
                }
                assertTrue(removed.await(5, java.util.concurrent.TimeUnit.SECONDS))
                assertFalse("replacement waits for the active stream", replacement!!.isCompleted)
                // A concurrent reader during the registry gap must not adopt C permanently.
                assertEquals(epubInitials(name), page.currentDocument?.initials)
                stream!!.close()
                assertTrue(replacement!!.await())
                val fresh = books.getBook(epubInitials(name))!!
                org.junit.Assert.assertSame("active page resolves B after the gap", fresh, page.currentDocument)
                assertTrue(page.currentDocument!!.getRawText(fresh.epubBackend!!.state.keys.first()).contains("quartz"))
            }
        } finally {
            stream?.close()
            runCatching { replacement?.await() }
            books.removeBooksListener(listener)
            listOf(name, otherName).forEach { n ->
                books.getBook(epubInitials(n))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
            }
        }
    }

    /** #3357: restoring an unavailable EPUB must not silently adopt another installed EPUB. */
    @Test
    fun restoredMissingEpubKeepsItsIdentityAndShowsDownloadMessage() = kotlinx.coroutines.runBlocking<Unit> {
        val missingInitials = epubInitials("issue-3357-missing.epub")
        val otherName = "issue-3357-other.epub"
        val books = org.crosswire.jsword.book.Books.installed()
        val manager = generalBookPage().pageManager
        val window = net.bible.android.control.page.window.Window(
            net.bible.android.database.WorkspaceEntities.Window(
                workspaceId = net.bible.android.database.IdType(),
                isSynchronized = false,
                isPinMode = false,
                windowLayout = net.bible.android.database.WorkspaceEntities.WindowLayout("VISIBLE"),
            ),
            manager,
            org.mockito.Mockito.mock(net.bible.android.control.page.window.WindowRepository::class.java),
        )
        createdDbFilenames.add("epub-${epubInitials(otherName)}.sqlite3")
        try {
            assertTrue(committer().commitEpub(epubArchive(otherName, "cobalt"), otherName))
            val other = books.getBook(epubInitials(otherName))!!
            assertTrue(other is org.crosswire.jsword.book.sword.SwordGenBook)
            assertTrue(other.epubBackend != null)
            assertEquals(null, books.getBook(missingInitials))
            withDefaultGeneralBook(other.initials) {
                manager.restoreFrom(net.bible.android.database.WorkspaceEntities.PageManager(
                    windowId = window.id,
                    biblePage = net.bible.android.database.WorkspaceEntities.BiblePage(
                        null, net.bible.android.database.WorkspaceEntities.Verse("KJV", 54, 3, 16),
                    ),
                    commentaryPage = null,
                    dictionaryPage = null,
                    generalBookPage = net.bible.android.database.WorkspaceEntities.Page(missingInitials, "chapter", 0),
                    mapPage = null,
                    currentCategoryName = "GENERAL_BOOK",
                    textDisplaySettings = null,
                    jsState = null,
                ))

                repeat(3) {
                    org.junit.Assert.assertSame(manager.currentGeneralBook, manager.currentPage)
                    val page = manager.currentPage
                    assertEquals(missingInitials, page.currentDocument?.initials)
                    assertTrue(page.currentDocument?.doesNotExist == true)
                    val content = page.currentPageContent()
                    assertTrue(content is net.bible.android.control.page.ErrorDocument)
                    val error = (content as net.bible.android.control.page.ErrorDocument).asHashMap
                    val message = error["errorMessage"]!!
                    assertTrue(message, message.contains("download://?initials=$missingInitials"))
                    assertEquals("`NORMAL`", error["severity"])
                    assertEquals(missingInitials, manager.currentGeneralBook.pageEntity.document)
                }
            }
        } finally {
            window.destroy()
            books.getBook(epubInitials(otherName))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
        }
    }

    @Test
    fun permanentEpubDeletionStillFallsBackToDefaultGeneralBook() = kotlinx.coroutines.runBlocking<Unit> {
        val name = "ep3-gone.epub"
        val otherName = "ep3-gone-other.epub"
        val books = org.crosswire.jsword.book.Books.installed()
        createdDbFilenames.add("epub-${epubInitials(name)}.sqlite3")
        createdDbFilenames.add("epub-${epubInitials(otherName)}.sqlite3")
        try {
            assertTrue(committer().commitEpub(epubArchive(name, "quiet"), name))
            assertTrue(committer().commitEpub(epubArchive(otherName, "cobalt"), otherName))
            val other = books.getBook(epubInitials(otherName))!!
            withDefaultGeneralBook(other.initials) {
                val oldBook = books.getBook(epubInitials(name))!!
                val page = generalBookPage()
                page.onlySetCurrentDocument(oldBook)
                oldBook.driver!!.delete(oldBook)
                org.junit.Assert.assertSame(other, page.currentDocument)
            }
        } finally {
            listOf(name, otherName).forEach { n ->
                books.getBook(epubInitials(n))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
            }
        }
    }

    @Test
    fun cssResponseReadsOriginalBytesBeforeReplacementCanUnlink() = kotlinx.coroutines.runBlocking<Unit> {
        val name = "ep3-css.epub"
        val books = org.crosswire.jsword.book.Books.installed()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val removed = java.util.concurrent.CountDownLatch(1)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        var reader: kotlinx.coroutines.Deferred<android.webkit.WebResourceResponse>? = null
        var replacement: kotlinx.coroutines.Deferred<Boolean>? = null
        val listener = object : org.crosswire.jsword.book.BooksListener {
            override fun bookAdded(ev: org.crosswire.jsword.book.BooksEvent) {}
            override fun bookRemoved(ev: org.crosswire.jsword.book.BooksEvent) { removed.countDown() }
        }
        createdDbFilenames.add("epub-${epubInitials(name)}.sqlite3")
        try {
            assertTrue(committer().commitEpub(epubArchive(name, "quiet"), name))
            val old = books.getBook(epubInitials(name))!!.epubBackend!!.state
            File(epubRoot, "$name/OEBPS/test.css").writeText("p { font-family: quiet; }")
            val field = EpubBackendState::class.java.getDeclaredField("dao").apply { isAccessible = true }
            val dao = field.get(old) as net.bible.android.database.EpubDao
            field.set(old, object : net.bible.android.database.EpubDao by dao {
                override suspend fun styleSheets(origId: String): List<net.bible.android.database.StyleSheet> {
                    entered.countDown()
                    check(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                    return listOf(net.bible.android.database.StyleSheet(origId, "test.css"))
                }
            })
            val key = old.keys.first().getOsisRef()
            reader = scope.async {
                net.bible.android.view.activity.page.BibleView.ModuleStylesAssetHandler()
                    .handle("epub/${epubInitials(name)}/$key/style.css")
            }
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val b = epubArchive(name, "quartz")
            books.addBooksListener(listener)
            replacement = scope.async { committer().commitEpub(b, name) }
            assertTrue(removed.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertFalse(replacement.isCompleted)
            release.countDown()
            assertEquals("p { font-family: quiet; }", reader.await().data.use { it.readBytes().toString(Charsets.UTF_8) })
            assertTrue(replacement.await())
        } finally {
            release.countDown()
            reader?.await()?.data?.close()
            replacement?.await()
            scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
            scope.coroutineContext[kotlinx.coroutines.Job]!!.join()
            books.removeBooksListener(listener)
            books.getBook(epubInitials(name))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
        }
    }

    @Test
    fun driverDeleteRemovesBookOnceAndAllowsCallerCleanup() = kotlinx.coroutines.runBlocking<Unit> {
        val name = "ep3-driver-delete.epub"
        val books = org.crosswire.jsword.book.Books.installed()
        createdDbFilenames.add("epub-${epubInitials(name)}.sqlite3")
        try {
            assertTrue(committer().commitEpub(epubArchive(name, "quiet"), name))
            val book = books.getBook(epubInitials(name))!!
            book.driver!!.delete(book)
            // The caller's post-delete cleanup is reachable only if the driver returns normally.
            assertEquals(null, books.getBook(epubInitials(name)))
            assertFalse(File(epubRoot, name).exists())
            assertFalse(File(AndroidAppEnvironment(application).databasePath("epub-${epubInitials(name)}.sqlite3")).exists())
        } finally {
            books.getBook(epubInitials(name))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
        }
    }

    @Test
    fun replacementWaitsForRenderBeforeClosingMetadataAndRemovingFragments() = readerOverlap(render = true)

    @Test
    fun replacementWaitsForCharacterCountBeforeClosingMetadataAndRemovingFragments() = readerOverlap(render = false)

    private fun readerOverlap(render: Boolean) = kotlinx.coroutines.runBlocking<Unit> {
        val name = "ep3-reader-$render.epub"
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val removed = java.util.concurrent.CountDownLatch(1)
        val books = org.crosswire.jsword.book.Books.installed()
        val listener = object : org.crosswire.jsword.book.BooksListener {
            override fun bookAdded(ev: org.crosswire.jsword.book.BooksEvent) {}
            override fun bookRemoved(ev: org.crosswire.jsword.book.BooksEvent) { removed.countDown() }
        }
        var reader: kotlinx.coroutines.Deferred<*>? = null
        var replacement: kotlinx.coroutines.Deferred<Boolean>? = null
        createdDbFilenames.add("epub-${epubInitials(name)}.sqlite3")
        try {
            assertTrue(committer().commitEpub(epubArchive(name, "quiet"), name))
            val old = books.getBook(epubInitials(name))!!.epubBackend!!.state
            val key = old.keys.first()
            val field = EpubBackendState::class.java.getDeclaredField("dao").apply { isAccessible = true }
            val dao = field.get(old) as net.bible.android.database.EpubDao
            fun barrier() {
                entered.countDown()
                check(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
            }
            field.set(old, object : net.bible.android.database.EpubDao by dao {
                override suspend fun getFragment(id: Long): net.bible.android.database.EpubFragment? {
                    barrier()
                    return dao.getFragment(id)
                }
                override suspend fun getMeta(): net.bible.android.database.EpubMeta? {
                    barrier()
                    return dao.getMeta()
                }
            })
            reader = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                if (render) old.read(key) else old.totalCharacters()
            }
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val archive = epubArchive(name, "quartz")
            books.addBooksListener(listener)
            replacement = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                committer().commitEpub(archive, name)
            }
            assertTrue(removed.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertFalse(replacement.isCompleted)
            assertTrue("active reader retains original fragment directory", old.fragDir.toFile().isDirectory)
            assertTrue(old.fragDir.toFile().listFiles()!!.isNotEmpty())
            release.countDown()
            val result = reader.await()
            if (render) assertTrue((result as String).contains("quiet"))
            else assertTrue((result as Int) > 0)
            assertTrue(replacement.await())
            assertReplacementContent(books.getBook(epubInitials(name))!!.epubBackend!!.state, name)
        } finally {
            release.countDown()
            reader?.await()
            replacement?.await()
            books.removeBooksListener(listener)
            books.getBook(epubInitials(name))?.let { it.epubBackend!!.state.close(); books.removeBook(it) }
        }
    }

    @Test
    fun insertFailureNeverPublishesDoneOrPartialCompletionTable() = kotlinx.coroutines.runBlocking<Unit> {
        val state = newState(buildEpub("ep3-insert-failure"))
        val searchField = EpubBackendState::class.java.getDeclaredField("search").apply { isAccessible = true }
        val search = searchField.get(state) as EpubSearch
        val dbField = EpubSearch::class.java.getDeclaredField("db").apply { isAccessible = true }
        val db = dbField.get(search) as androidx.sqlite.SQLiteConnection
        var inserts = 0
        dbField.set(search, object : androidx.sqlite.SQLiteConnection by db {
            override fun prepare(sql: String): androidx.sqlite.SQLiteStatement {
                if (sql.startsWith("INSERT", ignoreCase = true) && ++inserts == 2) {
                    throw androidx.sqlite.SQLiteException("controlled insert failure")
                }
                return db.prepare(sql)
            }
        })
        try {
            state.buildSearchIndex()
            assertEquals("test reached real index insertion", 2, inserts)
            assertEquals(org.crosswire.jsword.index.IndexStatus.UNDONE, state.getBookMetaData().indexStatus)
            val reopened = EpubSearch(search.file)
            try {
                assertFalse("failed index must not survive reopen as complete", reopened.isIndexed)
            } finally {
                reopened.close()
            }
        } finally {
            state.close()
        }
    }

    /** Cancellation after the first fragment's rows were committed must not publish them. */
    @Test
    fun aBuildCancelledBetweenFragmentsLeavesNoIndexAndCanBeRetried() = kotlinx.coroutines.runBlocking<Unit> {
        val state = newState(buildEpub("cancel-between-fragments"))
        val searchField = EpubBackendState::class.java.getDeclaredField("search").apply { isAccessible = true }
        val search = searchField.get(state) as EpubSearch
        val dbField = EpubSearch::class.java.getDeclaredField("db").apply { isAccessible = true }
        val db = dbField.get(search) as androidx.sqlite.SQLiteConnection
        var buildJob: kotlinx.coroutines.Job? = null
        var inserts = 0
        dbField.set(search, object : androidx.sqlite.SQLiteConnection by db {
            override fun prepare(sql: String): androidx.sqlite.SQLiteStatement {
                if (sql.startsWith("INSERT", ignoreCase = true) && ++inserts == 1) buildJob!!.cancel()
                return db.prepare(sql)
            }
        })
        try {
            buildJob = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { state.buildSearchIndex() }
            buildJob.start()
            buildJob.join()
            assertEquals("cancelled before the second fragment", 1, inserts)
            assertFalse(state.isIndexed)
            state.buildSearchIndex()
            assertEquals(1, state.search("first").size)
            assertEquals(1, state.search("second").size)
        } finally {
            state.close()
        }
    }

    private fun optimizedDirOf(epubDir: File) = File(epubDir, "optimized")

    @Test
    fun cloneKeepsRuntimeClassMetadataKeysAndSharesLiveBackendState() {
        val state = newState(buildEpub("clone"))
        val original = EpubBackend(state, state.getBookMetaData())
        val copy = original.clone() as EpubBackend
        try {
            org.junit.Assert.assertNotSame(original, copy)
            org.junit.Assert.assertSame(original.javaClass, copy.javaClass)
            org.junit.Assert.assertSame(original.bookMetaData, copy.bookMetaData)
            org.junit.Assert.assertSame(state, copy.state)
            assertEquals(original.getCardinality(), copy.getCardinality())
            assertEquals(original.get(0).getOsisRef(), copy.get(0).getOsisRef())
            state.setLastAccess(123)
            assertEquals(123L, copy.state.getLastAccess())
            copy.state.setLastAccess(456)
            assertEquals(456L, original.state.getLastAccess())
        } finally {
            state.close()
        }
    }

    @Test
    fun optimizationProducesReadableFragments() = runTest {
        val state = newState(buildEpub("intact"))
        val keys = state.keys
        assertTrue("expected fragments to be created", keys.isNotEmpty())
        // Every fragment reads back non-empty content.
        assertTrue(keys.all { state.read(it).isNotEmpty() })
        // Whole-book character count is available and positive.
        assertTrue(state.totalCharacters() > 0)
    }

    @Test
    fun readReturnsEmptyInsteadOfThrowingWhenFragmentFileMissing() {
        val epubDir = buildEpub("missing-read")
        val state = newState(epubDir)
        val keys = state.keys
        assertTrue(keys.isNotEmpty())

        // Delete one optimized fragment file, leaving its row in the database.
        val optimized = optimizedDirOf(epubDir)
        val fragFiles = optimized.listFiles { f -> f.name.endsWith(".xhtml.gz") }!!.sortedBy { it.name }
        assertTrue("fragment files should exist after optimization", fragFiles.isNotEmpty())
        assertTrue(fragFiles.first().delete())

        // read() must never throw for any key, and the orphaned fragment reads as empty.
        val results = keys.map { runCatching { state.read(it) } }
        assertTrue("read must not throw on a missing fragment file", results.all { it.isSuccess })
        assertTrue("the missing fragment must read as empty", results.any { it.getOrNull()?.isEmpty() == true })
    }

    @Test
    fun totalCharactersSkipsMissingFragmentInsteadOfCrashing() = runTest {
        val epubDir = buildEpub("missing-total")
        // Construct without touching totalCharacters, so the count is not yet cached.
        val state = newState(epubDir)
        assertTrue(state.keys.size >= 2)

        val optimized = optimizedDirOf(epubDir)
        val fragFiles = optimized.listFiles { f -> f.name.endsWith(".xhtml.gz") }!!.sortedBy { it.name }
        assertTrue(fragFiles.first().delete())

        // This is the exact call path that crashed on startup in #3364 / #3365.
        val total = state.totalCharacters()
        assertTrue("totalCharacters must survive a missing fragment", total >= 0)
    }

    /** F124: bundled database rows without their optimized files must be rebuilt from sources. */
    @Test fun aStaleOptimizedDatabaseWithoutFragmentsIsReoptimized() {
        val dir = buildEpub("stale-gz")
        newState(dir).close()
        assertTrue(File(dir, "optimized.sqlite3.gz").exists())
        assertTrue(optimizedDirOf(dir).deleteRecursively())
        buildEpub("stale-gz")
        application.deleteDatabase("epub-${epubInitials(dir.name)}.sqlite3")
        val state = newState(dir)
        assertTrue(state.keys.isNotEmpty())
        assertTrue("every fragment must read back content", state.keys.all { state.read(it).isNotEmpty() })
    }

    @Test fun missingFragmentsWithASurvivingAppDatabaseAreReoptimized() {
        val dir = buildEpub("stale-frags")
        newState(dir).close()
        assertTrue(optimizedDirOf(dir).deleteRecursively())
        buildEpub("stale-frags")
        val state = newState(dir)
        assertTrue(state.keys.isNotEmpty())
        assertTrue(state.keys.all { state.read(it).isNotEmpty() })
    }

    @Test fun rebuildingIncompleteOutputInvalidatesItsOldSearchIndex() = runTest {
        val dir = buildEpub("stale-output-index")
        val original = newState(dir)
        original.buildSearchIndex()
        assertTrue(original.isIndexed)
        original.close()
        assertTrue(optimizedDirOf(dir).deleteRecursively())
        buildEpub("stale-output-index")
        val rebuilt = newState(dir)
        assertFalse("old search fragment IDs cannot survive re-optimization", rebuilt.isIndexed)
        rebuilt.buildSearchIndex()
        assertTrue(rebuilt.isIndexed)
        assertTrue(rebuilt.search("first").isNotEmpty())
    }

    @Test fun missingVersionWithSourcesRebuildsIncompleteOutput() {
        val dir = buildEpub("stale-version")
        newState(dir).close()
        assertTrue(File(dir, "optimized/version.txt").delete())
        buildEpub("stale-version")
        File(dir, "OEBPS/ch1.xhtml").writeText(chapterXhtml("Rebuilt", "Fresh replacement prose."))
        val state = newState(dir)
        assertTrue(File(dir, "optimized/version.txt").isFile)
        assertTrue(state.read(state.keys.first()).contains("Fresh replacement prose"))
    }

    @Test fun nonemptyAppDatabaseIsNotReoptimizedEvenWhenSourcesArePresent() {
        val dir = buildEpub("nonempty-db-reuse")
        val first = newState(dir)
        first.close()
        val stamp = File(dir, "optimized/version.txt").lastModified()
        buildEpub("nonempty-db-reuse")
        val state = newState(dir)
        assertEquals(2, state.keys.size)
        assertTrue(File(dir, "OEBPS/ch1.xhtml").exists())
        assertEquals(stamp, File(dir, "optimized/version.txt").lastModified())
    }

    /** Review Focus 5: an intact optimized EPUB is reused, not optimized again on every open. */
    @Test
    fun anIntactOptimizedEpubIsNotReoptimized() {
        val epubDir = buildEpub("intact-reuse")
        newState(epubDir)
        val versionFile = File(optimizedDirOf(epubDir), "version.txt")
        val stamp = 1_000_000_000_000L
        assertTrue(versionFile.setLastModified(stamp))
        newState(epubDir)
        assertEquals("version.txt rewritten means a second optimization ran", stamp, versionFile.lastModified())
    }

    /** F124 guard: an EPUB optimized before version.txt existed has no sources and no version.txt; reuse it. */
    @Test
    fun anIntactPre2023EpubWithoutVersionFileOrSourcesIsReused() {
        val epubDir = buildEpub("pre-2023")
        newState(epubDir)
        assertTrue(File(optimizedDirOf(epubDir), "version.txt").delete())
        assertFalse(File(epubDir, "OEBPS/ch1.xhtml").exists())

        val state = newState(epubDir)
        assertTrue(File(epubDir, "optimized.sqlite3.gz").exists())
        assertFalse(File(epubDir, "optimize.lock").exists())
        assertTrue(state.keys.isNotEmpty())
        assertTrue(state.keys.all { state.read(it).isNotEmpty() })
    }
}

private suspend fun net.bible.service.installzip.DefaultInstallCommitter.commitEpub(file: File, name: String) =
    commitEpub(file.toOkioPath(), name)
