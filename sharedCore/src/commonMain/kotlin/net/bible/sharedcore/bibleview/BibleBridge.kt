package net.bible.sharedcore.bibleview

/**
 * Everything BibleView (`app/bibleview-js`) calls on `window.android`, as one platform-neutral
 * contract (L2a spec §3.2). Names and parameters match `BibleJavascriptInterface` in
 * `src/composables/android.ts`; `BibleJavascriptInterfaceParityTest` (`:app`) keeps them in step.
 *
 * Calls arrive through [BridgeDispatcher]. The calling thread is platform-specific (Android: the
 * WebView JavaBridge thread; iOS: main); implementations must not assume one. Deferred methods take
 * the JS `callId` first and answer with `BibleViewEvents.response(callId, …)`.
 * `getActiveLanguages` is not here: it is the one synchronous call and each platform answers it
 * outside the message path.
 */
interface BibleBridge {
    fun scrolledToOrdinal(keyStr: String, ordinal: Int)
    fun setClientReady()
    fun setLimitAmbiguousModalSize(value: Boolean)
    fun requestMoreToBeginning(callId: Long)
    fun requestMoreToEnd(callId: Long)
    fun goToNextChapter()
    fun goToPreviousChapter()
    fun parseRef(callId: Long, s: String)
    fun refChooserDialog(callId: Long)
    /**
     * [madeFrom]: the text the editor started from, or saved last; null when not known. The two below have it too.
     * [contentType]: what the editor writes, "HTML" or "MARKDOWN" (#4400); null when not known. The two below have it too.
     */
    fun saveBookmarkNote(bookmarkId: String, note: String?, madeFrom: String?, contentType: String?)
    fun saveGenericBookmarkNote(bookmarkId: String, note: String?, madeFrom: String?, contentType: String?)
    fun removeBookmark(bookmarkId: String)
    fun removeGenericBookmark(bookmarkId: String)
    fun assignLabels(bookmarkId: String)
    fun genericAssignLabels(bookmarkId: String)
    fun setBookmarkEditAction(bookmarkId: String, valueStr: String)
    fun console(loggerName: String, message: String)
    fun selectionCleared()

