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

import androidx.annotation.VisibleForTesting
import net.bible.service.format.osistohtml.osishandlers.SpeakReferenceText
import org.crosswire.common.util.KLocale
import org.crosswire.jsword.internationalisation.LocaleProviderManager
import net.bible.sharedlogic.sync.bookNameMonitor
import net.bible.sharedlogic.util.currentTimeMillis
import net.bible.sharedlogic.sync.withMonitor

import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.settings.StrongsNumbering
import net.bible.sharedcore.settings.strongsGreekNumbering
import net.bible.android.control.speak.SpeakPlatform

import net.bible.sharedcore.log.Log
import net.bible.sharedcore.reading.collapseWhitespace
import net.bible.sharedcore.reading.collapsedOffset
import net.bible.sharedcore.reading.trimEndWithPageGaps
import net.bible.sharedcore.reading.withoutPageGaps
import androidx.collection.LruCache
import kotlinx.atomicfu.locks.synchronized
import kotlinx.atomicfu.locks.SynchronizedObject
import net.bible.android.database.bookmarks.KJVA
import net.bible.android.database.bookmarks.SpeakSettings
import net.bible.android.control.speak.AdvancedSpeakSettings
import net.bible.service.common.useKdomBuilder
import net.bible.sharedcore.docs.SiteLinks
import net.bible.sharedcore.reading.ShareVersesEntry
import net.bible.sharedcore.reading.ShareVersesInput
import net.bible.service.device.speak.SpeakCommand
import net.bible.service.device.speak.SpeakCommandArray
import net.bible.service.device.speak.TextCommand
import net.bible.service.format.osistohtml.osishandlers.OsisToBibleSpeak
import net.bible.service.format.osistohtml.osishandlers.OsisToCanonicalTextSaxHandler
import net.bible.service.format.osistohtml.osishandlers.OsisToSpeakTextSaxHandler
import net.bible.service.sword.epub.EpubBackend
import net.bible.service.sword.epub.epubBackend
import net.bible.service.sword.epub.isEpub
import net.bible.service.sword.epub.xhtmlNamespace
import org.crosswire.common.xml.JDOMSAXEventProvider
import org.crosswire.common.xml.SAXEventProvider
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.BookData
import org.crosswire.jsword.book.BookException
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.book.sword.SwordGenBook
import org.crosswire.jsword.passage.Key
import org.crosswire.jsword.passage.NoSuchKeyException
import org.crosswire.jsword.passage.PassageKeyFactory
import org.crosswire.jsword.passage.RestrictionType
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.jsword.versification.BibleNames
import org.crosswire.jsword.versification.BookName
import org.crosswire.jsword.versification.Versification
import org.crosswire.jsword.versification.VersificationConverter
import org.koin.mp.KoinPlatform
import fi.sykero.kdom.Document
import fi.sykero.kdom.Element
import fi.sykero.kdom.Namespace
import fi.sykero.kdom.Text
import fi.sykero.kdom.sax.ContentHandler
import kotlin.math.min


open class OsisError(xmlMessage: String, val stringMsg: String) : Exception(xmlMessage) {
    constructor(msg: String): this(msg, msg)
    // Inline errors are rendered inside module fragments, whose direction can differ from the UI text.
    val xml: Element = useKdomBuilder { it.build("<div dir=\"auto\">$xmlMessage</div>").rootElement }
}

class DocumentNotFound(xmlMessage: String, stringMsg: String) : OsisError(xmlMessage, stringMsg) {
    constructor(msg: String): this(msg, msg)
}
class JSwordError(message: String) : OsisError(message, message)

/** JSword facade
 *
 * @author Martin Denham [mjdenham at gmail dot com]
 */

