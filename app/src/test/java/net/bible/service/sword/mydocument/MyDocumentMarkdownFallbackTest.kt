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

package net.bible.service.sword.mydocument

import kotlinx.coroutines.test.runTest
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.database.mydocument.MyDocument
import net.bible.android.database.mydocument.MyDocumentContentType
import net.bible.android.database.mydocument.MyDocumentPage
import net.bible.service.db.DatabaseContainer
import net.bible.sharedcore.platform.MarkdownRenderer
import org.crosswire.jsword.passage.DefaultLeafKeyList
import fi.sykero.kdom.Element
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A Markdown page whose renderer fails is shown as plain text instead of only "An error has occurred" (#3856). */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class MyDocumentMarkdownFallbackTest {
    private val dao get() = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
    private val document = MyDocument(name = "Fallback", initials = "MyDoc_Fallback")

    private object BrokenRenderer : MarkdownRenderer {
        override fun toXhtml(markdown: String): String = throw NoSuchMethodError("requireNonNullElseGet")
    }

    @After
    fun tearDown() = runTest {
        loadKoinModules(module { single<MarkdownRenderer> { MarkdownToXhtml } })
        dao.deleteDocumentWithPages(document)
    }

    private suspend fun insertPage(content: String) {
        dao.insert(document)
        dao.insertPageWithContent(
            MyDocumentPage(
                documentId = document.id, title = "Page", pageKey = "page",
                contentType = MyDocumentContentType.MARKDOWN, orderNumber = 0,
            ),
            content,
        )
    }

    private suspend fun render(content: String): String {
        insertPage(content)
        val backend = createMyDocumentBook(document).backend as MyDocumentBackend
        return backend.readRawContent(backend.initState(), DefaultLeafKeyList("page", "page"))
    }

    @Test
    fun failingRendererShowsTheEscapedText() = runTest {
        loadKoinModules(module { single<MarkdownRenderer> { BrokenRenderer } })
        assertEquals(
            "<div class=\"mydoc-markdown\"><p># T &lt;b&gt; &amp;</p><p>- a<br />- b</p></div>",
            render("# T <b> &\n\n- a\r\n- b\n"),
        )
    }

    @Test
    fun plainTextWithManyBlankLinesIsShown() = runTest {
        loadKoinModules(module { single<MarkdownRenderer> { BrokenRenderer } })
        assertEquals("<div class=\"mydoc-markdown\"><p>a</p><p>b</p></div>", render("a" + "\n".repeat(20_000) + "b"))
    }

    @Test
    fun workingRendererIsUsed() = runTest {
        assertEquals("<div class=\"mydoc-markdown\"><h1>T</h1>\n</div>", render("# T"))
    }

    /** Not only the raw content: a tag that is not closed makes the XML parse of the page remove every tag (#4427). */
    @Test
    fun rawVoidTagsKeepTheFormattingOfThePage() = runTest {
        insertPage("# Words\n\n| Greek | English |\n|---|---|\n| **agape** | love<br>grace |\n\none<hr>two <img src=\"a.png\">")
        val page = createMyDocumentBook(document)
            .getOsisIterator(DefaultLeafKeyList("page", "page"), true, false).asSequence().single() as Element
        assertEquals("Words", page.getChild("h1")?.text)
        val cells = page.getChild("table")!!.getChild("tbody")!!.getChild("tr")!!.getChildren("td")
        assertEquals("agape", cells[0].getChild("strong")?.text)
        assertEquals("lovegrace", cells[1].text)
        assertNotNull(cells[1].getChild("br"))
        assertNotNull(page.getChild("p")?.getChild("hr"))
        assertNotNull(page.getChild("p")?.getChild("img"))
    }
}
