@file:OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)

package net.bible.sharedui.app.bookmark

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavBackStackEntry
import androidx.savedstate.read
import androidx.navigation.NavHostController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.speak.SpeakControl
import net.bible.android.database.IdType
import net.bible.android.database.WorkspaceEntities
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.android.view.activity.bookmark.BookmarkRecreationState
import net.bible.android.view.activity.bookmark.BookmarksServiceImpl
import net.bible.android.view.activity.bookmark.BookmarksValue
import net.bible.android.view.activity.bookmark.LabelDraftValue
import net.bible.android.control.bookmark.AddonReadOnlyException
import net.bible.android.control.event.UserMessages
import net.bible.android.view.activity.bookmark.LabelEditContract
import net.bible.android.view.activity.bookmark.LabelEditMapper
import net.bible.android.view.activity.bookmark.ManageLabelsContract
import net.bible.android.view.activity.bookmark.ManageLabelsMapper
import net.bible.android.view.activity.bookmark.ManageLabelsValue
import net.bible.android.view.activity.bookmark.ManageLabelsWrites
import net.bible.android.view.activity.bookmark.assignableLabelItems
import net.bible.android.view.activity.bookmark.toLabelItem
import net.bible.android.view.activity.bookmark.updateFrom
import net.bible.service.db.DatabaseContainer
import net.bible.service.common.displayName
import net.bible.service.download.FakeBookFactory
import net.bible.service.sword.StudyPadKey
import net.bible.sharedcore.bookmark.BookmarksController
import net.bible.sharedcore.docs.DocsLink
import net.bible.sharedcore.bookmark.DeletePrompt
import net.bible.sharedcore.bookmark.LabelEditController
import net.bible.sharedcore.bookmark.LabelEditResult as ControllerLabelEditResult
import net.bible.sharedcore.bookmark.LabelEditService
import net.bible.sharedcore.bookmark.LabelEditState
import net.bible.sharedcore.bookmark.LabelItem
import net.bible.sharedcore.bookmark.ManageLabelsController
import net.bible.sharedcore.bookmark.ManageLabelsMode
import net.bible.sharedcore.bookmark.ManageLabelsService
import net.bible.sharedcore.bookmark.SearchMode
import net.bible.sharedcore.bookmark.defaultLabelName
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.nav.BookmarkResult
import net.bible.sharedcore.nav.LabelEditResult as NavLabelEditResult
import net.bible.sharedcore.nav.ManageLabelsResult
import net.bible.sharedcore.nav.NavRoutes
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedcore.platform.UserNotifier
import net.bible.sharedcore.platform.files.SaveOrShare
import net.bible.sharedlogic.util.currentTimeMillis
import net.bible.sharedui.app.HostShell
import net.bible.sharedui.app.installzip.InstallZipOpener
import net.bible.sharedui.bookmark.LabelAssignSheet
import net.bible.sharedui.bookmark.LabelAssignSheetActions
import net.bible.sharedui.bookmark.LabelAssignSheetState
import net.bible.sharedui.bookmark.ManageLabelsHelpDialog
import net.bible.sharedui.bookmark.nav.BookmarkNavDeps
import net.bible.sharedui.bookmark.nav.BookmarksDeps
import net.bible.sharedui.bookmark.nav.LabelEditDeps
import net.bible.sharedui.bookmark.nav.ManageLabelsDeps
import net.bible.sharedui.components.AbActionIconSize
import net.bible.sharedui.components.AbActionSheet
import net.bible.sharedui.components.AbActionSheetRow
import net.bible.sharedui.components.AbMenuItem
import net.bible.sharedui.components.AbMultiSelectSheet
import net.bible.sharedui.components.AbOverflowMenu
import net.bible.sharedui.nav.NavResultChannel
import net.bible.sharedui.nav.awaitEntryGone
import net.bible.sharedui.strings.Strings

private const val TAG_MANAGE_LABELS = "ManageLabelsNavHost"
private const val TAG_BOOKMARKS = "BookmarksNavHost"

/** Classic `ManageLabels`' `labels_list_search_mode` preference (STUDYPAD only). */
private const val MANAGE_LABELS_SEARCH_MODE_KEY = "labels_list_search_mode"

/**
 * The memo behind [BookmarksDeps.controllerFor], and the in-flight state of whichever label-manager
 * round trip is open.
 *
 * [pendingAssign] is what makes ONE result channel serve classic's TWO round trips: the assign one
 * (`BookmarksComposeActivity.kt:199-223`) has to write the returned label set onto the bookmarks the
 * user had selected when it started, and the manage one (`:257-271`) only updates the workspace. A
 * `ManageLabelsResult` carries the returned JSON and nothing else, so the DISTINCTION has to be
 * remembered at the point the payload was built -- which is here, the same shape
 * [ManageLabelsSession.pendingEdit] uses for the editor round trip one level down. The bookmark
 * ENTITIES are held rather than their ids because that is what classic held across its own
 * `awaitIntent`; re-resolving ids afterwards would depend on the list not having reloaded meanwhile.
 */
@kotlin.native.HiddenFromObjC
class BookmarksSession(
    /** The back-stack entry this visit to the list belongs to; null only for a caller with no entry. */
    val entryId: String? = null,
) {
    lateinit var controller: BookmarksController

    /**
     * The list's entry has left the back stack. The session is forgotten then, or, when a label assignment it asked
     * for is still open, once that has been answered (see [BookmarkHost.bookmarksSession]).
     */
    var left = false

    /** Runs the controller's loads only; cancelled when the visit ends. Writes run in scopes that outlive it. */
    lateinit var loads: CoroutineScope

    /**
     * Where a picked bookmark goes: re-pointed by every `bookmarksControllerFor` call, because this session (and its
     * controller) outlives the composition of the arm that built it, and a pick sent on behalf of a gone entry is
     * dropped (issue #4073).
     */
    var onSelectBookmark: (BookmarkResult) -> Unit = {}
    var restoredAssignIds: List<String>? = null
    var pendingAssign: List<BookmarkEntities.BaseBookmarkWithNotes>? = null

    /**
     * CR-5: this list navigated to the label manager and its answer has not been applied yet.
     * Snapshot state, not a plain field: the host-level collector composes once per Activity
     * and must recompose when a request starts, which can only happen after that composition.
     */
    var awaitingManageLabels by mutableStateOf(false)
}

/**
 * One visit to the label manager: the parsed payload, the authoritative `Label` objects, the
 * controller built around them, and the in-flight editor context.
 *
 * [labelsById] is classic's own `labelsById` (`ManageLabelsComposeActivity.kt:109-111`, itself a
 * mirror of classic `ManageLabels.allLabels`): the shared `LabelItem` carries display fields
 * only, not the `displayStyle`/`displayStyleWholeVerse` columns `BookmarkControl
 * .insertOrUpdateLabel` needs at save time, so the real entities have to be kept beside the
 * controller. Seeded broadly (it includes the Unlabeled special label) so any label reached
 * through the editor can be looked up later.
 *
 * [pendingEdit] is the one piece of state classic did NOT need a field for: its `editLabel`
 * awaited the child Activity inside a single coroutine, so the label being edited and whether it
 * was new were simply locals that survived the suspension. The editor is a destination now and
 * the result arrives later, through the channel, so the two have to be remembered across that
 * gap. One nullable field is enough because only one editor can be open at a time -- it is a
 * child destination, not a second window. It is part of the saved-state snapshot ([BookmarkRecreationState]),
 * so a recreation (or process death) restores it with the manager's working set.
 */
@kotlin.native.HiddenFromObjC
class ManageLabelsSession(
    val data: ManageLabelsContract.ManageLabelsData,
    val labelsById: MutableMap<String, BookmarkEntities.Label>,
    val writes: ManageLabelsWrites,
) {
    lateinit var controller: ManageLabelsController
    var pendingEdit: PendingLabelEdit? = null

    /** Told when the exit's writes failed and no result was delivered (the assign sheet shows itself again). */
    var onSaveFailed: () -> Unit = {}

    /**
     * This memo is an assign sheet's (issue #4201). The sheet is not restored after recreation (spec decision 6), so
     * its working state stays out of [BookmarkHost.recreationSnapshot]: restored, it would resume the abandoned ticks
     * the next time a request with the same payload opens.
     */
    var forAssignSheet = false
}

/** The label whose editor is currently open, and whether it was created by this visit. */
@kotlin.native.HiddenFromObjC
class PendingLabelEdit(val label: BookmarkEntities.Label, val isNew: Boolean)

/**
 * The bookmark cluster's deps builder and host baggage: the bookmark list, the label manager and the label
 * editor. Ported from `BookmarksComposeActivity`, `ManageLabelsComposeActivity` and `LabelEditComposeActivity`.
 *
 * `bookmarkResults`, `manageLabelsResults` and `labelEditResults` stay declared in the activity (the reading
 * destination's collectors read them, and the channel guards read those declarations); [navDeps] receives them.
 * Every service sits behind a provider, so constructing the host touches no database.
 */
