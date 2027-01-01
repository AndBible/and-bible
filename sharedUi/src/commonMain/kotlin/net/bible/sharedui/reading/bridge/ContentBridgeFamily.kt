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

package net.bible.sharedui.reading.bridge

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import net.bible.android.control.bookmark.BookmarkJsActions
import net.bible.android.control.bookmark.shareableBookmark
import net.bible.android.control.page.MultiFragmentDocument
import net.bible.android.control.page.MyNotesDocument
import net.bible.android.control.page.StudyPadDocument
import net.bible.android.database.IdType
import net.bible.sharedcore.docs.HelpLinks
import net.bible.service.common.displayName
import net.bible.service.llm.PromptContext
import net.bible.service.sword.knowledgegraph.knowledgeGraphLanguage
import net.bible.android.control.page.knowledgeGraphVerseNames
import net.bible.sharedlogic.knowledgegraph.KgKey
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import net.bible.sharedlogic.knowledgegraph.toJson
import net.bible.service.llm.agent.NoteEditorEntityType
import net.bible.service.sword.SwordContentFacade
import net.bible.service.sword.mydocument.MyDocumentBookManager
import net.bible.service.sword.mydocument.reportPageSave
import net.bible.android.view.activity.page.Selection
import net.bible.android.view.activity.page.positiveOrNull
import net.bible.sharedcore.bibleview.BibleViewEvents
import net.bible.sharedcore.bibleview.JsExpr
import net.bible.sharedcore.docs.DocsLink
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.AppJson
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedui.reading.session.BibleWindowSession
import org.koin.mp.KoinPlatform

/** The JSON the note editor's AI button sends to `noteEditorLlmAction`. */
@Serializable
internal data class NoteEditorLlmContext(
    val entityType: String,
    val entityId: String,
    val currentText: String,
    val contentType: String,
)

/**
 * The share, copy, help, LLM, MyDocument and prompt-editor calls of the JS bridge.
 *
 * Everything that opens UI, shares or copies is skipped for a disposed session. The MyDocument page
 * writes ([saveMyDocumentPageContent], [reloadMyDocumentPage]) and the deletion itself are data writes
 * keyed by page, not by window state, so they run even if the window closed meanwhile; only the
 * window bookkeeping that follows the deletion is skipped.
 */
