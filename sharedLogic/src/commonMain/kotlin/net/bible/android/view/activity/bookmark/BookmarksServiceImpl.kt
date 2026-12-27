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
package net.bible.android.view.activity.bookmark

import kotlinx.coroutines.IO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.bible.android.common.toV11n
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.page.window.WindowControl
import net.bible.android.database.bookmarks.BookmarkEntities.BaseBookmarkWithNotes
import net.bible.android.database.bookmarks.BookmarkEntities.BibleBookmarkWithNotes
import net.bible.android.database.bookmarks.BookmarkEntities.GenericBookmarkWithNotes
import net.bible.android.database.bookmarks.BookmarkSortOrder
import net.bible.service.common.displayName
import net.bible.sharedcore.bookmark.BookmarkFilterLabel
import net.bible.sharedcore.bookmark.BookmarkRow
import net.bible.sharedcore.bookmark.BookmarkSortMode
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.DateTimeFormats
import net.bible.sharedcore.bookmark.BookmarksService
import net.bible.sharedcore.search.StyledRun
import net.bible.sharedcore.search.StyledText
import org.crosswire.jsword.versification.Versification

private const val BOOKMARK_SORT_ORDER_PREF = "BookmarkSortOrder"
private const val BOOKMARK_SHOW_NOTES_PREF = "bookmark_show_notes"

/**
 * Android [BookmarksService]: Room/JSword-backed row loading for the Bookmarks list, mirroring
 * classic `Bookmarks.loadBookmarkList` (Bookmarks.kt:252-293) field-for-field against
 * `BookmarkItemAdapter`'s per-row rendering (verse/key name, date, highlighted content, notes,
 * label chips, speak icon).
 *
 * Also holds the host-resolvable id -> entity map: [BookmarksComposeActivity] resolves a
 * tapped/selected row's [BookmarkRow.id] back to its [BaseBookmarkWithNotes] (for the verbatim
 * select-result intent, assign-labels, delete, CSV export) via [bookmarkById] / [bookmarksByIds] /
 * [loadedBookmarks] — populated by the most recent [loadRows] call, mirroring how classic keeps its
 * `bookmarkList` around between the adapter and the button/menu handlers.
 */
