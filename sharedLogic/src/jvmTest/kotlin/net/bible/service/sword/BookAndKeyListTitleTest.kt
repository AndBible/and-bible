package net.bible.service.sword

import net.bible.sharedlogic.knowledgegraph.KgWordTap
import org.crosswire.common.util.KLocale
import org.crosswire.jsword.internationalisation.LocaleProvider
import org.crosswire.jsword.internationalisation.LocaleProviderManager
import org.crosswire.jsword.passage.DefaultLeafKeyList
import org.crosswire.jsword.passage.PassageKeyFactory
import org.crosswire.jsword.versification.BookName
import org.crosswire.jsword.versification.system.Versifications
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class BookAndKeyListTitleTest {
    private val kjv = Versifications.instance().getVersification("KJV")

    private fun references(vararg refs: String) = bookAndKeyListOf(refs.map {
        BookAndKey(PassageKeyFactory.instance().getKey(kjv, it))
    })

    @Test
    fun titleAbbreviatesReferencesWithoutDroppingTheVerse() {
        val before = BookName.isFullBookName()
        try {
            BookName.setFullBookName(true)
            assertEquals("Ecc 7:29, Gen 1:26", references("Eccl.7.29", "Gen.1.26").getName())
            assertEquals(true, BookName.isFullBookName())
        } finally {
            BookName.setFullBookName(before)
        }
    }

    @Test
    fun duplicateReferencesAppearOnlyOnceInTheTitleWithoutChangingContent() {
        val list = references("Eccl.7.29", "Gen.1.26", "Eccl.7.29")
        assertEquals("Ecc 7:29, Gen 1:26", list.getName())
        assertEquals(3, list.getCardinality())
        assertEquals("null:Eccl.7.29||null:Gen.1.26||null:Eccl.7.29", list.getOsisRef())
    }

    @Test
    fun titleUsesLocalizedAbbreviations() {
        val list = references("Eccl.7.29", "Gen.1.26")
        val provider = LocaleProviderManager.getLocaleProvider()
        try {
            LocaleProviderManager.setLocaleProvider(object : LocaleProvider {
                override fun getUserLocale() = KLocale("fi")
            })
            assertEquals("Saarn 7:29, 1Moos 1:26", list.getName())
        } finally {
            LocaleProviderManager.setLocaleProvider(provider)
        }
    }

    @Test
    fun titleRetainsRangesAndChapterReferences() {
        assertEquals("Gen 1:26-28, Gen 2", references("Gen.1.26-Gen.1.28", "Gen.2").getName())
    }

    @Test
    fun unnamedCloneRecomputesTitleWhenReferencesChange() {
        val original = references("Eccl.7.29")
        val copy = original.clone()
        copy.addAll(BookAndKey(PassageKeyFactory.instance().getKey(kjv, "Gen.1.26")))
        assertEquals("Ecc 7:29", original.getName())
        assertEquals("Ecc 7:29, Gen 1:26", copy.getName())
    }

    @Test
    fun customTitlesAndTheirClonesArePreserved() {
        val list = references("Gen.1.26")
        list.setName("Dictionary lookup")
        assertEquals("Dictionary lookup", list.getName())
        assertEquals("Dictionary lookup", list.clone().getName())
        list.setName(null)
        assertEquals("Gen 1:26", list.getName())
    }

    @Test
    fun nonVerseKeysKeepTheirNames() {
        val list = bookAndKeyListOf(listOf(BookAndKey(DefaultLeafKeyList("Dictionary entry"))))
        assertEquals("Dictionary entry", list.getName())
        assertEquals("", BookAndKeyList().getName())
    }

    private val tap = KgWordTap(listOf(KgWordTap.Word(1001001, "H9001", null), KgWordTap.Word(1001001, "H9011", 2)))

    @Test fun wordTapTellsListsApartAndIsCloned() {
        val plain = references("Gen.1.1")
        val tapped = references("Gen.1.1").apply { wordTap = tap }
        assertNotEquals(plain, tapped)
        assertNotEquals(tapped, plain)
        assertEquals(tapped, references("Gen.1.1").apply { wordTap = tap })
        assertEquals(tap, tapped.clone().wordTap)
        assertEquals(plain.getOsisRef(), tapped.getOsisRef())
    }

    @Test fun wordTapIsAPartOfTheStoredReference() {
        val list = references("Gen.1.1").apply { wordTap = tap }
        assertEquals("null:Gen.1.1||AndBibleKnowledgeGraph:1001001,H9001,;1001001,H9011,2", list.storedRef)
        assertEquals("AndBibleKnowledgeGraph:1001001,H9001,;1001001,H9011,2", BookAndKeyList().apply { wordTap = tap }.storedRef)
        assertEquals("null:Gen.1.1", references("Gen.1.1").storedRef)
        assertEquals(tap, KgWordTap.fromStoredForm(tap.storedForm))
        val unsure = KgWordTap(tap.words.map { it.copy(isUnsure = true) })
        assertEquals("1001001,H9001,,unsure;1001001,H9011,2,unsure", unsure.storedForm)
        assertEquals(unsure, KgWordTap.fromStoredForm(unsure.storedForm))
    }

    @Test fun aMalformedStoredWordTapIsIgnored() {
        for (stored in listOf("", "1001001,H9001", "x,H9001,", "0,H9001,", "1001001,Q1,", "1001001,H9001,x",
            "1001001,H9001,0", "1001001,H9001,;", "1001001,H9001,,", "1001001,H9001,,sure", "1001001,H9001,,unsure,")) {
            assertNull(KgWordTap.fromStoredForm(stored), stored)
        }
    }

    @Test fun aListWithoutEntriesIsNamedByTheNumbersOfTheTap() {
        assertEquals("H9001, H9011", BookAndKeyList().apply { wordTap = tap }.getName())
        assertEquals("Gen 1:1", references("Gen.1.1").apply { wordTap = tap }.getName())
    }
}
