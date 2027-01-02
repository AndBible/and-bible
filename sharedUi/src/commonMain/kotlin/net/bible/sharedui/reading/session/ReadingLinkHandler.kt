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

@file:OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)

package net.bible.sharedui.reading.session

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import net.bible.android.control.link.WindowMode
import net.bible.android.control.link.BibleLink
import net.bible.android.control.search.SearchControl
import net.bible.android.database.IdType
import net.bible.service.sword.BookAndKey
import net.bible.service.sword.StrongsUncertain
import net.bible.service.sword.epub.EpubBackend
import net.bible.sharedcore.log.Log
import net.bible.sharedlogic.knowledgegraph.KgAvailability
import net.bible.sharedlogic.knowledgegraph.KgKey
import net.bible.sharedlogic.knowledgegraph.KgTappedNumber
import net.bible.sharedlogic.knowledgegraph.KgVerseCodes
import net.bible.sharedlogic.knowledgegraph.readKnowledgeGraph
import net.bible.sharedlogic.knowledgegraph.wordTap
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import org.koin.mp.KoinPlatform
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordGenBook
import org.crosswire.jsword.passage.NoSuchKeyException
import org.crosswire.jsword.passage.NoSuchVerseException
import org.crosswire.jsword.passage.RangedPassage
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseFactory
import org.crosswire.jsword.versification.system.Versifications
import net.bible.android.control.page.OrdinalRange

/** The URL schemes of links the reading view's text can carry. */
@kotlin.native.HiddenFromObjC
object UriConstants {
    const val SCHEME_DOWNLOAD = "download"
    const val SCHEME_ERROR = "ab-error"
    /** The retry link of an error document shown after a failed load (`ErrorDocument.retry`): loads the window again. */
    const val SCHEME_RETRY = "ab-retry"
    const val SCHEME_W = "ab-w"
    /** A page of the knowledge graph: `ab-kg://open?key=` and the string of its `KgKey`. */
    const val SCHEME_KNOWLEDGE_GRAPH = "ab-kg"
    const val SCHEME_REFERENCE = "osis"
    const val MULTI_REFERENCE = "multi"
    const val SCHEME_MYNOTES = "my-notes"
    const val SCHEME_EPUB_REF = "epub-ref"
    const val SCHEME_STUDYPAD = "journal"
    const val SCHEME_FIND_ALL_OCCURRENCES = "ab-find-all"
    const val SCHEME_SWORD = "sword"
    const val SCHEME_STRONGS = "strongs"
    const val SCHEME_MORPHOLOGY = "morphology"
}

/**
 * Opens the links of a reading window's text (the former `BibleView.openLink`). A link with missing or
 * unusable parameters is not handled ([handle] returns false) instead of throwing.
 *
 * @param openEpubLink opens an EPUB target in [session]'s window (the owner's `ReadingBridge`)
 */
