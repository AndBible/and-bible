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
package net.bible.android.control.link

import androidx.annotation.VisibleForTesting
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookKey
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookManager
import net.bible.sharedlogic.knowledgegraph.KgKey
import org.koin.mp.KoinPlatform
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import net.bible.sharedlogic.knowledgegraph.KgAvailability
import net.bible.sharedlogic.knowledgegraph.KgWordTap
import net.bible.sharedcore.log.Log
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.page.CurrentPageManager
import net.bible.android.control.page.OrdinalRange
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.search.SearchControl
import net.bible.android.control.search.SearchControl.SearchBibleSection
import net.bible.android.database.IdType
import net.bible.sharedcore.nav.NavRoutes
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.UserNotifier
import net.bible.service.download.FakeBookFactory
import net.bible.service.sword.BookAndKey
import net.bible.service.sword.BookAndKeyList
import net.bible.service.sword.StrongsUncertain
import net.bible.service.sword.StudyPadKey
import net.bible.service.sword.SwordContentFacade
import net.bible.service.sword.SwordDocumentFacade
import net.bible.service.sword.bookAndKeyListOf
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.FeatureType
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.passage.Key
import org.crosswire.jsword.passage.NoSuchKeyException
import org.crosswire.jsword.passage.Passage
import org.crosswire.jsword.passage.PassageKeyFactory
import org.crosswire.jsword.passage.RestrictionType
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.jsword.versification.Versification
import org.crosswire.jsword.versification.system.Versifications
import net.bible.sharedlogic.util.decodeUrl


/** Control traversal via links pressed by user in a browser e.g. to Strongs
 *
 * @author Martin Denham [mjdenham at gmail dot com]
 */

enum class WindowMode {
    WINDOW_MODE_THIS,
    WINDOW_MODE_SPECIAL,
    WINDOW_MODE_NEW,
    WINDOW_MODE_UNDEFINED,
}