class BookmarksServiceImpl(
    private val bookmarkControl: BookmarkControl,
    private val windowControl: WindowControl,
    private val settings: AppSettings,
    private val coreStrings: CoreStrings,
    private val dateTimeFormats: DateTimeFormats,
) : BookmarksService {

    /** The bookmarks behind the most recent [loadRows] result, keyed by `id.toString()`. Insertion
     *  order (bible bookmarks then generic, same as classic's `bookmarkList`) is preserved by
     *  `associateBy` on a freshly-built map, so [loadedBookmarks] can be used for CSV export. */
    private var loaded: Map<String, BaseBookmarkWithNotes> = emptyMap()

    /** Counts [loadRows] calls: a load that a later one overtook must not replace [loaded] when it ends. */
    private var loadCount = 0L

    // Several rows can enter composition at once. Keep SWORD decompression sequential, as it was
    // during the bulk load, without blocking the UI or competing for memory across previews.
    private val previewDispatcher = Dispatchers.IO.limitedParallelism(1)

    override suspend fun filterLabels(): List<BookmarkFilterLabel> = withContext(Dispatchers.IO) {
        bookmarkControl.allLabels().mapIndexed { i, l -> BookmarkFilterLabel(i, l.displayName) }
    }

    override suspend fun loadRows(
        filterIndex: Int,
        sort: BookmarkSortMode,
        search: String?,
        showNotes: Boolean,
    ): List<BookmarkRow> {
        // Window state belongs to the main thread: read it before the IO hop, where it could initialise the
        // window repository off-main. A reload triggered by an event fired DURING a workspace load has no
        // active window to read (it would throw): use each bookmark's own versification then; the switch's
        // own notification reloads the rows afterwards.
        val load = ++loadCount
        val currentBible = if (windowControl.windowRepository.loadingFromDb) null
            else windowControl.activeWindowPageManager.currentBible
        val versification = currentBible?.versification
        val previewBookInitials = currentBible?.currentDocument?.initials
        val (rows, bookmarks) = withContext(Dispatchers.IO) {
            loadRowsOnIo(filterIndex, sort, search, showNotes, versification, previewBookInitials)
        }
        if (load == loadCount) loaded = bookmarks
        return rows
    }

    private suspend fun loadRowsOnIo(
        filterIndex: Int,
        sort: BookmarkSortMode,
        search: String?,
        showNotes: Boolean,
        versification: Versification?,
        previewBookInitials: String?,
    ): Pair<List<BookmarkRow>, Map<String, BaseBookmarkWithNotes>> {
        val label = bookmarkControl.allLabels().getOrNull(filterIndex) ?: return emptyList<BookmarkRow>() to emptyMap()

        val bible = bookmarkControl.getBibleBookmarksWithLabel(label, sort.toClassicSortOrder(), search = search)
        val generic = bookmarkControl.getGenericBookmarksWithLabel(label, search = search)
        val all: List<BaseBookmarkWithNotes> = bible + generic

        val rows = all.map { toRow(it, versification, showNotes, previewBookInitials) }
        return rows to all.associateBy { it.id.toString() }
    }

    private suspend fun toRow(
        bm: BaseBookmarkWithNotes,
        versification: Versification?,
        showNotes: Boolean,
        previewBookInitials: String?,
    ): BookmarkRow {
        // Mirrors BookmarkItemAdapter: isSpeak from the raw label list, THEN default an empty list
        // to [Unlabeled] for the chip colours (labelUnlabelled is never the speak label). Computed
        // first so the title branch below can reuse `isSpeak` instead of re-querying
        // `isSpeakBookmark` (which just re-runs `labelsForBookmark`).
        val labels = bookmarkControl.labelsForBookmark(bm)
        val isSpeak = labels.contains(bookmarkControl.speakLabel())

        val title = when (bm) {
            is BibleBookmarkWithNotes -> {
                val verseName = (if (versification != null) bm.verseRange.toV11n(versification) else bm.verseRange).getName()
                val speakBook = bm.speakBook
                if (isSpeak && speakBook != null) {
                    coreStrings.somethingWithParenthesis(verseName, speakBook.abbreviation)
                } else verseName
            }
            is GenericBookmarkWithNotes -> "${bm.book?.abbreviation ?: bm.bookInitials}: ${bm.bookKey?.getName() ?: bm.key}"
            else -> ""
        }

        val chipLabels = labels.ifEmpty { listOf(bookmarkControl.labelUnlabelled()) }
        val labelColors = chipLabels.filterNot { it.isSpeakLabel }.map { it.color }

        val dateText = dateTimeFormats.pattern("EEE, yyyy-MM-dd HH:mm", bm.createdAt.getTime())
        val notes = bm.notes
        return BookmarkRow(
            id = bm.id.toString(),
            title = title,
            dateText = dateText,
            content = null,
            notes = if (showNotes && notes != null) htmlToStyledText(notes) else null,
            labelColors = labelColors,
            isSpeak = isSpeak,
            loadContent = { loadPreview(bm) },
            previewRevision = bm.lastUpdatedOn.getTime(),
            previewBookInitials = when (bm) {
                is BibleBookmarkWithNotes -> bm.book?.initials ?: previewBookInitials
                is GenericBookmarkWithNotes -> bm.bookInitials
                else -> null
            },
        )
    }

    private suspend fun loadPreview(bookmark: BaseBookmarkWithNotes): StyledText = withContext(previewDispatcher) {
        // Hydrate a copy: addText also builds the OSIS fragment, which must not accumulate on
        // the entities kept for selection and export as users scroll through the list.
        val preview = when (bookmark) {
            is BibleBookmarkWithNotes -> bookmark.copy()
            is GenericBookmarkWithNotes -> bookmark.copy()
            else -> error("Unsupported bookmark type")
        }
        bookmarkControl.addText(preview)
        if (preview.text == null) StyledText.plain("") else htmlToStyledText(preview.highlightedText)
    }

    /** Resolves a [BookmarkRow.id] back to the Room/JSword entity, from the most recent [loadRows]. */
    fun bookmarkById(id: String): BaseBookmarkWithNotes? = loaded[id]

    /** Resolves a list of [BookmarkRow.id]s (order-preserving over [ids]) back to their entities. */
    fun bookmarksByIds(ids: List<String>): List<BaseBookmarkWithNotes> = ids.mapNotNull { loaded[it] }

    /** All bookmarks behind the most recent (filtered/sorted/searched) [loadRows] result, in the
     *  same order the rows were shown — used for CSV export (classic exports the currently-loaded
     *  `bookmarkList`, not the multi-selection). */
    fun loadedBookmarks(): List<BaseBookmarkWithNotes> = loaded.values.toList()

    override fun loadSortMode(): BookmarkSortMode {
        val str = settings.getString(BOOKMARK_SORT_ORDER_PREF, BookmarkSortOrder.BIBLE_ORDER.toString())
        val order = try {
            BookmarkSortOrder.valueOf(str!!)
        } catch (e: IllegalArgumentException) {
            BookmarkSortOrder.BIBLE_ORDER
        }
        return order.toSortMode()
    }

    override fun saveSortMode(mode: BookmarkSortMode) {
        settings.setString(BOOKMARK_SORT_ORDER_PREF, mode.toClassicSortOrder().toString())
    }

    override fun loadShowNotes(): Boolean = settings.getBoolean(BOOKMARK_SHOW_NOTES_PREF, true)

    override fun saveShowNotes(v: Boolean) {
        settings.setBoolean(BOOKMARK_SHOW_NOTES_PREF, v)
    }
}

/** The 4-state Compose cycle maps 1:1 onto its 4 same-named classic [BookmarkSortOrder] entries. */
fun BookmarkSortMode.toClassicSortOrder(): BookmarkSortOrder = when (this) {
    BookmarkSortMode.BIBLE_ORDER -> BookmarkSortOrder.BIBLE_ORDER
    BookmarkSortMode.BIBLE_ORDER_DESC -> BookmarkSortOrder.BIBLE_ORDER_DESC
    BookmarkSortMode.CREATED_AT_DESC -> BookmarkSortOrder.CREATED_AT_DESC
    BookmarkSortMode.CREATED_AT -> BookmarkSortOrder.CREATED_AT
}

