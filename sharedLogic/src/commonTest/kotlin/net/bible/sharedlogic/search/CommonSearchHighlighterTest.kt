package net.bible.sharedlogic.search

import fi.sykero.kdom.Content
import fi.sykero.kdom.Element
import fi.sykero.kdom.Text
import net.bible.sharedcore.search.StyledRun
import net.bible.sharedcore.search.StyledText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Fixtures mirror the Android `SearchHighlighterTest` cases; expected values are the exact `StyledText` output. */
class CommonSearchHighlighterTest {
    private fun osisWith(vararg verseContent: Content): Element {
        val verse = Element("verse")
        verseContent.forEach { verse.addContent(it) }
        return Element("div").addContent(verse)
    }

    private fun lemmaWord(lemma: String, text: String) = Element("w").apply {
        setAttribute("lemma", lemma)
        addContent(Text(text))
    }

    @Test fun wordTermMatchProducesHighlightedRun() {
        val osis = osisWith(Text("In the beginning God created the heaven"))

        val result = CommonSearchHighlighter.highlight(osis, listOf("God"), emptyList())

        assertEquals(
            StyledText(listOf(
                StyledRun("In the beginning "),
                StyledRun("God", highlight = true),
                StyledRun(" created the heaven"),
            )),
            result,
        )
    }

    @Test fun strongsLemmaMatchProducesBoldRun() {
        val osis = osisWith(Text("In the beginning "), lemmaWord("strong:H0430", "God"), Text(" created"))

        val result = CommonSearchHighlighter.highlight(osis, emptyList(), listOf("strong:h0*430"))

        assertEquals(
            StyledText(listOf(
                StyledRun("In the beginning "),
                StyledRun("God", bold = true),
                StyledRun(" created"),
            )),
            result,
        )
    }

    @Test fun everyNumberOfAGroupIsBold() {
        val osis = osisWith(lemmaWord("strong:G2258", "was"), Text(" "), lemmaWord("strong:G1510", "is"), Text(" "), lemmaWord("strong:G26", "love"))

        val result = CommonSearchHighlighter.highlight(osis, emptyList(), listOf("+(strong:g0*2258 strong:g0*1510)"))

        assertEquals(
            StyledText(listOf(StyledRun("was", bold = true), StyledRun(" "), StyledRun("is", bold = true), StyledRun(" love"))),
            result,
        )
    }

    @Test fun mixedBoldMatchesAndNonMatchingElementsStayPlain() {
        val osis = osisWith(
            lemmaWord("strong:H07225", "beginning"), Text(" "),
            lemmaWord("strong:H0430", "God"), Text(" "),
            lemmaWord("strong:H07225", "first"),
        )

        val result = CommonSearchHighlighter.highlight(osis, emptyList(), listOf("+strong:h0*7225"))

        assertEquals(
            StyledText(listOf(
                StyledRun("beginning", bold = true),
                StyledRun(" God "),
                StyledRun("first", bold = true),
            )),
            result,
        )
    }

    @Test fun multipleOccurrencesAndCaseInsensitiveMatch() {
        val osis = osisWith(Text("God said, and god saw"))

        val result = CommonSearchHighlighter.highlight(osis, listOf("god"), emptyList())

        assertEquals(
            StyledText(listOf(
                StyledRun("God", highlight = true),
                StyledRun(" said, and "),
                StyledRun("god", highlight = true),
                StyledRun(" saw"),
            )),
            result,
        )
    }

    @Test fun noMatchGivesSinglePlainRun() {
        val osis = osisWith(Text("In the beginning"))

        assertEquals(StyledText.plain("In the beginning"),
            CommonSearchHighlighter.highlight(osis, listOf("Moses"), emptyList()))
    }

