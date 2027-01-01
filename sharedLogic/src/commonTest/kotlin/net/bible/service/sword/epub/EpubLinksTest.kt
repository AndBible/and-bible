package net.bible.service.sword.epub

import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals

class EpubLinksTest {
    @Test fun relativePathsHaveForwardSlashesForWindowsPathsToo() {
        val root = "C:\\books\\epub\\b\\OEBPS".toPath()
        assertEquals("Text/ch2.xhtml", epubRelativePath(root, "C:\\books\\epub\\b\\OEBPS\\Text".toPath().child("ch2.xhtml")))
        assertEquals("Images/p.png", epubRelativePath(root, "C:\\books\\epub\\b\\OEBPS\\Text".toPath().child("../Images/p.png")))
        assertEquals("../css/x.css", epubRelativePath("/b/OEBPS".toPath(), "/b/OEBPS/Text".toPath().child("../../css/x.css")))
    }

    private val ids = mapOf("ch2.xhtml#a" to "ch2", "a&b.xhtml" to "x&\"y")

    @Test fun repairChangesOnlyTheWrongTargets() {
        val fragment = """<div><epubRef href="ch2.xhtml#a" to-key="ch1" to-id="a">to-key="ch1" &amp;lt;</epubRef>""" +
            """<h:epubRef id="i" href="a&amp;b.xhtml" to-key="ch1" to-id="">x</h:epubRef>""" +
            """<epubRef href="#a" to-key="ch1" to-id="a">same file</epubRef><epubA href="https://x.org/\">w</epubA>""" +
            """<img src="/epub/Images\p.png" alt="a\b"/><svg:image xlink:href="/epub/a\b\c.svg"/></div>"""
        val expected = """<div><epubRef href="ch2.xhtml#a" to-key="ch2" to-id="a">to-key="ch1" &amp;lt;</epubRef>""" +
            """<h:epubRef id="i" href="a&amp;b.xhtml" to-key="x&amp;&quot;y" to-id="">x</h:epubRef>""" +
            """<epubRef href="#a" to-key="ch1" to-id="a">same file</epubRef><epubA href="https://x.org/\">w</epubA>""" +
            """<img src="/epub/Images/p.png" alt="a\b"/><svg:image xlink:href="/epub/a/b/c.svg"/></div>"""
        assertEquals(expected, repairFragmentLinks(fragment) { ids[it] })
        assertEquals(expected, repairFragmentLinks(expected) { ids[it] }, "a second run changes nothing")
    }
}