/** The reverse mapping; [BookmarkSortOrder.LAST_UPDATED]/[BookmarkSortOrder.ORDER_NUMBER] are not
 *  reachable from the Compose toggle (classic's `else -> BIBLE_ORDER` catch-all for the pref reader
 *  hits this too), so they fall back to [BookmarkSortMode.BIBLE_ORDER]. */
fun BookmarkSortOrder.toSortMode(): BookmarkSortMode = when (this) {
    BookmarkSortOrder.BIBLE_ORDER -> BookmarkSortMode.BIBLE_ORDER
    BookmarkSortOrder.BIBLE_ORDER_DESC -> BookmarkSortMode.BIBLE_ORDER_DESC
    BookmarkSortOrder.CREATED_AT_DESC -> BookmarkSortMode.CREATED_AT_DESC
    BookmarkSortOrder.CREATED_AT -> BookmarkSortMode.CREATED_AT
    BookmarkSortOrder.LAST_UPDATED, BookmarkSortOrder.ORDER_NUMBER -> BookmarkSortMode.BIBLE_ORDER
}

/**
 * Parses `pre<b>bold</b>post`-shaped bookmark HTML — that's exactly what
 * `BaseBookmarkWithNotes.highlightedText` is (`"$startText<b>$text</b>$endText"`) — into a portable
 * [StyledText], mirroring [net.bible.sharedcore.search.parseHighlightHtml] (Batch-5 EPUB search):
 * `<b>`/`</b>` toggle a bold run and HTML entities are unescaped. Also used for bookmark notes,
 * which classic feeds through the same `Html.fromHtml`-based `htmlToSpan` — notes are ordinarily
 * plain user text, but on the (rare) chance one contains a stray tag other than `<b>`, that tag is
 * stripped rather than rendered literally, since [StyledText] only models bold/highlight runs.
 * Unlike [net.bible.sharedcore.search.parseHighlightHtml], this does NOT need whitespace
 * normalization: its input is bookmark/note text from the database, not raw source XHTML.
 */
fun htmlToStyledText(html: String): StyledText {
    val runs = mutableListOf<StyledRun>()
    var i = 0
    var bold = false
    var pendingBreak = false
    val buf = StringBuilder()
    fun flush() {
        if (buf.isNotEmpty()) {
            runs.add(StyledRun(buf.toString(), bold = bold))
            buf.clear()
        }
    }
    // A block boundary becomes one newline, but only between two pieces of text: none at the start or
    // the end, and none after a newline that is already there (<br> or an earlier block).
    fun startText() {
        if (pendingBreak) {
            pendingBreak = false
            if (runs.lastOrNull()?.text?.endsWith('\n') == false) runs.add(StyledRun("\n", bold = false))
        }
    }
    while (i < html.length) {
        when {
            html.startsWith("<b>", i) -> { flush(); bold = true; i += 3 }
            html.startsWith("</b>", i) -> { flush(); bold = false; i += 4 }
            html[i] == '<' -> {
                // Strip any other tag (e.g. a literal <i> a user typed into a note) — StyledText has no
                // run kind for it. Line and block boundaries survive as a newline, or list items and
                // paragraphs would run together ("do justicelove kindness", issue #4082).
                val gt = html.indexOf('>', i)
                if (gt > i) {
                    val name = html.substring(i + 1, gt).removePrefix("/").trimStart()
                        .takeWhile { it.isLetterOrDigit() }.lowercase()
                    when {
                        name == "br" -> { flush(); runs.add(StyledRun("\n", bold = bold)) }
                        name in BLOCK_TAGS -> { flush(); pendingBreak = runs.isNotEmpty() }
                    }
                    i = gt + 1
                } else {
                    i++
                }
            }
            html[i] == '&' -> {
                if (buf.isEmpty()) startText()
                val semi = html.indexOf(';', i)
                if (semi > i) {
                    when (html.substring(i, semi + 1)) {
                        "&amp;" -> buf.append('&')
                        "&lt;" -> buf.append('<')
                        "&gt;" -> buf.append('>')
                        "&quot;" -> buf.append('"')
                        "&#39;", "&apos;" -> buf.append('\'')
                        else -> buf.append(html, i, semi + 1)
                    }
                    i = semi + 1
                } else {
                    buf.append(html[i]); i++
                }
            }
            else -> { if (buf.isEmpty()) startText(); buf.append(html[i]); i++ }
        }
    }
    flush()
    if (runs.isEmpty()) runs.add(StyledRun(""))
    return StyledText(runs)
}

/** Tags whose boundaries [htmlToStyledText] turns into a line break (`Html.fromHtml` breaks on the same ones). */
private val BLOCK_TAGS = setOf(
    "p", "div", "li", "ul", "ol", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre", "table", "tr",
    "section", "article", "header", "footer", "dl", "dt", "dd",
)