@kotlin.native.HiddenFromObjC
class BookmarkHost(
    private val shell: HostShell,
    private val strings: Strings,
    private val icons: LabelIcons,
    private val studyPadExport: StudyPadExportPlatform,
    private val platform: BookmarkHostPlatform,
    private val openInstallZip: InstallZipOpener,
    private val appSettingsProvider: () -> AppSettings,
    private val bookmarksServiceProvider: () -> BookmarksServiceImpl,
    private val bookmarkControlProvider: () -> BookmarkControl,
    private val speakControlProvider: () -> SpeakControl,
    private val windowControlProvider: () -> WindowControl,
    private val manageLabelsServiceProvider: () -> ManageLabelsService,
    private val labelEditServiceProvider: () -> LabelEditService,
    private val fakeBookFactoryProvider: () -> FakeBookFactory,
    private val appScopeProvider: () -> AppCoroutineScope,
    private val orderedLauncherProvider: () -> OrderedLauncher,
    private val userNotifierProvider: () -> UserNotifier,
    restored: BookmarkRecreationState?,
    /** What the platform's file delivery offers; decides the label of the save row in the export sheet (#4027). */
    private val deliveryDestinations: () -> net.bible.sharedcore.platform.files.DeliveryDestinations =
        { net.bible.sharedcore.platform.files.DeliveryDestinations.SHARE_AND_PHONE_STORAGE },
) {
    private val appSettings: AppSettings by lazy(appSettingsProvider)
    private val bookmarksService: BookmarksServiceImpl by lazy(bookmarksServiceProvider)
    private val bookmarkControl: BookmarkControl by lazy(bookmarkControlProvider)
    private val speakControl: SpeakControl by lazy(speakControlProvider)
    private val windowControl: WindowControl by lazy(windowControlProvider)
    private val manageLabelsService: ManageLabelsService by lazy(manageLabelsServiceProvider)
    private val labelEditService: LabelEditService by lazy(labelEditServiceProvider)
    private val fakeBookFactory: FakeBookFactory by lazy(fakeBookFactoryProvider)
    private val appScope: AppCoroutineScope by lazy(appScopeProvider)
    private val orderedLauncher: OrderedLauncher by lazy(orderedLauncherProvider)
    private val userNotifier: UserNotifier by lazy(userNotifierProvider)

    /** Set by [navDeps]: the host's controller and the activity-declared channels the baggage delivers into. */
    private var navController: NavHostController? = null
    private var bookmarkResults: NavResultChannel<BookmarkResult>? = null
    private var manageLabelsResults: NavResultChannel<ManageLabelsResult>? = null
    private var labelEditResults: NavResultChannel<NavLabelEditResult>? = null

    /**
     * The value snapshot decoded from the saved state: a fallback each destination consumes when it re-composes,
     * and which later saves keep carrying until then. The manager/editor fields are cleared at their exits, the
     * bookmark list's when its visit resumes ([bookmarksControllerFor]), the My Documents parts by their own host.
     */
    private var restoredBookmarks: BookmarkRecreationState? = restored

    /** The restored snapshot not yet consumed; the My Documents screens (still in the activity) read their parts. */
    val restoredState: BookmarkRecreationState? get() = restoredBookmarks

    /** Replaces the restored snapshot, e.g. clearing the part a destination has consumed. */
    fun updateRestored(transform: (BookmarkRecreationState?) -> BookmarkRecreationState?) {
        restoredBookmarks = transform(restoredBookmarks)
    }

    private var labelEditSession: Pair<String, LabelEditController>? = null

    /** The bookmark list's deps, the label manager's and the label editor's; the channels are the activity's. */
    fun navDeps(
        navController: NavHostController,
        bookmarkResults: NavResultChannel<BookmarkResult>,
        manageLabelsResults: NavResultChannel<ManageLabelsResult>,
        labelEditResults: NavResultChannel<NavLabelEditResult>,
    ): BookmarkNavDeps {
        if (this.navController !== navController) popOrphanedSheetEditorOnRestore(navController)
        this.navController = navController
        this.bookmarkResults = bookmarkResults
        this.manageLabelsResults = manageLabelsResults
        this.labelEditResults = labelEditResults
        return BookmarkNavDeps(
            exitHost = { shell.exitHost() },
            setWindowTitle = { title -> shell.setWindowTitle(title) },
            bookmarkResults = bookmarkResults,
            manageLabelsResults = manageLabelsResults,
            labelEditResults = labelEditResults,
            bookmarks = BookmarksDeps(
                // A HOST-memoised factory, not a per-entry one -- see
                // BookmarksDeps.controllerFor: this controller holds the user's
                // multi-selection, and the label manager they assign it with sits on top
                // of this destination.
                controllerFor = { entry, initialFilterIndex, onSelectBookmark, navigateToManageLabels ->
                    bookmarksControllerFor(entry, initialFilterIndex, onSelectBookmark, navigateToManageLabels)
                },
                // Classic carried this as android:label on the host; one host now serves
                // every cluster. Same string the screen draws in its own top bar.
                title = strings.bookmarksAndMynotesTitle,
                subscribeSyncEvents = { onBookmarksChanged ->
                    platform.subscribeBookmarkSync(onBookmarksChanged)
                },
            ),
            manageLabels = ManageLabelsDeps(
                // A HOST-memoised factory, not a per-entry one — see
                // ManageLabelsDeps.controllerFor: this controller must survive the label
                // editor sitting on top of its destination.
                controllerFor = { data, onEditLabel, onResult ->
                    manageLabelsControllerFor(data, onEditLabel, onResult)
                },
                // Classic's `getString(data.titleId)` (`:170`): the title is chosen by mode, one of four.
                titleFor = { data ->
                    manageLabelsTitle(ManageLabelsContract.ManageLabelsData.fromJSON(data).mode)
                },
                onLabelEditResult = { result -> applyLabelEditResult(result) },
                initialSearchMode = {
                    appSettings.getInt(MANAGE_LABELS_SEARCH_MODE_KEY, SearchMode.NAME_START.ordinal)
                },
                iconSlot = { customIcon, tint, studyPadMode ->
                    icons.ManageLabelIcon(customIcon, tint, studyPadMode)
                },
                onRowTogglesShownChange = { manageLabelsRowTogglesShown = it },
                actions = { controller -> ManageLabelsActions(controller) },
                searchActions = { controller ->
                    NewLabelIcon(onClick = controller::newLabel)
                },
            ),
            labelEdit = LabelEditDeps(
                // A factory, one controller per back-stack entry — and the place the
                // controller's three outcomes become the nav result's two.
                controllerFor = { data, onResult -> labelEditControllerFor(data, onResult) },
                // Classic carried this as android:label="@string/edit_label" on the
                // host; one host now serves every cluster. Same string the screen draws
                // in its own top bar.
                title = strings.editLabelTitle,
                // Classic's `remember { customIconMap.keys.toList() + null }` — a pure
                // constant, so it is built once here instead of per composition. The
                // trailing null is the "no custom icon" cell.
                iconKeys = icons.iconKeys,
                iconSlot = { name, tint -> icons.LabelIcon(name, tint) },
                actions = { data, state, onSave, onDelete ->
                    LabelEditActions(data, state, onSave, onDelete)
                },
                deletePromptSlot = { prompt, labelName, onConfirm, onDismiss ->
                    LabelEditDeletePrompt(prompt, labelName, onConfirm, onDismiss)
                },
            ),
        )
    }

    /** The label manager's title, by mode (classic's `titleId`, one of four). */
    private fun manageLabelsTitle(mode: ManageLabelsContract.Mode): String = when (mode) {
        ManageLabelsContract.Mode.ASSIGN -> strings.assignLabelsLabel
        ManageLabelsContract.Mode.STUDYPAD -> strings.studyPadsLabel
        ManageLabelsContract.Mode.WORKSPACE -> strings.labelsTitle
        ManageLabelsContract.Mode.HIDELABELS -> strings.bookmarkSettingsHideLabelsTitle
    }

    // --- Bookmarks host baggage ----------------------------------------------------------------
    // Ported from BookmarksComposeActivity (which a later task deletes). Everything here needs a
    // `:app` type the graph cannot see -- the Room bookmark entities behind the rows, BookmarkControl,
    // SpeakControl, the workspace settings, an `Activity` for the CSV chooser, and an
    // `android.app.AlertDialog` -- which is the line that decides what is a deps slot and what is not.

    /**
     * The value snapshot to persist. A manager whose Save has started is not offered again, and the My Documents
     * parts come from the platform (their sessions are still the activity's).
     */
    fun recreationSnapshot(): BookmarkRecreationState {
        // A manager whose Save has started must not be offered again: the restored working set would still
        // hold new=true labels and a second Save would insert them twice.
        val fullScreenSession = manageLabelsSession?.takeUnless { it.second.forAssignSheet }
        val savingManager = fullScreenSession?.second?.writes?.isStarted == true
        val manager = fullScreenSession?.takeUnless { savingManager }
        val bookmarks = bookmarksSession
        val editor = labelEditSession
        val documents = platform.documentsRecreation()
        return BookmarkRecreationState(
            listEntryId = if (bookmarks != null) bookmarks.second.entryId else restoredBookmarks?.listEntryId,
            filter = bookmarks?.first ?: restoredBookmarks?.filter,
            list = bookmarks?.second?.controller?.snapshot()?.let {
                BookmarksValue.from(it)
            } ?: restoredBookmarks?.list,
            pendingAssignIds = if (bookmarks != null) bookmarks.second.let {
                it.pendingAssign?.map { b -> b.id.toString() } ?: it.restoredAssignIds
            } else restoredBookmarks?.pendingAssignIds,
            awaitingManager = bookmarks?.second?.awaitingManageLabels ?: (restoredBookmarks?.awaitingManager == true),
            managerKey = manager?.first ?: restoredBookmarks?.managerKey.takeIf { fullScreenSession == null },
            manager = manager?.second?.controller?.snapshot()?.let {
                ManageLabelsValue.from(it)
            } ?: restoredBookmarks?.manager.takeIf { fullScreenSession == null },
            // Only labels the user changed need the Bundle; every other one is reloaded from the database.
            labels = manager?.second?.let { m ->
                val changedIds = m.controller.resultChanged()
                m.labelsById.filterKeys { it in changedIds }.values.toList()
            } ?: restoredBookmarks?.labels.orEmpty().takeIf { fullScreenSession == null }.orEmpty(),
            pendingLabel = manager?.second?.pendingEdit?.label ?: if (fullScreenSession == null) restoredBookmarks?.pendingLabel else null,
            pendingLabelIsNew = manager?.second?.pendingEdit?.isNew ?: (fullScreenSession == null && restoredBookmarks?.pendingLabelIsNew == true),
            editorKey = editor?.first,
            editorDraft = editor?.second?.state?.value?.let {
                LabelDraftValue.from(it)
            },
            documentsSearch = documents.documentsSearch ?: restoredBookmarks?.documentsSearch,
            pages = documents.pages ?: restoredBookmarks?.pages,
            // The entry belongs to the screen only while it is on top; a stale entry from an earlier visit is not saved.
            cloudFilters = documents.cloudFilters ?: restoredBookmarks?.cloudFilters,
        )
    }

    /**
     * The bookmark list's memoised session: one VISIT to the list, i.e. one back-stack entry
     * ([BookmarksSession.entryId]) with its route's filter index. The list opens inside the reading view's graph, so
     * this host serves many visits, and each starts fresh, as every opening of the classic Activity did (issue #4362:
     * rows, labels, filter, search and selection of the previous visit were shown again).
     *
     * The entry stays on the back stack while the label manager is on top of the list and across an Activity
     * recreation, so the session lives through both. It is dropped when the entry leaves the stack ([endVisitOf]).
     *
     * Snapshot state, not a plain field: [BookmarksManageLabelsCollector] composes once per Activity
     * and must recompose when a session appears after that composition. A plain field read inside a
     * `?.let` registers no dependency when it is null, which is exactly the launch-on-bookmarks case
     * the comment above `manageLabelsHelpOpen` documents.
     */
    var bookmarksSession: Pair<Int, BookmarksSession>? by mutableStateOf(null)
        private set

    /**
     * Ends [session]'s visit once its entry [entryId] has left the back stack.
     */
    private fun endVisitOf(session: BookmarksSession, entryId: String, nav: NavHostController) {
        shell.hostScope.launch {
            nav.awaitEntryGone(entryId)
            session.left = true
            // A load of this visit that finished later would replace the bookmarks behind the next visit's rows:
            // BookmarksServiceImpl keeps those of the most recent load, whoever asked.
            session.loads.cancel()
            settleEndedLabelRequest(session, nav)
        }
    }

    /**
     * Sees the label request of a visit that is over through to its end. The answer is still written to the
     * bookmarks it was asked for; [BookmarksManageLabelsCollector] serves only [bookmarksSession], which may be a
     * newer visit, and the reading view under the label manager drops an answer it did not ask for. A label manager
     * that went away without an answer ends the request: left open, it would take the answer to a later one.
     */
    private suspend fun settleEndedLabelRequest(session: BookmarksSession, nav: NavHostController) {
        val results = manageLabelsResults
        if (session.awaitingManageLabels && results != null) {
            val manager = nav.currentBackStack.value.lastOrNull { it.destination.route == NavRoutes.MANAGE_LABELS_PATTERN }
            val answer = if (manager == null) results.consume() else coroutineScope {
                // An answer is published before the label manager's entry is popped.
                val claim = async { results.pending.first { it != null }; results.consume() }
                nav.awaitEntryGone(manager.id)
                if (claim.isCompleted) claim.await() else null.also { claim.cancel() }
            }
            if (answer != null) applyBookmarksManageLabelsResult(answer, session = session)
            else if (session.awaitingManageLabels) {
                session.awaitingManageLabels = false
                session.pendingAssign = null
                session.restoredAssignIds = null
            }
        }
        dropEndedVisit(session)
    }

    /**
     * Reloads the list after a write [session] asked for. The write may end after the user has left the list, or has
     * opened it again: then the visit that is open now is the one to show it, and what the user has selected there
     * since stays selected.
     */
    private fun refreshList(session: BookmarksSession) {
        val open = bookmarksSession?.second ?: session
        open.controller.refresh(keepSelection = open !== session)
    }

    /** Forgets [session] if its visit is over and no label request of it is still open. */
    private fun dropEndedVisit(session: BookmarksSession) {
        if (!session.left || session.awaitingManageLabels || session.pendingAssign != null) return
        if (bookmarksSession?.second === session) bookmarksSession = null
    }

    /**
     * Classic `BookmarksComposeActivity`'s `controller` (`:79-91`) plus its `onCreate` side effects
     * (`:95`), memoised on [bookmarksSession] -- see [BookmarksDeps.controllerFor] for why this
     * controller must survive the label manager sitting on top of its destination.
     *
     * The three lambdas that are NOT parameters here are the ones classic also kept private to the
     * host: CSV export/import (they hand `this` to `BookmarkControl`, which wants an `Activity`) and
     * the delete confirmation (an `android.app.AlertDialog`; converting platform dialogs is a
     * separate, queued port goal). Each of them ends by refreshing the controller being built, which
     * is why they close over [BookmarksSession] rather than being deps slots the arm would have to
     * hand a self-reference to.
     */
    private fun bookmarksControllerFor(
        entry: NavBackStackEntry?,
        initialFilterIndex: Int,
        onSelectBookmark: (BookmarkResult) -> Unit,
        navigateToManageLabels: (payload: String) -> Unit,
    ): BookmarksController {
        bookmarksSession?.let { (key, existing) ->
            if (key == initialFilterIndex && existing.entryId == entry?.id) {
                return existing.controller.also { existing.onSelectBookmark = onSelectBookmark }
            }
        }

        // Classic `BookmarksComposeActivity.onCreate` (`:95`). Once per opening of the list, as there.
        appSettings.setLong("bookmarks-last-used", currentTimeMillis())

        val session = BookmarksSession(entry?.id)
        session.onSelectBookmark = onSelectBookmark
        session.loads = shell.hostScope.let { CoroutineScope(it.coroutineContext + SupervisorJob(it.coroutineContext[Job])) }
        // Only the visit that was saved is resumed; one opened after it starts fresh.
        val restored = restoredBookmarks?.takeIf { it.filter == initialFilterIndex && it.listEntryId == entry?.id }
        restored?.let {
            session.restoredAssignIds = it.pendingAssignIds
            session.awaitingManageLabels = it.awaitingManager
        }
        session.controller = BookmarksController(
            service = bookmarksService,
            scope = session.loads,
            initialFilterIndex = initialFilterIndex,
            onSelectBookmark = { id, listPosition ->
                val labelNo = session.controller.selectedFilterIndex.value
                shell.hostScope.launch {
                    bookmarkResultFor(id, listPosition, labelNo)?.let { session.onSelectBookmark(it) }
                }
            },
            onAssignLabels = { ids -> requestAssignLabels(session, ids, navigateToManageLabels) },
            onDeleteSelected = { ids -> confirmDeleteBookmarks(session, ids) },
            onExportCsv = { exportBookmarksCsv(session) },
            onImportCsv = { importBookmarksCsv(session) },
            onManageLabels = { requestManageLabels(session, navigateToManageLabels) },
            restored = restored?.list?.toSnapshot(),
        )
        bookmarksSession = initialFilterIndex to session
        if (restored != null) {
            restoredBookmarks = restored.copy(
                listEntryId = null, filter = null, list = null, pendingAssignIds = null, awaitingManager = false,
            )
        }
        val nav = navController
        if (entry != null && nav != null) endVisitOf(session, entry.id, nav)
        return session.controller
    }

    /**
     * The half of classic `onSelectBookmark` (`BookmarksComposeActivity.kt:165-187`) that decides WHAT
     * the result says; how it LEAVES is the activity's `bookmarkResults` channel. Returns null when there is nothing to
     * report -- an id with no loaded bookmark behind it (classic's `?: return`), or the failure its
     * `try` caught.
     *
     * The `try` is classic's, split with the body it wrapped: what can throw here is the speak lookup
     * and `verseRange.start.osisID`, and what can throw there is the history/`setResult` pair. Both
     * halves keep the same log-and-toast, so a user sees exactly what classic showed them either way.
     *
     * [labelNo] is passed in rather than read off [BookmarksSession] so that this stays a function of
     * what the caller saw: it is `controller.selectedFilterIndex.value` at the moment of the tap,
     * which is what classic put in the extra (`:185`).
     */
    private suspend fun bookmarkResultFor(id: String, listPosition: Int, labelNo: Int): BookmarkResult? {
        val bookmark = bookmarksService.bookmarkById(id) ?: return null
        Log.i(TAG_BOOKMARKS, "Bookmark selected:$bookmark")
        return try {
            if (bookmark is BookmarkEntities.BibleBookmarkWithNotes && bookmarkControl.isSpeakBookmark(bookmark)) {
                speakControl.speakFromBookmark(bookmark)
            }
            // The window title is the HOST WINDOW's, which the arm's LaunchedEffect has already set to
            // this destination's -- the same CharSequence classic read off its own Activity (`:184`).
            val description = shell.windowTitle
            when (bookmark) {
                is BookmarkEntities.BibleBookmarkWithNotes -> BookmarkResult(
                    verse = bookmark.verseRange.start.getOsisID(),
                    description = description,
                    labelNo = labelNo,
                    listPosition = listPosition,
                )
                is BookmarkEntities.GenericBookmarkWithNotes -> BookmarkResult(
                    key = bookmark.key,
                    book = bookmark.book?.initials,
                    ordinal = bookmark.ordinalStart,
                    description = description,
                    labelNo = labelNo,
                    listPosition = listPosition,
                )
                else -> null
            }
        } catch (e: Exception) {
            Log.e(TAG_BOOKMARKS, "Error on bookmarkSelected", e)
            userNotifier.showInfo(strings.errorOccurred)
            null
        }
    }

    /**
     * Classic `assignLabels` (`BookmarksComposeActivity.kt:199-214`) up to the point it launched the
     * Intent: the Room read that collects every label already on the selected bookmarks, on
     * `Dispatchers.IO` exactly as classic ran it, then the ASSIGN-mode payload. The navigation itself
     * is the arm's, so it is handed back on the MAIN thread -- `navController.navigate` is not
     * thread-safe and classic's `awaitIntent` was reached from a main-dispatched continuation.
     */
    private fun requestAssignLabels(
        session: BookmarksSession,
        ids: List<String>,
        navigateToManageLabels: (payload: String) -> Unit,
    ) {
        // Looked up before the hop: a later load must not change what the selection stands for.
        val bookmarks = bookmarksService.bookmarksByIds(ids)
        shell.hostScope.launch(Dispatchers.IO) {
            // An add-on collection bookmark is read-only: no chooser for a selection that has one (all or nothing).
            try {
                bookmarkControl.requireOwnRows(*bookmarks.map { it.id }.toTypedArray())
            } catch (e: AddonReadOnlyException) {
                bookmarkControl.reportAddonReadOnly(e)
                return@launch
            }
            val labels = mutableSetOf<IdType>()
            for (bookmark in bookmarks) {
                labels.addAll(bookmarkControl.labelsForBookmark(bookmark).map { it.id })
            }
            val payload = ManageLabelsContract.ManageLabelsData(
                mode = ManageLabelsContract.Mode.ASSIGN,
                selectedLabels = labels,
                bookmarkPrimaryApplies = false,
            ).applyFrom(windowControl.windowRepository.workspaceSettings).toJSON()
            withContext(Dispatchers.Main) {
                // The user left the list before the sheet could open: nothing to ask any more.
                if (session.left) return@withContext
                // Nor if the list moved on meanwhile: the sheet would open for bookmarks no longer selected (#4365).
                if (session.controller.loading.value || session.controller.selection.value != ids.toSet()) return@withContext
                session.pendingAssign = bookmarks
                session.restoredAssignIds = null
                // Issue #4201: the sheet first; "Edit labels" in it opens the full-screen list as before.
                when (val outcome = requestLabelAssign(payload)) {
                    // Ticks as seeded (only labels themselves were edited): the bookmarks keep their own labels.
                    is LabelAssignOutcome.Assigned -> applyBookmarksManageLabelsResult(
                        ManageLabelsResult(outcome.data),
                        writeBookmarkLabels = outcome.bookmarkLabelsChanged,
                        session = session,
                    )
                    is LabelAssignOutcome.Expand -> {
                        session.awaitingManageLabels = true
                        navigateToManageLabels(outcome.data)
                        // The list was removed under the sheet: nothing else follows this request any more.
                        val nav = navController
                        if (session.left && nav != null) shell.hostScope.launch { settleEndedLabelRequest(session, nav) }
                    }
                    LabelAssignOutcome.Cancelled -> if (session.pendingAssign === bookmarks) {
                        session.pendingAssign = null
                        dropEndedVisit(session)
                    }
                }
            }
        }
    }

    /**
     * The shared repository's workspace settings, after loading its workspace if nothing has yet. A host that
     * started off the reading route holds `WindowControl`'s lazy fallback, whose settings are a placeholder
     * until the first `activeWindow` read loads the workspace and replaces them wholesale: read before that, the
     * label manager opened with defaults; written before that, the answer was silently dropped by the load (the
     * list's own first `loadRows` is such a read, and can land just after the answer). Main thread only, like
     * the load's apply phase; a failing first read throws here as it would in `loadRows`.
     */
    private fun loadedWorkspaceSettings(): WorkspaceEntities.WorkspaceSettings =
        windowControl.windowRepository.apply { initializeAtEdge() }.workspaceSettings

    /** Classic `manageLabels` (`:257-265`): the WORKSPACE-mode payload, and no pending assignment. */
    private fun requestManageLabels(
        session: BookmarksSession,
        navigateToManageLabels: (payload: String) -> Unit,
    ) {
        shell.hostScope.launch(Dispatchers.Main) {
            val payload = ManageLabelsContract.ManageLabelsData(
                mode = ManageLabelsContract.Mode.WORKSPACE,
            ).applyFrom(loadedWorkspaceSettings()).toJSON()
            if (session.left) return@launch
            session.pendingAssign = null
            session.restoredAssignIds = null
            session.awaitingManageLabels = true
            navigateToManageLabels(payload)
        }
    }

    /**
     * Both of classic's label-manager continuations, joined at the one channel the arm consumes:
     * `assignLabels`' (`:215-222`) and `manageLabels`' (`:266-270`). Which one runs is decided by the
     * [BookmarksSession.pendingAssign] recorded when the payload was built, not by anything in the
     * result -- see that field's kdoc.
     *
     * There is no `RESULT_OK` guard, and none is missing: classic's was always true on this edge,
     * because the label manager has no cancel path at all (its Back press SAVES) and every exit it
     * has delivers a result. A user who backs out of it has, by classic's own design, saved.
     *
     * [session] is the visit that asked. The assign sheet passes its own, which may have ended meanwhile: the
     * assignment is still written.
     */
    private fun applyBookmarksManageLabelsResult(
        result: ManageLabelsResult,
        writeBookmarkLabels: Boolean = true,
        session: BookmarksSession? = bookmarksSession?.second,
    ) {
        if (session == null) return
        val bookmarks = session.pendingAssign
        val restoredIds = session.restoredAssignIds
        session.pendingAssign = null
        session.restoredAssignIds = null
        session.awaitingManageLabels = false
        dropEndedVisit(session)

        val resultData = ManageLabelsContract.ManageLabelsData.fromJSON(result.data)
        if (writeBookmarkLabels && (bookmarks != null || restoredIds != null)) {
            shell.hostScope.launch(Dispatchers.IO) {
                // A sync may have deleted some while the label chooser was open.
                val targets = bookmarks?.filter { bookmarkControl.isBookmarkPersisted(it.id) }
                    ?: restoredIds.orEmpty().mapNotNull { id ->
                        bookmarkControl.bibleBookmarkById(IdType(id)) ?: bookmarkControl.genericBookmarkById(IdType(id))
                    }
                // The owner hydrates each bookmark and announces the batch once (F54).
                try {
                    bookmarkControl.changeLabelsForBookmarks(targets, resultData.selectedLabels.toList())
                } catch (e: AddonReadOnlyException) {
                    bookmarkControl.reportAddonReadOnly(e) // an add-on collection row: told to the user, never a silent no-op
                }
                // The workspace half on Main, where the repository's state lives and its first load may apply.
                withContext(Dispatchers.Main) {
                    val settings = loadedWorkspaceSettings()
                    windowControl.windowRepository.updateRecentLabels(resultData.selectedLabels.toList())
                    settings.updateFrom(resultData)
                    refreshList(session)
                }
            }
        } else {
            loadedWorkspaceSettings().updateFrom(resultData)
            refreshList(session)
        }
    }

    /**
     * Classic `onDelete` (`BookmarksComposeActivity.kt:227-240`), minus the confirmation: the
     * question now lives in `BookmarksController.dialog` (Task 13), and this runs only once the
     * controller's own `confirmDialog()` has confirmed it -- this stays host-side because it needs
     * the Room entities behind the selected ids.
     */
    private fun confirmDeleteBookmarks(session: BookmarksSession, ids: List<String>) {
        val bookmarks = bookmarksService.bookmarksByIds(ids)
        // The delete must complete even if this screen closes at once (app scope); the refresh follows it.
        val write = appScope.launch {
            for (bookmark in bookmarks) {
                // An add-on collection bookmark is read-only: the others of the selection are still deleted.
                try { bookmarkControl.deleteBookmark(bookmark) } catch (e: AddonReadOnlyException) { bookmarkControl.reportAddonReadOnly(e) }
            }
        }
        shell.hostScope.launch {
            write.join()
            refreshList(session)
        }
    }

    /** Classic `onExportCsv` (`:244-248`) -- `BookmarkCsvFlow.exportBookmarksToCSV` wants an `Activity`, hence the platform. */
    private fun exportBookmarksCsv(session: BookmarksSession) {
        shell.hostScope.launch {
            val bibleBookmarks = bookmarksService.loadedBookmarks()
                .filterIsInstance<BookmarkEntities.BibleBookmarkWithNotes>()
            platform.exportBookmarksCsv(bibleBookmarks)
            refreshList(session)
        }
    }

    /** Classic `onImportCsv` (`:250-253`). */
    private fun importBookmarksCsv(session: BookmarksSession) {
        shell.hostScope.launch(Dispatchers.Main) {
            platform.importBookmarksCsv()
            refreshList(session)
        }
    }

    // --- ManageLabels host baggage -------------------------------------------------------------
    // Ported from ManageLabelsComposeActivity (which a later task deletes). Everything here needs a
    // `:app` type the graph cannot see -- `BookmarkEntities.Label` and its style columns, the
    // workspace override DAO, `ManageLabelsContract.ManageLabelsData`, the settings store,
    // icon resources, an `android.app.AlertDialog` -- which is exactly the boundary
    // `ManageLabelsDeps` draws.

    /**
     * The memo behind [ManageLabelsDeps.controllerFor] — see that field's kdoc for WHY the label
     * manager's controller is host-held while every other controller in these graphs is built per
     * back-stack entry. Keyed on the route's payload, and dropped at every exit
     * ([deliverManageLabelsResult]), so a later entry with a different payload — or a re-entry after
     * this one has finished — is seeded afresh rather than resuming a stale working set.
     */
    internal var manageLabelsSession: Pair<String, ManageLabelsSession>? = null

    /**
     * The label-assign sheet (issue #4201): the bookmark list's multi-select and the reading view's
     * bookmark flow ask through it, and [Overlays] renders the open request above every destination.
     */
    val labelAssignSheets = LabelAssignSheetRequests()

    /**
     * Opens the assign sheet with an ASSIGN payload and waits for how it ended; the [LabelAssignSheetOpener] of
     * every entry point. A sheet that ended without its save (a cancelled requester, a replaced request) leaves no
     * memoised controller behind: the full-screen list opened next with the same payload must not resume it, and
     * would otherwise answer this finished request instead of its own caller.
     */
    suspend fun requestLabelAssign(data: String): LabelAssignOutcome = labelAssignRequests.withLock {
        try {
            labelAssignSheets.request(data)
        } finally {
            // Callers are on Main (the sheet is UI), so the plain field is touched where it always is.
            manageLabelsSession?.let { (key, session) ->
                if (key == data && !session.writes.isStarted) manageLabelsSession = null
            }
        }
    }

    /**
     * One assign sheet at a time, queued like the full screen's requests were (`HostReadingNavigator.labelRequests`): a
     * second request waits until the first sheet has saved and answered, instead of cancelling it (its ticks would be
     * lost) or meeting its still-running save in the memo (it would resume the first request's controller).
     */
    private val labelAssignRequests = Mutex()

    /** Raised from the ManageLabels overflow; rendered host-level in [Overlays]. */
    internal var manageLabelsHelpOpen by mutableStateOf(false)
    // Published by the constrained list, not inferred from this overlay's window.
    private var manageLabelsRowTogglesShown by mutableStateOf(true)
    internal var manageLabelsExportOpen by mutableStateOf(false)

    private fun manageLabelsControllerFor(
        data: String,
        onEditLabel: (labelEditPayload: String) -> Unit,
        onResult: (ManageLabelsResult) -> Unit,
    ): ManageLabelsController {
        manageLabelsSession?.let { (key, existing) -> if (key == data) return existing.controller }

        // Restore the absent parent request with this Activity's navigation bindings before results can arrive.
        // Only while the saved visit's entry is on the stack under the label manager: a list the user has left asks
        // nothing. Its own arm re-points the pick callback when it is composed (BookmarksSession.onSelectBookmark).
        val saved = restoredBookmarks
        val savedFilter = saved?.filter
        val bookmarksEntry = navController?.currentBackStack?.value?.lastOrNull {
            it.destination.route == NavRoutes.BOOKMARKS_PATTERN && it.id == saved?.listEntryId
        }
        if (bookmarksSession == null && savedFilter != null && bookmarksEntry != null) {
            bookmarksControllerFor(bookmarksEntry, savedFilter,
                { result -> navController?.let { nav -> bookmarkResults?.deliver(nav, bookmarksEntry, result) } },
                { payload -> navController?.navigate(NavRoutes.manageLabels(payload)) },
            )
        }
        val restored = restoredBookmarks?.takeIf { it.managerKey == data }
        val parsed = ManageLabelsContract.ManageLabelsData.fromJSON(data)
        val session = ManageLabelsSession(
            data = parsed,
            labelsById = mutableMapOf(),
            writes = ManageLabelsWrites(bookmarkControl, appScope, barrier = { orderedLauncher.join("workspace") }),
        )
        restored?.let {
            session.labelsById.putAll(it.labels.associateBy { label -> label.id.toString() })
            session.pendingEdit = it.pendingLabel?.let { label -> PendingLabelEdit(label, it.pendingLabelIsNew) }
        }
        // labelsById is filled by the controller's own initial label load (on the host scope, so on
        // Main), from the same entities its rows are built from. An entry an editor round trip already
        // put there wins over the loaded copy.
        val sessionService = object : ManageLabelsService by manageLabelsService {
            override suspend fun assignableLabels(): List<LabelItem> {
                val all = withContext(Dispatchers.IO) { bookmarkControl.assignableLabels() }
                all.forEach { session.labelsById.getOrPut(it.id.toString()) { it } }
                return all.assignableLabelItems(withContext(Dispatchers.IO) { bookmarkControl.addonLabelModuleNames() })
            }
        }
        // Only STUDYPAD reads the active window: other modes are opened from hosts whose window repository may not
        // be initialised (e.g. a host started on backup), where activeWindow throws.
        val highlightId = if (parsed.mode == ManageLabelsContract.Mode.STUDYPAD) {
            (windowControl.activeWindowPageManager.currentPage.key as? StudyPadKey)?.label?.id?.toString()
        } else null
        session.controller = ManageLabelsController(
            mode = ManageLabelsMapper.toMode(parsed.mode),
            service = sessionService,
            scope = shell.hostScope,
            initialSelected = ManageLabelsMapper.seedSelected(parsed),
            initialAutoAssign = ManageLabelsMapper.seedAutoAssign(parsed),
            initialAutoAssignPrimary = ManageLabelsMapper.seedAutoAssignPrimary(parsed),
            initialBookmarkPrimary = ManageLabelsMapper.seedBookmarkPrimary(parsed),
            highlightLabelId = highlightId,
            // Classic launched an Intent here; the payload is built the same way and the GRAPH turns
            // it into a destination. A label that cannot be resolved navigates nowhere, exactly as
            // classic's `?: return` did.
            onEditLabel = { id -> shell.hostScope.launch { buildLabelEditPayload(session, id)?.let(onEditLabel) } },
            onSelectStudyPad = { id, entryId -> shell.hostScope.launch { selectStudyPad(session, id, entryId, onResult) } },
            onSave = { saveManageLabelsAndExit(session, onResult) },
            onReset = { resetManageLabels(session, onResult) },
            restored = restored?.manager?.toSnapshot(),
        )
        manageLabelsSession = data to session
        return session.controller
    }

    /**
     * Classic `ManageLabelsComposeActivity.onEditLabel` (`:439-497`) up to the point it built the
     * Intent: everything that decides WHAT the editor opens on. Returns the `LabelEditContract
     * .LabelData` JSON the `bookmarks/labelEdit` route carries, or null when the label cannot be
     * resolved (classic's bare `return`).
     */
    private suspend fun buildLabelEditPayload(session: ManageLabelsSession, id: String?): String? {
        val controller = session.controller
        val isNew = id == null
        val label: BookmarkEntities.Label = if (id != null) {
            session.labelsById[id] ?: bookmarkControl.labelById(IdType(id)) ?: return null
        } else {
            BookmarkEntities.Label(new = true).apply { color = manageLabelsService.randomColorArgb() }
        }
        // A new label opened from the toolbar + with no live query must arrive with a real,
        // editable, unique name, or the return path below discards it silently (round 17b).
        val suggestedName = if (isNew) {
            controller.searchText.value.trim().ifBlank {
                defaultLabelName(
                    existing = session.labelsById.values.mapTo(mutableSetOf()) { it.displayName },
                    format = strings.newLabelDefaultName,
                )
            }
        } else {
            null
        }

        // F97 (fix batch 3 §2.3.1): a hide list does not know its workspace, so its editor gets none --
        // no override is read, none is returned, and applyLabelEditResult's override write is skipped.
        val workspaceContext = ManageLabelsMapper.labelEditHasWorkspaceContext(session.data.mode)
        val workspaceOverride = if (!workspaceContext) null else {
            val workspaceId = windowControl.windowRepository.id
            val workspaceDao = DatabaseContainer.instance.workspaceDb.workspaceDao()
            val existingOverrides = if (!isNew) workspaceDao.labelOverrides(workspaceId) else emptyList()
            existingOverrides.find { it.labelId == label.id } ?: WorkspaceEntities.WorkspaceLabelOverride(
                workspaceId = workspaceId,
                labelId = label.id,
            )
        }

        val labelData = LabelEditContract.LabelData(
            isAssigning = session.data.mode == ManageLabelsContract.Mode.ASSIGN,
            label = label,
            isAutoAssign = controller.resultAutoAssign().contains(label.id.toString()),
            isAutoAssignPrimary = controller.resultAutoAssignPrimary() == label.id.toString(),
            isThisBookmarkPrimary = controller.resultBookmarkPrimary() == label.id.toString(),
            isThisBookmarkSelected = controller.resultSelected().contains(label.id.toString()),
            suggestedName = suggestedName,
            workspaceOverride = workspaceOverride,
            hasWorkspaceContext = workspaceContext,
            thisBookmarkPrimaryApplies = session.data.bookmarkPrimaryApplies,
            addonModuleName = if (isNew) null else bookmarkControl.addonModuleOfLabel(label.id)?.let(bookmarkControl::addonModuleName),
        )
        if (isNew) {
            ManageLabelsMapper.newLabelPresets(session.data.mode).let {
                labelData.isThisBookmarkSelected = it.thisBookmarkSelected
                labelData.isThisBookmarkPrimary = it.thisBookmarkPrimary
                labelData.isAutoAssign = it.autoAssign
                labelData.isAutoAssignPrimary = it.autoAssignPrimary
            }
        }

        session.pendingEdit = PendingLabelEdit(label, isNew)
        return labelData.toJSON()
    }

    /**
     * Classic's `editLabel` continuation (`ManageLabelsComposeActivity.kt:499-551`), field for
     * field, with `awaitIntent`'s `ActivityResult` replaced by the channel's [NavLabelEditResult] —
     * `Cancelled` IS classic's `RESULT_CANCELED`, and `Saved` carries the same `"data"` JSON its
     * `"data"` extra did, including a delete expressed as `delete`/`deleteOrphanedBookmarks` flags
     * on the payload.
     *
     * Called from the `MANAGE_LABELS_PATTERN` arm's `LaunchedEffect` over
     * `BookmarkNavDeps.labelEditResults`. Reads the session rather than taking the controller as a
     * parameter: the reconciliation needs `labelsById` and the in-flight [PendingLabelEdit] too, and
     * those live together or not at all.
     */
    private fun applyLabelEditResult(result: NavLabelEditResult) {
        val session = manageLabelsSession?.second ?: return
        val pending = session.pendingEdit ?: return
        session.pendingEdit = null
        val label = pending.label
        val controller = session.controller

        if (result !is NavLabelEditResult.Saved) return

        val newLabelData = LabelEditContract.LabelData.fromJSON(result.data)

        // A name the user deliberately cleared is still not a label.
        if (newLabelData.label.name.isEmpty() && pending.isNew) return

        if (newLabelData.delete) {
            session.labelsById.remove(label.id.toString())
            controller.applyLabelDeleted(label.id.toString(), newLabelData.deleteOrphanedBookmarks)
        } else {
            val updatedLabel = newLabelData.label
            session.labelsById[updatedLabel.id.toString()] = updatedLabel

            // All four applied unconditionally, as classic did (`ManageLabels.kt:614-634`): the
            // three non-ASSIGN checkboxes are hidden on the editor, so their round-tripped values
            // are unchanged from the seeds and passing them is behaviourally identical.
            controller.applyLabelChanged(
                item = updatedLabel.toLabelItem(),
                selectedFlag = newLabelData.isThisBookmarkSelected,
                autoAssignFlag = newLabelData.isAutoAssign,
                bookmarkPrimaryFlag = newLabelData.isThisBookmarkPrimary,
                autoAssignPrimaryFlag = newLabelData.isAutoAssignPrimary,
            )

            // SU-14 D5: a label that already exists in Room (`!updatedLabel.new`: judged on the entity,
            // not on this edit, because a label created during this visit is still `new` on its second
            // OK) is written the moment the editor's OK arrives, not only at the manager's exit
            // (saveManageLabelsAndExit), so a process kill while the user is still on the list cannot
            // lose an edit the list already shows. The exit write stays (idempotent update). A label
            // that is still new stays staged: it is inserted, and its temporary id remapped, at exit.
            // `insertOrUpdateLabel` emits LabelUpserted itself, so it replaces `notifyLabelChanged`;
            // with an override it runs AFTER the override write, keeping override-before-notification.
            val earlyWrite = !updatedLabel.new

            // Workspace override (classic `ManageLabels.kt:637-649`).
            val returnedOverride = newLabelData.workspaceOverride
            if (returnedOverride != null) {
                val dao = DatabaseContainer.instance.workspaceDb.workspaceDao()
                orderedLauncher.launch("workspace") {
                    if (returnedOverride.hasOverride) {
                        dao.insertOrUpdateLabelOverride(returnedOverride)
                    } else {
                        dao.deleteLabelOverride(returnedOverride.workspaceId, returnedOverride.labelId)
                    }
                    if (earlyWrite) saveLabelReportingReadOnly(updatedLabel)
                    else bookmarkControl.notifyLabelChanged(updatedLabel)
                    controller.refresh() // Re-derive the indicator after persistence.
                }
            } else if (earlyWrite) {
                orderedLauncher.launch("workspace") { saveLabelReportingReadOnly(updatedLabel) }
            }
        }
    }

    /** Saves [label]; a refused write to add-on content is told to the user, never a silent no-op. */
    private suspend fun saveLabelReportingReadOnly(label: BookmarkEntities.Label) {
        try {
            bookmarkControl.insertOrUpdateLabel(label)
        } catch (e: AddonReadOnlyException) {
            bookmarkControl.reportAddonReadOnly(e)
        }
    }

    /**
     * Classic `onSelectStudyPad` (`:557-569`): point the active window at the StudyPad, then leave
     * the way every other exit leaves.
     */
    private suspend fun selectStudyPad(
        session: ManageLabelsSession,
        id: String,
        firstMatchEntryId: String?,
        onResult: (ManageLabelsResult) -> Unit,
    ) {
        val label = session.labelsById[id] ?: bookmarkControl.labelById(IdType(id)) ?: return
        try {
            windowControl.activeWindowPageManager.setCurrentDocumentAndKey(
                fakeBookFactory.journalDocument,
                StudyPadKey(label, entryId = firstMatchEntryId?.let { IdType(it) }),
            )
        } catch (e: Exception) {
            Log.e(TAG_MANAGE_LABELS, "Error on attempt to show journal", e)
            userNotifier.showError(strings.errorOccurred, e)
        }
        saveManageLabelsAndExit(session, onResult)
    }

    /**
     * Classic `saveAndExit` (`ManageLabelsComposeActivity.kt:573-637`), with `setResult`/`finish()`
     * replaced by the channel delivery — which is the whole of the change, because every line of the
     * rest is Room work.
     *
     * That includes classic's `labels_list_search_mode` write (`:576-578`), which stays HERE rather
     * than moving into the arm: every exit this screen has routes through `controller.save()` and so
     * through this function — the up-arrow, Back, and `selectStudyPad`, which ends by calling it —
     * so there is no exit an exit-time write can miss. Only the READ half is a deps lambda, because
     * only the seeding happens inside the arm's composition.
     */
    private fun saveManageLabelsAndExit(
        session: ManageLabelsSession,
        onResult: (ManageLabelsResult) -> Unit,
    ) {
        // Already saving (a second Save tap or a StudyPad pick): leave the running save alone.
        if (session.writes.isStarted) return
        val controller = session.controller

        val deletedIds = controller.resultDeleted()
        val orphanedIds = controller.resultDeletedWithOrphaned()
        val withoutOrphaned = deletedIds.filterNot { orphanedIds.contains(it) }.map { IdType(it) }
        val withOrphaned = orphanedIds.map { IdType(it) }

        val changedIds = controller.resultChanged()
        val toSave = changedIds.filterNot { deletedIds.contains(it) }.mapNotNull { session.labelsById[it] }

        // The list's quick favourite-toggle only flips the controller's own LabelItem copy, so
        // re-apply the controller's current favourite onto the entity before persisting.
        val currentFavourites = controller.currentLabelItems().associate { it.id to it.favourite }
        toSave.forEach { label -> currentFavourites[label.id.toString()]?.let { label.favourite = it } }

        // The writes must land even if this screen is closed right away (app scope); the result is
        // delivered only after they have, on the host's own scope. A second Save (or a StudyPad pick)
        // while they are running is ignored: it would write every new label again and deliver twice.
        val writes = session.writes.start(withoutOrphaned, withOrphaned, toSave) ?: return

        // Classic `ManageLabelsComposeActivity.kt:576-578` (itself classic `ManageLabels`'
        // saveFilteringSettings): STUDYPAD only, because it is the only mode with a content search.
        if (session.data.mode == ManageLabelsContract.Mode.STUDYPAD) {
            appSettings.setInt(MANAGE_LABELS_SEARCH_MODE_KEY, controller.searchMode.value.ordinal)
        }

        shell.hostScope.launch {
            // A failed write was already logged by the app scope's handler; stay on the screen.
            val idRemap = try { writes.await() } catch (e: Exception) { session.onSaveFailed(); return@launch }

            fun remapSet(ids: Set<String>) = ids.map { idRemap[it] ?: it }.toSet()
            fun remapId(id: String?) = id?.let { idRemap[it] ?: it }

            ManageLabelsMapper.applyResult(
                data = session.data,
                selected = remapSet(controller.resultSelected()),
                autoAssign = remapSet(controller.resultAutoAssign()),
                changed = remapSet(controller.resultChanged()),
                deleted = controller.resultDeleted(),
                deletedWithOrphaned = controller.resultDeletedWithOrphaned(),
                autoAssignPrimary = remapId(controller.resultAutoAssignPrimary()),
                bookmarkPrimary = remapId(controller.resultBookmarkPrimary()),
            )

            deliverManageLabelsResult(session, onResult)
        }
    }

    /**
     * Classic `reset` (`ManageLabelsComposeActivity.kt:656-674`), minus the confirmation: the
     * question ("Do you want to remove all auto-assign labels..." / "...reset setting for hiding...")
     * now lives in `ManageLabelsController.dialog` (Task 13), and this runs only once the
     * controller's own `confirmDialog()` has confirmed it. Unchanged otherwise: WORKSPACE clears the
     * auto-assign set IN PLACE and stays on the list, HIDELABELS flips the payload's `reset` flag and
     * leaves — the same `"data"` extra, because [ManageLabelsMapper.applyReset] sets a FIELD rather
     * than producing a second result shape.
     */
    private fun resetManageLabels(
        session: ManageLabelsSession,
        onResult: (ManageLabelsResult) -> Unit,
    ) {
        when (session.data.mode) {
            ManageLabelsContract.Mode.WORKSPACE -> session.controller.clearAutoAssign()
            ManageLabelsContract.Mode.HIDELABELS -> {
                ManageLabelsMapper.applyReset(session.data)
                deliverManageLabelsResult(session, onResult)
            }
            else -> throw RuntimeException("Illegal value")
        }
    }

    /**
     * The ONE place the label manager leaves. Drops the memoised session first, so that a re-entry
     * (from `Bookmarks`, once that destination exists) builds a fresh controller from a fresh
     * payload rather than resuming a finished one — see [manageLabelsSession].
     *
     * Only [session]'s own memo is dropped (#4073 follow-up): a second Reset from a screen that is already fading
     * out, or a delivery after async writes, may arrive after the memo was cleared or after the user re-entered the
     * label manager. Its delivery is then dropped by the result channel (and logged there), and it must not clear the
     * newer visit's controller or sheets either. `internal` for `BookmarkHostTest`.
     */
    internal fun deliverManageLabelsResult(
        session: ManageLabelsSession,
        onResult: (ManageLabelsResult) -> Unit,
    ) {
        if (manageLabelsSession?.second === session) {
            manageLabelsSession = null
            restoredBookmarks = restoredBookmarks?.copy(
                managerKey = null, manager = null, labels = emptyList(), pendingLabel = null, pendingLabelIsNew = false,
            )
            manageLabelsHelpOpen = false
            manageLabelsExportOpen = false
        }
        onResult(ManageLabelsResult(session.data.toJSON()))
    }

    /**
     * Classic `importStudyPads` (`:308-313`): InstallZip, then a controller refresh. Slice 8 D2: InstallZip is a
     * destination of this host, answered through [openInstallZip] -- never `awaitIntent` (M5).
     */
    private fun importStudyPads(controller: ManageLabelsController) {
        openInstallZip(null, emptyList()) { shell.hostScope.launch(Dispatchers.Main) { controller.refresh() } }
    }

    /**
     * The New (+) icon, in both the normal bar's [ManageLabelsActions] and the search bar's
     * `searchActions` slot — see the arm's comment at that call site for why the search bar needs its
     * own copy. Verbatim from classic (`:334-343`).
     */
    @Composable
    private fun RowScope.NewLabelIcon(onClick: () -> Unit) {
        IconButton(onClick = onClick) {
            icons.ActionIcon(BookmarkActionIcon.NEW, strings.newItem, Modifier.size(AbActionIconSize))
        }
    }

    /**
     * The label manager's top-bar actions, verbatim from classic `ManageLabelsComposeActivity
     * .ManageLabelsActions` (`:345-435`) — including every comment's worth of reasoning about which
     * rows are mode-gated and which icons deliberately differ from classic's XML menu.
     *
     * Takes the whole controller rather than five callbacks: it reads `mode` and `styleTagsVisible`
     * off it as well as commanding it, and classic read them the same way (off the Activity's own
     * `controller` field). The two rows that are NOT controller commands — help and export — flip
     * host state instead, because both raise sheets that are rendered host-level; see
     * [manageLabelsHelpOpen].
     */
    @Composable
    private fun RowScope.ManageLabelsActions(controller: ManageLabelsController) {
        IconButton(onClick = controller::openSearch) {
            icons.ActionIcon(BookmarkActionIcon.SEARCH, strings.search, Modifier.size(AbActionIconSize))
        }
        NewLabelIcon(onClick = { controller.newLabel() })
        val styleTagsVisible by controller.styleTagsVisible.collectAsState()
        AbOverflowMenu(contentDescription = null) { close ->
            AbMenuItem(
                text = strings.help,
                onClick = { close(); manageLabelsHelpOpen = true },
                icon = { icons.ActionIcon(BookmarkActionIcon.HELP, null, Modifier) },
            )
            if (controller.mode.hasReOrderButton) {
                AbMenuItem(
                    text = strings.reorder,
                    onClick = { close(); controller.reOrder() },
                    icon = { icons.ActionIcon(BookmarkActionIcon.REORDER, null, Modifier) },
                )
            }
            if (controller.mode.styleTagsShown) {
                AbMenuItem(
                    text = strings.showStyleExamples,
                    onClick = { close(); controller.toggleStyleTags() },
                    checkable = true,
                    checked = styleTagsVisible,
                    icon = { icons.ActionIcon(BookmarkActionIcon.STYLE_EXAMPLES, null, Modifier) },
                )
            }
            if (controller.mode.hasResetButton) {
                AbMenuItem(
                    // Two different actions, two different labels (round 17b): WORKSPACE clears the
                    // auto-assign set and stays; HIDELABELS reverts to the inherited value and leaves.
                    text = if (controller.mode == ManageLabelsMode.WORKSPACE) {
                        strings.clearAutoAssignLabels
                    } else {
                        strings.resetGeneric
                    },
                    onClick = { close(); controller.reset() },
                    icon = { icons.ActionIcon(BookmarkActionIcon.UNDO, null, Modifier) },
                )
            }
            // Export/import StudyPads: visible in ALL modes (classic onCreateOptionsMenu parity).
            AbMenuItem(
                text = strings.exportSomething(strings.studyPadsLabel),
                onClick = { close(); manageLabelsExportOpen = true },
                icon = { icons.ActionIcon(BookmarkActionIcon.EXPORT, null, Modifier) },
            )
            AbMenuItem(
                text = strings.importItems(strings.studyPadsLabel),
                onClick = { close(); importStudyPads(controller) },
                icon = { icons.ActionIcon(BookmarkActionIcon.IMPORT, null, Modifier) },
            )
        }
    }

    // --- LabelEdit host baggage ---------------------------------------------------------------
    // Ported from LabelEditComposeActivity (which a later task deletes): the icon renderer, the top-bar
    // actions, the delete confirmations, the discard-changes dialog and the export-destination chooser.
    // Every one of them is here rather than in `BookmarkNavGraph.kt` because it ends in a platform call
    // `commonMain` has no equivalent for, now behind [LabelIcons], [StudyPadExportPlatform] and
    // [BookmarkHostPlatform].

    /**
     * Non-null while the "Export to where?" chooser is awaiting an answer — rendered as an
     * [AbActionSheet] in [Overlays], so the export (via `BackupControl.saveOrShare`) skips its own
     * platform `AlertDialog` and awaits this one instead. Verbatim from
     * classic `LabelEditComposeActivity.kt:89-95`, including the `finally` that clears the field and
     * so closes the sheet.
     */
    internal var destinationRequest: CompletableDeferred<SaveOrShare?>? by mutableStateOf(null)

    /** The save row's label: "Save to Files" on Apple platforms, "Phone storage" on Android. */
    internal fun saveDestinationLabel(): String =
        if (deliveryDestinations() == net.bible.sharedcore.platform.files.DeliveryDestinations.SHARE_AND_FILES)
            strings.backupSaveToFiles else strings.backupPhoneStorage

    /**
     * Asks "save or share?" through the host-level sheet in [Overlays]. Also the chooser of the My Documents page
     * export, which still lives in the activity.
     */
    suspend fun askDestination(): SaveOrShare? {
        // A platform with only a save dialog has nothing to ask (#4027); the sheet below is never raised there.
        if (deliveryDestinations() == net.bible.sharedcore.platform.files.DeliveryDestinations.SAVE_ONLY) return SaveOrShare.SAVE
        val deferred = CompletableDeferred<SaveOrShare?>()
        destinationRequest = deferred
        return try { deferred.await() } finally { destinationRequest = null }
    }

    /**
     * Builds the label editor's controller for one back-stack entry, AND collapses its three
     * outcomes onto [NavLabelEditResult]'s two.
     *
     * The collapse is classic `onFinish` (`LabelEditComposeActivity.kt:234-247`) with `setResult` +
     * `finish()` replaced by `onResult`, and nothing else changed:
     * - [ControllerLabelEditResult.Save] → [NavLabelEditResult.Saved] carrying the updated payload's
     *   JSON, which is exactly what `finishWithData` put in the `"data"` extra.
     * - [ControllerLabelEditResult.Delete] → also [NavLabelEditResult.Saved], because classic's
     *   `Delete` arm ALSO ended at `finishWithData`. It is not a third result shape: it sets
     *   `delete`/`deleteOrphanedBookmarks` on the payload first and then returns the same extra, so
     *   a completed delete IS a saved `LabelData` whose own `delete` flag is set. Collapsing it any
     *   other way would change the contract `ManageLabels` reads back.
     * - [ControllerLabelEditResult.Cancel] → [NavLabelEditResult.Cancelled], classic's bare
     *   `setResult(RESULT_CANCELED)` with no `"data"` extra at all.
     *
     * It stays here rather than in the graph because every line of it needs `LabelEditMapper` and
     * `LabelEditContract.LabelData`, types that embed Room entities and cannot cross into
     * the graph's `commonMain`. [data] is parsed ONCE per controller, not per outcome: the `Delete` arm mutates
     * that instance exactly as classic mutated its `lateinit var data` field.
     */
    private fun labelEditControllerFor(
        data: String,
        onResult: (NavLabelEditResult) -> Unit,
    ): LabelEditController {
        val labelData = LabelEditContract.LabelData.fromJSON(data)
        // The saved draft knows nothing of the add-on marking, which is part of the payload.
        val restoredDraft = restoredBookmarks?.takeIf { it.editorKey == data }?.editorDraft?.toState()
            ?.copy(addonModule = labelData.addonModuleName)
        return LabelEditController(
            LabelEditMapper.toState(labelData),
            labelEditService,
            shell.hostScope,
            restoredDraft,
        ) { result ->
            labelEditSession = null
            restoredBookmarks = restoredBookmarks?.copy(editorKey = null, editorDraft = null)
            when (result) {
                is ControllerLabelEditResult.Save ->
                    onResult(NavLabelEditResult.Saved(LabelEditMapper.applyToData(labelData, result.state).toJSON()))
                is ControllerLabelEditResult.Delete -> {
                    labelData.delete = true
                    labelData.deleteOrphanedBookmarks = result.deleteOrphaned
                    onResult(NavLabelEditResult.Saved(LabelEditMapper.applyToData(labelData, result.state).toJSON()))
                }
                ControllerLabelEditResult.Cancel -> onResult(NavLabelEditResult.Cancelled)
                is ControllerLabelEditResult.Copied -> {
                    // The editable copy is a new label: the open list reloads, then the editor closes unsaved.
                    shell.hostScope.launch {
                        manageLabelsSession?.second?.controller?.reloadLabels()
                        UserMessages.toast(strings.addonLabelCopied(result.name))
                    }
                    // Unsaved editor changes (the favourite toggle) are saved first, never silently dropped.
                    val unsaved = result.unsavedState
                    if (unsaved == null) onResult(NavLabelEditResult.Cancelled)
                    else onResult(NavLabelEditResult.Saved(LabelEditMapper.applyToData(labelData, unsaved).toJSON()))
                }
            }
        }.also { labelEditSession = data to it }
    }

    /**
     * Classic `shareLabel` (`LabelEditComposeActivity.kt:227-232`): applies the pending (unsaved)
     * edits onto the payload before exporting, so the exported StudyPad matches what is on screen.
     * Takes the route's [data] and the live [state] instead of reading two Activity fields — the
     * editor's payload and controller belong to a back-stack entry now, not to this host.
     */
    private fun shareLabel(data: String, state: LabelEditState) {
        val current = LabelEditMapper.applyToData(LabelEditContract.LabelData.fromJSON(data), state)
        shell.hostScope.launch {
            studyPadExport.export(listOf(current.label), ::askDestination)
        }
    }

    /**
     * The label editor's top-bar actions, verbatim from classic `LabelEditComposeActivity
     * .LabelEditActions` (`:158-183`). [onSave] and [onDelete] are the GRAPH-owned controller's, so
     * they arrive as parameters; [data] and [state] are the two halves [shareLabel] needs.
     */
    @Composable
    private fun RowScope.LabelEditActions(
        data: String,
        state: LabelEditState,
        onSave: () -> Unit,
        onDelete: () -> Unit,
    ) {
        IconButton(onClick = onSave) {
            icons.ActionIcon(BookmarkActionIcon.CHECK, strings.okay, Modifier.size(AbActionIconSize))
        }
        if (state.deleteVisible) {
            IconButton(onClick = onDelete) {
                icons.ActionIcon(BookmarkActionIcon.DELETE, strings.deleteLabel, Modifier.size(AbActionIconSize))
            }
        }
        // An add-on StudyPad is not exported: its rows belong to the module and import nowhere else.
        if (!state.isAddon) AbOverflowMenu(contentDescription = null) { close ->
            AbMenuItem(
                text = strings.export,
                onClick = { close(); shareLabel(data, state) },
                icon = { icons.ShareIcon() },
            )
        }
    }

    /**
     * Classic `DeletePromptDialog` (`LabelEditComposeActivity.kt:190-224`), with the controller's
     * two calls hoisted into [onConfirm]/[onDismiss] parameters. [labelName] comes from the LIVE
     * controller state (not the route payload's name, which `LabelEditMapper.applyToData` only syncs
     * at save/delete/share time) — otherwise a name typed but not yet saved would show stale here.
     *
     * This member only resolves strings and hands them to the top-level [LabelEditDeletePromptContent],
     * which does the actual rendering and is driven directly by a compose-ui test.
     */
    @Composable
    private fun LabelEditDeletePrompt(
        prompt: DeletePrompt,
        labelName: String,
        onConfirm: (deleteOrphaned: Boolean) -> Unit,
        onDismiss: () -> Unit,
    ) {
        LabelEditDeletePromptContent(
            prompt = prompt,
            lead = strings.dialogLabelDeleteLead(labelName),
            detail = when (prompt) {
                is DeletePrompt.Orphaned -> strings.dialogLabelDeleteOrphansDetail(prompt.count)
                DeletePrompt.Confirm -> strings.dialogLabelDeleteDetail
            },
            deleteBothLabel = (prompt as? DeletePrompt.Orphaned)?.let { strings.dialogLabelDeleteBoth(it.count) },
            deleteBothConsequence = strings.dialogLabelDeleteBothConsequence,
            deleteOnlyLabel = strings.deleteLabelOnly,
            deleteOnlyConsequence = strings.dialogLabelDeleteOnlyConsequence,
            cancelLabel = strings.cancel,
            confirmLabel = strings.delete,
            onConfirm = onConfirm,
            onDismiss = onDismiss,
        )
    }

    // --- Overlays ------------------------------------------------------------------------------

    /**
     * Host-level collectors and sheets of the bookmark cluster, outside the NavHost; composed by
     * `AppHosts.Overlays`.
     */
    @Composable
    fun Overlays() {
        // CR-5: the bookmark list's claim on a label-manager answer. Host-level, outside the
        // NavHost, for InstallZipHost.Overlays' reason: the arm that asked is disposed while
        // the label manager is on top, and the settings arm (which shares this channel) may be
        // the resumed destination when the answer arrives. An arm-local consume would miss it,
        // leave it pending, and apply it stale the next time the list composed.
        BookmarksManageLabelsCollector()

        // Read unconditionally (snapshot state), for the reason the comment below spells out.
        labelAssignSheets.current?.let { request -> key(request) { LabelAssignSheetHost(request) } }

        // Host-level, deliberately OUTSIDE the NavHost: the export runs in the host scope
        // and outlives the destination that started it, so a chooser scoped
        // to that destination's composition could be disposed mid-await and leave the
        // export hanging on a deferred nobody can complete. Verbatim from classic
        // `LabelEditComposeActivity.kt:128-153`, including the no-Cancel-row shape (round
        // 14a G2.9): dismissing IS "chose nothing", completing with null.
        // The label manager's help dialog and StudyPad-export multiselect, host-level for
        // `destinationRequest`'s reason above and for one of their own: both are raised from
        // the ManageLabels top-bar overflow, which is a `RowScope` slot inside the nav
        // graph's top app bar — a sheet composed there would be a child of the bar's own
        // layout.
        //
        // ORDER IS LOAD-BEARING, and this is the correction of a justification that used to
        // stand here claiming the opposite. The two booleans are read UNCONDITIONALLY, with
        // the plain-field [manageLabelsSession] looked up INSIDE each branch — never the
        // other way round. `manageLabelsSession` is NOT snapshot state, so a scope that can
        // only reach the booleans through a `?.let` on it registers no dependency on them
        // whenever the field is null at the moment this lambda composes. This lambda
        // composes ONCE per Activity (NavHost's own recompositions do not invalidate it),
        // and when the host is launched on `bookmarks` and the user navigates to the label
        // manager from there (`MenuCommandHandler.kt:207`), the field IS null then — so the
        // overflow's Help and Export StudyPads items would flip a boolean nobody observes
        // and open nothing. Reading the state first makes the subscription unconditional;
        // the plain-field read inside is safe because it runs only when a boolean is true,
        // and only a LIVE ManageLabels destination's overflow can make one true.
        // `ManageLabelsOverflowSubscriptionTest` proves both halves — do not re-nest these.
        if (manageLabelsHelpOpen) {
            manageLabelsSession?.second?.let { session ->
                ManageLabelsHelpDialog(
                    mode = session.controller.mode,
                    rowTogglesShown = manageLabelsRowTogglesShown,
                    title = manageLabelsTitle(session.data.mode),
                    // Classic showed this only for WORKSPACE and HIDE, the two scoped
                    // settings (`ManageLabelsComposeActivity.kt:254-263`).
                    scopeSentence = if (
                        session.controller.mode == ManageLabelsMode.WORKSPACE ||
                        session.controller.mode == ManageLabelsMode.HIDELABELS
                    ) {
                        strings.settingScope(
                            if (session.data.isWindow) strings.settingScopeWindow else strings.settingScopeWorkspace,
                        )
                    } else null,
                    // STUDYPAD keeps its own guide page; the other three modes use the
                    // Labels & highlights one. Don't collapse this to one topic.
                    helpTopic = if (session.controller.mode == ManageLabelsMode.STUDYPAD) DocsLink.STUDY_PADS
                    else DocsLink.LABELS,
                    onDismiss = { manageLabelsHelpOpen = false },
                )
            }
        }

        // Classic `ManageLabelsComposeActivity.kt:218-248` (the export_studypads menu
        // handler): a multiselect over every assignable label, then the export for
        // the chosen ones. The `manageLabelsSession != null` half keeps the old gate ("only
        // while a label manager is live") without putting the session read in FRONT of the
        // boolean — see the note above; `&&` short-circuits left to right, so the state is
        // still read on every composition of this scope.
        if (manageLabelsExportOpen && manageLabelsSession != null) {
            val loadedExportableLabels by produceState<List<BookmarkEntities.Label>?>(null, manageLabelsExportOpen) { value = bookmarkControl.assignableLabels() }
            // Not shown until the list has loaded, so it never opens with an empty option list.
            val exportableLabels = loadedExportableLabels
            if (exportableLabels != null) AbMultiSelectSheet(
                open = true,
                title = strings.exportSomething(strings.studyPadsLabel),
                options = exportableLabels,
                selectedIds = emptyList(),
                idOf = { it.id.toString() },
                labelOf = { it.displayName },
                confirmText = strings.okay,
                dismissText = strings.cancel,
                onConfirm = { ids ->
                    manageLabelsExportOpen = false
                    val selected = exportableLabels.filter { ids.contains(it.id.toString()) }
                    if (selected.isNotEmpty()) {
                        shell.hostScope.launch(Dispatchers.Main) {
                            studyPadExport.export(selected, ::askDestination)
                        }
                    }
                },
                onDismiss = { manageLabelsExportOpen = false },
                selectAllText = strings.selectAll,
                selectNoneText = strings.selectNone,
            )
        }

        destinationRequest?.let { req ->
            AbActionSheet(
                open = true,
                title = strings.exportDestinationTitle,
                message = strings.exportDestinationMessage,
                onDismiss = { req.complete(null) },
            ) {
                AbActionSheetRow(
                    label = strings.shareLabel,
                    onClick = { req.complete(SaveOrShare.SHARE) },
                    icon = { icons.ShareIcon() },
                )
                AbActionSheetRow(
                    label = saveDestinationLabel(),
                    onClick = { req.complete(SaveOrShare.SAVE) },
                    icon = { icons.SaveIcon() },
                )
            }
        }
    }

    /**
     * The open assign sheet's behaviour ([LabelAssignSheetSession]), or null while none is open. Built when the
     * sheet is first composed; host tests drive the sheet through it.
     */
    var assignSheet: LabelAssignSheetSession? by mutableStateOf(null)
        private set

    /**
     * The [LabelAssignSheetSession] for [request]. Its controller is the full screen's own (the host memo
     * [manageLabelsControllerFor], ASSIGN mode), and a close that saves goes through the same
     * [saveManageLabelsAndExit], so the answer is the result payload the full screen would deliver.
     * New (+) and a row's long press open the full-screen label editor ([NavRoutes.labelEdit]) over the screen the
     * sheet was opened on; its answer comes back through [labelEditResults] ([LabelAssignSheetHost] collects it)
     * and is applied by [applyLabelEditResult], exactly as the full-screen list applies it.
     */
    private fun assignSheetSessionFor(request: LabelAssignSheetRequests.Request): AssignSheetBinding {
        lateinit var sheet: LabelAssignSheetSession
        // A memo for the same payload belongs to an earlier sheet whose requester was cancelled while its save ran:
        // reusing it would keep that sheet's answer callback. Its save still finishes on its own session.
        if (manageLabelsSession?.first == request.data) manageLabelsSession = null
        val controller = manageLabelsControllerFor(
            request.data,
            // The sheet opens the editor itself (startEditor below), so it can tell when that fails.
            onEditLabel = {},
            onResult = { result -> sheet.onSaved(result.data) },
        )
        val session = manageLabelsSession?.second?.takeIf { it.controller === controller }
        session?.forAssignSheet = true
        lateinit var binding: AssignSheetBinding
        /** This sheet is still the open request and still waiting for its editor. */
        fun stillEditing() = sheet.phase == LabelAssignSheetSession.Phase.EDITING && labelAssignSheets.current === request
        sheet = LabelAssignSheetSession(
            request = request,
            hasChanges = controller::hasChanges,
            save = controller::save,
            startEditor = { id ->
                shell.hostScope.launch {
                    val nav = navController
                    val entry = try {
                        val payload = session?.let { buildLabelEditPayload(it, id) }
                        when {
                            // Cancelled or replaced while the payload was built: open nothing for a sheet that is gone.
                            !stillEditing() -> { session?.pendingEdit = null; return@launch }
                            payload == null || nav == null -> null
                            else -> {
                                labelEditResults?.consume() // a stale answer must not be taken for this editor's
                                nav.navigate(NavRoutes.labelEdit(payload))
                                nav.currentBackStackEntry
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG_MANAGE_LABELS, "Could not open the label editor from the assign sheet", e)
                        null
                    }
                    if (entry == null || nav == null) { sheet.onEditorFailed(); return@launch }
                    binding.editorEntry = entry
                    // The editor's answer is published before its entry is popped, and LabelAssignSheetHost takes it.
                    // An entry popped with no answer (iOS/desktop openReading pops to the reading route) would leave
                    // the sheet EDITING and every later request waiting on labelAssignRequests: end it as a cancel.
                    nav.awaitEntryGone(entry.id)
                    if (binding.editorEntry === entry) binding.editorEntry = null
                    if (stillEditing() && labelEditResults?.pending?.value == null) {
                        dropLabelEditSession(entry)
                        sheet.onEditorResult(NavLabelEditResult.Cancelled)
                    }
                }
            },
            applyEditorResult = ::applyLabelEditResult,
            bookmarkLabelsChanged = controller::bookmarkLabelsChanged,
        )
        // A failed save delivers nothing: show the sheet again, so the user can retry or keep the ticks in view.
        session?.onSaveFailed = sheet::onSaveFailed
        binding = AssignSheetBinding(sheet, controller, session)
        return binding
    }

    /** One open assign sheet's session, its controller and memo, and the label editor it has open, if any. */
    private class AssignSheetBinding(
        val sheet: LabelAssignSheetSession,
        val controller: ManageLabelsController,
        val session: ManageLabelsSession?,
    ) {
        var editorEntry: NavBackStackEntry? = null
    }

    /**
     * Pops the label editor [binding]'s sheet opened and drops its answer, once that sheet's request is gone. Touches
     * only that sheet's own editor entry and memo: a newer request may already have its own.
     */
    private fun closeOrphanedLabelEditor(binding: AssignSheetBinding) {
        val nav = navController
        val entry = binding.editorEntry
        binding.editorEntry = null
        if (nav != null && entry != null) {
            try {
                if (nav.currentBackStackEntry?.id == entry.id) nav.popBackStack()
            } catch (e: Exception) {
                Log.e(TAG_MANAGE_LABELS, "Could not close the assign sheet's label editor", e)
            }
            labelEditResults?.consume()
            dropLabelEditSession(entry)
        }
        binding.session?.pendingEdit = null
    }

    /** Forgets the editor draft of [entry], popped without its controller's answer, so no later save offers it again. */
    private fun dropLabelEditSession(entry: NavBackStackEntry) {
        val payload = entry.arguments?.read { getStringOrNull(NavRoutes.ARG_LABEL_DATA) }
        if (payload != null && labelEditSession?.first == payload) labelEditSession = null
    }

    /**
     * After an Activity recreation (or process death) the navigation back stack comes back, but the assign sheet does
     * not (spec decision 6): a label editor it opened (a LABEL_EDIT entry not over the full-screen label manager) has
     * nobody to take its Save. Pops it once the restored stack is in place, and drops its restored draft.
     */
    private fun popOrphanedSheetEditorOnRestore(nav: NavHostController) {
        shell.hostScope.launch {
            nav.currentBackStack.first { it.isNotEmpty() }
            // The restored stack is published from inside the controller's own graph set-up, and the host scope may be
            // immediate: step out of that call before popping.
            yield()
            val stack = nav.currentBackStack.value
            val top = stack.lastOrNull() ?: return@launch
            if (top.destination.route != NavRoutes.LABEL_EDIT_PATTERN) return@launch
            val parent = stack.getOrNull(stack.size - 2)
            if (parent?.destination?.route == NavRoutes.MANAGE_LABELS_PATTERN) return@launch
            if (assignSheet != null || labelAssignSheets.current != null) return@launch
            if (nav.currentBackStackEntry?.id != top.id) return@launch
            nav.popBackStack()
            labelEditResults?.consume()
            dropLabelEditSession(top)
            updateRestored { it?.copy(editorKey = null, editorDraft = null, pendingLabel = null, pendingLabelIsNew = false) }
        }
    }

    /**
     * One open assign sheet, drawn while its session is [LabelAssignSheetSession.Phase.OPEN]. While the label
     * editor is open the sheet is not drawn (it would cover the editor), but this host stays composed to take the
     * editor's answer; the sheet then slides in again. A close that saves takes the sheet down at once and the save
     * finishes on the host scope.
     */
    @Composable
    private fun LabelAssignSheetHost(request: LabelAssignSheetRequests.Request) {
        val binding = remember(request) { assignSheetSessionFor(request) }
        val sheet = binding.sheet
        val controller = binding.controller
        DisposableEffect(sheet) {
            assignSheet = sheet
            onDispose {
                if (assignSheet === sheet) assignSheet = null
                // The requester went away while the editor was open: the editor's answer has nobody to go to.
                if (sheet.phase == LabelAssignSheetSession.Phase.EDITING) closeOrphanedLabelEditor(binding)
            }
        }
        val editorResults = labelEditResults
        if (editorResults != null) {
            val pendingEdit by editorResults.pending.collectAsState()
            LaunchedEffect(pendingEdit, sheet.phase) {
                if (pendingEdit != null && sheet.phase == LabelAssignSheetSession.Phase.EDITING) {
                    editorResults.consume()?.let(sheet::onEditorResult)
                }
            }
        }
        val rows by controller.rows.collectAsState()
        val searchText by controller.searchText.collectAsState()
        val styleTagsVisible by controller.styleTagsVisible.collectAsState()
        val filters by controller.filters.collectAsState()
        if (sheet.phase != LabelAssignSheetSession.Phase.OPEN) return
        LabelAssignSheet(
            state = LabelAssignSheetState(
                title = strings.assignLabelsLabel,
                rows = rows,
                styleTagsVisible = styleTagsVisible,
                searchText = searchText,
                filters = filters,
            ),
            actions = LabelAssignSheetActions(
                onSearch = controller::setNameSearch,
                onToggleFilter = controller::toggleFilter,
                onToggleChecked = controller::toggleChecked,
                onToggleFavourite = controller::toggleFavourite,
                onSetPrimary = controller::setPrimary,
                onToggleAutoAssign = controller::toggleAutoAssign,
                onEditLabel = sheet::editLabel,
                onNewLabel = sheet::newLabel,
                onEditLabels = sheet::editLabels,
                newLabelIcon = { onClick -> NewLabelIcon(onClick) },
                iconSlot = { customIcon, tint -> icons.ManageLabelIcon(customIcon, tint, false) },
            ),
            onDismiss = sheet::dismiss,
        )
    }

    /**
     * CR-5's consumer, and the only one `manageLabelsResults` has for the bookmark list. The session
     * flag is the source of truth for "this list asked"; the channel's pending is the answer. Both
     * are read UNCONDITIONALLY, for the reason the comment in [Overlays] spells out:
     * this lambda composes once per Activity, and a scope that could reach the flag only through a
     * `?.let` on a plain field would register no dependency whenever the field was null at that one
     * composition. Both the session and the flag are snapshot state, and both are read before the
     * null check, so the subscription is unconditional.
     *
     * An answer the list did not ask for is left in the channel, for whoever did (the settings arm's
     * own gate is that side of the same contract).
     */
    @Composable
    private fun BookmarksManageLabelsCollector() {
        // Read UNCONDITIONALLY, before the null check, for the reason above: a `?.let` that only
        // reached the flag when a session already existed would subscribe to nothing on the
        // composition where the field was null, and a later request would flip a state nobody observes.
        val awaiting = bookmarksSession?.second?.awaitingManageLabels == true
        val results = manageLabelsResults ?: return
        net.bible.sharedui.bookmark.nav.BookmarksManageLabelsCollector(
            results = results,
            awaiting = awaiting,
            onResult = { applyBookmarksManageLabelsResult(it) },
        )
    }
}