    /**
     * The page shows the document of [generation] now: the content it was sent with that generation's
     * `clear_document` has replaced the previous one in the DOM (#3975). Native admits link navigations only from a
     * page that shows the window's admitted document.
     */
    fun documentShown(generation: Long)
    fun reportInputFocus(newValue: Boolean)
    fun openEpubLink(bookInitials: String, toKeyStr: String, toId: String)
    fun openExternalLink(link: String)
    fun openDownloads()
    fun setEditing(enabled: Boolean)
    fun createNewStudyPadEntry(labelId: String, entryType: String, afterEntryId: String)
    fun deleteStudyPadEntry(studyPadId: String)
    fun removeBookmarkLabel(bookmarkId: String, labelId: String)
    fun removeGenericBookmarkLabel(bookmarkId: String, labelId: String)
    fun updateOrderNumber(labelId: String, data: String)
    fun setStudyPadCursor(labelId: String, orderNumber: Int)
    fun toast(text: String)
    fun updateStudyPadTextEntry(data: String)
    fun updateStudyPadTextEntryText(id: String, text: String, madeFrom: String?, contentType: String?)
    fun updateBookmarkToLabel(data: String)
    fun updateGenericBookmarkToLabel(data: String)
    fun shareBookmarkVerse(bookmarkId: String)
    fun shareVerse(bookInitials: String, startOrdinal: Int, endOrdinal: Int)
    fun copyVerse(bookInitials: String, startOrdinal: Int, endOrdinal: Int)
    fun addBookmark(bookInitials: String, startOrdinal: Int, endOrdinal: Int, addNote: Boolean)
    /** A new own bookmark of exactly the range of add-on collection bookmark [bookmarkId] ("Bookmark this verse"). */
    fun bookmarkAddonVerse(bookmarkId: String)
    fun addGenericBookmark(bookInitials: String, osisRef: String, startOrdinal: Int, endOrdinal: Int, addNote: Boolean)
    fun addParagraphBreakBookmark(bookInitials: String, startOrdinal: Int, endOrdinal: Int)
    fun addGenericParagraphBreakBookmark(bookInitials: String, osisRef: String, startOrdinal: Int, endOrdinal: Int)
    fun createWholePageBookmark(bookInitials: String, bookKey: String)
    fun compare(bookInitials: String, verseOrdinal: Int, endOrdinal: Int)
    fun exploreVerses(bookInitials: String, startOrdinal: Int, endOrdinal: Int)
    fun memorize(bookInitials: String, verseOrdinal: Int, endOrdinal: Int)
    fun markAsMemorized(bookInitials: String, startOrdinal: Int, endOrdinal: Int)
    fun addMemorizationTarget(bookInitials: String, startOrdinal: Int, endOrdinal: Int)
    fun unmarkMemorized(bookInitials: String, startOrdinal: Int, endOrdinal: Int)
    fun removeMemorizationTarget(bookInitials: String, startOrdinal: Int, endOrdinal: Int)
    fun setReadingProgressSettings(json: String)
    fun openReadingProgress(tab: Int)
    fun openReadingProgressSettings()
    fun showHelpDialog(scopeKey: String)
    fun recordChapterRead(bookInitials: String, startOrdinal: Int, chapter: Int, source: String)
    fun openChapterReadHistory(bookInitials: String, startOrdinal: Int, chapter: Int)
    fun saveState(newState: String)
    fun openStudyPad(labelId: String, bookmarkId: String)
    fun openMyNotes(v11n: String, ordinal: Int)
    fun openAiDocPage(documentInitials: String, pageKey: String)
    fun speak(bookInitials: String, v11nName: String, ordinal: Int, endOrdinal: Int)
    fun speakMemorizationLoop(bookInitials: String, v11nName: String, ordinal: Int, endOrdinal: Int)
    fun speakGeneric(bookInitials: String, osisRef: String, ordinal: Int, endOrdinal: Int)
    fun setAsPrimaryLabel(bookmarkId: String, labelId: String)
    fun setAsPrimaryLabelGeneric(bookmarkId: String, labelId: String)
    fun toggleBookmarkLabel(bookmarkId: String, labelId: String)
    fun toggleGenericBookmarkLabel(bookmarkId: String, labelId: String)
    fun setBookmarkCustomIcon(bookmarkId: String, value: String?)
    fun setGenericBookmarkCustomIcon(bookmarkId: String, value: String?)
    fun reportModalState(value: Boolean)
    /** A finger landed on the page: whether on an open dialog ([value]) or on the document. Sent for every press. */
    fun reportPressInModal(value: Boolean)
    fun setBookmarkWholeVerse(bookmarkId: String, value: Boolean)
    fun setGenericBookmarkWholeVerse(bookmarkId: String, value: Boolean)
    fun toggleCompareDocument(documentId: String)
    fun helpDialog(content: String, title: String?)
    fun helpBookmarks()
    fun shareHtml(html: String)
    fun onKeyDown(key: String)
    fun crash()
    fun llmAction(bookInitials: String, startOrdinal: Int, endOrdinal: Int, text: String)
    fun llmActionGeneric(bookInitials: String, osisRef: String, startOrdinal: Int, endOrdinal: Int, text: String)
    fun noteEditorLlmAction(contextJson: String)
    fun getMyDocumentPageRawContent(callId: Long, bookInitials: String, pageKey: String)
    /** Answers the rows of a long section of a knowledge graph page as JSON. */
    fun kgRows(callId: Long, key: String, section: String, offset: Int, limit: Int)
    fun kgBaseMap(callId: Long)
    fun kgTree(callId: Long, entity: String, up: Int, down: Int, siblings: Boolean)
    fun kgTimelineRows(callId: Long, key: String, offset: Int, limit: Int)
    /** The kind of tab the user chose in a Strong's document: "entity" or "dictionary". */
    fun setStrongsLastTabKind(kind: String)
    fun shareMyDocumentContent(bookInitials: String, pageKey: String)
    fun copyMyDocumentContent(bookInitials: String, pageKey: String)
    fun saveMyDocumentPageContent(bookInitials: String, pageId: String, content: String, title: String?)
    fun reloadMyDocumentPage(bookInitials: String)
    fun regenerateMyDocumentPage(pageId: String)
    fun deleteMyDocumentPage(pageId: String)
    fun openPromptEditor(promptId: String)
}
