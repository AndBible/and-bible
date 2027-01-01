/*
 * Copyright (c) 2020-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.service.sword

import kotlin.jvm.Transient
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer
import net.bible.android.control.page.OrdinalRange
import net.bible.android.control.versification.toVerseRange
import net.bible.sharedcore.platform.AppJson
import net.bible.sharedlogic.knowledgegraph.KgWordTap
import net.bible.service.common.shortName
import net.bible.service.download.FakeBookFactory
import net.bible.service.download.doesNotExist
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookManager
import org.crosswire.common.util.ItemIterator
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.passage.DefaultKeyList
import org.crosswire.jsword.passage.Key
import org.crosswire.jsword.passage.RangedPassage
import org.crosswire.jsword.passage.RestrictionType

/**
 * A Strong's number that is uncertain in the Bible text it was opened from.
 *
 * @property alternatives the other numbers the word may have, as in the text (e.g. `H0935`); may be empty
 */
@Serializable
data class StrongsUncertain(val alternatives: List<String>) {
    /** `unsure=H0935,H3068`: a part of a stored key ([BookAndKeyList.storedRef]). */
    internal val storedForm: String get() = STORED_PREFIX + alternatives.joinToString(",")

    companion object {
        private const val STORED_PREFIX = "unsure="

        /** Reads [storedForm]; null when [stored] is missing or something else. */
        internal fun fromStoredForm(stored: String?): StrongsUncertain? {
            if (stored?.startsWith(STORED_PREFIX) != true) return null
            return StrongsUncertain(stored.removePrefix(STORED_PREFIX).split(",").filter { it.isNotEmpty() })
        }
    }
}

@Serializable
class BookAndKeySerialized(
    val key: String,
    val document: String,
    val ordinalRange: OrdinalRange?,
    val htmlId: String?,
    val strongsUncertain: StrongsUncertain? = null,
) {

    fun resolve(fakeBookFactory: FakeBookFactory): BookAndKey {
        val book = Books.installed().getBook(document) ?: fakeBookFactory.giveDoesNotExist(document)
        var key = book.getKey(key)
        if(key is RangedPassage) {
           key = key.toVerseRange
        }
        return BookAndKey(key, book, ordinalRange, htmlId, strongsUncertain)
    }

    companion object {
        fun fromJSON(str: String): BookAndKeySerialized = AppJson.decodeFromString(serializer(), str)
    }
}

class BookAndKey(
    _key: Key,
    document: Book? = null,
    @Transient val ordinal: OrdinalRange? = null,
    @Transient val htmlId: String? = null,
    /** Set when this is the dictionary entry of an uncertain Strong's number. */
    @Transient val strongsUncertain: StrongsUncertain? = null,
): Key {
    val serialized: String get() {
        val s = BookAndKeySerialized(key.getOsisRef(), documentInitials, ordinal, htmlId, strongsUncertain)
        return AppJson.encodeToString(serializer(), s)
    }

    val key: Key = if(_key is BookAndKey) {
        if(_key.document != document) {
            throw RuntimeException("Document does not match")
        }
        _key.key
    } else _key

    private val documentInitials = document?.initials?: ""

    @Transient var _document: Book? = document

    val document: Book?
        get() {
            if (_document == null) {
                _document = Books.installed().getBook(documentInitials)
            }

            if(_document?.doesNotExist == true) {
                val real = Books.installed().getBook(documentInitials)
                if(real != null) {
                    _document = real
                }
            }
            return _document
        }

    override fun compareTo(other: Key?): Int = key.compareTo(other)

    override fun iterator(): MutableIterator<Key> = ItemIterator(this)

    override fun clone(): Key = BookAndKey(key.clone(), document, strongsUncertain = strongsUncertain)

    override fun getName(): String = if(document == null) key.getName() else "${document?.abbreviation}: ${key.getName()}"

    val shortName: String get() {
        return if(document == null) key.shortName else "${document?.abbreviation}: ${key.shortName}"
    }

    override fun getName(base: Key?): String = getName()

    override fun getRootName(): String = getName()

    override fun getOsisRef(): String = "${document?.initials}:${key.getOsisRef()}"

    override fun getOsisID(): String = "${document?.initials}:${key.getOsisID()}"

    override fun getParent(): Key? = null

    override fun canHaveChildren(): Boolean = false

    override fun getChildCount(): Int = 0

    override fun getCardinality(): Int = 1

    override fun isEmpty(): Boolean = false

    override fun contains(key: Key?): Boolean = this == key

    override fun addAll(key: Key?): Unit = throw UnsupportedOperationException()

    override fun removeAll(key: Key?): Unit = throw UnsupportedOperationException()

    override fun retainAll(key: Key?): Unit = throw UnsupportedOperationException()

    override fun clear(): Unit = throw UnsupportedOperationException()

    override fun get(index: Int): Key? {
        if(index == 0) return this
        return null
    }

    override fun indexOf(that: Key?): Int {
        if(this == that) return 0
        return -1
    }

    override fun blur(by: Int, restrict: RestrictionType?): Unit = throw UnsupportedOperationException()

    override fun blur(by: Int, restrict: RestrictionType?, blurDown: Boolean, blurUp: Boolean): Unit =
        throw UnsupportedOperationException()

}