    /** #4092: readOsisFragment returns a commentary entry without its <verse> wrapper. */
    @Test fun fragmentWithoutVerseElementUsesItsWholeText() {
        val osis = Element("div").addContent(Element("p").addContent(Text("I am the vine"))).addContent(Text(", ye are"))
        assertEquals(StyledText(listOf(StyledRun("I am the "), StyledRun("vine", highlight = true), StyledRun(", ye are"))),
            CommonSearchHighlighter.highlight(osis, listOf("vine"), emptyList()))
    }

    @Test fun excerptLengthCutsAroundTheMatch() {
        val filler = (1..40).joinToString(" ") { "word$it" }
        val osis = osisWith(Text("$filler the true vine $filler"))
        val result = CommonSearchHighlighter.highlight(osis, listOf("vine"), emptyList(), 40)
        val text = result.runs.joinToString("") { it.text }
        kotlin.test.assertTrue(text.startsWith("…") && text.endsWith("…") && text.length <= 42, text)
        kotlin.test.assertTrue(result.runs.any { it.highlight && it.text == "vine" }, text)
    }

    @Test fun strongsSearchExcerptIsCutAroundTheFirstLemmaMatch() {
        val filler = (1..40).joinToString(" ") { "word$it" }
        val osis = osisWith(Text("$filler "), lemmaWord("strong:H0430", "God"), Text(" created $filler"))
        val result = CommonSearchHighlighter.highlight(osis, emptyList(), listOf("strong:h0430"), 40)
        val text = result.runs.joinToString("") { it.text }
        kotlin.test.assertTrue(text.startsWith("…") && text.endsWith("…") && text.length <= 42, text)
        kotlin.test.assertTrue(result.runs.any { it.bold && it.text == "God" }, text)
    }

    @Test fun stemmedTermStillShowsTheInflectedWordInTheExcerpt() {
        val filler = (1..40).joinToString(" ") { "word$it" }
        val osis = osisWith(Text("$filler the true vine $filler"))
        val text = CommonSearchHighlighter.highlight(osis, listOf("vines"), emptyList(), 40).runs.joinToString("") { it.text }
        kotlin.test.assertTrue(text.contains("true vine"), text)
    }

    @Test fun notesAndReferencesAreExcluded() {
        val note = Element("note").addContent(Text("footnote"))
        val osis = osisWith(Text("Text "), note, Text("end"))

        assertEquals(StyledText.plain("Text end"),
            CommonSearchHighlighter.highlight(osis, listOf("footnote"), emptyList()))
    }

    @Test fun chineseTermIsHighlighted() {
        val osis = osisWith(Text("神爱世人上帝的话"))

        val result = CommonSearchHighlighter.highlight(osis, listOf("上帝"), emptyList())

        assertEquals(
            StyledText(listOf(StyledRun("神爱世人"), StyledRun("上帝", highlight = true), StyledRun("的话"))),
            result,
        )
    }

    // Literal expectations (derived from the input; Android's output is cross-checked in :app SearchHighlighterTest).

    @Test fun whitespaceRunsCollapseAndLeadingWhitespaceIsDropped() {
        val osis = osisWith(Text("  \n In  the\n\nbeginning   God"))

        val result = CommonSearchHighlighter.highlight(osis, listOf("God"), emptyList())

        assertEquals(
            StyledText(listOf(StyledRun("In the beginning "), StyledRun("God", highlight = true))),
            result,
        )
    }

    @Test fun whitespaceCollapsesAcrossBoldBoundaryInLemmaMode() {
        val osis = osisWith(Text("a  b\n"), lemmaWord("strong:H0430", "God  is"), Text("\n c"))

        val result = CommonSearchHighlighter.highlight(osis, emptyList(), listOf("strong:h0*430"))

        assertEquals(
            StyledText(listOf(StyledRun("a b "), StyledRun("God is", bold = true), StyledRun(" c"))),
            result,
        )
    }