@kotlin.native.HiddenFromObjC
class ReadingLinkHandler(
    private val session: BibleWindowSession,
    private val knowledgeGraph: () -> KnowledgeGraph = { KoinPlatform.getKoin().get() },
    private val openEpubLink: (SwordGenBook, EpubBackend, String, String) -> Unit,
) {
    private val linkControl get() = session.linkControl

    /** Counts the accepted links: a word's lookup opens nothing once a newer link was accepted. Main thread. */
    private var acceptedLinks = 0

    /** The word of a tap, as the `kg-*` parameters of its `ab-w` link tell it. */
    private class TappedWord(val verse: Verse, val occurrences: List<Int?>)

    /** Null when the link does not name a verse, or there is no knowledge graph to ask. */
    private fun tappedWord(link: ParsedLink): TappedWord? {
        val osisId = link.param(PARAM_KG_VERSE) ?: return null
        val v11n = link.param(PARAM_KG_V11N)?.let { Versifications.instance().getVersification(it) } ?: return null
        val verse = try {
            VerseFactory.fromString(v11n, osisId)
        } catch (e: NoSuchVerseException) {
            null
        }
        // The parser also accepts other forms, such as a chapter for its first verse, and verses the Bible has not.
        if (verse == null || verse.getOsisID() != osisId) return null
        if (!v11n.validate(verse.book, verse.chapter, verse.verse, true)) return null
        if (knowledgeGraph().availability.value is KgAvailability.Absent) return null
        return TappedWord(verse, link.param(PARAM_KG_OCCURRENCES)?.split(",").orEmpty().map { it.toIntOrNull() })
    }

    /** The dictionaries (and morphology) of a tapped word, without the knowledge graph. */
    private fun openDictionaries(links: List<BibleLink>, windowMode: WindowMode) {
        if (links.size > 1 || links.first().strongsUncertain != null) {
            linkControl.openMulti(links, windowMode)
        } else {
            linkControl.loadApplicationUrl(links.first(), null, windowMode)
        }
    }

    /** Looks up the [numbers] of a word off the main thread and then opens it, with the graph's tabs if it has any. */
    private fun openWithKnowledgeGraph(links: List<BibleLink>, verse: Verse, numbers: List<KgTappedNumber>) {
        // The number [handle] gives this link when it accepts it.
        val tap = acceptedLinks + 1
        // Read now: the context menu's choice is reset as soon as this synchronous URL handler returns.
        val windowMode = linkControl.windowMode
        val ticket = session.documentTicket()
        val activeWindow = session.windowControl.activeWindow
        session.scope.launch(Dispatchers.Main) {
            val wordTap = readKnowledgeGraph { knowledgeGraph().wordTap(KgVerseCodes.encode(verse), numbers) }
            if (!session.holdsDocument(ticket) || tap != acceptedLinks) return@launch
            // A link opens from the active window: in another one than at the tap, the word would replace a page that the
            // reader did not tap. The word's own window can become active by the tap itself.
            val activeNow = session.windowControl.activeWindow
            if (activeNow !== activeWindow && activeNow !== session.windowOrNull) return@launch
            if (wordTap == null) openDictionaries(links, windowMode) else linkControl.openWordTap(links, wordTap, windowMode)
        }
    }

    /**
     * The uncertain Strong's numbers of an `ab-w` link, by [comparableStrongsNumber]: `strong-unsure=H01961` names the
     * number, and each `strong-alt=H01961.H0935` adds an alternative to it.
     */
    private fun strongsUncertainties(link: ParsedLink): Map<String, StrongsUncertain> {
        val alternatives = link.query[PARAM_STRONG_ALT].orEmpty().groupBy(
            { comparableStrongsNumber(it.substringBefore('.')) }, { it.substringAfter('.', "") })
        return link.query[PARAM_STRONG_UNSURE].orEmpty().map(::comparableStrongsNumber).associateWith { number ->
            // The text of a module: anything that is not a number is left out (it is stored in the window's page key).
            StrongsUncertain(alternatives[number].orEmpty().filter(STRONGS_NUMBER::matches))
        }
    }

    /** h1961, H01961 -> H1961 */
    private fun comparableStrongsNumber(number: String) = number.uppercase().replace(STRONGS_PADDING, "$1")

    /**
     * Opens [url]; true when it was handled, false for an unknown scheme or unusable parameters.
     *
     * A link of a page that does not show the window's admitted document is swallowed (true, nothing opened): the old
     * page of an adopted or parked web view, or a page whose window has requested another document (#3975). The link
     * navigation carries no document generation, so the page's own report of what it shows decides
     * ([BibleWindowSession.pageShowsAdmittedDocument]).
     */
    fun handle(url: String): Boolean {
        if (!session.pageShowsAdmittedDocument()) {
            val state = session.admission.state
            // A page that never reports documentShown (an old or broken BibleView-JS) loses every link: visible here.
            Log.w(TAG, "Link of a page that does not show the admitted document ignored: $url (shown ${state.shown}, " +
                "admitted ${state.admitted?.generation}, pending ${state.pending != null})")
            return true
        }
        val link = parseLink(url)
        if (link == null) {
            Log.e(TAG, "Unsupported link $url")
            return false
        }
        val accepted = open(link, url)
        if (accepted) acceptedLinks++
        return accepted
    }

    /** [handle] for a link of the admitted document. */
    private fun open(link: ParsedLink, url: String): Boolean {
        return when (link.scheme) {
            UriConstants.SCHEME_W -> {
                val uncertainties = strongsUncertainties(link)
                val links = mutableListOf<BibleLink>()
                for ((paramName, values) in link.query) {
                    if (paramName == PARAM_STRONG_UNSURE || paramName == PARAM_STRONG_ALT) continue
                    if (paramName.startsWith(PARAM_KG_PREFIX)) continue
                    links.addAll(values.map {
                        BibleLink(paramName, it,
                            strongsUncertain = if (paramName == PARAM_STRONG) uncertainties[comparableStrongsNumber(it)] else null)
                    })
                }
                if (links.isEmpty()) return false
                val tapped = tappedWord(link)
                if (tapped == null) {
                    openDictionaries(links, linkControl.windowMode)
                } else {
                    val numbers = link.query[PARAM_STRONG].orEmpty().mapIndexed { index, strong ->
                        KgTappedNumber(strong, tapped.occurrences.getOrNull(index),
                            isUnsure = comparableStrongsNumber(strong) in uncertainties)
                    }
                    openWithKnowledgeGraph(links, tapped.verse, numbers)
                }
                true
            }
            UriConstants.SCHEME_KNOWLEDGE_GRAPH -> {
                linkControl.openKnowledgeGraph(link.param("key")?.let { KgKey.parse(it) } ?: KgKey.Start)
                true
            }
            UriConstants.SCHEME_MYNOTES -> {
                val ordinal = link.param("ordinal")?.toIntOrNull() ?: return false
                val v11n = link.param("v11n") ?: return false
                linkControl.openMyNotes(v11n, ordinal)
            }
            UriConstants.SCHEME_EPUB_REF -> {
                val bookStr = link.param("book") ?: return false
                val keyStr = link.param("toKey") ?: return false
                val idStr = link.param("toId") ?: return false

                val book = Books.installed().getBook(bookStr) as? SwordGenBook ?: return false
                val backend = book.backend as? EpubBackend ?: return false
                openEpubLink(book, backend, keyStr, idStr)
                true
            }
            UriConstants.MULTI_REFERENCE -> {
                val osisRefs = link.query["osis"] ?: return false
                val v11n = link.param("v11n")
                linkControl.openMulti(osisRefs.map { BibleLink("osis", it, v11n) })
            }
            UriConstants.SCHEME_STUDYPAD -> {
                val id = link.param("id") ?: return false
                val entryId = link.param("entryId") ?: link.param("bookmarkId")
                // The label lookup suspends, so launch; the context-menu window mode is read now because
                // the menu handler resets it as soon as this synchronous URL handler returns.
                val windowMode = linkControl.windowMode
                val ticket = session.documentTicket()
                session.scope.launch(Dispatchers.Main) {
                    linkControl.openStudyPad(IdType(id), IdType(entryId), windowMode) { session.holdsDocument(ticket) }
                }
                true
            }
            UriConstants.SCHEME_REFERENCE -> {
                val osisRef = link.param("osis")
                val doc = link.param("doc")
                val ordinal = link.param("ordinal")
                val v11n = link.param("v11n")
                val forceDoc = link.booleanParam("force-doc", false)
                val book = doc?.let { Books.installed().getBook(it) }
                if (ordinal != null && ordinal.toIntOrNull() != null && book != null) {
                    val bookKey = try {
                        book.getKey(osisRef ?: return false)
                    } catch (e: NoSuchKeyException) {
                        return false
                    }.let { if (it is RangedPassage) it.first() else it }
                    linkControl.showLink(book, BookAndKey(bookKey, book, OrdinalRange(ordinal.toInt())))
                } else if (osisRef != null) {
                    linkControl.loadApplicationUrl(BibleLink("osis", osisRef.trim(), v11n, forceDoc = forceDoc), book)
                } else {
                    val contentRef = link.param("content") ?: return false
                    linkControl.loadApplicationUrl(BibleLink("content", contentRef.trim(), v11n, forceDoc = forceDoc), book)
                }
                true
            }
            UriConstants.SCHEME_FIND_ALL_OCCURRENCES -> {
                val type = link.param("type") ?: return false
                var name = link.param("name")?.lowercase() ?: return false
                if (!(name.startsWith("g") || name.startsWith("h"))) {
                    name = (type.firstOrNull() ?: return false) + name
                }
                linkControl.showAllOccurrences(name, SearchControl.SearchBibleSection.ALL)
                true
            }
            UriConstants.SCHEME_ERROR -> {
                linkControl.errorLink()
                true
            }
            UriConstants.SCHEME_RETRY -> {
                session.windowOrNull?.loadText()
                true
            }
            UriConstants.SCHEME_DOWNLOAD -> {
                session.navigator.openDownloadSearch(link.param("initials"))
                true
            }
            UriConstants.SCHEME_SWORD -> {
                // Handle sword://MODULE/KEY format
                // URI like sword://KJV/Matt.5.3 or sword://MHC/Matt.5.3
                linkControl.loadApplicationUrl(BibleLink("sword", url), null)
                true
            }
            UriConstants.SCHEME_STRONGS -> {
                // Document-independent Strong's links: strongs://G2316, strongs://H430
                // Resolves to user's configured default Strong's dictionary via UriAnalyzer
                val ref = link.authority ?: link.schemeSpecificPart
                linkControl.loadApplicationUrl(BibleLink("strong", ref), null)
                true
            }
            UriConstants.SCHEME_MORPHOLOGY -> {
                // Document-independent morphology links: morphology://robinson/V-PAI-3S
                // Resolves to user's configured default morphology dictionary via UriAnalyzer
                val morphType = link.authority ?: ""
                val code = link.path?.trimStart('/') ?: ""
                linkControl.loadApplicationUrl(BibleLink(morphType, code), null)
                true
            }
            "http", "https" -> {
                session.navigator.openWebLink(url)
                true
            }
            else -> {
                Log.e(TAG, "Unsupported scheme ${link.scheme}")
                false
            }
        }
    }

    private companion object {
        const val TAG = "ReadingLinkHandler"
        const val PARAM_STRONG = "strong"
        const val PARAM_STRONG_UNSURE = "strong-unsure"
        const val PARAM_STRONG_ALT = "strong-alt"
        const val PARAM_KG_PREFIX = "kg-"
        const val PARAM_KG_VERSE = "kg-verse"
        const val PARAM_KG_V11N = "kg-v11n"
        const val PARAM_KG_OCCURRENCES = "kg-occ"
        val STRONGS_NUMBER = Regex("[GHgh]\\d+[A-Za-z]*")
        val STRONGS_PADDING = Regex("^([GH]?)0+(?=\\d)")
    }
}
