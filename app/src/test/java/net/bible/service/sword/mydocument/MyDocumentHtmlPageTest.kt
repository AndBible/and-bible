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
import net.bible.android.misc.OsisFragment
import net.bible.service.db.DatabaseContainer
import net.bible.service.sword.SwordContentFacade
import net.bible.test.testCoreStrings
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.passage.DefaultLeafKeyList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An HTML page reaches BibleView as elements with scroll anchors in its text, like a Markdown page (#4431). */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class MyDocumentHtmlPageTest {
    private val dao get() = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
    private val document = MyDocument(name = "Html", initials = "MyDoc_Html")
    private val book by lazy { createMyDocumentBook(document) }

    @After
    fun tearDown() = runTest {
        Books.installed().removeBook(book)
        dao.deleteDocumentWithPages(document)
    }

    /** `html-page.spec.js` of bibleview-js renders this same XML. */
    @Test
    fun anImportedPageHasElementsAndAnchors() = runTest {
        dao.insert(document)
        dao.insertPageWithContent(
            MyDocumentPage(
                documentId = document.id, title = "Page", pageKey = "page",
                contentType = MyDocumentContentType.HTML, orderNumber = 0,
            ),
            "<!DOCTYPE html><html><head><title>T</title><style>p { color: red }</style></head><body>" +
                "<h1>Grace &amp; peace</h1><p>See <a href=\"osis://John.3.16\">John</a>, <b>bold</b><br>text" +
                "<p>1 &lt; 2</body></html>",
        )
        Books.installed().addBook(book)
        val key = DefaultLeafKeyList("page", "page")
        val fragment = OsisFragment(SwordContentFacade.readOsisFragment(book, key, strings = testCoreStrings()), key, book)
        val ns = "xmlns=\"http://www.w3.org/1999/xhtml\""
        assertEquals(
            "<div><div class=\"mydoc-html\"><h1><BVA $ns ordinal=\"0\">Grace &amp; peace</BVA></h1>" +
                "<p><BVA $ns ordinal=\"1\">See </BVA><a href=\"osis://John.3.16\"><BVA $ns ordinal=\"2\">John</BVA></a>" +
                "<BVA $ns ordinal=\"3\">, </BVA><b><BVA $ns ordinal=\"4\">bold</BVA></b><br /><BVA $ns ordinal=\"5\">text</BVA></p>" +
                "<p><BVA $ns ordinal=\"6\">1 &lt; 2</BVA></p></div></div>",
            fragment.xmlStr,
        )
    }
}
