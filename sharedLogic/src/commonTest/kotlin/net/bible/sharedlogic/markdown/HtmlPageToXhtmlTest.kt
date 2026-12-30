package net.bible.sharedlogic.markdown

import fi.sykero.kdom.input.KdomBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HtmlPageToXhtmlTest {
    private fun convert(html: String): String = HtmlPageToXhtml.toXhtml(html).also {
        KdomBuilder().build("<root>$it</root>") // throws when not well-formed
    }

    @Test fun wellFormedContentStays() {
        val html = "<h1>T</h1><p>a <b>b</b> <a href=\"osis://John.3.16\">c</a></p><ul><li>x</li></ul><br /><p>d</p>"
        assertEquals(html, convert(html))
    }

    @Test fun onlyTheContentOfTheBodyIsKept() {
        assertEquals("<p>a</p>", convert("<?xml version=\"1.0\"?><!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">" +
            "<link rel=\"x\"><title>T</title><STYLE>p > b { }</STYLE><script>if (a < b) '<p>'</script></head>" +
            "<body class=\"x\"><!-- c > d --><p>a</p></body></html>"))
    }

    @Test fun omittedEndTagsAreAdded() {
        assertEquals("<p>a</p><p>b</p><div>c</div>", convert("<p>a<p>b<div>c</div>"))
        assertEquals("<ul><li>a<ul><li>b</li><li>c</li></ul></li><li>d</li></ul>", convert("<ul><li>a<ul><li>b<li>c</ul><li>d</ul>"))
        assertEquals("<dl><dt>a</dt><dd>b</dd><dt>c</dt></dl>", convert("<dl><dt>a<dd>b<dt>c</dl>"))
        assertEquals("<table><tr><th>a</th><td>b</td></tr><tr><td><p>c</p></td></tr></table>",
            convert("<table><tr><th>a<td>b<tr><td><p>c</table>"))
        assertEquals("<table><thead><tr><td>a</td></tr></thead><tbody><tr><td>b</td></tr></tbody></table>",
            convert("<table><thead><tr><td>a<tbody><tr><td>b</table>"))
    }

    @Test fun aNestedTableDoesNotCloseTheOuterCell() {
        val html = "<table><tr><td><table><tr><td>a</td></tr></table></td></tr></table>"
        assertEquals(html, convert(html))
    }

    @Test fun wronglyNestedAndStrayEndTags() {
        assertEquals("<b>a<i>b</i></b><i>c</i>d", convert("<b>a<i>b</b>c</i>d"))
        assertEquals("a<div>b</div>c", convert("a</span></p><div>b</div></div>c"))
        assertEquals("<div><b>a</b></div>b", convert("<div><b>a</div>b"))
        assertEquals("<table><tr><td>a b</td></tr></table>", convert("<table><tr><td>a</b> b</table>"))
    }

    @Test fun anInlineElementThatEndsInsideABlockEndsWithIt() {
        assertEquals("<b><ul><li>a</li><li>c</li></ul></b>d", convert("<b><ul><li>a</b></li><li>c</li></ul>d"))
        assertEquals("<a name=\"top\"><ul><li>a <a href=\"x\">b</a></li><li>c</li></ul></a>d",
            convert("<a name=\"top\"><ul><li>a <a href=\"x\">b</a></li><li>c</li></ul>d"))
        assertEquals("<a href=\"x\">a</a><a href=\"y\">b</a>", convert("<a href=x>a<a href=y>b"))
    }

    @Test fun anyHeadingEndTagEndsTheHeading() {
        assertEquals("<h2>T</h2><p>a</p>", convert("<h2>T</h3><p>a"))
    }

    @Test fun commentsEndAsInABrowser() {
        assertEquals("abcd", convert("<!-->a<!--->b<!-- x --!>c<!-- > -->d<!-- e"))
    }

    @Test fun theLineBreakAtTheStartOfPreIsNotText() {
        assertEquals("<pre>a\n</pre><pre>\nb</pre>", convert("<pre>\na\n</pre><pre>\r\n\nb</pre>"))
    }

    @Test fun attributesOfAllForms() {
        assertEquals("<a href=\"x?a=1&amp;b=2\" title=\"a &gt; b\" hidden=\"\">t</a>",
            convert("<A HREF=x?a=1&b=2 title='a > b' hidden title=\"second\" xlink:href=\"y\" 1x=\"y\">t</A>"))
        assertEquals("<img src=\"a/b.png\" alt=\"say &quot;x&quot;\" />", convert("<img src=a/b.png alt='say \"x\"'/>"))
    }

    @Test fun textThatIsNotMarkup() {
        assertEquals("1 &lt; 2 &amp; 3 &gt; 2 \u00a0\u2014 &amp;bogus; a&lt;3", convert("1 < 2 & 3 > 2 &nbsp;&mdash; &bogus; a<3"))
        assertEquals("don&apos;t &amp;apos;", convert("don&apos;t &amp;apos;"))
        assertEquals("a&lt;b title=&quot;x", convert("a<b title=\"x"))
        assertEquals("ab c &lt;d", convert("a\u0001&#2;b <![CDATA[c <d]]>"))
    }

    /** The tags of our own anchors and those whose content an HTML parser reads as plain text would show markup. */
    @Test fun elementsThatWouldBreakTheAnchorsLoseTheirTagsButNotTheirText() {
        assertEquals("a b c", convert("<BVA ordinal=\"3\">a</BVA> <textarea>b</textarea> <o:p>c</o:p>"))
    }

    /** Old Word pages write their quotes and dashes as Windows-1252 numbers; a browser shows them. */
    @Test fun numericReferencesOfWindows1252() {
        assertEquals("\u2019\u201c\u2013\u201d\u20ac", convert("&#146;&#147;&#150;&#x94;&#128;"))
        assertEquals("<a title=\"\u2019\">a</a>", convert("<a title=\"&#146;\">a</a>"))
    }

    @Test fun namedEntitiesOfHtml5() {
        assertEquals("\u2713 \u2606 \u2010 \ud835\udd04", convert("&check; &star; &hyphen; &Afr;"))
    }

    /** The fallback table is TagSoup's, which has the symbol form of phi: the HTML4 names keep their HTML4 characters. */
    @Test fun namesOfHtml4KeepTheirCharacters() {
        assertEquals("\u03c6 \u2329", convert("&phi; &lang;"))
    }

    @Test fun whatIsNoReferenceIsText() {
        assertEquals("&amp;bogus; &amp;check &amp;#; &amp;#x110000; &amp;#99999999999; a\tb",
            convert("&bogus; &check &#; &#x110000; &#99999999999; a&Tab;b"))
    }

    @Test fun anEndTagOfBrIsALineBreak() {
        assertEquals("a<br />b<br />c", convert("a</br>b</BR >c"))
        assertEquals("<p>a<br />b</p>", convert("<p>a</br>b</p>"))
    }

    @Test fun longAndDeepInputIsAccepted() {
        val n = 100_000
        for (html in listOf("<b><i>", "</b>", "<p", "<!--", "<b \"", "<", "<td>", "<p><b>a</p>", "<script>", "& ")) {
            assertTrue(convert(html.repeat(n / html.length)).length < 20 * n, html)
        }
        assertTrue(convert("<b>".repeat(5000) + "<i>".repeat(5000) + "</b>".repeat(5000)).length < 200_000)
    }
}