internal class ContentBridgeFamily(
    private val session: BibleWindowSession,
    private val bookmarkJsActions: BookmarkJsActions,
    private val facade: () -> SwordContentFacade = { KoinPlatform.getKoin().get() },
    private val strings: () -> CoreStrings = { KoinPlatform.getKoin().get() },
    private val settings: () -> AppSettings = { KoinPlatform.getKoin().get() },
    private val dialogs: () -> AppDialogController = { KoinPlatform.getKoin().get() },
    private val knowledgeGraph: () -> KnowledgeGraph = { KoinPlatform.getKoin().get() },
) {
    private val windowId get() = session.window.id

    fun shareBookmarkVerse(bookmarkId: String) {
        if (session.isDisposed) return
        bookmarkJsActions.launch(windowId) {
            val bookmark = session.bookmarkControl.bibleBookmarkById(IdType(bookmarkId)) ?: return@launch
            session.scope.launch(Dispatchers.Main) {
                if (session.isDisposed) return@launch
                // A book-less bookmark is shared through the default Bible (see shareableBookmark).
                val shareBookmark = shareableBookmark(bookmark) { session.windowControl.defaultBibleDoc(false) }
                session.hostSheets?.showShare(facade().buildShareVersesInput(Selection(shareBookmark)))
            }
        }
    }

    fun shareVerse(bookInitials: String, startOrdinal: Int, endOrdinal: Int) {
        if (session.isDisposed) return
        session.scope.launch(Dispatchers.Main) {
            if (session.isDisposed) return@launch
            session.hostSheets?.showShare(
                facade().buildShareVersesInput(Selection(bookInitials, startOrdinal, positiveOrNull(endOrdinal)))
            )
        }
    }

    /** Copies the text of the verse range itself (never the user's current text selection). */
    fun copyVerse(bookInitials: String, startOrdinal: Int, endOrdinal: Int) {
        if (session.isDisposed) return
        session.scope.launch(Dispatchers.Main) {
            if (session.isDisposed) return@launch
            val selection = Selection(bookInitials, startOrdinal, positiveOrNull(endOrdinal))
            session.surface.copyText(selection.verseRange?.getName(), shareableSelectionText(selection, facade(), settings()))
        }
    }

    /**
     * Copies the current native text selection (Ctrl+C) on every platform: asks the page for its selection
     * (`bibleView.querySelection()`) and copies what [selectionCopy] decides; nothing is copied when there is no
     * selection or it cannot be read.
     */
    fun copyCurrentSelection() {
        if (session.isDisposed) return
        session.scope.launch(Dispatchers.Main) {
            val result = try {
                session.jsChannel.evaluate("bibleView.querySelection()")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "copyCurrentSelection failed", e)
                return@launch
            }
            if (session.isDisposed) return@launch
            when (val copy = selectionCopy(result)) {
                is SelectionCopy.Verses -> session.surface.copyText(
                    copy.selection.verseRange?.getName(), shareableSelectionText(copy.selection, facade(), settings()),
                )
                is SelectionCopy.PlainText -> session.surface.copyText(null, copy.text)
                null -> {}
            }
        }
    }

    /**
     * Shows a help dialog for a Vue-side view. The [scopeKey] string is resolved here to a
     * (title, message, help topic) triple so that the JS side cannot inject arbitrary URLs. The link opens the in-app
     * user guide at the topic's page (#4159).
     */
    fun showHelpDialog(scopeKey: String) {
        if (session.isDisposed) return
        val s = strings()
        val (title, message, topic) = when (scopeKey) {
            "memorize" -> Triple(s.help, s.helpMemorizeText, DocsLink.MEMORIZE)
            else -> {
                Log.w(TAG, "Unknown help scope: $scopeKey")
                return
            }
        }
        session.scope.launch(Dispatchers.Main) {
            if (session.isDisposed) return@launch
            val messageHtml = message + "<br><br><i><a href=\"${HelpLinks.url(topic)}\">${s.helpInUserGuide}</a></i>"
            dialogs().post(
                AppDialogRequest.Message(
                    title = title,
                    message = messageHtml,
                    confirmText = s.okay,
                    cancellable = true,
                ),
            )
        }
    }

    /** [content] is parsed as the app's small HTML subset, not shown as literal plain text. */
    fun helpDialog(content: String, title: String?) {
        if (session.isDisposed) return
        session.hostSheets?.showHelp(title, content)
    }

    fun helpBookmarks() {
        if (session.isDisposed) return
        val s = strings()
        // #4159: the guide's Bookmarks page (with its tutorial video) rather than the video directly.
        val message = "<i><a href=\"${HelpLinks.url(DocsLink.BOOKMARKS)}\">${s.helpInUserGuide}</a></i>" +
            "<br><br><b>${s.verseTip}</b><br><br>${s.helpBookmarksText}"
        session.hostSheets?.showHelp(s.bookmarksAndMyNotesTitle, message)
    }

    fun shareHtml(html: String) {
        if (session.isDisposed) return
        val s = strings()
        val docName = when (val firstDoc = session.firstDocument) {
            is StudyPadDocument -> firstDoc.label.displayName
            is MultiFragmentDocument -> s.multiDescription
            is MyNotesDocument -> s.myNotesAbbreviation
            else -> throw RuntimeException("Illegal doc type")
        }
        session.surface.shareHtml(html, docName)
    }

    fun llmAction(bookInitials: String, startOrdinal: Int, endOrdinal: Int, text: String) {
        if (session.isDisposed) return
        val ticket = session.documentTicket()
        session.scope.launch(Dispatchers.Main) {
            if (!session.holdsDocument(ticket)) return@launch
            showPromptSelector(
                Selection(bookInitials, startOrdinal, positiveOrNull(endOrdinal), text = text),
                PromptContext.VERSE_SELECTION,
            )
        }
    }

    fun llmActionGeneric(bookInitials: String, osisRef: String, startOrdinal: Int, endOrdinal: Int, text: String) {
        if (session.isDisposed) return
        val ticket = session.documentTicket()
        session.scope.launch(Dispatchers.Main) {
            if (!session.holdsDocument(ticket)) return@launch
            showPromptSelector(
                Selection(bookInitials, osisRef, startOrdinal, positiveOrNull(endOrdinal), text = text),
                PromptContext.VERSE_SELECTION,
            )
        }
    }

    /** Opens the prompt selector with the document category of the active window's page. Main thread. */
    private fun showPromptSelector(selection: Selection, context: PromptContext) {
        if (session.isDisposed) return
        val category = session.windowControl.windowRepository.activeWindow.pageManager.currentPage.documentCategory
        session.hostSheets?.showPromptSelector(selection, context, category)
    }

    /**
     * Triggers the LLM prompt selector for the note editor context. Called from the Vue.js
     * MarkdownEditor/HtmlEditor AI button. A malformed [contextJson] is logged and ignored.
     */
    fun noteEditorLlmAction(contextJson: String) {
        if (session.isDisposed) return
        val ticket = session.documentTicket()
        session.scope.launch(Dispatchers.Main) {
            if (!session.holdsDocument(ticket)) return@launch
            val ctx = try {
                AppJson.decodeFromString<NoteEditorLlmContext>(contextJson)
            } catch (e: kotlinx.serialization.SerializationException) {
                Log.e(TAG, "noteEditorLlmAction: bad context", e)
                return@launch
            }

            // Try to get verse context from the bookmark for better AI context
            var bookInitials: String? = null
            var startOrdinal = 0
            var endOrdinal = 0
            if (ctx.entityType == NoteEditorEntityType.BOOKMARK_NOTE.name) {
                val bookmark = session.bookmarkControl.bibleBookmarkById(IdType(ctx.entityId))
                if (bookmark != null) {
                    bookInitials = bookmark.book?.initials
                    startOrdinal = bookmark.ordinalStart
                    endOrdinal = bookmark.ordinalEnd
                }
            }

            // The bookmark read suspended: the selector takes the active window's category NOW (#3975 review C2).
            if (!session.holdsDocument(ticket)) return@launch
            val selection = Selection(
                bookInitials = bookInitials,
                startOrdinal = startOrdinal,
                startOffset = null,
                endOrdinal = endOrdinal,
                endOffset = null,
                bookmarks = emptyList(),
                noteEditorEntityType = try { NoteEditorEntityType.valueOf(ctx.entityType) } catch (_: IllegalArgumentException) { null },
                noteEditorEntityId = ctx.entityId,
                noteEditorContent = ctx.currentText,
                noteEditorContentType = ctx.contentType,
            )
            showPromptSelector(selection, PromptContext.NOTE_EDITOR)
        }
    }

    /**
     * Answers the JS promise [callId] with the page's raw content, or `null` for a missing page or a
     * failing lookup. The caller has already answered `null` for a disposed session.
     */
    fun getMyDocumentPageRawContent(callId: Long, bookInitials: String, pageKey: String) {
        session.scope.launch {
            val result = try {
                MyDocumentBookManager.launcher.join(documentQueue()) // the closing editor's last save comes first
                MyDocumentBookManager.getPageRawContent(bookInitials, pageKey, editor = documentQueue())
            } catch (e: CancellationException) {
                session.jsChannel.execute(BibleViewEvents.response(callId, null))
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "getMyDocumentPageRawContent failed", e)
                null
            }
            val jsonResult = if (result != null) AppJson.encodeToString(result) else "null"
            session.emit(BibleViewEvents.response(callId, JsExpr(jsonResult)))
        }
    }

    /**
     * Answers the JS promise [callId] with the rows of [section] of the knowledge graph page [key], from [offset] on,
     * at most [limit] and [MAX_KG_ROWS]. The list is empty for a request that has no rows and for a file that cannot
     * be read; `null` is answered only when something else fails. Verses are named as on the page that the window shows. The caller has already answered `null` for a disposed session.
     */
    fun kgRows(callId: Long, key: String, section: String, offset: Int, limit: Int) {
        session.scope.launch {
            val json = try {
                val names = session.window.pageManager.run {
                    knowledgeGraphVerseNames(currentGeneralBook.knowledgeGraphVersification ?: currentBible.versification)
                }
                // Reads a file.
                withContext(Dispatchers.IO) {
                    val rows = KgKey.parse(key)?.let {
                        knowledgeGraph().rows(it, section, offset, minOf(limit, MAX_KG_ROWS), knowledgeGraphLanguage(), names)
                    }
                    rows.orEmpty().toJson()
                }
            } catch (e: CancellationException) {
                session.jsChannel.execute(BibleViewEvents.response(callId, null))
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "kgRows failed", e)
                "null"
            }
            session.emit(BibleViewEvents.response(callId, JsExpr(json)))
        }
    }

    fun shareMyDocumentContent(bookInitials: String, pageKey: String) {
        if (session.isDisposed) return
        session.scope.launch {
            val result = MyDocumentBookManager.getPageRawContent(bookInitials, pageKey) ?: return@launch
            withContext(Dispatchers.Main) {
                if (!session.isDisposed) session.surface.shareText(result.content, result.title)
            }
        }
    }

    fun copyMyDocumentContent(bookInitials: String, pageKey: String) {
        if (session.isDisposed) return
        session.scope.launch {
            val result = MyDocumentBookManager.getPageRawContent(bookInitials, pageKey) ?: return@launch
            withContext(Dispatchers.Main) {
                if (!session.isDisposed) session.surface.copyText(result.title, result.content)
            }
        }
    }

    fun saveMyDocumentPageContent(pageId: String, content: String, title: String?) {
        MyDocumentBookManager.launcher.launch(documentQueue()) {
            val result = try {
                Result.success(MyDocumentBookManager.savePageContent(IdType(pageId), content, title, editor = documentQueue(), whenLate = { reportPageSave(it, strings, dialogs) }))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            reportPageSave(result, strings, dialogs)
        }
    }

    fun reloadMyDocumentPage(bookInitials: String) {
        MyDocumentBookManager.launcher.launch(documentQueue()) {
            MyDocumentBookManager.refreshDocument(bookInitials)
        }
    }

    fun regenerateMyDocumentPage(pageId: String) {
        if (session.isDisposed) return
        val id = IdType(pageId)
        // The asking window travels with the request: the host must not guess it (the active window can differ).
        // `windowOrNull` is never null for a live Android BibleView (its session is built with the window).
        val windowId = session.windowOrNull?.id ?: return
        val ticket = session.documentTicket()
        session.scope.launch(Dispatchers.Main) {
            if (!session.holdsDocument(ticket)) return@launch
            session.hostSheets?.showRegenerate(id, windowId)
        }
    }

    /** Asks first; on "yes" deletes the page and closes this window if it is removable. */
    fun deleteMyDocumentPage(pageId: String) {
        if (session.isDisposed) return
        val id = IdType(pageId)
        val ticket = session.documentTicket()
        session.scope.launch(Dispatchers.Main) {
            if (!session.holdsDocument(ticket)) return@launch
            // What the asking window shows when it asks, before the dialog: the page being deleted. The window may move
            // on while the dialog is open (#3975 review C3, codex I2).
            val shown = session.windowOrNull?.let { ShownPage(it) }
            session.hostSheets?.showDeleteDocumentPageConfirm {
                MyDocumentBookManager.launcher.launch(documentQueue()) {
                    MyDocumentBookManager.deleteAIDocumentPage(id)
                    withContext(Dispatchers.Main) {
                        // The confirmed deletion stands. The window is closed or switched to its Bible only while it
                        // still shows the deleted page: not once it shows another document or page (#3975 review C3).
                        // The deletion's own refresh may already have reloaded the page, so this compares what the
                        // window shows, not the document generation.
                        if (session.isDisposed || shown == null || !shown.stillShown(session.windowOrNull)) return@withContext
                        val window = session.window
                        if (session.windowControl.isWindowRemovable(window)) {
                            session.windowControl.closeWindow(window)
                        } else {
                            window.pageManager.setCurrentDocument(window.pageManager.currentBible.currentDocument)
                        }
                    }
                }
            }
        }
    }

    /** The document page a window shows: its page object, book and key (the key by its osisRef). */
    private class ShownPage(private val window: net.bible.android.control.page.window.Window) {
        private val page = window.pageManager.currentPage
        private val initials = page.currentDocument?.initials
        private val keyRef = page.key?.getOsisRef()

        fun stillShown(now: net.bible.android.control.page.window.Window?): Boolean =
            now === window && window.pageManager.currentPage === page &&
                page.currentDocument?.initials == initials && page.key?.getOsisRef() == keyRef
    }

    fun openPromptEditor(promptId: String) {
        if (session.isDisposed) return
        session.navigator.openPromptEditor(promptId)
    }

    private fun documentQueue() = "mydocument-window-$windowId"

    private companion object {
        const val TAG = "ContentBridgeFamily"
        /** More rows than this are not read for one call; the page asks for the rest. */
        const val MAX_KG_ROWS = 500
    }
}
