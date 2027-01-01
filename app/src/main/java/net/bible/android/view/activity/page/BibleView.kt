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

package net.bible.android.view.activity.page

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.text.TextUtils
import android.util.LayoutDirection
import net.bible.sharedcore.log.Log
import android.view.ActionMode
import android.view.KeyEvent
import android.view.ContextMenu
import android.view.ContextMenu.ContextMenuInfo
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.ValueCallback
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.RequiresApi
import androidx.annotation.VisibleForTesting
import androidx.core.view.GestureDetectorCompat
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import net.bible.sharedui.reading.bridge.ReadingBridge
import net.bible.sharedui.reading.bridge.ReadingKeyActions
import net.bible.sharedui.reading.session.LeavingPages
import net.bible.sharedui.reading.session.BibleWindowSession
import net.bible.sharedui.reading.session.ReadingLinkHandler
import net.bible.sharedui.reading.session.UriConstants
import net.bible.sharedui.reading.session.ConfigCommand
import net.bible.sharedui.reading.session.ConfigInputs
import net.bible.sharedui.reading.session.DocumentLoader
import net.bible.sharedui.reading.session.DocumentLoaderPlatform
import net.bible.sharedui.reading.session.SessionEventRelay
import net.bible.sharedui.reading.session.SessionEventRelayPlatform
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewAssetLoader.PathHandler
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.serializer
import net.bible.android.activity.R
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.sharedcore.reading.ShareVersesInput
import net.bible.sharedui.reading.session.ReadingSheets
import net.bible.service.llm.PromptContext
import net.bible.android.control.download.DownloadControl
import net.bible.android.control.link.LinkControl
import net.bible.android.control.link.WindowMode
import net.bible.android.control.page.BibleDocument
import net.bible.android.control.page.KnowledgeGraphDocument
import net.bible.android.control.page.MemorizeDocument
import net.bible.android.control.page.CurrentPageManager
import net.bible.android.control.page.Document
import net.bible.android.control.page.DocumentCategory
import net.bible.android.control.page.OrdinalRange
import net.bible.android.control.page.OsisDocument
import net.bible.android.control.page.PageControl
import net.bible.android.control.page.PageTiltScrollControl
import net.bible.android.control.page.StudyPadDocument
import net.bible.android.control.page.window.Window
import net.bible.android.control.page.window.WindowView
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.search.SearchControl
import net.bible.android.database.IdType
import net.bible.android.database.json
import net.bible.android.view.activity.base.DocumentView
import net.bible.android.view.activity.base.SharedActivityState
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.android.view.Screen
import net.bible.android.view.ScreenLauncher
import net.bible.android.view.activity.page.screen.readingBackgroundArgb
import net.bible.android.view.activity.page.screen.PageTiltScroller
import net.bible.android.view.activity.page.screen.clipboardKey
import net.bible.android.view.util.UiUtils
import net.bible.service.sword.SwordContentFacade
import net.bible.service.common.CommonUtils
import net.bible.service.common.VideoLook
import net.bible.service.common.AndBibleAddons
import net.bible.service.common.AndBibleAddons.fontsByModule
import net.bible.service.common.CommonUtils.parseAndBibleReference
import net.bible.service.device.ScreenSettings
import net.bible.sharedcore.event.Subscriptions
import net.bible.sharedcore.nav.NavRoutes
import net.bible.sharedui.currentWorkspaceThemeSeedArgb
import net.bible.sharedui.theme.themeColorsJson
import net.bible.sharedcore.platform.resolveExactWorkspaceColor
import net.bible.sharedcore.platform.resolveUseSystemColors
import net.bible.sharedcore.settings.strongsGreekNumbering
import net.bible.sharedcore.settings.strongsLastTabKind
import net.bible.service.sword.SwordDocumentFacade
import net.bible.service.sword.epub.EpubBackend
import net.bible.service.sword.epub.isEpub
import net.bible.service.sword.index.isInProgress
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.Books
import okio.buffer
import org.crosswire.jsword.book.sword.SwordGenBook
import org.crosswire.jsword.index.search.SearchType
import org.crosswire.jsword.passage.Key
import org.crosswire.jsword.passage.NoSuchKeyException
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.jsword.versification.BookName
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.URLConnection
import java.util.*
import net.bible.sharedcore.bibleview.BibleViewJsChannel
import net.bible.sharedcore.bibleview.BibleViewEvents
import net.bible.sharedcore.bibleview.PagePoint
import net.bible.sharedcore.bibleview.JsCall
import net.bible.sharedcore.bibleview.JsHost
import org.koin.core.context.GlobalContext
import net.bible.service.db.blockingAtEdge

private val notFound = WebResourceResponse(null, null, null)

const val white = -1
const val black = -16777216

/**
 * Resolves the reader background colour for [window] — day/night, per-window/workspace/global
 * colour-scheme, and monochrome aware. Extracted from [BibleView.backgroundColor] (which now
 * delegates here) so [net.bible.android.view.activity.page.screen.ComposeReadingViewHost.paneBackgroundArgbFor]
 * can resolve the SAME colour for a [Window] that has no live [BibleView] yet — a brand-new window
 * created via [net.bible.android.control.page.window.WindowControl.restoreWindow] doesn't get one
 * until its pane's `AndroidView` factory runs, which happens strictly AFTER the pane `Box`'s
 * background modifier is evaluated (A/B batch 4a whole-batch review C1: `paneBackgroundArgbFor`
 * previously read `Window.bibleView?.backgroundColor`, which is exactly `null` in that window —
 * the one case F5 exists to paint).
 *
 * Only depends on [window] (never on `this@BibleView`), so it needs no [BibleView] instance at all.
 */
fun bibleViewBackgroundColorFor(window: Window): Int =
    readingBackgroundArgb(
        window.pageManager.actualTextDisplaySettings.colors,
        nightMode = ScreenSettings.nightMode,
        monochrome = CommonUtils.settings.monochromeMode,
    )