class LinkControl constructor(
    private val fakeBookFactory: FakeBookFactory,
    private val windowControl: WindowControl,
	private val bookmarkControl: BookmarkControl,
	private val searchControl: SearchControl,
	private val settings: AppSettings,
	private val notifier: UserNotifier,
	private val strings: CoreStrings,
	private val platform: LinkPlatform,
)  {
    var windowMode: WindowMode = WindowMode.WINDOW_MODE_UNDEFINED

    fun openMulti(links: List<BibleLink>, windowMode: WindowMode = this.windowMode): Boolean {
        val bookKeys = bookKeysOf(links)
        // As a certain number that no dictionary has, which goes through loadApplicationUrl.
        if (bookKeys.isEmpty() && links.singleOrNull()?.strongsUncertain != null) return false
        showLink(fakeBookFactory.multiDocument, multiKey(bookKeys), windowMode = windowMode)
        return true
    }

    /**
     * [openMulti] for a tapped word that the knowledge graph has something for. Opens also when no dictionary has
     * anything.
     */
    fun openWordTap(links: List<BibleLink>, wordTap: KgWordTap, windowMode: WindowMode = this.windowMode) {
        val key = multiKey(bookKeysOf(links))
        key.wordTap = wordTap
        showLink(fakeBookFactory.multiDocument, key, windowMode = windowMode)
    }

    private fun bookKeysOf(links: List<BibleLink>): List<Key> = links.mapNotNull {
        try {
            getBookAndKey(it.url, it.versification, null)?.withUncertainty(it.strongsUncertain)
        } catch (e: NoSuchKeyException) {
            null
        }
    }

    private fun multiKey(bookKeys: List<Key>): BookAndKeyList {
        val key = BookAndKeyList()
        for(k in bookKeys) {
            when(k) {
                is BookAndKeyList -> {
                    for(kk in k) {
                        key.addAll(kk)
                    }
                }
                is BookAndKey -> key.addAll(k)
                else -> throw Exception("Unknown key type: ${k::class}")
            }
        }
        return key
    }

    /** This Strong's number ([BookAndKey], or [BookAndKeyList] with one entry per dictionary) marked with [uncertain]. */
    private fun Key.withUncertainty(uncertain: StrongsUncertain?): Key = when {
        uncertain == null -> this
        this is BookAndKeyList -> bookAndKeyListOf(map { it.withUncertainty(uncertain) as BookAndKey })
        this is BookAndKey -> BookAndKey(key, document, ordinal, htmlId, uncertain)
        else -> this
    }

    fun openCompare(verseRange: VerseRange): Boolean {
        showLink(fakeBookFactory.compareDocument, verseRange)
        return true
    }

    fun openMemorize(verseRange: BookAndKey): Boolean {
        showLink(fakeBookFactory.memorizeDocument, verseRange)
        return true
    }

    /**
     * The Back step for a maximised window, before the history; returns whether it consumed the press.
     *
     * A maximised window that shows Memorize in place (#4118: links window setting off, or "open here") un-maximises
     * and keeps the exercise on screen, because its history would step back to the Bible it came from; the next Back
     * walks the history as usual. Back in the links window shown beside a maximised window (#4141) walks only what was
     * opened in it since it was shown, then closes it ([WindowControl.backInMaximisedLinksPane]).
     */
    fun backInMaximisedWindow(): Boolean {
        if (windowControl.backInMaximisedLinksPane()) return true
        val window = windowControl.windowRepository.maximizedWindow ?: return false
        if (windowControl.activeWindow != window) return false
        val document = window.pageManager.currentPage.currentDocument ?: return false
        if (document.initials != fakeBookFactory.memorizeDocument.initials) return false
        windowControl.unMaximise()
        return true
    }

    fun loadApplicationUrl(link: BibleLink, book: Book? = null, windowMode: WindowMode = this.windowMode): Boolean =
        loadApplicationUrl(link.url, link.versification, link.forceDoc, book, windowMode)

    fun errorLink() {
        platform.reportJsError()
    }

    /**
     *  Returns either BookAndKey or BookAndKeyList
     */
    private fun getBookAndKey(uriStr: String, versification: Versification, book: Book?): Key? {
        Log.i(TAG, "Loading: $uriStr")
        val uriAnalyzer = UriAnalyzer()
        if (uriAnalyzer.analyze(uriStr)) {
            val key = when (uriAnalyzer.docType) {
                UriAnalyzer.DocType.BIBLE -> getBibleKey(uriAnalyzer.key, versification, book)
                UriAnalyzer.DocType.GREEK_DIC -> getStrongsKey(SwordDocumentFacade.defaultStrongsGreekDictionary(fakeBookFactory, settings), uriAnalyzer.key, StrongsKeyType.GREEK)
                UriAnalyzer.DocType.HEBREW_DIC -> getStrongsKey(SwordDocumentFacade.defaultStrongsHebrewDictionary(fakeBookFactory, settings), uriAnalyzer.key, StrongsKeyType.HEBREW)
                UriAnalyzer.DocType.ROBINSON -> getRobinsonMorphologyKey(uriAnalyzer.key)
                UriAnalyzer.DocType.OSHM -> getHebrewMorphologyKey(uriAnalyzer.key)
                UriAnalyzer.DocType.SPECIFIC_DOC -> getSpecificDocRefKey(uriAnalyzer.book, uriAnalyzer.key, versification, book)
                else -> null
            }
            // If a fragment was present (e.g. #o5 or #o5-10), parse ordinal range
            // and attach it for scroll + highlight in the frontend
            val fragment = uriAnalyzer.fragment
            if (key is BookAndKey && fragment != null) {
                val rangeParts = fragment.removePrefix("o").split("-", limit = 2)
                val start = rangeParts[0].toIntOrNull()
                if (start != null) {
                    val end = rangeParts.getOrNull(1)?.toIntOrNull() ?: start
                    return BookAndKey(key.key, key.document,
                        ordinal = OrdinalRange(start, end),
                        htmlId = "o-$start"
                    )
                }
            }
            return key
        }
        return null
    }

    private fun loadApplicationUrl(
        uriStr: String, versification: Versification, forceDoc: Boolean, book: Book?, windowMode: WindowMode,
    ): Boolean {
        val bookAndKeys =
            try {getBookAndKey(uriStr, versification, if(forceDoc) book else null)}
            catch (e: NoSuchKeyException) {return false} ?: return false

        when(bookAndKeys) {
            is BookAndKey -> {
                val key = bookAndKeys.key
                if(key is Passage && key.countRanges(RestrictionType.NONE) > 1) {
                    val keyList = BookAndKeyList()
                    for( range in (0 until key.countRanges(RestrictionType.NONE)).map { key.getRangeAt(it, RestrictionType.NONE) }) {
                        keyList.addAll(BookAndKey(range, bookAndKeys.document))
                    }
                    showLink(fakeBookFactory.multiDocument, keyList, windowMode = windowMode)
                } else {
                    // Pass the full BookAndKey (not just .key) to preserve htmlId for anchor navigation
                    showLink(bookAndKeys.document, bookAndKeys, windowMode = windowMode)
                }
            }
            is BookAndKeyList -> {
                showLink(fakeBookFactory.multiDocument, bookAndKeys, windowMode = windowMode)
            }
        }

        return true
	}

    private fun getSpecificDocRefKey(initials: String?, reference: String, versification: Versification, book: Book?): Key? {
        var ref = reference
        if (initials.isNullOrEmpty()) {
            return getBibleKey(ref, versification, book)
        } else {
            val document = SwordDocumentFacade.getDocumentByInitials(initials)
            if (document == null) {
                val strongsMatch = Regex("^([GH])0*[0-9]+").find(reference)
                if (strongsMatch != null) {
                    return when (strongsMatch.groupValues[1]) {
                        "G" -> getStrongsKey(SwordDocumentFacade.defaultStrongsGreekDictionary(fakeBookFactory, settings), reference, StrongsKeyType.GREEK)
                        "H" -> getStrongsKey(SwordDocumentFacade.defaultStrongsHebrewDictionary(fakeBookFactory, settings), reference, StrongsKeyType.HEBREW)
                        else -> { notifier.showError(strings.documentNotInstalled(initials.orEmpty())); null }
                    }
                }
                notifier.showError(strings.documentNotInstalled(initials.orEmpty()))
            } else if(document.bookCategory == BookCategory.BIBLE && book == null) {
                return getBibleKey(ref, versification, book)
            } else if(document.isGreekDef || document.isHebrewDef) {
                return getStrongsKey(document, reference)
            }
            else { //Foreign language keys may have been URLEncoded so need to URLDecode them e.g. UZV module at Matthew 1. The first link is "David" (looks a bit like DOBYA)
                ref = decodeUrl(ref)
                //According to the OSIS schema, the osisRef attribute can contain letters and "_", but NOT punctuation and NOT spaces
				//IBT dictionary entries sometimes contain spaces but osisrefs can't so _32_ is used
				// e.g.  UZV Matthew 1:18: The link to "Holy Spirit" (Muqaddas Ruhdan)
                ref = replaceIBTSpecialCharacters(ref)
                val bookKey = document.getKey(ref)
                return BookAndKey(bookKey, document)
            }
        }
        return null
    }

    /**
     * IBT use _nn_ for punctuation chars in references to dictionaries e.g. _32_ represents a space so 'Holy_32_Spirit' should be converted to 'Holy Spirit'
     * @param ref Key e.g. dictionary key
     * @return ref with _nn_ replaced by punctuation
     */
    private fun replaceIBTSpecialCharacters(ref: String): String {
        return IBT_SPECIAL_CHAR_RE.replace(ref) { it.groupValues[1].toInt().toChar().toString() }
    }

    /** user has selected a Bible verse link
     */
    private fun getBibleKey(keyText: String, versification: Versification, book: Book?): BookAndKey {
        val key: Passage = PassageKeyFactory.instance().getKey(versification, keyText)
        return BookAndKey(key, book)
    }

    enum class KeyType {
        KEY,
        ZERO_PADDED_KEY,
        ZERO_PADDED_KEY_R,
        CATEGORY;

        companion object {
            val ALL_TYPES = listOf(KEY, ZERO_PADDED_KEY, ZERO_PADDED_KEY_R, CATEGORY)
        }
    }

    private val preferredKeyType = hashMapOf<String, KeyType>()

    enum class StrongsKeyType {HEBREW, GREEK}

    fun getStrongsKey(book: Book, key: String): BookAndKey? {
        val match = Regex("^([GH])(0*)([0-9]+).*").find(key)
        val category = match?.groups?.get(1)?.value
            ?: if(book.isHebrewDef) "H"
            else if(book.isGreekDef) "G"
            else return null

        val lst = getStrongsKey(listOf(book), key, when(category) {
            "H" -> StrongsKeyType.HEBREW
            "G" -> StrongsKeyType.GREEK
            else -> return null
        })
        return lst?.firstOrNull() as BookAndKey?
    }

    private fun getStrongsKey(books: List<Book>, key: String, strongsKeyType: StrongsKeyType): BookAndKeyList? {
        val match = Regex("^([GH]?)(0*)([0-9]+).*").find(key)
        val match2 = Regex("^(0*)([0-9]+).*").find(key)

        val category = when(strongsKeyType) {
            StrongsKeyType.HEBREW -> "H"
            StrongsKeyType.GREEK -> "G"
        }

        val sanitizedKeyBase = match?.groups?.get(3)?.value ?: match2?.groups?.get(2)?.value

        val zeroPaddedKey = sanitizedKeyBase?.padStart(5, '0') ?: ""

        val keyOptions = mapOf(
            KeyType.KEY to key,
            KeyType.ZERO_PADDED_KEY to zeroPaddedKey,
            KeyType.ZERO_PADDED_KEY_R to zeroPaddedKey + "\r",

            // MyBible dictionaries
            KeyType.CATEGORY to category + sanitizedKeyBase
        )

        val bookAndKeys = books.mapNotNull { book ->
            val preferred = preferredKeyType[book.initials] ?: KeyType.KEY

            val keyTypes = mutableListOf(preferred)
            keyTypes.addAll(KeyType.ALL_TYPES.filterNot { it == preferred })

            val k = run {
                for (keyType in keyTypes) {
                    val opt = keyOptions[keyType]
                    val candidate = try {
                        book.getKey(opt)
                    } catch (e: NoSuchKeyException) {
                        null
                    }
                    if (candidate != null) {
                        preferredKeyType[book.initials] = keyType
                        return@run candidate
                    }
                }
                null
            }

            if (k == null) null else BookAndKey(k, book)
        }
        if(bookAndKeys.isEmpty()) return null
        return bookAndKeyListOf(bookAndKeys)
    }

    private fun getRobinsonMorphologyKey(key: String): BookAndKeyList {
        val robinsonBooks = SwordDocumentFacade.defaultRobinsonGreekMorphology(fakeBookFactory, settings)
        return bookAndKeyListOf(robinsonBooks.mapNotNull {
            val k = try { it.getKey(key) } catch (e: NoSuchKeyException) { null }
            if(k != null) BookAndKey(k, it) else null
        })
    }

    /**
     * The entries of [code], a Hebrew morphology code; null when no dictionary explains exactly this code. The lookup of a
     * dictionary ignores case, but `HVqp3ms` and `HVQp3ms` are different codes, and the name of a key tells which one it is.
     */
    private fun getHebrewMorphologyKey(code: String): BookAndKeyList? {
        val entries = SwordDocumentFacade.hebrewMorphologyDictionaries(fakeBookFactory).mapNotNull { book ->
            val key = try { book.getKey(code) } catch (e: NoSuchKeyException) { null }
            key?.takeIf { it.getName() == code }?.let { BookAndKey(it, book) }
        }
        return if (entries.isEmpty()) null else bookAndKeyListOf(entries)
    }

    fun showAllOccurrences(ref: String, bibleSection: SearchBibleSection) {
        val currentBible = currentPageManager.currentBible.currentDocument ?: return
        // if current bible has no Strongs refs then try to find one that has
        val strongsBible = if (currentBible.hasFeature(FeatureType.STRONGS_NUMBERS)) {
            currentBible
        } else {
            SwordDocumentFacade.defaultBibleWithStrongs
        }
        // possibly no Strong's bible
        if (strongsBible == null) {
            notifier.showError(strings.noIndexedBibleWithStrongsRef)
            return
        }

        // Restore the document(s) chosen last time in the search-results document selector so
        // find-all remembers the user's preferred Strong's translation(s). Keep only installed,
        // Strong's-enabled books; fall back to the auto-selected strongsBible when nothing usable
        // is remembered.
        val remembered = settings.getString(SearchControl.STRONGS_SEARCH_TRANSLATIONS_PREF, null)
            ?.split(",").orEmpty()
            .filter { it.isNotBlank() }
            .mapNotNull { SwordDocumentFacade.getDocumentByInitials(it) as? SwordBook }
            .filter { it.hasFeature(FeatureType.STRONGS_NUMBERS) }
        val selection = remembered.ifEmpty { listOf(strongsBible) }
        val searchBible = selection.first()

        val request = net.bible.sharedcore.search.ReadingSearchRequest(
            query = "strong:$ref",
            documentId = searchBible.initials,
            translationIds = selection.map { it.initials },
            strongsOrigin = true,
            section = when (bibleSection) {
                SearchBibleSection.ALL -> net.bible.sharedcore.search.SearchBibleSection.ALL
                SearchBibleSection.OT -> net.bible.sharedcore.search.SearchBibleSection.OLD_TESTAMENT
                SearchBibleSection.NT -> net.bible.sharedcore.search.SearchBibleSection.NEW_TESTAMENT
                SearchBibleSection.CURRENT_BOOK -> net.bible.sharedcore.search.SearchBibleSection.CURRENT_BOOK
            },
        )
        if (!platform.openSearchInReadingView(request)) platform.openRoute(NavRoutes.readingSearch(request))
    }

    fun resolveRef(searchRef: String, doc: SwordBook? = null, allowAbbreviatedBook: Boolean = false): Key? {
        val searchDoc = doc ?: windowControl.defaultBibleDoc(useLinks = true)
        return SwordContentFacade.resolveRef(searchRef, searchDoc.language.code, searchDoc.versification, allowAbbreviatedBook)
    }

    fun tryToOpenRef(searchRef: String, doc: SwordBook? = null, allowAbbreviatedBook: Boolean = false): Boolean {
        val key = resolveRef(searchRef, doc, allowAbbreviatedBook)
        if (key != null) {
            showLink(doc, key, forceOpenHere = true)
            return true
        }
        return false
    }

    /**
     * [windowMode] defaults to the current [LinkControl.windowMode]; a caller that shows the link after a
     * suspension (e.g. [openStudyPad]) passes the mode read at click time, because the context-menu choice is
     * reset as soon as the synchronous link handler returns.
     */
    fun showLink(document: Book?, key: Key, forceOpenHere: Boolean = false, windowMode: WindowMode = this.windowMode) {
        val currentPageManager = currentPageManager
        val defaultDocument = currentPageManager.currentBible.currentDocument
        if (defaultDocument == null) {
            Log.w(TAG, "No current Bible document available for link navigation")
            return
        }
        if (windowMode == WindowMode.WINDOW_MODE_NEW) {
            windowControl.addNewWindow(document?: defaultDocument, key)
        } else if (checkIfOpenLinksInDedicatedWindow(windowMode) && !forceOpenHere) {
            // Pass document through (it may be null for non-specific links, e.g. cross
            // references in Bibles or in EPUBs) so the links window keeps its current
            // Bible version instead of being forced to a specific one (#2502).
            // WindowControl.showLink substitutes a default Bible only when the links
            // window has no Bible document of its own yet.
            windowControl.showLink(document, key)
        } else { // old style - open links in current window
            currentPageManager.setCurrentDocumentAndKey(document ?: defaultDocument, key)
        }
    }

    private fun checkIfOpenLinksInDedicatedWindow(windowMode: WindowMode): Boolean {
        return when (windowMode) {
            WindowMode.WINDOW_MODE_SPECIAL -> true
            WindowMode.WINDOW_MODE_THIS -> false
            WindowMode.WINDOW_MODE_UNDEFINED -> settings.getBoolean("open_links_in_special_window_pref", true)
            else -> settings.getBoolean("open_links_in_special_window_pref", true)
        }
    }

    private val currentPageManager: CurrentPageManager
        get() = windowControl.activeWindowPageManager

    /** A page of the knowledge graph opens like a link to a dictionary. Without a graph nothing is opened or changed. */
    fun openKnowledgeGraph(key: KgKey) {
        if (KoinPlatform.getKoin().get<KnowledgeGraph>().availability.value !is KgAvailability.Available) {
            notifier.showError(strings.documentNotInstalled(strings.knowledgeGraphDocumentName))
            return
        }
        showLink(KnowledgeGraphBookManager.book, KnowledgeGraphBookKey(key))
    }

    fun openMyNotes(v11nName: String, ordinal: Int): Boolean {
        val v11n = Versifications.instance().getVersification(v11nName)
        val verse = Verse(v11n, ordinal)
        showLink(currentPageManager.currentMyNotePage.currentDocument, verse)
        return true
    }

    /**
     * Opens the StudyPad of [labelId], scrolled to [entryId]. Call on the main thread (it shows the link);
     * [windowMode] is read when the call is made, before the label lookup suspends. [stillWanted] is asked after the
     * lookup, right before the link is shown: false (the page that asked was replaced meanwhile) opens nothing.
     */
    suspend fun openStudyPad(
        labelId: IdType, entryId: IdType?, windowMode: WindowMode = this.windowMode,
        stillWanted: () -> Boolean = { true },
    ): Boolean {
        val label = bookmarkControl.labelById(labelId) ?: return false
        if (!stillWanted()) return false
        val key = StudyPadKey(label, entryId)
        showLink(fakeBookFactory.journalDocument, key, windowMode = windowMode)
        return true
    }

    /**
     * Open an AI Document page in the dedicated links window.
     *
     * @param documentInitials The initials of the AI Document (e.g., "AIDocuments")
     * @param pageKey The page key within the document
     * @return True if the page was successfully opened, false otherwise
     */
    fun openAIDocument(documentInitials: String, pageKey: String): Boolean {
        val book = Books.installed().getBook(documentInitials)
        if (book == null) {
            Log.w(TAG, "AI Document not found: $documentInitials")
            return false
        }
        val key = try {
            book.getKey(pageKey)
        } catch (e: NoSuchKeyException) {
            Log.w(TAG, "Page key not found: $pageKey in $documentInitials", e)
            return false
        }
        if (key == null) {
            Log.w(TAG, "Page key returned null: $pageKey")
            return false
        }
        showLink(book, key)
        return true
    }

    /**
     * Look up a word/phrase in configured dictionaries.
     * Uses efficient binary search via book.getKey() for exact matching.
     * Returns true if results were found, false otherwise.
     */
    fun lookupInDictionaries(text: String): Boolean = lookupInDictionaries(text, SwordDocumentFacade.wordLookupDictionaries(settings))

    /** [lookupInDictionaries] over an explicit dictionary list (the installed ones in production). */
    @VisibleForTesting fun lookupInDictionaries(text: String, dictionaries: List<Book>): Boolean {
        if (dictionaries.isEmpty()) {
            notifier.showError(strings.wordNotFoundInDictionaries)
            return false
        }

        val searchText = normalizeSearchText(text)
        if (searchText.isBlank()) {
            notifier.showError(strings.wordNotFoundInDictionaries)
            return false
        }

        val bookAndKeys = mutableListOf<BookAndKey>()

        for (dict in dictionaries) {
            // Use getKey() which internally uses binary search - efficient O(log n)
            // JSword handles case normalization internally (converts to uppercase by default)
            val key = try {
                dict.getKey(searchText)
            } catch (_: NoSuchKeyException) {
                null
            }
            if (key != null) {
                bookAndKeys.add(BookAndKey(key, dict))
            }
        }

        if (bookAndKeys.isEmpty()) {
            notifier.showError(strings.wordNotFoundInDictionaries)
            return false
        }

        val keyList = bookAndKeyListOf(bookAndKeys)
        keyList.setName(text)
        showLink(fakeBookFactory.multiDocument, keyList)
        return true
    }

    private fun normalizeSearchText(text: String): String {
        // Trim and remove trailing punctuation
        return text.trim()
            .replace(Regex("[.,;:!?\"'()\\[\\]]+$"), "")
    }

    companion object {
        private val IBT_SPECIAL_CHAR_RE = Regex("_(\\d+)_")
        private const val TAG = "LinkControl"
    }

}

val Book.isHebrewDef get() = bookMetaData.getValues("Feature")?.contains("HebrewDef") == true
val Book.isGreekDef get() = bookMetaData.getValues("Feature")?.contains("GreekDef") == true