    @Test fun nestedLemmaElementBoldsAllDescendants() {
        val inner = Element("seg").addContent(Text("inner")).addContent(Element("hi").addContent(Text(" deep")))
        val osis = osisWith(
            Text("start "),
            Element("w").apply { setAttribute("lemma", "strong:H0430"); addContent(inner); addContent(Text(" tail")) },
            Text(" end"),
        )

        val result = CommonSearchHighlighter.highlight(osis, emptyList(), listOf("strong:h0*430"))

        assertEquals(
            StyledText(listOf(StyledRun("start "), StyledRun("inner deep tail", bold = true), StyledRun(" end"))),
            result,
        )
    }

    @Test fun multipleTermsWithRepeatedMatches() {
        val osis = osisWith(Text("God said, and god saw that God was good"))

        val result = CommonSearchHighlighter.highlight(osis, listOf("god", "said"), emptyList())

        assertEquals(
            StyledText(listOf(
                StyledRun("God", highlight = true),
                StyledRun(" "),
                StyledRun("said", highlight = true),
                StyledRun(", and "),
                StyledRun("god", highlight = true),
                StyledRun(" saw that "),
                StyledRun("God", highlight = true),
                StyledRun(" was good"),
            )),
            result,
        )
    }

    // #4393: a paragraph, poetry line or line break inside a verse separates words even without whitespace.

    private fun element(name: String, vararg content: Content, type: String? = null) = Element(name).apply {
        type?.let { setAttribute("type", it) }
        content.forEach { addContent(it) }
    }

    /** Container, empty (`<lb/>`) and milestone (`sID`/`eID`) forms; each gives "one two". */
    private fun blockBoundaries(word: (String) -> Content): List<Pair<String, Array<Content>>> = listOf(
        "p" to arrayOf(element("p", word("one")), element("p", word("two"))),
        "l" to arrayOf(element("lg", element("l", word("one")), element("l", word("two")))),
        "lb" to arrayOf(word("one"), element("lb"), word("two")),
        "milestone l" to arrayOf(element("l"), word("one"), element("l"), element("l"), word("two"), element("l")),
        "milestone div" to arrayOf(word("one"), element("div", type = "paragraph"), word("two")),
        "line milestone" to arrayOf(word("one"), element("milestone", type = "line"), word("two")),
        "x-p milestone" to arrayOf(word("one"), element("milestone", type = "x-p"), word("two")),
        "title" to arrayOf(element("title", word("one")), word("two")),
        "html br" to arrayOf(word("one"), element("br"), word("two")),
    )

    private fun plainResult(osis: Element, lemmaTerms: List<String>) =
        CommonSearchHighlighter.highlight(osis, emptyList(), lemmaTerms).plainText()

    @Test fun blockBoundariesSeparateWordsInTheWordWalk() {
        for ((name, content) in blockBoundaries { Text(it) }) {
            assertEquals("one two", plainResult(osisWith(*content), emptyList()), name)
        }
    }

    @Test fun blockBoundariesSeparateWordsInTheStrongsWalk() {
        for ((name, content) in blockBoundaries { lemmaWord("strong:H0430", it) }) {
            val result = CommonSearchHighlighter.highlight(osisWith(*content), emptyList(), listOf("strong:h0*430"))
            assertEquals(
                StyledText(listOf(StyledRun("one", bold = true), StyledRun(" "), StyledRun("two", bold = true))),
                result, name,
            )
        }
    }

    @Test fun separateVersesAreSeparated() {
        val osis = Element("div").addContent(element("verse", Text("one"))).addContent(element("verse", Text("two")))
        assertEquals("one two", plainResult(osis, emptyList()))
    }

    @Test fun inlineMarkupDoesNotSplitAWord() {
        for (name in listOf("divineName", "hi", "seg", "w", "transChange", "q", "BVA")) {
            val osis = osisWith(Text("be"), element(name, Text("fo")), Text("re"))
            assertEquals("before", plainResult(osis, emptyList()), name)
            assertEquals("before", plainResult(osis, listOf("strong:h0*430")), name)
        }
        val quoteMark = osisWith(Text("be"), element("milestone", type = "cQuote"), Text("fore"))
        assertEquals("before", plainResult(quoteMark, emptyList()))
    }

