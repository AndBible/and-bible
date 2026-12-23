package net.bible.service.sword

import fi.sykero.kdom.Document
import fi.sykero.kdom.Element
import fi.sykero.kdom.input.KdomBuilder
import net.bible.android.control.speak.AdvancedSpeakSettings
import net.bible.android.control.speak.SpeakPhrases
import net.bible.android.database.bookmarks.PlaybackSettings
import net.bible.android.database.bookmarks.SpeakSettings
import net.bible.service.device.speak.TextCommand
import net.bible.service.format.SaxTextPolicy
import net.bible.service.format.osistohtml.osishandlers.OsisToBibleSpeak
import net.bible.service.format.osistohtml.osishandlers.OsisToCanonicalTextSaxHandler
import net.bible.service.format.osistohtml.osishandlers.OsisToSpeakTextSaxHandler
import net.bible.sharedlogic.settings.DatabaseAppSettings
import org.crosswire.common.xml.JDOMSAXEventProvider
import org.crosswire.common.xml.SAXEventProvider
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookData
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.strongs.StoredTags
import org.crosswire.jsword.book.strongs.StrongsOverlay
import org.crosswire.jsword.book.strongs.StrongsOverlayProvider
import org.crosswire.jsword.book.strongs.StrongsOverlays
import org.crosswire.jsword.book.strongs.StrongsTokenizer
import org.crosswire.jsword.book.strongs.applyStrongs
import org.crosswire.jsword.book.strongs.verseCheck
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.passage.Key
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The texts [SwordContentFacade] makes for bookmarks, sharing and speech are the same with and without a Strong's
 * add-on that tags every word. Bookmark offsets are positions in this text. Failures give verse ids and lengths only,
 * because the modules are copyrighted.
 */
class StrongsAddonTextTest {
    private val phrases = SpeakPhrases("first", "second", "third", "fourth", "fifth", "book", "chapter")
    private val advanced = AdvancedSpeakSettings(DatabaseAppSettings({ error("No settings needed") }, { false }))

    /** Every extractor's text by name. */
    private fun texts(events: SAXEventProvider): Map<String, String> = buildMap {
        for (policy in SaxTextPolicy.entries) {
            for (compatibleOffsets in listOf(true, false)) {
                val canonical = OsisToCanonicalTextSaxHandler(compatibleOffsets, policy)
                events.provideSAXEvents(canonical)
                put("canonical $policy compatibleOffsets=$compatibleOffsets", canonical.toString())
            }
            val speech = OsisToSpeakTextSaxHandler(false, policy)
            events.provideSAXEvents(speech)
            put("speech $policy", speech.toString())
        }
    }

    /** What reading a Bible aloud says: one entry for each command, because a voice pauses between them. */
    private fun bibleSpeech(events: SAXEventProvider, policy: SaxTextPolicy): List<String> {
        val handler = OsisToBibleSpeak(SpeakSettings(playbackSettings = PlaybackSettings()), phrases, advanced, 4000, policy)
        events.provideSAXEvents(handler)
        return handler.speakCommands.map { if (it is TextCommand) "${it.type} ${it.joinToPrevious} ${it.text}" else it::class.simpleName!! }
    }

    private fun verse(osis: String): Document = KdomBuilder().build("<div><verse osisID=\"Gen.1.1\">$osis</verse></div>")

    @Test
    fun textOfEverySeparatorAndElementIsTheSame() {
        val cases = listOf(
            "one\ntwo", "one\ttwo", "one\u2009two", "one\u00a0two", "one  two", "one \n two", " one two", "one two ", "  one  ",
            "one, two - three: 'four' \"five\"", "one &amp;amp; two &amp;lt; three", "one&amp;nbsp;two",
            "one<seg>two three</seg>four", "one <seg> two\tthree </seg> four",
            "one<note type=\"study\">two\nthree</note> four", "one <divineName>two\u2009three</divineName>, four",
            "<title>one\ntwo</title>three  four", "<title canonical=\"true\">one\ntwo</title>three  four",
            "<l>one\ntwo</l><l>three</l>", "<q marker=\"“\">one\ttwo</q> three", "one <reference osisRef=\"Gen.1.2\">two\nthree</reference> four",
        )
        val changed = cases.filter { osis ->
            val plain = JDOMSAXEventProvider(verse(osis))
            val document = verse(osis)
            val content = document.rootElement.getChild("verse")!!.content
            assertTrue(applyStrongs(content, tagsForAll(StrongsTokenizer.tokens(content).map { it.text })), osis)
            val tagged = JDOMSAXEventProvider(document)
            texts(plain) != texts(tagged) || SaxTextPolicy.entries.any { bibleSpeech(plain, it) != bibleSpeech(tagged, it) }
        }
        assertEquals(emptyList(), changed)
    }

    @Test fun finStlk2017() = assertTextsAreTheSame("FinSTLK2017")

    @Test fun finRk() = assertTextsAreTheSame("FinRK")

    private fun tagsForAll(tokens: List<String>) =
        StoredTags(verseCheck(tokens), tokens.indices.joinToString(";") { "$it=H1" })

    /** Tags every token of the verse being read, from what the source filter gives for that verse. */
    private inner class TagEverything(private val book: Book) : StrongsOverlay {
        override val id = "TagEverything"
        override val version = "1"
        lateinit var verse: Key
        var words = 0

        override fun tags(osisId: String): StoredTags {
            val osis = (book.bookMetaData as SwordBookMetaData).filter.toOSIS(book, verse, book.getRawText(verse))
            val tokens = StrongsTokenizer.tokens(osis).map { it.text }
            words = tokens.size
            return tagsForAll(tokens)
        }
    }

    private fun assertTextsAreTheSame(initials: String) {
        val book = Books.installed().getBook(initials)
        assumeTrue("$initials is not in ~/.sword: its bookmark and speech texts were NOT checked", book != null)
        val overlay = TagEverything(book!!)
        val changed = LinkedHashMap<String, MutableList<String>>()
        var verses = 0
        val saved = StrongsOverlays.provider
        try {
            for (verse in book.getGlobalKeyList()) {
                StrongsOverlays.provider = null
                val plain = BookData(book, verse).getSAXEventProvider()
                overlay.verse = verse
                overlay.words = 0
                StrongsOverlays.provider = StrongsOverlayProvider { overlay }
                val data = BookData(book, verse)
                val tagged = data.getSAXEventProvider()
                if (overlay.words == 0) continue
                verses++
                assertEquals(overlay.words, numberedWords(data.osisFragment), "numbers in ${verse.getOsisID()}")
                val expected = texts(plain)
                for ((name, text) in texts(tagged)) {
                    val before = expected.getValue(name)
                    if (text != before) changed.getOrPut(name) { ArrayList() } += "${verse.getOsisID()} (${before.length} -> ${text.length})"
                }
                for (policy in SaxTextPolicy.entries) {
                    if (bibleSpeech(plain, policy) != bibleSpeech(tagged, policy)) {
                        changed.getOrPut("Bible speech $policy") { ArrayList() } += verse.getOsisID()
                    }
                }
            }
        } finally {
            StrongsOverlays.provider = saved
        }
        println("$initials: $verses verses compared")
        assertTrue(verses > 30_000, "$initials: only $verses verses compared")
        assertTrue(changed.isEmpty(), "$initials: " + changed.map { (name, ids) -> "$name: ${ids.size} verses, first ${ids.take(5)}" })
    }

    private fun numberedWords(element: Element): Int =
        element.getChildren("w").count { it.getAttributeValue("lemma") == "strong:H01" } +
            element.children.sumOf { numberedWords(it) }
}
