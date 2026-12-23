package net.bible.service.sword

import com.nhaarman.mockitokotlin2.mock
import net.bible.service.download.FakeBookFactory
import org.crosswire.jsword.passage.DefaultLeafKeyList
import org.crosswire.jsword.passage.DistinctPassage
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.system.Versifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookAndKeyListTest {
    private val kjv = Versifications.instance().getVersification("KJV")!!
    private val book = FakeBookFactory(mock()).giveDoesNotExist("ListBook")

    private fun key(verse: Int) =
        BookAndKey(DistinctPassage(kjv).apply { addAll(Verse(kjv, BibleBook.GEN, 1, verse)) }, book)

    private fun list() = BookAndKeyList().apply {
        addAll(key(1))
        addAll(key(2))
    }

    @Test
    fun cloneHasTheSameKeysAndOsisRef() {
        val original = list()
        val copy = original.clone()
        assertTrue((copy as Any) is BookAndKeyList)
        assertNotSame(original, copy)
        assertEquals(original.getOsisRef(), copy.getOsisRef())
        assertEquals(original.getCardinality(), copy.getCardinality())
        assertEquals(2, copy.getCardinality())
    }

    @Test
    fun cloneDoesNotShareTheList() {
        val original = list()
        val copy = original.clone()
        copy.addAll(key(3))
        assertEquals(2, original.getCardinality())
        assertEquals(3, copy.getCardinality())
    }

    @Test
    fun serializedKeyKeepsTheUncertaintyOfAStrongsNumber() {
        val books = FakeBookFactory(mock())
        val uncertain = StrongsUncertain(listOf("H0935", "H3068"), ai = true)
        val original = BookAndKey(Verse(kjv, BibleBook.GEN, 1, 1), book, strongsUncertain = uncertain)
        val restored = BookAndKeySerialized.fromJSON(original.serialized).resolve(books)
        assertEquals(uncertain, restored.strongsUncertain)
    }

    @Test
    fun serializedKeyWithoutUncertaintyStillOpens() {
        val old = """{"key":"Gen.1.1","document":"ListBook","ordinalRange":null,"htmlId":"x"}"""
        val restored = BookAndKeySerialized.fromJSON(old).resolve(FakeBookFactory(mock()))
        assertEquals("x", restored.htmlId)
        assertNull(restored.strongsUncertain)
    }

    /** History drops a step whose key equals the previous one: the two show different pages. */
    @Test
    fun listsThatDifferOnlyInUncertaintyAreNotEqual() {
        fun list(uncertain: StrongsUncertain?) =
            bookAndKeyListOf(listOf(BookAndKey(DefaultLeafKeyList("01961"), strongsUncertain = uncertain)))
        val alternative = StrongsUncertain(listOf("H0935"), ai = false)
        assertNotEquals(list(null), list(alternative))
        assertNotEquals(list(alternative), list(StrongsUncertain(emptyList(), ai = false)))
        assertEquals(list(null), list(null))
        assertEquals(list(alternative), list(alternative.copy()))
        assertEquals(list(null).hashCode(), list(alternative).hashCode())
    }
}