    @Test fun noSpaceBeforePunctuationAfterABlock() {
        for (mark in listOf(",", ".", ";", ":", "!", "?", ")", "。", "，")) {
            val osis = osisWith(element("l", lemmaWord("strong:H0430", "holy")), element("lb"), Text(mark))
            assertEquals("holy$mark", plainResult(osis, emptyList()), mark)
            assertEquals("holy$mark", plainResult(osis, listOf("strong:h0*430")), mark)
        }
    }

    @Test fun existingWhitespaceIsNotDoubledAndNothingLeadsOrTrails() {
        val osis = osisWith(element("p", Text("one ")), Text("\n"), element("p", Text(" two")))
        assertEquals("one two", plainResult(osis, emptyList()))
    }

    private fun twoLines(first: String, second: String) =
        plainResult(osisWith(element("l", Text(first)), element("l", Text(second))), emptyList())

    @Test fun quoteMarksAndEllipsesAroundABlock() {
        for (mark in listOf("”", "’", "»")) {
            assertEquals("said$mark", twoLines("said", mark), mark)
            assertEquals("said$mark he", twoLines("said", "$mark he"), mark)
            // The same mark opens a quotation in some languages (Finnish ”, German and Danish »).
            assertEquals("said ${mark}Next", twoLines("said", "${mark}Next"), mark)
        }
        assertEquals("(one", twoLines("(", "one"))
        assertEquals("one ...two", twoLines("one", "...two"))
    }

    @Test fun unspacedScriptsStayUnspacedAcrossABlock() {
        val osis = osisWith(element("l", Text("神爱世人，")), element("l", Text("上帝")), element("l", Text("的话")))
        val result = CommonSearchHighlighter.highlight(osis, listOf("上帝的话"), emptyList())
        assertEquals(StyledText(listOf(StyledRun("神爱世人，"), StyledRun("上帝的话", highlight = true))), result)
        assertEquals("神 God", twoLines("神", "God"))
    }

    @Test fun htmlAndOsisBlocksAndParagraphMilestones() {
        for (name in listOf("section", "dt", "dd", "pre", "hr", "figcaption", "caption", "closer", "salute", "speaker")) {
            val osis = osisWith(Text("one"), element(name, Text("two")))
            assertEquals("one two", plainResult(osis, emptyList()), name)
        }
        for (type in listOf("paragraph", "x-end-paragraph")) {
            val osis = osisWith(Text("one"), element("milestone", type = type), Text("two"))
            assertEquals("one two", plainResult(osis, emptyList()), type)
        }
    }

    @Test fun phraseIsHighlightedAcrossAPoetryLine() {
        val osis = osisWith(element("l", Text("the true")), element("l", Text("vine")))
        val result = CommonSearchHighlighter.highlight(osis, listOf("true vine"), emptyList())
        assertEquals(StyledText(listOf(StyledRun("the "), StyledRun("true vine", highlight = true))), result)
    }

    private fun lines(vararg texts: String) =
        plainResult(osisWith(*texts.map { element("l", Text(it)) }.toTypedArray()), emptyList())

    @Test fun neutralPunctuationInChineseAndJapaneseStaysUnspaced() {
        assertEquals("他说：“我是”耶稣", lines("他说：", "“我是”", "耶稣"))
        assertEquals("他说‘我是’耶稣", lines("他说", "‘我是’", "耶稣"))
        for (mark in listOf("—", "——", "…", "……", "”", "’")) {
            assertEquals("我是${mark}耶稣", lines("我是$mark", "耶稣"), "after $mark")
            assertEquals("我是${mark}耶稣", lines("我是", "${mark}耶稣"), "before $mark")
        }
        assertEquals("イエスは“道”です", lines("イエスは", "“道”", "です"))
        // The nearest letter decides, also with tags of a bold run in between.
        val osis = osisWith(element("l", lemmaWord("strong:H0430", "神")), element("l", Text("“爱")))
        assertEquals("神“爱", plainResult(osis, listOf("strong:h0*430")))
        // The letter after the mark is inside a bold run: the tag is not the letter.
        val boldAfter = osisWith(element("l", Text("神")), element("l", Text("“"), lemmaWord("strong:H0430", "爱")))
        assertEquals("神“爱", plainResult(boldAfter, listOf("strong:h0*430")))
    }