/** The WebView component that shows the bible and other documents */
@SuppressLint("ViewConstructor")
class BibleView(
                /**
                 * R6a: R4's narrow reading-host interface, not the Activity. The
                 * `MainBibleActivity`-only members this class used to reach through it are in
                 * [hostCallbacks]; everything else here is chrome the interface owns, a plain
                 * `Context` ([ReadingHostActivity.hostContext]) or `LifecycleOwner`.
                 */
                val host: ReadingHostActivity,
                /** See [BibleViewHostCallbacks]. Also read by this view's [BibleJavascriptInterface]. */
                val hostCallbacks: BibleViewHostCallbacks,
                initialWindowRef: WeakReference<Window>,
                internal val windowControl: WindowControl,
                private val pageControl: PageControl,
                private val pageTiltScrollControl: PageTiltScrollControl,
                internal val linkControl: LinkControl,
                internal val bookmarkControl: BookmarkControl,
                internal val downloadControl: DownloadControl,
                private val searchControl: SearchControl
) : WebView(host.hostContext.applicationContext), DocumentView, WindowView
{
    private lateinit var bibleJavascriptInterface: BibleJavascriptInterface
    private val swordContentFacade: SwordContentFacade by lazy { GlobalContext.get().get() }
    private val knowledgeGraph: KnowledgeGraph by lazy { GlobalContext.get().get() }

    private lateinit var pageTiltScroller: PageTiltScroller
    private var hideScrollBar: Boolean = false
    private var nativeScrollbarState: NativeScrollbarState? = null

    private class NativeScrollbarState(view: WebView) {
        val vertical = view.isVerticalScrollBarEnabled
        val horizontal = view.isHorizontalScrollBarEnabled
    }

    /** MONO hides native chrome on every API; retaining the original flags makes exit reversible. */
    private fun updateNativeScrollbars() {
        if (!CommonUtils.settings.pureMonochromeMode) {
            val saved = nativeScrollbarState ?: return
            isVerticalScrollBarEnabled = saved.vertical
            isHorizontalScrollBarEnabled = saved.horizontal
            nativeScrollbarState = null
            return
        }
        if (nativeScrollbarState == null) nativeScrollbarState = NativeScrollbarState(this)
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        // Leave drawables, fading and geometry untouched; autoscroll retains its own range policy.
    }

    private var wasAtRightEdge: Boolean = false
    private var wasAtLeftEdge: Boolean = false

    private var minChapter: Int
        get() = session.minChapter
        set(value) { session.minChapter = value }
    private var maxChapter: Int
        get() = session.maxChapter
        set(value) { session.maxChapter = value }

    private var gestureDetector: GestureDetectorCompat

    /** Used to prevent scroll off bottom using auto-scroll
     * see http://stackoverflow.com/questions/5069765/android-webview-how-to-autoscroll-a-page
     */
    //TODO get these once, they probably won't change
    private val maxVerticalScroll: Int
        get() = computeVerticalScrollRange() - computeVerticalScrollExtent()

    private val maxHorizontalScroll: Int
        get() = computeHorizontalScrollRange() - computeHorizontalScrollExtent()

    private val gestureListener  = BibleGestureListener(host, this,
        onNext = { hostCallbacks.onNext() }, onPrevious = { hostCallbacks.onPrevious() })

    private var toBeDestroyed = false

    private inner class WebViewJsHost : JsHost {
        override val isMainThread: Boolean get() = Looper.myLooper() == Looper.getMainLooper()
        override val isAttached: Boolean get() = isAttachedToWindow
        override val mainDispatcher: CoroutineDispatcher = Dispatchers.Main
        override fun post(block: () -> Unit) { this@BibleView.post { block() } }
        override fun evaluate(js: String, callback: ((String) -> Unit)?) {
            evaluateJavascript(js, callback?.let { cb -> ValueCallback<String> { cb(it) } })
        }
    }

    internal val jsChannel = BibleViewJsChannel(WebViewJsHost()) { Log.e(TAG, it) }

    /** Platform-independent session state; [window], [firstDocument] etc. below forward to it. */
    val session: BibleWindowSession = BibleWindowSession(
        window = initialWindowRef.get(),
        jsChannel = jsChannel,
        hostScope = { host.lifecycleScope },
        surface = BibleViewSurface(this),
        navigator = AndroidReadingNavigator(
            host = { hostCallbacks.hostActivity },
            downloadControl = { downloadControl },
            workspaceSettings = { windowControl.windowRepository.workspaceSettings },
        ),
        windowControlProvider = { windowControl },
        bookmarkControlProvider = { bookmarkControl },
        linkControlProvider = { linkControl },
        downloadControlProvider = { downloadControl },
        searchControlProvider = { searchControl },
        pageControlProvider = { pageControl },
    ).also {
        it.keyActions = object : ReadingKeyActions {
            override fun openDrawer() {
                if (!hostCallbacks.composeOpenDrawerIfHosted()) hostCallbacks.openDrawerAndFocusIt()
            }

            override fun openOverflowMenu() {
                hostCallbacks.composeReadingViewHost()?.openOverflowMenu()
            }

            override fun showWorkspaceSheetIfHosted(): Boolean {
                val readingHost = hostCallbacks.composeReadingViewHost() ?: return false
                readingHost.showWorkspaceSheet()
                return true
            }

            /** Ctrl+C: the shared copy path, so Android, iOS and desktop copy the same text. */
            override fun copySelection() = readingBridge.copyCurrentSelection()

            override fun searchIfHosted(): Boolean {
                val readingHost = hostCallbacks.composeReadingViewHost() ?: return false
                readingHost.openSearchFromShortcut()
                return true
            }

            override fun crashAllBibleViews() = hostCallbacks.crashAllBibleViews()
        }
        it.hostSheets = object : ReadingSheets {
            override fun showReadHistory(bookId: String, chapter: Int) {
                hostCallbacks.composeReadingViewHost()?.showReadHistorySheet(bookId, chapter)
            }

            override fun showCompare(range: VerseRange) {
                linkControl.openCompare(range)
            }

            override fun showShare(input: ShareVersesInput) {
                hostCallbacks.composeReadingViewHost()?.showShareSheet(input)
            }

            override fun showPromptSelector(selection: Selection, context: PromptContext, category: DocumentCategory?) {
                hostCallbacks.composeReadingViewHost()?.showPromptSelector(selection, context, category)
            }

            override fun showRegenerate(pageId: IdType, windowId: IdType) {
                hostCallbacks.showRegenerate(pageId, this@BibleView)
            }

            override fun showHelp(title: String?, html: String) {
                hostCallbacks.composeReadingViewHost()?.showHelp(title, html)
            }

            override fun showDeleteDocumentPageConfirm(onConfirm: () -> Unit) {
                hostCallbacks.composeReadingViewHost()?.showDeleteDocumentPageConfirm(onConfirm)
            }
        }
        it.verseChooser = { hostCallbacks.composeReadingViewHost()?.openVerseChooserSheetForResult()?.await() }
    }

    private val loaderPlatform = object : DocumentLoaderPlatform {
        override val lastUpdated: Long get() = this@BibleView.lastUpdated
        override val topOffset: Float get() = this@BibleView.topOffset
        override val bottomOffset: Float get() = this@BibleView.bottomOffset
        override val hasActiveIndicator: Boolean get() = this@BibleView.hasActiveIndicator
        override fun configInputs(favouriteLabelIds: List<IdType>) = this@BibleView.configInputs(favouriteLabelIds)
        override fun isCurrentView() = window.bibleView === this@BibleView
        override fun enableZoomForMap(isMap: Boolean) = this@BibleView.enableZoomForMap(isMap)
    }

    /** Document loading, chapter paging and `set_config` (common code); the bridge reaches it via `session.paging`. */
    val documentLoader = DocumentLoader(session, loaderPlatform).also { session.paging = it }

    /** The platform-independent JS bridge; [BibleJavascriptInterface] delegates the moved families to it. */
    val readingBridge = ReadingBridge(session, viewIsCurrent = { window.bibleView === this })
    private val linkHandler = ReadingLinkHandler(session) { book, backend, keyStr, idStr ->
        openEpubLink(book, backend, keyStr, idStr)
    }

    internal val windowRef: WeakReference<Window> get() = WeakReference(session.windowOrNull)

    var window: Window
        get() = session.window
        set(value) { session.window = value }

    init {
        //if ((0 != BibleApplication.application.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) || CommonUtils.isBeta) {
            setWebContentsDebuggingEnabled(true)
        //}
        gestureDetector = GestureDetectorCompat(context, gestureListener)
        setOnTouchListener { v, event ->
            if (gestureDetector.onTouchEvent(event)) {
                // A handled swipe still has to end the touch in the page: without ACTION_UP the
                // page never gets pointerup/touchend, and a drag there (the memorize Order tiles)
                // never finishes and keeps cancelling every later touchmove (#3736).
                event.actionMasked != MotionEvent.ACTION_UP
            } else v.performClick()
        }
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        // osTicket 3496: out of touch mode (hardware keyboard, mouse, Waydroid) Android hands focus
        // to the first focusable view whenever the focused one lets go (the search field's release,
        // the search toolbar closing). With the default `true`, a WebView gaining focus that way makes
        // Chromium focus the page's first focusable node and scroll it into view, so a StudyPad in
        // another window jumped to its top. The page keeps its own scroll position; focus must not move it.
        settings.setNeedInitialFocus(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            defaultFocusHighlightEnabled = false
        }
        setOnLongClickListener(BibleViewLongClickListener())
        updateNativeScrollbars()
    }

    private var step2 = false

    private fun onActionMenuItemClicked(mode: ActionMode, item: MenuItem): Boolean {
        return when(item.itemId) {
            R.id.add_bookmark -> {
                findViewTreeLifecycleOwner()
                val cat = currentSelection?.book?.bookCategory
                if(cat != null && cat != BookCategory.BIBLE) {
                    makeBookmark()
                    mode.finish()
                } else {
                    step2 = true
                    mode.menu.clear()
                    mode.invalidate()
                    reshowFloatingToolbar(mode)
                }
                return false
            }
            R.id.add_bookmark_selection -> {
                makeBookmark()
                mode.finish()
                return true
            }
            R.id.add_bookmark_whole_verse -> {
                makeBookmark(wholeVerse = true)
                mode.finish()
                return true
            }
            R.id.add_paragraph_break -> {
                addParagraphBreakBookmark()
                mode.finish()
                return true
            }
            R.id.compare -> {
                compareSelection()
                mode.finish()
                return true
            }
            R.id.memorize -> {
                memorizeSelection()
                mode.finish()
                return true
            }
            R.id.share_verses -> {
                val sel = currentSelection ?: return true
                hostCallbacks.composeReadingViewHost()?.showShareSheet(swordContentFacade.buildShareVersesInput(sel))
                return true
            }
            R.id.open_ref -> {
                val ref = currentSelectionRef
                if(ref != null) { linkControl.showLink(null,  ref) }
                return true
            }
            R.id.copy -> {
                surface.copyText(application.getString(R.string.add_bookmark3), currentSelectionText ?: "")
                return true
            }
            R.id.web_search -> {
                if (currentSelectionText != null) { surface.openWebSearch(currentSelectionText!!) }
                return true
            }
            R.id.lookup_dictionary -> {
                val text = currentSelectionText
                if (text != null) {
                    linkControl.lookupInDictionaries(text)
                }
                return true
            }
            R.id.llm_action -> {
                val sel = currentSelection
                // The menu can outlive the page it was built on.
                if (sel != null && !isKnowledgeGraph) {
                    hostCallbacks.showLlmPromptSelector(sel, PromptContext.VERSE_SELECTION)
                }
                mode.finish()
                return true
            }
            R.id.search -> {
                val text = currentSelectionText
                val sel = currentSelection
                val selText = sel?.text?:text?:return true
                val currentBible = currentPageManager.currentBible.currentDocument ?: return true
                // Section-less decorated query for highlighting result previews (mirrors Search.kt).
                val searchText = searchControl.decorateSearchString(
                    selText,
                    SearchType.PHRASE,
                    SearchControl.SearchBibleSection.ALL,
                    "",
                    expandStrongs = false, // shown in the search field
                )

                // F6 Task 8b entry point 7: retarget into the reading view's search when a Compose
                // host is mounted. `searchText` is ALREADY decorated (PHRASE + no section term) —
                // `preDecorated = true` tells the host to re-decorate with identity decorators
                // instead of the live settings-sheet word-mode/section, reproducing this exact
                // string rather than decorating it twice (see
                // `ComposeReadingViewHost.openSearch`'s kdoc). Classic behaviour unchanged otherwise.
                if (hostCallbacks.composeSearchIfHosted(searchText, /* preDecorated = */ true)) {
                    return true
                }

                val route = NavRoutes.readingSearch(net.bible.sharedcore.search.ReadingSearchRequest(
                    query = searchText, documentId = currentBible.initials, preDecorated = true,
                ))
                host.hostContext.startActivity(NavHostComposeActivity.intentFor(host.hostContext, route))

                return true
            }
            else -> false
        }
    }

    /**
     * Makes a floating selection toolbar show the menu that [ActionMode.invalidate] just rebuilt.
     *
     * The two-step bookmark swap changes the menu while the selection (the toolbar's content rect) stays put. AOSP
     * re-reads the menu on every invalidate, but some vendor toolbars (Xiaomi, Android 15: osTicket 3193, #3759)
     * re-lay out their rows only when the content rect moves or the toolbar is shown again, so they kept the stale
     * "Bookmark" row whose tap did nothing; the notification shade fixed it by taking window focus (hide + show).
     * A minimal [ActionMode.hide] does that same hide and re-show; [ActionMode.invalidateContentRect] is the documented
     * re-layout trigger and is requested too, for toolbars that re-lay out on it without a re-show.
     */
    private fun reshowFloatingToolbar(mode: ActionMode) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && mode.type == ActionMode.TYPE_FLOATING) {
            mode.invalidateContentRect()
            mode.hide(1)
        }
    }

    fun makeBookmark(selection: Selection? = currentSelection, wholeVerse: Boolean = false, openNotes: Boolean = false) =
        readingBridge.bookmarkCreation.makeBookmark(selection, wholeVerse, openNotes)

    fun createWholePageBookmark(bookInitials: String, bookKey: String) =
        readingBridge.bookmarkCreation.createWholePageBookmark(bookInitials, bookKey)

    fun addParagraphBreakBookmark(selection: Selection? = currentSelection) =
        readingBridge.bookmarkCreation.addParagraphBreakBookmark(selection)

    internal fun compareSelection(selection: Selection? = currentSelection) {
        Log.i(TAG, "compareSelection")
        readingBridge.compareSelection(selection)
    }

    internal fun memorizeSelection(selection: Selection? = currentSelection) {
        Log.i(TAG, "memorizeSelection")
        readingBridge.memorizeSelection(selection)
    }

    val scope get() = host.lifecycleScope

    /** Platform seams (see [AndroidReadingNavigator], [BibleViewSurface]). */
    val navigator get() = session.navigator as AndroidReadingNavigator
    val surface get() = session.surface as BibleViewSurface

    var menuPrepared = false
    var currentSelection: Selection? = null
    var currentSelectionRef: Key? = null
    var currentSelectionText: String? = null

    @RequiresApi(Build.VERSION_CODES.M)
    private fun createProcessTextIntent(text: String) = Intent()
        .setAction(Intent.ACTION_PROCESS_TEXT)
        .setType("text/plain")
        .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        .putExtra(Intent.EXTRA_PROCESS_TEXT, text)

    @RequiresApi(Build.VERSION_CODES.M)
    private fun getSupportedActivities(text: String): List<ResolveInfo> {
        val packageManager: PackageManager = context.packageManager
        // No filter: AndBible stopped registering itself as a PROCESS_TEXT handler when the
        // SearchResults <activity-alias> was removed (837515385690, 2025-08-21), so there is no
        // longer an own entry to strip out of this list. See spec §9.2 / Appendix F.2.
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentActivities(createProcessTextIntent(text), PackageManager.ResolveInfoFlags.of(0))
        } else {
            packageManager.queryIntentActivities(createProcessTextIntent(text), 0)
        }
    }

    private fun getLabel(resolveInfo: ResolveInfo): CharSequence {
        return resolveInfo.loadLabel(context.packageManager)
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun createProcessTextIntentForResolveInfo(info: ResolveInfo, text: String) =
        createProcessTextIntent(text)
            .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
            .setClassName(info.activityInfo.packageName, info.activityInfo.name)

    private fun selectionMenuId(item: SelectionMenuItem): Int = when (item) {
        SelectionMenuItem.AddBookmark -> R.id.add_bookmark
        SelectionMenuItem.AddBookmarkSelection -> R.id.add_bookmark_selection
        SelectionMenuItem.AddBookmarkWholeVerse -> R.id.add_bookmark_whole_verse
        SelectionMenuItem.AddParagraphBreak -> R.id.add_paragraph_break
        SelectionMenuItem.Compare -> R.id.compare
        SelectionMenuItem.Memorize -> R.id.memorize
        SelectionMenuItem.ShareVerses -> R.id.share_verses
        SelectionMenuItem.OpenRef -> R.id.open_ref
        SelectionMenuItem.Search -> R.id.search
        SelectionMenuItem.WebSearch -> R.id.web_search
        SelectionMenuItem.LookupDictionary -> R.id.lookup_dictionary
        SelectionMenuItem.Copy -> R.id.copy
        SelectionMenuItem.LlmAction -> R.id.llm_action
    }

    /** Shows exactly the [items] among the inflated selection menu's rows and hides the rest. */
    private fun applySelectionMenuItems(menu: Menu, items: List<SelectionMenuItem>) {
        val visibleIds = items.map(::selectionMenuId).toSet()
        for (item in SelectionMenuItem.entries) {
            val id = selectionMenuId(item)
            val menuItem = menu.findItem(id) ?: continue
            menuItem.isVisible = id in visibleIds
            // For some reason, these do not seem to be correct from XML, even though specified there
            if (id in visibleIds) menuItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        }
    }

    private fun onPrepareActionMenu(mode: ActionMode, menu: Menu): Boolean {
        Log.i(TAG, "onPrepareActionMode $menuPrepared ${currentSelection?.verseRange}")

        if(menuPrepared) {
            mode.menu.clear()
            mode.menuInflater.inflate(R.menu.bibleview_selection, menu)

            val ref = currentSelectionRef
            val text = currentSelectionText
            // The common policy decides which rows show (same decisions the code here used to make inline).
            val items = selectionMenuItems(
                SelectionMenuInput(
                    isBible = isBible,
                    twoStepDisabled = CommonUtils.settings.getBoolean("disable_two_step_bookmarking", false),
                    hasVerseSelection = currentSelection != null,
                    selectionText = text,
                    resolvedRef = ref != null,
                    paragraphBreakEnabled = CommonUtils.settings.addParagraphBreakEnabled,
                    hasLookupDictionaries = text != null && SwordDocumentFacade.wordLookupDictionaries(CommonUtils.settings).isNotEmpty(),
                    llmConfigured = text != null && CommonUtils.settings.llmConfigured,
                    isKnowledgeGraph = isKnowledgeGraph,
                ),
                step2 = false,
            )
            applySelectionMenuItems(menu, items)

            if(ref != null) {
                val item = menu.findItem(R.id.open_ref)
                synchronized(BookName::class.java) {
                    val wasFullBookName = BookName.isFullBookName()
                    BookName.setFullBookName(false)
                    try {
                        item.title = context.getString(R.string.go_to_ref, ref.getName())
                    } finally {
                        BookName.setFullBookName(wasFullBookName)
                    }
                }
            }
            if(ref == null && text != null) {
                val item = menu.findItem(R.id.search)
                item.title = if(text.length < 16) context.getString(R.string.search_what, text) else context.getString(R.string.search)
            }
            // The JavaScript bridge can clear the selection while this menu is being prepared.
            // Use the same text snapshot for the query and every handler's intent.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && text != null) {
                var menuItemOrder = 100
                for (resolveInfo in getSupportedActivities(text)) {
                    menu.add(Menu.NONE, Menu.NONE,
                        menuItemOrder++,
                        getLabel(resolveInfo))
                        .setIntent(createProcessTextIntentForResolveInfo(resolveInfo, text))
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                }
            }

            menuPrepared = false
            return true
        }
        else {
            if(step2) {
                mode.menu.clear()
                mode.menuInflater.inflate(R.menu.bibleview_selection2, menu)
                applySelectionMenuItems(menu, selectionMenuItems(SelectionMenuInput(
                    isBible = true, twoStepDisabled = false, hasVerseSelection = true, selectionText = currentSelectionText,
                    resolvedRef = false, paragraphBreakEnabled = false, hasLookupDictionaries = false, llmConfigured = false,
                    isKnowledgeGraph = false,
                ), step2 = true))
                step2 = false
                return true
            }
            if (editingTextInJs) {
                return true
            } else {
                menu.clear()
                scope.launch {
                    if (setCurrentSelection())
                        menuPrepared = true

                    withContext(Dispatchers.Main) {
                        mode.invalidate()
                    }
                }
                return false
            }
        }
    }

    /** @return true if bibleView.querySelection() result was not null */
    private suspend fun setCurrentSelection(): Boolean = withContext(Dispatchers.Main) {
        val result = evaluateJavascriptAsync("bibleView.querySelection()")
        if (result != "null") {
            val sel = try {
                json.decodeFromString(serializer<Selection?>(), result)
            } catch (e: SerializationException) {
                null
            }
            val selText = try { json.decodeFromString(serializer(), result) } catch (e: SerializationException) { result }
            currentSelection = sel
            currentSelectionText = sel?.text ?: selText
            currentSelectionRef = linkControl.resolveRef(currentSelectionText?: "")
            return@withContext true
        }

        return@withContext false
    }

    var editingTextInJs: Boolean
        get() = session.editingTextInJs
        set(value) { session.editingTextInJs = value }

    var lastPressInModal: Boolean
        get() = session.lastPressInModal
        set(value) { session.lastPressInModal = value }

    fun stopSelection(removeRanges: Boolean = false) {
        currentSelection = null
        currentSelectionText = null
        currentSelectionRef = null
        menuPrepared = false
        if(removeRanges) emit(BibleViewEvents.removeRanges())
    }

    /**
     * Chromium WebView's selection menu uses its own resource id for Select all
     * (`select_action_menu_select_all` in the WebView package), not [android.R.id.selectAll],
     * so the item is matched by resource entry name as well.
     */
    private fun isSelectAllItem(item: MenuItem): Boolean =
        item.itemId == android.R.id.selectAll ||
            runCatching { resources.getResourceEntryName(item.itemId) }.getOrNull() == "select_action_menu_select_all"

    @RequiresApi(Build.VERSION_CODES.M)
    private inner class ActionModeCallback2(val callback: ActionMode.Callback): ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            emit(BibleViewEvents.setActionMode(true))
            val wasUpdated2 = callback.onCreateActionMode(mode, menu)
            val wasUpdated1 = false
            return wasUpdated1 || wasUpdated2
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            val wasUpdated2 = callback.onPrepareActionMode(mode, menu)
            val wasUpdated1 = onPrepareActionMenu(mode, menu)
            return wasUpdated1 || wasUpdated2
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            if(editingTextInJs) {
                val rv = callback.onActionItemClicked(mode, item)
                // Select all expands the selection; finishing the mode would clear it again.
                if (!isSelectAllItem(item)) mode.finish()
                return rv
            }
            val handled = onActionMenuItemClicked(mode, item)
            if(handled) stopSelection(true)
            return handled
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            emit(BibleViewEvents.setActionMode(false))
            return callback.onDestroyActionMode(mode)
        }

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
            if(callback is ActionMode.Callback2) {
                callback.onGetContentRect(mode, view, outRect)
            } else {
                super.onGetContentRect(mode, view, outRect)
            }
        }
    }

    override fun startActionMode(callback: ActionMode.Callback, type: Int): ActionMode {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            super.startActionMode(ActionModeCallback2(callback), type)
        } else {
            super.startActionMode(ActionModeCallback(callback), type)
        }
    }

    override fun startActionMode(callback: ActionMode.Callback): ActionMode {
        return super.startActionMode(ActionModeCallback(callback))
    }

    // This can be removed after Lollipop support is dropped.
    private inner class ActionModeCallback(val callback: ActionMode.Callback): ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            emit(BibleViewEvents.setActionMode(true))
            callback.onCreateActionMode(mode, menu)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            val wasUpdated1 = callback.onPrepareActionMode(mode, menu)
            val wasUpdated2 = onPrepareActionMenu(mode, menu)
            return wasUpdated1 || wasUpdated2
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            return onActionMenuItemClicked(mode, item) || callback.onActionItemClicked(mode, item)
        }

        override fun onDestroyActionMode(mode: ActionMode?) {
            emit(BibleViewEvents.setActionMode(false))
            return callback.onDestroyActionMode(mode)
        }
    }

    /** The `androidBridge` object the page posts to; exposed so tests drive the production entry (#3975). */
    @VisibleForTesting
    var androidBridgeEndpoint: AndroidBridgeEndpoint? = null
        private set

    fun setBibleJavascriptInterface(bibleJavascriptInterface: BibleJavascriptInterface) {
        this.bibleJavascriptInterface = bibleJavascriptInterface
        val dispatcher = net.bible.sharedcore.bibleview.BridgeDispatcher(
            bridge = bibleJavascriptInterface,
            respondNull = { callId -> emit(BibleViewEvents.response(callId, null)) },
            log = { Log.e(TAG, it) },
            // Guarded calls of a replaced page are dropped (#3975); the interface delegates the gate to ReadingBridge.
            gate = bibleJavascriptInterface,
        )
        val endpoint = AndroidBridgeEndpoint(dispatcher, bibleJavascriptInterface::getActiveLanguages)
        androidBridgeEndpoint = endpoint
        addJavascriptInterface(endpoint, "androidBridge")
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun initialise() {
        Log.i(TAG, "initialise")
        webViewClient = BibleViewClient()
        addJavascriptInterface(ReadingEscapeEndpoint({ hostCallbacks.hostActivity as? EscapeBackHost }), "androidEscape")

        webChromeClient = object : WebChromeClient() {
            override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
                Log.i(TAG, message)
                result.confirm()
                return true
            }
            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                // If errorBox is enabled, console logging is handled in js interface so we don't want anything
                // from here anymore.
                if (!showErrorBox) {
                    Log.i(TAG, "bibleview-js: ${consoleMessage.messageLevel()} ${consoleMessage.message()}")
                }
                return true
            }
        }

        settings.javaScriptEnabled = true

        pageTiltScroller = PageTiltScroller(this, pageTiltScrollControl)
        pageTiltScroller.enableTiltScroll(true)

        // if this webview becomes (in)active then must start/stop auto-scroll
        listenEvents = true

        val locale = Locale.getDefault()
        val isRtl = TextUtils.getLayoutDirectionFromLocale(locale) == LayoutDirection.RTL
        val lang = locale.toLanguageTag()

        val fontModuleNames = AndBibleAddons.fontModuleNames.joinToString(",")
        val featureModuleNames = AndBibleAddons.featureModuleNames.joinToString(",")
        val styleModuleNames = AndBibleAddons.styleModuleNames.joinToString(",")
        // Workaround for #1756
        if (setOf(Build.VERSION_CODES.O, Build.VERSION_CODES.O_MR1).contains(Build.VERSION.SDK_INT)) {
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        }
        loadUrl("https://appassets.androidplatform.net/assets/bibleview-js/index.html" +
            "?lang=$lang&fontModuleNames=$fontModuleNames&styleModuleNames=$styleModuleNames&featureModuleNames=$featureModuleNames&rtl=$isRtl&night=$nightMode")
    }


    override fun destroy() {
        toBeDestroyed = true
        releaseHost()
        removeJavascriptInterface("androidBridge")
        removeJavascriptInterface("androidEscape")
    }

    private val subscriptions = Subscriptions()

    /** The platform side of [SessionEventRelay]'s window-change handling. */
    private val relayPlatform = object : SessionEventRelayPlatform {
        override fun onActiveWindowChanged(isThisWindowActive: Boolean) {
            if (isThisWindowActive) {
                bibleJavascriptInterface.notificationsEnabled = true
                resumeTiltScroll()
            } else {
                bibleJavascriptInterface.notificationsEnabled = false
                pauseTiltScroll()
            }
        }
        override fun updateOffsets(immediate: Boolean) = this@BibleView.updateOffsets(immediate)
        override fun markWindowsCheckNeeded() { checkWindows = true }
        override fun updateConfig() = this@BibleView.updateConfig()
    }

    private val eventRelay = SessionEventRelay(session, documentLoader, relayPlatform)

    override var listenEvents: Boolean = false
        set(value) {
            if(value == field) return
            if(value) {
                subscriptions.add(AndBibleAddons.reloaded.subscribe {
                    emit(BibleViewEvents.reloadAddons(AndBibleAddons.fontModuleNames, AndBibleAddons.featureModuleNames, AndBibleAddons.styleModuleNames))
                })
                // Workspace-settings edits (WorkspaceChange.SettingsEdited) reach updateConfig through the shared eventRelay (#4285).
                // updateConfig carries llmConfigured: follow the value itself (aiSettings.configChanged fires before it is refreshed).
                subscriptions.add(CommonUtils.llmConfiguredChanges.subscribe { updateConfig() })
                // `WebViewsBuiltEvent` / `AfterRemoveWebViewEvent` handlers used to sit here
                // and finish a deferred teardown. Both events were posted only by the classic
                // split reading area, so they became unpostable when it went; the live teardown
                // route is `BibleViewFactory.clear()`, which calls `doDestroy()` directly and
                // is not event-driven. Removed in Batch Z-late's epilogue (spec 10.3).
                subscriptions.add(hostCallbacks.insetsChanges().subscribe { updateOffsets(it.immediate) })
                subscriptions.add(SharedActivityState.instance.fullScreenChanged.subscribe { updateOffsets() })
                eventRelay.start()
            } else {
                subscriptions.cancelAll()
                eventRelay.stop()
            }
            field = value
        }

    /**
     * Parks this view on a workspace switch (`BibleViewFactory.retireForReuse`, #3950): it stops following events
     * and leaves its window, but the page and its content stay alive (and on screen) for the next window.
     */
    fun retire() {
        listenEvents = false
        // The parked page still calls the bridge; with no admitted document none of its guarded calls (scroll reports,
        // paging, links, ...) reaches the outgoing window, which a later write would sync into the new workspace (#3975).
        documentLoader.forgetDocument()
        val win = windowRef.get()
        if (win != null && win.bibleView === this) win.bibleView = null
    }

    /**
     * Takes this parked view over for [window] (#3950). The old page stays on screen until [window]'s document
     * replaces it, which the switch's reload delivers; nothing of the old window may leak into that load.
     */
    fun adoptWindow(window: Window) {
        Log.i(TAG, "adopting window ${window.displayId}")
        this.window = window
        lastUpdated = 0L
        // A modal of the old window's page must not survive into the new window.
        emit(BibleViewEvents.closeModals())
        modalOpen = false
        editingTextInJs = false
        lastPressInModal = false
        documentLoader.forgetDocument()
        listenEvents = true
        updateBackgroundColor()
        updateActive()
    }

    /** Set while the page saves its open editors after [leave]; ends the wait. */
    private var onLeft: (() -> Unit)? = null
    private var leaving = false

    /** Whether the page has started and can be asked to save; see [leave]. */
    val isPageReady: Boolean get() = !session.jsChannel.loading

    /**
     * Takes this view off the screen for good and asks its page to save the note editors open in it (#4423); [onSaved]
     * runs when it has, or when its renderer is gone. The owner then calls [doDestroy], also when the page never
     * answers. Only the page's data writes have an effect meanwhile: the session is disposed.
     */
    fun leave(onSaved: () -> Unit) {
        (parent as? ViewGroup)?.removeView(this)
        releaseHost()
        listenEvents = false
        session.dispose()
        leaving = true
        onLeft = onSaved
        // The page's bridge calls are synchronous, so its saves have reached native before the answer.
        evaluateJavascript(LeavingPages.SAVE_JS) { left() }
    }

    private fun left() = onLeft.also { onLeft = null }?.invoke()

    private var hostReleased = false

    private fun releaseHost() {
        if (hostReleased) return
        hostReleased = true
        gestureListener.destroy()
        pageTiltScroller.destroy()
    }

    fun doDestroy() {
        // Android requires a WebView to leave the hierarchy before native destruction. Activity
        // teardown can run while its Compose AndroidView holder still owns this view.
        (parent as? ViewGroup)?.removeView(this)
        if(!toBeDestroyed) {
            destroy()
        }
        listenEvents = false
        Log.i(TAG, "Destroying Bibleview")
        session.dispose()
        super.destroy()
        val win = windowRef.get()
        if(win != null && win.bibleView === this) {
            win.bibleView = null
        }
        onDestroy?.invoke()
    }

    class ModuleAssetHandler: PathHandler {
        override fun handle(path: String): WebResourceResponse {
            val parts = path.split("/", limit = 2);
            if(parts.size != 2) return notFound
            val (bookName, resourcePath) = parts
            val location = File(Books.installed().getBook(bookName)!!.bookMetaData.location)
            val f = File(location, resourcePath)
            return if(f.isFile && f.exists()) {
                WebResourceResponse(URLConnection.guessContentTypeFromName(resourcePath), null, f.inputStream())
            } else notFound
        }
    }

    inner class EpubResourcesAssetHandler: PathHandler {
        override fun handle(path: String): WebResourceResponse {
            val book = (firstDocument as? OsisDocument)?.book ?: return notFound
            val stream = ((book as? SwordGenBook)?.backend as? EpubBackend)?.openResource(path)?.buffer()?.inputStream() ?: return notFound
            return WebResourceResponse(URLConnection.guessContentTypeFromName(path), null, stream)
        }
    }

    class ModuleStylesAssetHandler: PathHandler {
        private val epubRe = Regex("""^epub/([^/]+)/([^/]+)/style.css$""")
        private val epubRelatedResourcesRe = Regex("""^epub/([^/]+)/(.*)$""")
        private val colorRe = Regex("""\b(background-color|background|background-image|color):[^;]+;""")
        private val bodyRe = Regex("""\bbody\s*\{[^}]*\}""")
        private val lineHeightRe = Regex("""\bline-height:[^;]*;""")
        override fun handle(path: String): WebResourceResponse {
            val epubMatch = epubRe.matchEntire(path)
            if(epubMatch != null) {
                val bookInitials = epubMatch.groupValues[1]
                val keyStr = epubMatch.groupValues[2]
                val book = Books.installed().getBook(bookInitials)?: return notFound
                if (!book.isEpub) return notFound
                val key = try { book.getKey(keyStr) } catch (e: NoSuchKeyException) {return notFound}

                val backend = (book as? SwordGenBook)?.backend as? EpubBackend ?: return notFound
                val content = try {
                    blockingAtEdge { backend.styleSheetContent(key) } // L1-edge: WebView shouldInterceptRequest
                } catch (_: IllegalStateException) {
                    return notFound // A request for a retired page must not read replacement assets.
                }.replace(colorRe, "")
                    .replace(bodyRe, "")
                    .replace(lineHeightRe, "")

                return WebResourceResponse(URLConnection.guessContentTypeFromName(path), null, content.byteInputStream())
            }
            val resourceMatch = epubRelatedResourcesRe.matchEntire(path)
            if(resourceMatch != null) {
                val bookInitials = resourceMatch.groupValues[1]
                val relativePath = resourceMatch.groupValues[2]
                val book = Books.installed().getBook(bookInitials)?: return notFound
                if (!book.isEpub) return notFound
                val stream = ((book as? SwordGenBook)?.backend as? EpubBackend)?.openResource(relativePath)?.buffer()?.inputStream() ?: return notFound
                return WebResourceResponse(URLConnection.guessContentTypeFromName(relativePath), null, stream)
            }
            val parts = path.split("/", limit = 2);
            if(parts.size != 2) return notFound
            val (bookName, resourcePath) = parts
            val book = Books.installed().getBook(bookName) ?: return notFound

            val styleFile = book.bookMetaData.getProperty("AndBibleCSS") ?: return notFound

            val location = File(book.bookMetaData.location)
            var f = File(location, styleFile)
            if(resourcePath != "style.css") {
                f = File(f.parent, resourcePath)
            }

            return if (f.isFile && f.exists()) {
                WebResourceResponse(URLConnection.guessContentTypeFromName(resourcePath), null, f.inputStream())
            } else notFound
        }
    }

    class FontsAssetHandler: PathHandler {
        override fun handle(path: String): WebResourceResponse {
            val parts = path.split("/", limit = 2);
            if(parts.size != 2) return notFound
            val (moduleName, resourcePath) = parts
            val book = Books.installed().getBook(moduleName) ?: return notFound
            if(resourcePath == "fonts.css") {
                val fontCss = StringBuilder()
                val fonts = fontsByModule[book.initials] ?: return notFound
                for(font in fonts) {
                    fontCss.append("""@font-face {
                        |font-family: '${font.name}';
                        |src: url('${font.path}') format('truetype');
                        |}
                        |""".trimMargin())
                }
                return WebResourceResponse("text/css", null, fontCss.toString().byteInputStream())
            }
            else {
                val location = File(book.bookMetaData.location)
                val f = File(location, resourcePath)
                return if (f.isFile && f.exists()) {
                    WebResourceResponse(URLConnection.guessContentTypeFromName(resourcePath), null, f.inputStream())
                } else notFound
            }
        }
    }

    class BackgroundImageAssetHandler: PathHandler {
        override fun handle(path: String): WebResourceResponse {
            val moduleName = path.trim('/')
            val provided = AndBibleAddons.providedBackgroundImages[moduleName] ?: return notFound
            val f = provided.file
            return if (f.isFile && f.exists()) {
                WebResourceResponse(URLConnection.guessContentTypeFromName(f.name), null, f.inputStream())
            } else notFound
        }
    }

    class FeatureAssetHandler: PathHandler {
        override fun handle(path: String): WebResourceResponse {
            val parts = path.split("/", limit = 2);
            if(parts.size != 2) return notFound;
            val (moduleName, resourcePath) = parts
            val book = Books.installed().getBook(moduleName) ?: return notFound
            val location = File(book.bookMetaData.location)
            val f = File(location, resourcePath)
            if (!f.isFile) return notFound
            // Read once, verify those bytes, serve those bytes: the file may change after verification.
            val content = try { f.readBytes() } catch (_: IOException) { return notFound }
            return if (CommonUtils.verifyFeatureBytes(content, File(f.path + ".sign"))) {
                WebResourceResponse(URLConnection.guessContentTypeFromName(resourcePath), null, content.inputStream())
            } else notFound
        }
    }
    inner class MyAssetsPathHandler: PathHandler {
        override fun handle(path: String): WebResourceResponse {
            return try {
                val inputStream = context.resources.assets.open(path)
                val mimeType = when(File(path).extension) {
                    "js" -> "application/javascript"
                    "html" -> "text/html"
                    "css" -> "text/css"
                    "svg" -> "image/svg+xml"
                    else -> "text/plain"
                }
                WebResourceResponse(mimeType, null, inputStream)
            } catch (e: IOException) {
                Log.e(TAG, "Error opening asset path: $path", e)
                notFound
            }
        }
    }
    class NotFoundHandler: PathHandler {
        override fun handle(path: String): WebResourceResponse = notFound
    }

    val assetLoader = WebViewAssetLoader.Builder()
        .addPathHandler("/assets/", MyAssetsPathHandler())
        .addPathHandler("/module/", ModuleAssetHandler())
        .addPathHandler("/fonts/", FontsAssetHandler())
        .addPathHandler("/background/", BackgroundImageAssetHandler())
        .addPathHandler("/features/", FeatureAssetHandler())
        .addPathHandler("/module-style/", ModuleStylesAssetHandler())
        .addPathHandler("/epub/", EpubResourcesAssetHandler())
        .addPathHandler("/", NotFoundHandler())
        .build()


    internal fun openEpubLink(book: SwordGenBook, backend: EpubBackend, keyStr: String, idStr: String) =
        readingBridge.openEpubLink(book, backend, keyStr, idStr)

    /**
     * Opens [uri] through [linkHandler]. Always true: the WebView must never navigate to one of the text's
     * own schemes (a navigation to `osis://` or `journal://` can blank the reading pane), so a link the
     * handler cannot use (unknown scheme, missing parameters) is swallowed, as the old `else -> true` did.
     */
    fun openLink(uri: Uri): Boolean {
        linkHandler.handle(uri.toString())
        return true
    }

    private inner class BibleViewClient: WebViewClient() {
        override fun onLoadResource(view: WebView, url: String) {
            Log.i(TAG, "onLoadResource:$url")
            super.onLoadResource(view, url)
        }

        override fun shouldOverrideUrlLoading(view: WebView?, url: String): Boolean {
            return if(openLink(Uri.parse(url))) {
                true
            } else {
                super.shouldOverrideUrlLoading(view, url)
            }
        }
        override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
            return if(openLink(req.url)) {
                true
            } else {
                super.shouldOverrideUrlLoading(view, req)
            }
        }


        override fun onReceivedError(view: WebView, errorCode: Int, description: String, failingUrl: String) {
            super.onReceivedError(view, errorCode, description, failingUrl)
            Log.e(TAG, description)
        }

        /**
         * A plain Esc the page did not use is answered by the page's own report (`androidEscape`, #4203). The default
         * would hand it to the platform, whose key-character-map fallback on Android 15 and older is a full BACK
         * (history walk, exit warning, exit); the docs promise Esc never does that.
         */
        override fun onUnhandledKeyEvent(view: WebView, event: KeyEvent) {
            if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && event.hasNoModifiers()) return
            super.onUnhandledKeyEvent(view, event)
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            assetLoader.shouldInterceptRequest(request.url)

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            Log.i(TAG, "onRenderProcessGone")
            if (leaving) { // nothing to recover
                left()
                return true
            }
            // removeView can synchronously move input focus to a surviving pane.
            rendererRecoveryFocus.rendererGone(window.id)
            // A dead renderer's WebView cannot be reused. Dispose it (also evicting the factory
            // cache) before Compose remounts its AndroidViews; a rebuild alone would reuse it.
            (view.parent as? ViewGroup)?.removeView(view)
            doDestroy()
            hostCallbacks.composeReadingViewHost()?.rebuild()
            // loadText waits for the replacement view if recomposition has not mounted it yet.
            window.loadText()
            return true
        }
    }

    private var contextMenuInfo: BibleViewContextMenuInfo? = null
    override fun getContextMenuInfo(): ContextMenuInfo? {
        return contextMenuInfo
    }

    private inner class BibleViewLongClickListener() : OnLongClickListener {
        override fun onLongClick(v: View): Boolean {
            Log.i(TAG, "onLongClickListener")
            val result = hitTestResult
            return if (result.type == HitTestResult.SRC_ANCHOR_TYPE) {
                contextMenuInfo = LinkLongPressContextMenuInfo(result.extra!!)
                v.showContextMenu()
            } else {
                contextMenuInfo = null
                false
            }
        }
    }

    internal interface BibleViewContextMenuInfo: ContextMenuInfo {
        fun onContextItemSelected(item: MenuItem): Boolean
        fun onCreateContextMenu(menu: ContextMenu, v: View, menuInflater: MenuInflater)
    }

    internal inner class LinkLongPressContextMenuInfo(private val targetLink: String) : BibleViewContextMenuInfo {
        override fun onContextItemSelected(item: MenuItem): Boolean {
            val uri = Uri.parse(targetLink)
            if(item.itemId == R.id.copy_link_to_clipboard) {
                val osisRef = uri.getQueryParameter("osis")?: return false
                val doc = uri.getQueryParameter("doc")
                val ordinal = uri.getQueryParameter("ordinal")?.toInt()
                val v11n = uri.getQueryParameter("v11n")
                val abUrl = CommonUtils.makeAndBibleUrl(
                    osisRef,
                    doc,
                    v11n,
                    ordinal
                )
                clipboardKey = parseAndBibleReference(abUrl)
                CommonUtils.copyToClipboard(
                    ClipData.newPlainText(abUrl, abUrl),
                    R.string.reference_copied_to_clipboard
                )
            } else {
                val windowMode = when (item.itemId) {
                    R.id.open_link_in_special_window -> WindowMode.WINDOW_MODE_SPECIAL
                    R.id.open_link_in_new_window -> WindowMode.WINDOW_MODE_NEW
                    R.id.open_link_in_this_window -> WindowMode.WINDOW_MODE_THIS
                    else -> WindowMode.WINDOW_MODE_UNDEFINED
                }
                linkControl.windowMode = windowMode
                openLink(uri)
                linkControl.windowMode = WindowMode.WINDOW_MODE_UNDEFINED
                contextMenuInfo = null
            }
            return true
        }

        override fun onCreateContextMenu(menu: ContextMenu, v: View, menuInflater: MenuInflater) {
            menuInflater.inflate(R.menu.link_context_menu, menu)

            val parsed: Uri = Uri.parse(targetLink)
            menu.findItem(R.id.copy_link_to_clipboard).isVisible = parsed.scheme == UriConstants.SCHEME_REFERENCE
            val openLinksInSpecialWindowByDefault = CommonUtils.settings.getBoolean("open_links_in_special_window_pref", true)
            val item =
                if(openLinksInSpecialWindowByDefault)
                    menu.findItem(R.id.open_link_in_special_window)
                else
                    menu.findItem(R.id.open_link_in_this_window)
            item.isVisible = false
        }
    }

    // A/B batch 4a whole-batch review C1: delegates to the top-level bibleViewBackgroundColorFor
    // (declared above, next to the `white`/`black` consts it uses) so ComposeReadingViewHost can
    // resolve the SAME colour for a window with no BibleView yet. Behaviour-preserving: identical
    // body, just extracted.
    val backgroundColor: Int get() = bibleViewBackgroundColorFor(window)

    override var lastUpdated = 0L

    override var firstDocument: Document?
        get() = session.firstDocument
        set(value) { session.firstDocument = value }

    override suspend fun loadDocument(document: Document,
                             updateLocation: Boolean,
                             key: Key?,
                             anchorOrdinal: OrdinalRange?,
                             htmlId: String?,
                             windowContentGeneration: Long?,
    ) = documentLoader.loadDocument(document, updateLocation, key, anchorOrdinal, htmlId, windowContentGeneration)

    internal var initialKey: Key?
        get() = session.initialKey
        set(value) { session.initialKey = value }
    private var lastKey: Key?
        get() = session.lastKey
        set(value) { session.lastKey = value }
    private var firstKey: Key?
        get() = session.firstKey
        set(value) { session.firstKey = value }
    private val displaySettings get() = window.pageManager.actualTextDisplaySettings
    internal val workspaceSettings get() = session.workspaceSettings

    override fun updateTextDisplaySettings(onAttach: Boolean) {
        Log.i(TAG, "updateTextDisplaySettings")
        updateBackgroundColor()
        updateConfig(onAttach)
    }

    private val hasActiveIndicator get() =
        CommonUtils.settings.getBoolean("show_active_window_indicator", true)
            && isActive && windowControl.windowRepository.visibleWindows.size > 1

    private val isActive get() = windowControl.activeWindow.id == window.id

    private fun updateActive() = documentLoader.updateActive()

    private val showErrorBox get() = if(CommonUtils.isBeta) CommonUtils.settings.getBoolean("show_errorbox", false) else false

    /** Gathers what `set_config` reads (Android settings and window state); the script itself is [ConfigCommand]. */
    private fun configInputs(favouriteLabelIds: List<IdType>) = ConfigInputs(
        displaySettings = displaySettings,
        isActive = isActive,
        isBottomWindow = isBottomWindow,
        hasActiveIndicator = hasActiveIndicator,
        nightMode = nightMode,
        showErrorBox = showErrorBox,
        favouriteLabels = favouriteLabelIds,
        recentLabels = workspaceSettings.recentLabels.map { it.labelId },
        studyPadCursors = workspaceSettings.studyPadCursors.toMap(),
        autoAssignLabels = workspaceSettings.autoAssignLabels.toList(),
        hideCompareDocuments = workspaceSettings.hideCompareDocuments.toSet(),
        limitAmbiguousModalSize = workspaceSettings.limitAmbiguousModalSize,
        windowDisplayId = window.displayId,
        disableBibleModalButtons = CommonUtils.settings.getStringSet("disable_bible_bookmark_modal_buttons", emptySet()),
        disableGenericModalButtons = CommonUtils.settings.getStringSet("disable_gen_bookmark_modal_buttons", emptySet()),
        monochromeMode = CommonUtils.settings.monochromeMode,
        einkMode = CommonUtils.settings.einkMode,
        colorEinkMode = CommonUtils.settings.colorEinkMode,
        pureMonochromeMode = CommonUtils.settings.pureMonochromeMode,
        disableAnimations = CommonUtils.settings.disableAnimations,
        fontSizeMultiplier = CommonUtils.settings.fontSizeMultiplierFloat,
        enabledExperimentalFeatures = CommonUtils.settings.enabledExperimentalFeatures.toList(),
        themeColors = themeColorsJson(
            seedArgb = currentWorkspaceThemeSeedArgb(),
            dark = nightMode,
            colorMode = CommonUtils.settings.displayColorMode,
            useSystemColors = CommonUtils.settings.resolveUseSystemColors(),
            exactWorkspaceColor = CommonUtils.settings.resolveExactWorkspaceColor(),
        ),
        disableClickToEdit = CommonUtils.settings.disableClickToEdit,
        llmConfigured = CommonUtils.settings.llmConfigured,
        notesContentType = CommonUtils.settings.notesContentType,
        strongsNumbering = CommonUtils.settings.strongsGreekNumbering(),
        strongHighlights = VideoLook.enabled,
        knowledgeGraph = knowledgeGraph.availability.value,
        strongsLastTabKind = CommonUtils.settings.strongsLastTabKind(),
    )

    // Synchronous, so set_config keeps its place in the JS task queue relative to what is emitted
    // right after it (an `initial` config must never land after a later one). Favourites come from
    // the loader's `favouriteLabels` cache ([DocumentLoader]).
    private fun updateConfig(initial: Boolean = false) = documentLoader.updateConfig(initial)

    fun updateBackgroundColor() {
        Log.i(TAG, "updateBackgroundColor")
        updateNativeScrollbars()
        setBackgroundColor(backgroundColor)
    }

    private val nightMode get() = hostCallbacks.currentNightMode()

    override fun adjustLoadingCount(adj: Int): Boolean {
        return emit(BibleViewEvents.adjustLoadingCount(adj))
    }

    /**
     * Enable or disable zoom controls depending on whether map is currently shown
     */
    private fun enableZoomForMap(isMap: Boolean) {
        Log.i(TAG, "enableZoomForMap $isMap")
        settings.builtInZoomControls = true
        settings.setSupportZoom(isMap)
        settings.displayZoomControls = false
        // http://stackoverflow.com/questions/3808532/how-to-set-the-initial-zoom-width-for-a-webview
        settings.loadWithOverviewMode = isMap
        //settings.useWideViewPort = isMap
    }


    var contentVisible: Boolean
        get() = session.contentVisible
        set(value) { session.contentVisible = value }

    /** prevent swipe right if the user is scrolling the page right  */
    override val isPageNextOkay: Boolean get () {
        var isOkay = true
        if(modalOpen) return false
        if(firstDocument is StudyPadDocument) return false
        if(firstDocument is MemorizeDocument) return false
        if (window.pageManager.isMapShown) {
            // allow swipe right if at right side of map
            val isAtRightEdge = if(CommonUtils.isRtl) scrollX == 0 else scrollX >= maxHorizontalScroll

            // the first side swipe takes us to the edge and second takes us to next page
            isOkay = isAtRightEdge && wasAtRightEdge
            wasAtRightEdge = isAtRightEdge
            wasAtLeftEdge = false
        }
        return isOkay
    }

    /** prevent swipe left if the user is scrolling the page left  */
    override val isPagePreviousOkay: Boolean get () {
        var isOkay = true
        if(modalOpen) return false
        if(firstDocument is StudyPadDocument) return false
        if(firstDocument is MemorizeDocument) return false
        if (window.pageManager.isMapShown) {
            // allow swipe left if at left edge of map
            val isAtLeftEdge = if(!CommonUtils.isRtl) scrollX == 0 else scrollX >= maxHorizontalScroll

            // the first side swipe takes us to the edge and second takes us to next page
            isOkay = isAtLeftEdge && wasAtLeftEdge
            wasAtLeftEdge = isAtLeftEdge
            wasAtRightEdge = false
        }
        return isOkay
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        Log.i(TAG, "Focus changed so start/stop scroll $hasWindowFocus")
        if (hasWindowFocus) {
            resumeTiltScroll()
        } else {
            pauseTiltScroll()
        }
    }

    private fun pauseTiltScroll() {
        pageTiltScroller.enableTiltScroll(false)
    }

    private fun resumeTiltScroll() {
        // but if multiple windows then only if the current active window
        if (windowControl.isActiveWindow(window)) {
            pageTiltScroller.enableTiltScroll(true)
        }
    }

    var lastTouched: Long = 0L

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        lastTouched = System.currentTimeMillis()
        super.onScrollChanged(l, t, oldl, oldt)
        if ((l != oldl || t != oldt) && isActive) {
            hostCallbacks.composeReadingViewHost()?.onBibleViewScrolled()
        }
    }

    /** ensure auto-scroll does not continue when screen is powered off
     */
    override fun onScreenTurnedOn() {
        resumeTiltScroll()
    }

    override fun onScreenTurnedOff() {
        pauseTiltScroll()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        windowControl.activeWindow = window

        val handled = super.onTouchEvent(event)

        // Allow user to redefine viewing angle by touching screen
        pageTiltScroller.recalculateViewingPosition()

        return handled
    }

    fun scroll(forward: Boolean, scrollAmount: Int): Boolean {
        var ok = false
        hideScrollBar = true
        for (i in 0 until scrollAmount) {
            if (forward) {
                // scroll down/forward if not at bottom
                if (scrollY + 1 < maxVerticalScroll) {
                    scrollBy(0, 1)
                    ok = true
                }
            } else {
                // scroll up/backward if not at top
                if (scrollY > TOP_OF_SCREEN) {
                    // scroll up/back
                    scrollBy(0, -1)
                    ok = true
                }
            }
        }
        hideScrollBar = false
        return ok
    }

    /** allow vertical scroll bar to be hidden during auto-scroll
     */
    override fun awakenScrollBars(startDelay: Int, invalidate: Boolean): Boolean {
        return if (!hideScrollBar) {
            super.awakenScrollBars(startDelay, invalidate)
        } else {
            false
        }
    }

    override fun asView(): View {
        return this
    }

    private var checkWindows = false

    /**
     * Sends this window's offsets to the JS side. Every visible window with content sends them (a
     * middle window's offsets are 0, so a window that moved from bottom to middle resets its stale
     * bottom offset); the top window always does.
     */
    internal fun updateOffsets(immediate: Boolean = false) {
        if(isTopWindow || contentVisible && window.isVisible)
            emit(BibleViewEvents.setOffsets(topOffset, bottomOffset, immediate, hostCallbacks.imeHeight() > 0))
    }

    /**
     * R6a: `MainBibleActivity.isSplitVertically` DERIVED rather than bundled as a lambda. Its body
     * is `if (workspaceSettings.enableReverseSplitMode) !CommonUtils.isPortrait else
     * CommonUtils.isPortrait`, and both halves are already in reach here: the settings come off the
     * very `windowControl.windowRepository` the two properties below read on the same line (that IS
     * the Activity's `windowRepository` — `ReadingAppBootstrap` assigns
     * `windowControl.windowRepository = windowRepository` when it creates it), and
     * `CommonUtils.isPortrait` is a global reading the current Activity's configuration. A derived
     * value beats a lambda: there is no host left that could supply a different answer, and nothing
     * to keep in sync.
     */
    private val isSplitVertically: Boolean
        get() {
            val reverse = windowControl.windowRepository.workspaceSettings.enableReverseSplitMode
            return if (reverse) !CommonUtils.isPortrait else CommonUtils.isPortrait
        }

    private val isTopWindow
        get() = !isSplitVertically || windowControl.windowRepository.firstVisibleWindow == window

    private val isBottomWindow
        get() = !isSplitVertically || windowControl.windowRepository.lastVisibleWindow == window

    val topOffset
        get() =
            if(isTopWindow && !SharedActivityState.instance.isFullScreen)
                (hostCallbacks.topOffset2()
                    / host.hostContext.resources.displayMetrics.density)
            else 0F
    
    val bottomOffset: Float
        get() {
            val pixels = hostCallbacks.bottomOffsetForWindow?.invoke(window.id.toString(), isBottomWindow)
                ?: if (isBottomWindow) hostCallbacks.bottomOffsetForWebView() else 0
            return pixels / host.hostContext.resources.displayMetrics.density
        }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        // `separatorMoving` used to gate this: the classic split reading area suppressed the check
        // while a separator was being dragged. Its only writer was the `WindowSizeChangedEvent`
        // handler, whose only poster was that separator, so the epilogue removed the whole chain
        // (spec 10.3) and the check is unconditional again.
        if(lastUpdated != 0L && w != ow) {
            doCheckWindows()
        }
    }

    private fun doCheckWindows() {
        if(!jsChannel.loading && checkWindows) {
            jsChannel.executeNow(BibleViewEvents.setOffsetsWithoutScroll(topOffset, bottomOffset))
            if (window.pageManager.currentPage.documentCategory == DocumentCategory.BIBLE) {
                scrollOrJumpToVerse(window.pageManager.currentBible.currentBibleVerse.verse, true)
            }
            checkWindows = false
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        Log.i(TAG, "Detached from window")
        // prevent random verse changes while layout is being rebuild because of window changes
        bibleJavascriptInterface.notificationsEnabled = false
        pauseTiltScroll()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Log.i(TAG, "Attached to window")
        if (windowControl.isActiveWindow(window)) {
            bibleJavascriptInterface.notificationsEnabled = true

            resumeTiltScroll()
        }
        if(contentVisible) {
            updateTextDisplaySettings(true)
        }
        jsChannel.flush()
    }

    override fun scrollOrJumpToVerse(key: Key, forceNow: Boolean) = documentLoader.scrollOrJumpToVerse(key, forceNow)

    override fun documentRequested(): Long = documentLoader.documentRequested()

    override fun documentRequestEnded(request: Long, unchanged: Boolean, failure: Throwable?) =
        documentLoader.documentRequestEnded(request, unchanged, failure)

    override fun scrollOrJumpToOrdinal(ordinal: OrdinalRange?, htmlId: String?, bookInitials: String?, osisRef: String?, forceNow: Boolean) =
        documentLoader.scrollOrJumpToOrdinal(ordinal, htmlId, bookInitials, osisRef, forceNow)

    override fun highlightOrdinalRange(bookInitials: String, osisRef: String, range: IntRange) =
        documentLoader.highlightOrdinalRange(bookInitials, osisRef, range)

    override fun highlightBibleOrdinalRange(range: IntRange) = documentLoader.highlightBibleOrdinalRange(range)

    fun emit(call: JsCall): Boolean = session.emit(call)

    private suspend fun evaluateJavascriptAsync(javascript: String): String = jsChannel.evaluate(javascript)

    private val isBible get() = firstDocument is BibleDocument
    private val isKnowledgeGraph get() = firstDocument is KnowledgeGraphDocument

    override val verseRangeLoaded: VerseRange? get() {
        val key = (firstKey as? Verse)?: return null
        return CommonUtils.getWholeChapters(key.versification, key.book, minChapter, maxChapter)
    }

    override fun hasChapterLoaded(chapter: Int) = session.hasChapterLoaded(chapter)

    /** JS finished starting up; the bridge reaches [documentLoader] itself, this stays for callers holding the view. */
    fun setClientReady() = documentLoader.setClientReady()

    var modalOpen: Boolean
        get() = session.modalOpen
        set(value) { session.modalOpen = value }

    private fun closeModals() {
        emit(BibleViewEvents.closeModals())
    }

    fun backButtonPressed(): Boolean {
        if(modalOpen) {
            closeModals()
            return true;
        }
        return false
    }

    fun volumeUpPressed(): Boolean {
        emit(BibleViewEvents.scrollUp())
        return true
    }

    fun volumeDownPressed(): Boolean {
        emit(BibleViewEvents.scrollDown())
        return true
    }

    /** Turns the page [down] or up for a swipe that began at ([x], [y]) of this view, in pixels. */
    fun pageSwiped(down: Boolean, x: Float, y: Float) {
        val density = host.hostContext.resources.displayMetrics.density
        val from = PagePoint(x / density, y / density)
        emit(if (down) BibleViewEvents.scrollDown(from) else BibleViewEvents.scrollUp(from))
    }

    fun exportHtml() {
        emit(BibleViewEvents.exportHtml())
    }

    internal lateinit var rendererRecoveryFocus: RendererRecoveryFocus

    /** True while [requestFocus] runs for a request made when no view of the window had focus. */
    private var focusRequestWithoutPreviousFocus = false

    override fun requestFocus(direction: Int, previouslyFocusedRect: Rect?): Boolean {
        focusRequestWithoutPreviousFocus = rootView.findFocus() == null
        try {
            return super.requestFocus(direction, previouslyFocusedRect)
        } finally {
            focusRequestWithoutPreviousFocus = false
        }
    }

    /**
     * Gaining view focus makes this window the active one, so that keyboard / D-pad navigation
     * between the panes (and focus in touch mode, e.g. by accessibility services) selects a window.
     *
     * Except for a focus hand-over: out of touch mode (mouse, hardware keyboard, Waydroid) Android
     * gives focus to the first focusable view whenever the focused one lets go of it with nothing
     * to pass it to (`View.clearFocus` -> `rootViewRequestFocus`; the Compose search field or the
     * search-index sheet leaving the composition) or when leaving touch mode with nothing focused
     * (`restoreDefaultFocus`). That view is usually window 1's BibleView, and a search made in
     * window 3 then made window 1 active. Such a gain, with no view focused before it, is not the
     * user's choice of window: keep the active window and hand focus back to its pane.
     */
    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        if(focused && windowRepository.activeWindow.id != window.id) {
            if (focusRequestWithoutPreviousFocus && !isInTouchMode) {
                post {
                    val activeView = windowRepository.activeWindow.bibleView
                    if (hasFocus() && activeView !== this) activeView?.requestFocus()
                }
            } else {
                rendererRecoveryFocus.focusChanged(window)
            }
        }
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
    }

    var onDestroy: (() -> Unit)? = null

    private val TAG get() = "BibleView[${windowRef.get()?.displayId}]"

    companion object {
        // never go to 0 because a bug in Android prevents invalidate after loadDataWithBaseURL so
        // no scrollOrJumpToVerse will occur
        private const val TOP_OF_SCREEN = 1
    }

    private val currentPageManager: CurrentPageManager
        get() = windowControl.activeWindowPageManager


}