class BookAndKeyList: DefaultKeyList() {
    private var customName: String? = null

    /** Set when the list is of a tapped word that the knowledge graph has something for. */
    var wordTap: KgWordTap? = null

    override fun setName(name: String?) {
        customName = name
    }

    /** Compact localized titles for every multi-reference entry point, including restored windows. */
    override fun getName(): String = customName ?: tappedNumbers ?: map {
        (it as? BookAndKey)?.shortName ?: it.shortName
    }.distinct().joinToString(", ")

    /** The name of a list without entries, which a word tap can make when there is no dictionary. */
    private val tappedNumbers: String?
        get() = wordTap?.takeIf { isEmpty() }?.words?.map { it.strong }?.distinct()?.joinToString(", ")

    /** An independent copy: same keys in the same order, no shared list. */
    override fun clone(): BookAndKeyList = BookAndKeyList().also { copy ->
        for (key in this) copy.addAll(key)
        copy.setName(customName)
        copy.wordTap = wordTap
    }

    override fun getOsisRef(): String {
        return this.joinToString("||") { it.getOsisRef() }
    }

    /**
     * [getOsisRef] for storing the list in a window's page: the reference of an uncertain Strong's number gets a third
     * part, `document:key:unsure=H0935`. App versions that do not know it read only the first two parts.
     * [wordTap] is a further entry, of a document that app versions without the knowledge graph do not have and drop.
     */
    val storedRef: String get() = (map { key ->
        val uncertain = (key as? BookAndKey)?.strongsUncertain
        if (uncertain == null) key.getOsisRef() else "${key.getOsisRef()}:${uncertain.storedForm}"
    } + listOfNotNull(wordTap?.let { "${KnowledgeGraphBookManager.INITIALS}:${it.storedForm}" })).joinToString("||")

    /** Lists that differ only in uncertainty or in the tapped word show different pages, so history must keep both. */
    override fun equals(other: Any?): Boolean =
        super.equals(other) && uncertainties == (other as BookAndKeyList).uncertainties && wordTap == other.wordTap

    override fun hashCode(): Int = super.hashCode()

    private val uncertainties get() = map { (it as? BookAndKey)?.strongsUncertain }

}

fun bookAndKeyListOf(keys: Collection<BookAndKey>): BookAndKeyList {
    val list = BookAndKeyList()
    for (it in keys) {
        list.addAll(it)
    }
    return list
}

/**
 * The key's own name, without the `"<document abbreviation>: "` prefix [BookAndKey.getName] adds.
 *
 * For rendering a key on a screen whose document is already established — an EPUB search (which
 * targets exactly one book) and a chapter/key picker (which lists exactly one book's keys). Everywhere
 * a key can appear next to keys from OTHER documents — bookmarks, history, multi-document result
 * lists — the prefix is what tells them apart, so those keep using [Key.getName].
 *
 * A no-op for any key that is not a [BookAndKey], which is why all three `KeyRow` builders can call
 * it uniformly rather than the general-book one alone.
 */
val Key.nameWithoutDocument: String get() = (this as? BookAndKey)?.key?.getName() ?: getName()