class SwordContentFacade(
    private val strings: CoreStrings,
    private val environment: AppEnvironment,
    private val htmlToPlainText: HtmlToPlainText,
    private val advancedSpeakSettings: AdvancedSpeakSettings,
    private val speakPlatform: SpeakPlatform,
    internal val saxTextPolicy: net.bible.service.format.SaxTextPolicy,
) {
    companion object {
        private const val docCacheSize = 25
        private val osisFragmentCache = LruCache<String, Element>(docCacheSize)
        private val plainTextCache = LruCache<String, Map<Int, String>>(docCacheSize)

        private val cacheLock = SynchronizedObject()

        /** Counts the evictions: what was read before one may be outdated, and is not cached when it is ready after it. */
        private var evictions = 0
        private fun evictions(): Int = synchronized(cacheLock) { evictions }

        private fun <T : Any> LruCache<String, T>.putUnlessEvicted(key: String, value: T, evictionsBefore: Int) {
            synchronized(cacheLock) { if (evictions == evictionsBefore) put(key, value) }
        }

        /** top level method to fetch html from the raw document data
         */
        fun clearCaches(): Unit = synchronized(cacheLock) {
            evictions++
            osisFragmentCache.evictAll()
            plainTextCache.evictAll()
        }

        fun evictBook(initials: String): Unit = synchronized(cacheLock) {
            evictions++
            val prefix = "$initials-"
            osisFragmentCache.snapshot().keys
                .filter { it.startsWith(prefix) }
                .forEach { osisFragmentCache.remove(it) }
            plainTextCache.snapshot().keys
                .filter { it.startsWith(prefix) }
                .forEach { plainTextCache.remove(it) }
        }

        private val dashesRe = Regex("""\p{Pd}""")

        /**
         * A book name (one word, optionally numbered) followed by a chapter AND a verse: "1 joh 3 16", "revel 3:20".
         * Only such a query may resolve its book name by prefix (#4089): a number pair after a word is a reference
         * in practice, while a word alone or with one number must stay a word search (#2380).
         */
        private val chapterAndVerseRe = Regex(
            """^\s*(?:[1-3]|i{1,3})?\s*\p{L}[\p{L}.]*\s*\d+\s*[:.\s]\s*\d+(?:\s*-\s*\d+)?\s*$""",
            RegexOption.IGNORE_CASE,
        )

        /**
         * The passage [searchRef_] names, or null when it is not a reference (then Find runs it as a word search).
         * Book names are matched exactly in the UI language, then in [lang]; a query shaped like
         * book-chapter-verse ([chapterAndVerseRe]) then also matches abbreviated book names by prefix, but only when the
         * caller opts in with [allowAbbreviatedBook] (Find's reference path). Prefix matching also matches reverse
         * prefixes ("Michael 3:5" -> Micah), so EPUB auto-linking and other callers keep exact matching.
         * A key that names only a book (chapter 0) is not a reference.
         */
        fun resolveRef(searchRef_: String, lang: String, v11n: Versification, allowAbbreviatedBook: Boolean = false): Key? {
            val searchRef = searchRef_.replace(dashesRe, "-")
            val bibleNames = BibleNames.instance()

            fun getKey(): Key? {
                val k =
                    try { PassageKeyFactory.instance().getKey(v11n, searchRef) }
                    catch (e: Exception) { null }
                if(k != null &&
                    try {
                        k.getRangeAt(0, RestrictionType.NONE)?.start?.chapter
                    } catch (e: Exception) {
                        Log.e(TAG, "k.getRangeAt exception", e)
                        null
                    } == 0
                )  {
                    return null
                }
                return k
            }

            fun getKey(fuzzy: Boolean, language: String?): Key? = withMonitor(bibleNames) {
                val provider = LocaleProviderManager.getLocaleProvider() as? OverridableLocaleProvider
                if (language != null) provider?.override = KLocale(language)
                val orig = bibleNames.enableFuzzy
                bibleNames.enableFuzzy = fuzzy
                try {
                    getKey()
                } finally {
                    bibleNames.enableFuzzy = orig
                    if (language != null) provider?.override = null
                }
            }

            val otherLanguage = lang.takeIf { it != LocaleProviderManager.getLocale().language }
            val attempts = buildList {
                add(false to null)
                if (otherLanguage != null) add(false to otherLanguage)
                if (allowAbbreviatedBook && chapterAndVerseRe.matches(searchRef)) {
                    add(true to null)
                    if (otherLanguage != null) add(true to otherLanguage)
                }
            }
            for ((fuzzy, language) in attempts) {
                getKey(fuzzy, language)?.let { return it }
            }
            return null
        }
        /**
         * Render-cache key. An EPUB key also names its module owner: a render of a replaced owner that finishes
         * after its same-initials replacement was published must not be served for the replacement.
         * Keeps the "$initials-" prefix that [evictBook] relies on.
         */
        private fun renderCacheKey(book: Book?, key: Key?): String {
            val owner = book?.takeIf { it.isEpub }?.epubBackend?.stateOrNull?.ownerGeneration
            return if (owner == null) "${book?.initials}-${key?.getOsisRef()}"
            else "${book.initials}-@$owner-${key?.getOsisRef()}"
        }

        /**
         * The rendered OSIS of [key]. Unless Greek Strong's numbers are shown as in the Bible, the `<w>` elements also
         * carry the dictionary form of their number (`strong.base:`). The setting is read once and is part of the cache
         * key, so a render that is still running when the setting changes is not served for the new value.
         */
        fun readOsisFragment(book: Book?, key: Key?, strings: CoreStrings): Element {
            val numbering = KoinPlatform.getKoinOrNull()?.getOrNull<AppSettings>()?.strongsGreekNumbering()
            val withBases = numbering != null && numbering != StrongsNumbering.AS_IN_BIBLE
            val cacheKey = renderCacheKey(book, key) + if (withBases) "-strong.base" else ""

            if(book == null || key == null) {
                Log.e(TAG, "Key or book was null")
                throw OsisError(strings.errorNoContent)
            }

            osisFragmentCache.get(cacheKey)?.let { return it }

            when {
                Books.installed().getBook(book.initials) == null -> {
                    Log.w(TAG, "Book may have been uninstalled:$book")
                    val link = "<AndBibleLink href='download://?initials=${book.initials}'>${book.initials}</AndBibleLink>"
                    val errorXml = strings.documentNotInstalled(link)
                    val errorMsg = strings.documentNotInstalled(book.initials)
                    throw DocumentNotFound(errorXml, errorMsg)
                }
                !bookContainsAnyOf(book, key) -> {
                    Log.w(TAG, "KEY:" + key.getOsisID() + " not found in doc:" + book)
                    throw DocumentNotFound(strings.errorKeyNotInDocument(key.getName(), book.initials))
                }
            }

            return withMonitor(book) {
                val before = evictions()
                osisFragmentCache.get(cacheKey) ?: let {
                    Log.d(TAG, "Cache key $cacheKey not found in cache, size now ${osisFragmentCache.size()}")
                    readXmlTextStandardJSwordMethod(book, key, strings)
                        .also { if (withBases) addStrongsBases(it, StrongsForms.shared) }
                }.also {
                    osisFragmentCache.putUnlessEvicted(cacheKey, it, before)
                    Log.d(TAG, "Put to cache $cacheKey, size ${osisFragmentCache.size()}")
                }
            }
        }

        private const val TARGET_MAX_LENGTH = 150

        private val regexCache = LruCache<Int, Regex>(1000)
        private fun getCutRegex(targetLength: Int): Regex =
            regexCache.get(targetLength)
                ?: Regex("""(.{$targetLength}\p{Z}\p{L}+\p{Z}+)(\p{L}+\p{Z}.*)""")
                    .also { regexCache.put(targetLength, it) }
        private fun cutLongSentences(p: String): List<String> {
            val newPieces = mutableListOf<String>()
            if (p.length > TARGET_MAX_LENGTH) {
                val targetLength = p.length/2
                val re = getCutRegex(targetLength)
                val m = re.find(p)
                if(m == null) {
                    newPieces.add(p)
                }
                else {
                    for(part in listOf(p.slice(0 until m.range.first) + m.groupValues[1], m.groupValues[2])) {
                        if (part.length > TARGET_MAX_LENGTH*1.1) {
                            newPieces.addAll(cutLongSentences(part))
                        } else {
                            newPieces.add(part)
                        }
                    }
                }
            } else {
                newPieces.add(p)
            }
            return newPieces
        }

        /*
           IMPORTANT! This may not be changed ever! If it is changed, non-bible bookmark locations are messed up.
           Split sentences as well as possible, but avoid splitting bible references.

            before: before sentence ending punctuation marker, we allow 2 digits or non-digit.
              We want to avoid matching for example "1. John", but we can safely allow
              "... sentence ending with Matt 12. ..."
            marker:
              m1: after marker there can be also ending quotation marker
              m2: marker could be also dash.
            after: After sentence there must be a real word starting. Before word can be
              some punctuations, like quotation marks etc.
         */
        private val splitMatch = Regex(""+
            // group 1: before marker
            """((\d{2,}|\D)""" +
            // marker itself
            """(([.,;:!?。，；]["'\p{Pf}]?\p{Z}+)|(\p{Z}*\p{Pd}\p{Z}*)))"""+
            // group 6: after marker
            """(["'¡¿\p{Pi}]?\p{L})"""
        )

        fun splitSentences(text: String): List<String> {
            val matches = splitMatch.findAll(text)
            val pieces = mutableListOf<String>()
            var lastStartPosition = 0
            val currentPiece = StringBuilder()

            fun addStr(s: String) {
                if(s.length > TARGET_MAX_LENGTH) {
                    pieces.addAll(cutLongSentences(s))
                } else {
                    pieces.add(s)
                }
            }

            for(m in matches) {
                currentPiece.append(text.slice(lastStartPosition until m.range.first) + m.groupValues[1])
                addStr(currentPiece.toString())
                currentPiece.clear()
                currentPiece.append(m.groupValues[6])
                lastStartPosition = m.range.last + 1
            }
            currentPiece.append(text.slice(lastStartPosition   until text.length))
            if (currentPiece.isNotEmpty()) {
                addStr(currentPiece.toString())
            }
            return pieces
        }

        // Beginning of a bible reference: 1 John 2:3
        private const val BIBLE_REF_START =
            """(?:(?:\d\.?\p{Z}+)?\p{Lu}\p{L}+\.?)\p{Z}+(?:\d+(?::\d+)?)(?:\p{Pd}\d+(?::\d+)?)?"""

        // One continuation of it. The guards after a number (?!\d...) keep it from being cut in the middle (#4350).
        private const val BIBLE_REF_CONTINUATION = "(?:" +
            // After a comma or semicolon: ,4:5-6:7 or , 4-5, also before an ordinary word. A lone 1-5 is left out
            // when it can start the next book name (1 John, 5. Mose, 1 and 2 Corinthians).
            """[,;]\p{Z}*(?:\d{1,3}:\d{1,3}|""" +
            // (\s too in that guard: hard-wrapped XHTML text has line breaks, which \p{Z} does not match.)
            """(?![1-5]\.?[\p{Z}\s]*(?:\p{Lu}|[\p{L}&]+[\p{Z}\s]+[1-5]\.?[\p{Z}\s]*\p{Lu}))""" +
            """\d{1,3})(?!\d|:\d|\p{L})""" +
            "|" +
            // Without a separator a following number is taken only when no word comes after it.
            """\p{Z}*(?:\d+:\d+|\d+)(?!\d|:\d|\.?\p{Z}*\p{L}))""" +
            """(?:\p{Pd}\d+(?::\d+)?)?"""

        // Detect bible references, like 1 John 2:3-4, 4:5-6:7, 4-5. Group 1 is the reference without continuations.
        val bibleRefRe = Regex("($BIBLE_REF_START)(?:$BIBLE_REF_CONTINUATION)*")
        private val bibleRefContinuationRe = Regex(BIBLE_REF_CONTINUATION)

        /** Ends of the shorter forms of the [bibleRefRe] match [ref], longest first: one continuation less each. */
        private fun shorterReferenceEnds(ref: String): List<Int> {
            var end = bibleRefRe.find(ref)?.groups?.get(1)?.value?.length ?: return emptyList()
            val ends = mutableListOf<Int>()
            while (end < ref.length) {
                ends.add(end)
                end = bibleRefContinuationRe.matchAt(ref, end)?.range?.last?.plus(1) ?: break
            }
            return ends.asReversed()
        }

        fun bibleRefSplit(text: String): List<Pair<String, Boolean>> {
            val matches = bibleRefRe.findAll(text)
            val pieces = mutableListOf<Pair<String, Boolean>>()
            var lastStartPosition = 0

            for(m in matches) {
                val prevText = text.slice(lastStartPosition until m.range.first)
                if(prevText.isNotEmpty()) {
                    pieces.add(Pair(prevText, false))
                }
                pieces.add(Pair(m.groupValues[0], true))
                lastStartPosition = m.range.last + 1
            }
            val leftover = text.slice(lastStartPosition   until text.length)
            if (leftover.isNotEmpty()) {
                pieces.add(Pair(leftover, false))
            }
            return pieces
        }


        private val ns =  Namespace.getNamespace("http://www.w3.org/1999/xhtml")

        // IMPORTANT! The logic of this function not be changed ever! If it is changed, non-bible bookmark locations are messed up.
        fun addAnchors(frag: Element, lang: String, isEpub: Boolean = false): Int {
            var ordinal = 0
            val startTime = currentTimeMillis()

            fun addReference(span: Element, text: String): Boolean {
                val osisRef = resolveRef(text, lang, KJVA)?.getOsisRef() ?: return false
                val refNode = Element("reference", ns)
                refNode.addContent(Text(text))
                refNode.setAttribute("osisRef", osisRef)
                span.addContent(refNode)
                return true
            }

            fun addContent(span: Element, textContent: String) {
                if(isEpub) {
                    for ((t, isRef) in bibleRefSplit(textContent)) {
                        if (!isRef) {
                            span.addContent(Text(t))
                        } else if (!addReference(span, t)) {
                            // A continuation may not resolve ("Matt 5:3, 50 times"): drop them from the end until
                            // the rest does.
                            val end = shorterReferenceEnds(t).firstOrNull { addReference(span, t.substring(0, it)) }
                            if (end == null) Log.e(TAG, "Failed parsing ref $t")
                            span.addContent(Text(t.substring(end ?: 0)))
                        }
                    }
                } else {
                    span.addContent(Text(textContent))
                }
            }

            for(content in net.bible.service.common.XmlQueries.textsOutsideNotes(frag)) {
                if(content.text.trim().isEmpty()) continue
                val parent = content.parentElement!!
                val textContents = splitSentences(content.text)
                if (textContents.isNotEmpty()) {
                    var pos = parent.indexOf(content)
                    content.detach()
                    for (textContent in textContents) {
                        val bva = Element("BVA", ns) // BibleViewAnchor.vue
                        bva.setAttribute("ordinal", "${ordinal++}")
                        addContent(bva, textContent)
                        parent.addContent(pos++, bva)
                    }
                }
            }

            val delta = currentTimeMillis() - startTime
            Log.i(TAG, "Parsing took ${delta/1000.0} seconds")
            return ordinal
        }
        private fun readXmlTextStandardJSwordMethod(book: Book, key: Key, strings: CoreStrings): Element {
            Log.d(TAG, "readXmlTextStandardJSwordMethod: book=${book.initials}, key=${key.getOsisRef()}")
            return try {
                val data = BookData(book, key)
                val frag = data.osisFragment

                val bookCategory = book.bookCategory
                if (bookCategory == BookCategory.COMMENTARY && key.getCardinality() == 1) {
                    val verse = frag.getChild("verse")
                        ?: throw DocumentNotFound(
                            strings.errorKeyNotInDocument(key.getName(), book.initials)
                        )
                    val verseContent = verse.content.toList()
                    verse.removeContent()
                    frag.removeContent()
                    frag.addContent(verseContent)
                    addAnchors(frag, book.language.code)
                    frag
                } else if(bookCategory != BookCategory.BIBLE) {
                    if(!book.isEpub) {
                        addAnchors(frag, book.language.code)
                    }

                    frag
                } else {
                    frag
                }
            } catch (e: OsisError) {
                throw e
            } catch (e: Throwable) {
                if (e is Exception)
                    Log.e(TAG, "Parsing error", e)
                else
                    Log.e(TAG, "Parsing error $e")
                throw JSwordError(strings.errorOccurred)
            }
        }

        fun getTextWithinOrdinalsAsString(book: Book, key: Key, ordinalRange: IntRange, strings: CoreStrings): List<String> {
            val map = cachedText(book, key, strings)
            return ordinalRange.mapNotNull { map[it] }
        }


        private fun cachedText(book: Book, key: Key, strings: CoreStrings, forSpeech: Boolean = false, speakLinks: Boolean = true): Map<Int, String> = withMonitor(book) {
            val cacheKey = renderCacheKey(book, key) + if (forSpeech) "-speech-links-$speakLinks" else ""
            val before = evictions()
            plainTextCache.get(cacheKey) ?: run {
                val frag = try {
                    readOsisFragment(book, key, strings)
                } catch (e: OsisError) {
                    Log.e(TAG, "Could not read fragment", e)
                    return@run emptyMap()
                }
                val anchors = net.bible.service.common.XmlQueries.bvasBelow(frag, xhtmlNamespace).toList()
                val content = if (forSpeech) SpeakReferenceText(KLocale(book.language.code)).forAnchors(anchors, speakLinks)
                    else anchors.map(::getTextRecursively)
                val texts = anchors.zip(content).associate { (anchor, text) ->
                    anchor.getAttribute("ordinal")!!.value.toInt() to text
                }
                plainTextCache.putUnlessEvicted(cacheKey, texts, before)
                texts
            }
        }

        suspend fun ordinalRangeFor(book: Book, key: Key, strings: CoreStrings): IntRange {
            return if(book.isEpub) {
                ((book as SwordGenBook).backend as EpubBackend).getOrdinalRange(key)
            } else {
                val texts = cachedText(book, key, strings)
                val keys = texts.keys
                if (keys.isEmpty()) return 0..0
                val first = keys.min()
                val last = keys.max()
                first..last
            }
        }

        private fun getTextRecursively(element: Element): String {
            val textBuilder = StringBuilder()
            for(c in element.content) {
                if(c is Element) {
                    textBuilder.append(getTextRecursively(c))
                }
                if(c is Text) {
                    textBuilder.append(c.text)
                }
            }
            return textBuilder.toString()
        }
        /**
         * Get just the canonical text of one or more book entries without any
         * markup.
         *
         * @param book
         * the book to use
         * @param key
         * a reference, appropriate for the book, of one or more entries
         */
        fun getCanonicalText(book: Book?, key: Key?, compatibleOffsets: Boolean = false, strings: CoreStrings, saxTextPolicy: net.bible.service.format.SaxTextPolicy): String {
            return try {
                val data = BookData(book, key)
                val osissep = data.getSAXEventProvider()
                val osisHandler: ContentHandler = OsisToCanonicalTextSaxHandler(compatibleOffsets, saxTextPolicy)
                osissep.provideSAXEvents(osisHandler)
                osisHandler.toString()
            } catch (e: Exception) {
                Log.e(TAG, "Error getting text from book", e)
                strings.errorOccurred
            }
        }

        /**
         * Get text to be spoken without any markup.
         *
         * @param book
         * the book to use
         * @param key
         * a reference, appropriate for the book, of one or more entries
         */
        fun getTextToSpeak(book: Book, key: Key?, strings: CoreStrings, saxTextPolicy: net.bible.service.format.SaxTextPolicy, speakLinks: Boolean = true): String {
            return try {
                val data = BookData(book, key)
                val osissep = data.getSAXEventProvider()
                val sayReferences = BookCategory.GENERAL_BOOK == book.bookCategory
                val osisHandler = OsisToSpeakTextSaxHandler(sayReferences && speakLinks, saxTextPolicy, KLocale(book.language.code), speakLinks)
                osissep.provideSAXEvents(osisHandler)
                osisHandler.toString()
            } catch (e: Exception) {
                Log.e(TAG, "Error getting text from book", e)
                strings.errorOccurred
            }
        }

        fun search(bible: Book, searchText: String?): Key {
            // example of fetching Strongs ref - only works with downloaded indexes!
            // Book book = getDocumentByInitials("KJV");
            // Key key1 = book.find("strong:h3068");
            Log.i(TAG, "Searching:$bible Search term:$searchText")
            // This does a standard operator search. See the search
            // documentation for more examples of how to search
            val key = bible.find(searchText) //$NON-NLS-1$
            Log.i(TAG, "There are " + key!!.getCardinality() + " verses containing " + searchText)
            return key
        }

        /**
         * When checking a book contains a chapter SwordBook returns false if verse 0 is not in the chapter so this method compensates for that
         *
         * This can be removed if SwordBook.contains is converted to be containsAnyOf as discussed in JS-273
         */
        private fun bookContainsAnyOf(book: Book, key: Key): Boolean {
            try {
                if (book.contains(key)) {
                    return true
                }
                for (aKey in key) {
                    if (book.contains(aKey)) {
                        return true
                    }
                }
            } catch (e: IndexOutOfBoundsException) {
                return false
            } catch (e: NullPointerException) {
                // JSword RawLDBackend can throw NPE when module data files are not properly initialized
                return false
            }
            return false
        }

        private const val TAG = "SwordContentFacade"

    }
    /**
     * Gets the user's selected text, with markup options
     *
     * @param selection
     * verse or verse range Selection
     *
     * @param showVerseNumbers
     * if true and selection contains multiple verses, verse numbers are included
     *
     * @param advertiseApp
     * if true, an ad for the app is included
     *
     * @param showReference
     * if true, verse reference is included
     *
     * @param showReferenceAtFront
     * if true and showReference is true, the verse reference appears before the verse text
     *
     * @param abbreviateReference
     * if true and showReference is true, the verse reference is abbreviated
     *
     * @param showNotes
     * if true, any notes the user has added to any part of the selection is included
     *
     * @param showVersion
     * if true, the Bible translation version is included
     *
     * @param showSelectionOnly
     * if true, the selection is based on the user's exact text selection, not a verse or range of verses
     *
     * @param showEllipsis
     * if true and showSelectionOnly is true, an ellipsis appears where the user's exact text selection truncates verse
     * text
     *
     * @param showQuotes
     * if true, quotation marks surround the returned String
     *
     * @return
     * the selected text, with markup according to options
     */
    fun getSelectionText(
        selection: ShareSelection,
        showVerseNumbers: Boolean,
        advertiseApp: Boolean,
        showReference: Boolean = true,
        showReferenceAtFront: Boolean = false,
        abbreviateReference: Boolean = true,
        showNotes: Boolean = true,
        showVersion: Boolean = true,
        showSelectionOnly: Boolean = true,
        showEllipsis: Boolean = true,
        showQuotes: Boolean = true,
        separateVersesWithNewlines: Boolean = false,
    ): String {

        class VerseAndText(val verse: Verse, val rawText: String, val text: String)

        fun normalizeWhitespace(text: String): String {
            return if (separateVersesWithNewlines) {
                text.collapseWhitespace()
            } else {
                text
            }
        }

        val book = (Books.installed().getBook(selection.bookInitials) as? SwordBook)
        val verseTexts = selection.verseRange?.map {
            val rawText = getCanonicalText(book, it, true, strings, saxTextPolicy).trimEndWithPageGaps()
            VerseAndText(it as Verse, rawText, normalizeWhitespace(rawText))
        }?: return ""
        // The page counted the offsets in the raw text.
        fun offsetIn(rawText: String, offset: Int): Int =
            if (separateVersesWithNewlines) rawText.collapsedOffset(offset) else offset

        val startOffset = offsetIn(verseTexts.first().rawText, selection.startOffset ?: 0)
        var startVerse = verseTexts.first().text
        val endOffset = selection.endOffset?.let { offsetIn(verseTexts.last().rawText, it) } ?: verseTexts.last().text.length

        val start = startVerse.slice(0 until min(startOffset, startVerse.length))

        var startVerseNumber = ""
        if (showVerseNumbers && verseTexts.size > 1 && (!showReferenceAtFront || separateVersesWithNewlines)) {
            startVerseNumber = "${selection.verseRange?.start?.verse}. "
        }
        if (showSelectionOnly && startOffset > 0 && showEllipsis) {
            startVerseNumber = "$startVerseNumber..."
        }
        val bookLocale = Books.installed().getBook(selection.bookInitials)?.language?.code?.let { KLocale(it) }
        val isRtl = isRtlLanguage(bookLocale?.language)

        val versionText = if (showVersion) (Books.installed().getBook(selection.bookInitials)?.abbreviation) else ""
        val quotationStart = if (showQuotes) "“" else ""
        val quotationEnd = if (showQuotes) "”" else ""

        val reference = if (showReference) {
            if (abbreviateReference) {
                withMonitor(bookNameMonitor) {
                    val oldValue = BookName.isFullBookName()
                    BookName.setFullBookName(false)
                    try {
                        val verseRangeName = selection.verseRange?.getNameInLocale(null, bookLocale)
                        "$verseRangeName"
                    } finally {
                        BookName.setFullBookName(oldValue)
                    }
                }
            } else {
                val verseRangeName = selection.verseRange?.getNameInLocale(null, bookLocale)
                "$verseRangeName"
            }
        } else
            ""

        val advertise = if (shareAdvertAllowed(advertiseApp, environment.isDiscrete)) "\n\n${
            strings.verseShareAdvertise
        } (${SiteLinks.HOME_URL})" else ""
        val notesOrig = selection.notes
        val notes =
            if (showNotes && notesOrig != null)
                "\n\n" + htmlToPlainText.convert(notesOrig)
            else
                ""


        val verseTextWithGaps = when {
            verseTexts.size == 1 -> {
                val end = startVerse.slice(endOffset until startVerse.length)
                val text = startVerse.slice(startOffset until min(endOffset, startVerse.length))
                val post = if (showSelectionOnly && end.withoutPageGaps().isNotEmpty() && showEllipsis) "..." else ""
                if (!showSelectionOnly) {
                    val beforeText = start
                    val afterText = end
                    """$quotationStart$startVerseNumber$beforeText$text$afterText$quotationEnd"""
                } else {
                    "$quotationStart$startVerseNumber${text.withoutPageGaps()}$post$quotationEnd"
                }
            }
            verseTexts.size > 1 -> {
                startVerse = startVerse.slice(startOffset until startVerse.length)
                val lastVerse = verseTexts.last()
                val endVerseNum = if (showVerseNumbers) "${lastVerse.verse.verse}. " else ""
                val endVerse = lastVerse.text.slice(0 until min(lastVerse.text.length, endOffset))
                val end = lastVerse.text.slice(endOffset until lastVerse.text.length)
                
                val text = if (separateVersesWithNewlines) {
                    var result = startVerse.trimEnd()
                    if (verseTexts.size > 2) {
                        val middleVerses = verseTexts.slice(1 until verseTexts.size - 1).map {
                            if (showVerseNumbers && it.verse.verse != 0) "${it.verse.verse}. ${it.text}" else it.text
                        }
                        for (middleVerse in middleVerses) {
                            result += "\n\n$middleVerse"
                        }
                    }
                    result += "\n\n$endVerseNum$endVerse"
                    result.replace(Regex("\n{3,}"), "\n\n")
                } else {
                    var middleVerses = if (verseTexts.size > 2) {
                        verseTexts.slice(1 until verseTexts.size - 1).joinToString(" ") {
                            if (showVerseNumbers && it.verse.verse != 0) "${it.verse.verse}. ${it.text}" else it.text
                        }
                    } else ""
                    if (middleVerses.isNotEmpty()) {
                        middleVerses += " "
                    }
                    "${startVerse.trimEnd()} ${middleVerses.trimStart()}$endVerseNum$endVerse"
                }
                
                val post = if (showSelectionOnly && end.withoutPageGaps().isNotEmpty() && showEllipsis) "..." else ""

                if (!showSelectionOnly) {
                    val beforeText = start
                    val afterText = end
                    """$quotationStart$startVerseNumber$beforeText$text$afterText$post$quotationEnd"""
                } else {
                    "$quotationStart$startVerseNumber${text.withoutPageGaps()}$post$quotationEnd"
                }
            }
            else -> throw RuntimeException("what")
        }
        val verseText = verseTextWithGaps.withoutPageGaps()
        return if (showReference) {
            if (showReferenceAtFront) {
                val refText = ("$reference $versionText").trim()
                val separator = if (separateVersesWithNewlines) "\n\n" else " "
                "$refText$separator$verseText$notes$advertise"
            } else {
                val refText = if (versionText == "") reference else "$reference, $versionText"
                if (separateVersesWithNewlines) {
                    "$verseText\n\n$refText$notes$advertise"
                } else {
                    "$verseText ($refText)$notes$advertise"
                }
            }
        } else {
            "$verseText$notes$advertise"
        }
    }

    /**
     * Resolves everything [ShareVersesOptions.buildText] needs from JSword/Android for
     * [selection], without baking in any of the ten toggle-controlled formatting choices from
     * [getSelectionText] — those move to [ShareVersesOptions.buildText] (Task 26, share sheet),
     * which has no JSword dependency and lives in `:sharedCore` so the sheet's preview can be
     * rebuilt on every switch toggle without a fresh JSword lookup.
     *
     * This is a SIBLING of [getSelectionText], not a replacement — that function is untouched and
     * still serves its one other caller, [net.bible.android.view.activity.page.Selection
     * .copyToClipboard]. [referenceAbbreviated]/[referenceFull] are both resolved here (mirroring
     * [getSelectionText]'s two `abbreviateReference` branches) so the sheet never needs to re-ask
     * JSword when the user flips that switch.
     */
    fun buildShareVersesInput(selection: ShareSelection): ShareVersesInput {
        val book = (Books.installed().getBook(selection.bookInitials) as? SwordBook)
        val verseRange = selection.verseRange
        val bookLocale = Books.installed().getBook(selection.bookInitials)?.language?.code?.let { KLocale(it) }

        // Batch 6 A6: empty when discrete -- ShareVersesOptions.buildText appends no advert for a blank line.
        val advertiseText = if (environment.isDiscrete) "" else "${
            strings.verseShareAdvertise
        } (${SiteLinks.HOME_URL})"
        val notesOrig = selection.notes
        val notesText = if (notesOrig != null) htmlToPlainText.convert(notesOrig) else null

        if (book == null || verseRange == null) {
            return ShareVersesInput(
                verses = emptyList(),
                startOffset = selection.startOffset,
                endOffset = selection.endOffset,
                referenceAbbreviated = "",
                referenceFull = "",
                versionAbbreviation = "",
                notesText = notesText,
                advertiseText = advertiseText,
                hasRange = (selection.startOffset != null && selection.endOffset != null),
            )
        }

        val verses = verseRange.map {
            val rawText = getCanonicalText(book, it, true, strings, saxTextPolicy).trimEndWithPageGaps()
            ShareVersesEntry((it as Verse).verse, rawText)
        }

        // Mirrors getSelectionText's abbreviateReference=true branch: forces non-full book names
        // for the duration of the call, under the same lock, then restores whatever the app-wide
        // setting was.
        val referenceAbbreviated = withMonitor(bookNameMonitor) {
            val oldValue = BookName.isFullBookName()
            BookName.setFullBookName(false)
            try {
                "${verseRange.getNameInLocale(null, bookLocale)}"
            } finally {
                BookName.setFullBookName(oldValue)
            }
        }
        // Mirrors getSelectionText's abbreviateReference=false branch: no forcing, just whatever
        // the app-wide BookName.isFullBookName() setting already is. Evaluated right after the
        // synchronized block above (no intervening suspension), so it sees the SAME ambient value
        // getSelectionText would have used had it taken this branch instead.
        val referenceFull = "${verseRange.getNameInLocale(null, bookLocale)}"

        return ShareVersesInput(
            verses = verses,
            startOffset = selection.startOffset,
            endOffset = selection.endOffset,
            referenceAbbreviated = referenceAbbreviated,
            referenceFull = referenceFull,
            versionAbbreviation = Books.installed().getBook(selection.bookInitials)?.abbreviation ?: "",
            notesText = notesText,
            advertiseText = advertiseText,
            hasRange = (selection.startOffset != null && selection.endOffset != null),
        )
    }

    private fun getSpeakCommandsForVerse(settings: SpeakSettings, book: Book, key: Key): List<SpeakCommand> = try {
        val data = BookData(book, key)
        val frag = data.getOsisFragment(false)
        val doc = frag.document ?: Document(frag)
        val osissep: SAXEventProvider = JDOMSAXEventProvider(doc)
        val osisHandler: ContentHandler = OsisToBibleSpeak(settings, speakPlatform.phrasesFor(book.language.code), advancedSpeakSettings, speakPlatform.maxSpeechInputLength, saxTextPolicy, KLocale(book.language.code))
        osissep.provideSAXEvents(osisHandler)
        (osisHandler as OsisToBibleSpeak).speakCommands
    } catch (e: Exception) {
        Log.e(TAG, "Error getting text from book", e)
        emptyList()
    }

    fun getBibleSpeakCommands(settings: SpeakSettings, book: SwordBook, verse: Verse?): SpeakCommandArray {
        val v11nConverter = VersificationConverter()
        val verse_ = v11nConverter.convert(verse, book.versification)
        val lst = SpeakCommandArray(speakPlatform.maxSpeechInputLength)
        if (verse_.verse == 1) {
            lst.addAll(
                getSpeakCommandsForVerse(
                    settings, book,
                    Verse(book.versification, verse_.book, verse_.chapter, 0)
                )
            )
        }
        lst.addAll(getSpeakCommandsForVerse(settings, book, verse_))
        return lst
    }

    fun getGenBookSpeakCommands(key: BookAndKey, settings: SpeakSettings = SpeakSettings()): SpeakCommandArray {
        val book = key.document!!
        var actualKey = key.key
        if(actualKey is VerseRange) {
            actualKey = actualKey.start
        }
        val arr = SpeakCommandArray(speakPlatform.maxSpeechInputLength)
        cachedText(book, actualKey, strings, forSpeech = true, speakLinks = settings.playbackSettings.speakLinks != false)[key.ordinal!!.start]?.takeIf { it.isNotBlank() }?.let {
            arr.add(TextCommand(it.replace("\n", " ")))
        }
        return arr
    }


}

/**
 * Fix batch 6 A6 (surface 7): the "Shared using AndBible" advert is never appended when [discrete],
 * whatever the `share_show_add` preference (default true) says.
 */
@VisibleForTesting fun shareAdvertAllowed(userWantsAdvert: Boolean, discrete: Boolean): Boolean = userWantsAdvert && !discrete