    @Test fun japaneseIterationMarkAndHalfWidthKanaCountAsLetters() {
        for (word in listOf("人々", "ｲｴｽ")) assertEquals("$word”と", lines("$word”", "と"), word)
    }

    @Test fun trailingDashInChineseStaysUnspaced() {
        assertEquals("耶稣——", lines("耶稣", "——"))
        assertEquals("Jesus ——", lines("Jesus", "——"))
    }

    @Test fun anEllipsisThatOpensAQuotedOrBracketedWordKeepsItsSpace() {
        for (next in listOf("…“Behold", "……and", "…(and)", "…’twas")) {
            assertEquals("said $next", lines("said", next), next)
        }
        assertEquals("said…” he", lines("said", "…” he"))
    }

    @Test fun neutralPunctuationInOtherScriptsKeepsTheSpace() {
        assertEquals("said: “I am” Jesus", lines("said:", "“I am”", "Jesus"))
        assertEquals("one— two", lines("one—", "two"))
        assertEquals("ข้า” พระ", lines("ข้า”", "พระ"))
        assertEquals("神” God", lines("神”", "God"))
    }

    @Test fun noSpaceBeforeRightToLeftPunctuationOrALoneEllipsis() {
        for (mark in listOf("،", "؛", "؟", "׃", "…")) {
            assertEquals("word$mark", lines("word", mark), mark)
            assertEquals("word$mark next", lines("word", "$mark next"), mark)
        }
        assertEquals("word… next", lines("word", "…", "next"))
        assertEquals("one …two", lines("one", "…two"))
    }

    @Test fun noSpaceAfterAHebrewMaqafAtTheEndOfALine() {
        assertEquals("על־פני", lines("על־", "פני"))
    }

    @Test fun blockBoundaryIsSpacedInAnExcerpt() {
        val filler = "word ".repeat(40)
        val words = osisWith(element("p", Text(filler + "the true")), element("p", Text("vine " + filler)))
        val result = CommonSearchHighlighter.highlight(words, listOf("true vine"), emptyList(), excerptLength = 60)
        assertEquals(listOf("true vine"), result.runs.filter { it.highlight }.map { it.text })
        assertTrue(result.plainText().length < 100, result.plainText())

        val strongs = osisWith(
            element("p", Text(filler + "the")),
            element("p", lemmaWord("strong:H0430", "vine")),
            element("p", Text(filler)),
        )
        val excerpt = CommonSearchHighlighter.highlight(strongs, emptyList(), listOf("strong:h0*430"), excerptLength = 60)
        assertEquals(listOf("vine"), excerpt.runs.filter { it.bold }.map { it.text })
        assertTrue("the vine word" in excerpt.plainText(), excerpt.plainText())
        assertTrue(excerpt.plainText().length < 100, excerpt.plainText())
    }

    /** #4425: a MyBible footnote marker is not shown on the page, so it is not shown in a search result either. */
    @Test fun myBibleMarkersAndNumbersAreLeftOut() {
        val osis = osisWith(Text("The king"), Element("f").apply { text = "①" }, Text(" of that land"),
            Element("S").apply { text = "776" }, Text("."))
        for (lemmas in listOf(emptyList(), listOf("strong:h0*430"))) {
            val result = CommonSearchHighlighter.highlight(osis, listOf("land"), lemmas)
            assertEquals("The king of that land.", result.runs.joinToString("") { it.text })
        }
    }
}
