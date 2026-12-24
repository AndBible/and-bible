package net.bible.service.sword.epub

import net.bible.sharedcore.search.EpubSearchMode
import net.bible.sharedcore.search.adjustSearchText
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The queries [adjustSearchText] builds, run against the real FTS5 table of an EPUB index (#4353). */
class EpubSearchQueryTest {
    @get:Rule val folder = TemporaryFolder()

    private val texts = listOf(
        "Romans 8:18 I don't know",
        "god said let there be light",
        "don’t stop the blessing",
        "he said \"yes\" - to god",
        "a smile \uD83D\uDE42 here",
    )

    private fun withIndex(block: (EpubSearch) -> Unit) {
        val search = EpubSearch(folder.root.resolve("search.db").toOkioPath())
        try {
            search.createTable()
            search.addContent(1, texts.mapIndexed { i, t -> EpubSearchRow(i, t) })
            search.commitIndex()
            block(search)
        } finally {
            search.close()
        }
    }

    private fun EpubSearch.hits(mode: EpubSearchMode, query: String) =
        search(adjustSearchText(mode, query)).map { it.ordinal }.sorted()

    @Test fun wordModesAcceptPunctuation() = withIndex {
        for (mode in listOf(EpubSearchMode.ALL_WORDS, EpubSearchMode.ANY_WORD)) {
            assertEquals(listOf(0), it.hits(mode, "8:18"))
            assertEquals(listOf(0, 2), it.hits(mode, "don't"))
            assertEquals(listOf(1, 3), it.hits(mode, "god  -"))
            assertEquals(listOf(2), it.hits(mode, "bless*"))
            assertEquals(listOf(3), it.hits(mode, "\"yes\""))
            assertEquals(listOf(1), it.hits(mode, "(light)"))
        }
        assertEquals(listOf(1, 3), it.hits(EpubSearchMode.ALL_WORDS, "god said"))
        assertEquals(listOf(0), it.hits(EpubSearchMode.ALL_WORDS, "8:18 don't"))
        assertEquals(listOf(0, 1, 3), it.hits(EpubSearchMode.ANY_WORD, "8:18 god"))
    }

    @Test fun anIndexedEmojiIsFoundAlone() = withIndex {
        assertEquals(listOf(4), it.hits(EpubSearchMode.ALL_WORDS, "\uD83D\uDE42"))
    }

    @Test fun phraseModeAcceptsQuotes() = withIndex {
        assertEquals(listOf(3), it.hits(EpubSearchMode.PHRASE, "said \"yes"))
        assertEquals(listOf(0), it.hits(EpubSearchMode.PHRASE, "8:18 I don't"))
    }

    @Test fun nothingSearchableFindsNothing() = withIndex {
        for (mode in listOf(EpubSearchMode.ALL_WORDS, EpubSearchMode.ANY_WORD, EpubSearchMode.PHRASE)) {
            for (query in listOf("", "  ", "- : *", "\"")) {
                assertEquals("$mode '$query'", emptyList<Int>(), it.hits(mode, query))
            }
        }
    }
}
