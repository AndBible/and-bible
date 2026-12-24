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

package net.bible.android.view.activity.search

import net.bible.sharedcore.search.EpubSearchMode
import org.crosswire.jsword.index.search.SearchType

/**
 * The classic settings key the EPUB search word-mode is stored under. Two surfaces read or write it:
 * the reading-view host and `EpubSearchComposeActivity`. (`EpubSearchResultsComposeActivity` uses the
 * wire FORMAT below but never this key — it receives the mode as a `"searchType"` intent extra.) Kept
 * beside the format itself because the key and the format are one contract: a surface that gets
 * either half wrong reads back a mode another surface never set.
 *
 * Classic `EpubSearch.kt` deliberately still spells the same key literally: it is on the deletion
 * path, and importing an `:app` Compose-era const into it would only make that deletion noisier.
 */
@kotlin.native.HiddenFromObjC
const val EPUB_SEARCH_TYPE_KEY = "epubSearch-SearchType"

/**
 * The single settings wire format for the EPUB search word-mode, in BOTH directions.
 *
 * A word-mode is stored as its JSword [SearchType] name, which does not match [EpubSearchMode]'s own names
 * (`ANY_WORD` vs [SearchType.ANY_WORDS]). Raw query syntax is stored as [RAW_QUERY_NAME]; classic stored it
 * as an absent value, which now means that nothing was chosen (#4353).
 *
 * Kept out of `:sharedCore`, which has no JSword ([SearchType]) on its classpath.
 */
@kotlin.native.HiddenFromObjC
fun EpubSearchMode.toClassicSearchTypeName(): String = when (this) {
    EpubSearchMode.ALL_WORDS -> SearchType.ALL_WORDS.name
    EpubSearchMode.ANY_WORD -> SearchType.ANY_WORDS.name
    EpubSearchMode.PHRASE -> SearchType.PHRASE.name
    EpubSearchMode.FTS -> RAW_QUERY_NAME
}

private const val RAW_QUERY_NAME = "FTS"

/**
 * The read half of [toClassicSearchTypeName]. Absent, blank (the iOS legacy-data migration writes `""` for an
 * absent setting) or unknown → [EpubSearchMode.ALL_WORDS], so that typed text is not read as query syntax
 * unless the user asked for that. Parses the 7-constant JSword [SearchType] — NOT
 * [net.bible.sharedcore.search.SearchType], the unrelated 3-constant enum that shares three names with it.
 */
@kotlin.native.HiddenFromObjC
fun epubSearchModeFromClassicName(name: String?): EpubSearchMode = when (name) {
    RAW_QUERY_NAME -> EpubSearchMode.FTS
    SearchType.ANY_WORDS.name -> EpubSearchMode.ANY_WORD
    SearchType.PHRASE.name -> EpubSearchMode.PHRASE
    else -> EpubSearchMode.ALL_WORDS
}

/**
 * Removes the LUCENE decoration [net.bible.android.control.search.SearchControl.decorateSearchString]
 * wrapped around a text-selection seed, so the raw selected text can be handed to the FTS5 engine.
 *
 * The one entry point that needs this is the reading view's "Search '…'" text-selection action
 * (`BibleView.kt`), which decorates its selection as a Lucene PHRASE — `" \"selected text\""` —
 * before handing it to the host. That string is correct for the SWORD path (which re-decorates with
 * identity decorators) and WRONG for an EPUB: `adjustSearchText(PHRASE, ...)` would quote it a second
 * time (`""selected text""` — an FTS5 syntax error), and the word modes would read the whole quoted
 * blob as a single phrase.
 *
 * Strips CONSERVATIVELY, and that is the point: trim, then remove exactly ONE layer of surrounding
 * double quotes if both are present. A selection that itself contains quotes keeps them, and an
 * undecorated string is returned unchanged — so this can never corrupt a query it was not meant for.
 */
@kotlin.native.HiddenFromObjC
fun stripSearchDecoration(query: String): String {
    val trimmed = query.trim()
    val quoted = trimmed.length >= 2 && trimmed.first() == '"' && trimmed.last() == '"'
    return if (quoted) trimmed.substring(1, trimmed.length - 1) else trimmed
}

/** The query text and word-mode one EPUB search run should use — see [epubSearchRunFor]. */
@kotlin.native.HiddenFromObjC
data class EpubSearchRunParams(val query: String, val mode: EpubSearchMode)

/**
 * The parameters for a single EPUB search run.
 *
 * An ordinary run uses the query as typed and [storedMode], the mode the user chose in the settings
 * sheet. A [preDecorated] run — only ever the text-selection "Search '…'" entry point — instead
 * strips the Lucene decoration off the seed ([stripSearchDecoration]) and forces
 * [EpubSearchMode.PHRASE], because a selection IS a phrase: the user asked to find that exact run of
 * text in the book being read.
 *
 * The forcing is ONE-SHOT by construction — it is returned, never stored — so a selection search does
 * not overwrite the mode the user picked and will see again next time the settings sheet opens.
 */
@kotlin.native.HiddenFromObjC
fun epubSearchRunFor(query: String, preDecorated: Boolean, storedMode: EpubSearchMode): EpubSearchRunParams =
    if (preDecorated) EpubSearchRunParams(stripSearchDecoration(query), EpubSearchMode.PHRASE)
    else EpubSearchRunParams(query, storedMode)
