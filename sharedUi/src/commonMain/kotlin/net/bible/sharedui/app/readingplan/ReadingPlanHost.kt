@file:OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)

package net.bible.sharedui.app.readingplan

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.navigation.NavHostController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import net.bible.android.control.event.UserMessages
import net.bible.android.control.readingplan.ReadingPlanControl
import net.bible.android.control.readingplan.ReadingPlanDayWrites
import net.bible.android.control.readingplan.ReadingStatus
import net.bible.android.control.speak.SpeakChange
import net.bible.android.control.speak.SpeakChanges
import net.bible.android.control.speak.SpeakControl
import net.bible.android.database.DbDate
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.readingplan.ReadingPlanAwaitsCopyException
import net.bible.service.readingplan.OneDaysReadingsDto
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.nav.NavRoutes
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.readingplan.DailyReadingController
import net.bible.sharedcore.readingplan.DailyReadingListController
import net.bible.sharedcore.readingplan.DailyReadingUi
import net.bible.sharedcore.readingplan.DayEntry
import net.bible.sharedcore.readingplan.PlanEntry
import net.bible.sharedcore.readingplan.ReadingItem
import net.bible.sharedcore.readingplan.ReadingPlanSelectorController
import net.bible.sharedcore.readingplan.SpeakState
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
import net.bible.sharedlogic.sync.bookNameMonitor
import net.bible.sharedlogic.sync.withMonitor
import net.bible.sharedlogic.util.currentTimeMillis
import net.bible.sharedui.app.HostShell
import net.bible.android.view.activity.installzip.INSTALL_ZIP_ACTION_VIEW
import net.bible.sharedui.app.installzip.InstallZipOpener
import net.bible.sharedui.app.ports.DocumentPicker
import net.bible.sharedui.components.ymdToUtcMidnightMillis
import net.bible.sharedui.readingplan.nav.DailyReadingDeps
import net.bible.sharedui.readingplan.nav.DailyReadingLoad
import net.bible.sharedui.readingplan.nav.DayListDeps
import net.bible.sharedui.readingplan.nav.LoadedReadingDay
import net.bible.sharedui.readingplan.nav.ReadingPlanNavDeps
import net.bible.sharedui.readingplan.nav.ReadingPlanSelection
import net.bible.sharedui.readingplan.nav.showPlanListOrPopTo
import net.bible.sharedui.readingplan.nav.SelectorDeps
import net.bible.sharedui.strings.Strings
import org.crosswire.jsword.versification.BookName
import kotlin.coroutines.cancellation.CancellationException

private const val TAG_READING_PLAN = "DailyReadingNavHost"

/** A locale refresh is best effort: keep loaded UI on failure, but never swallow structured cancellation. */
internal suspend fun refreshReadingPlanMetadata(
    log: (Throwable) -> Unit = { Log.e(TAG_READING_PLAN, "Error refreshing reading-plan metadata", it) },
    refresh: suspend () -> Unit,
) {
    try {
        refresh()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log(e)
    }
}


/**
 * Re-reads the language-dependent texts of the loaded day into [controller] after a language switch. [OneDaysReadingsDto.dayDesc]
 * and [OneDaysReadingsDto.readingDateString] are computed on every access (through the live core strings and calendar), so
 * this is a real re-read, not a recycled snapshot. Readings, read marks and any open confirmation are not touched.
 */
internal fun applyLoadedDayMetadata(controller: DailyReadingController, dto: OneDaysReadingsDto, planName: String?) {
    dto.readingPlanInfo.planName = planName ?: dto.readingPlanInfo.planName
    controller.updateMetadata(dto.readingPlanInfo.planName.orEmpty(), dto.dayDesc, dto.readingDateString)
}

/**
 * What of the reading plan host survives `recreate()` and process death: the plans reset since they were last
 * chosen. The loaded day is not saved; it is rebuilt from the destination's route arguments.
 */
@Serializable
@kotlin.native.HiddenFromObjC
data class ReadingPlanRecreationState(val resetPlanCodes: Set<String> = emptySet())

/**
 * The reading plan cluster's deps builder and host baggage: the daily reading view, the day list and the plan
 * selector. Ported from classic DailyReadingComposeActivity / DailyReadingListComposeActivity /
 * ReadingPlanSelectorComposeActivity.
 *
 * Every controller sits behind a provider, so constructing the host touches no database.
 */
@kotlin.native.HiddenFromObjC
class ReadingPlanHost(
    private val shell: HostShell,
    private val strings: Strings,
    private val platform: ReadingPlanHostPlatform,
    private val openInstallZip: InstallZipOpener,
    private val documentPicker: DocumentPicker,
    private val readingPlanControlProvider: () -> ReadingPlanControl,
    private val speakControlProvider: () -> SpeakControl,
    private val appScopeProvider: () -> AppCoroutineScope,
    private val dialogsProvider: () -> AppDialogController,
    restored: ReadingPlanRecreationState? = null,
    /** Seam for tests: clears a plan's progress. Defaults to [ReadingPlanControl.reset], which outlives the screen. */
    private val resetPlan: suspend (String) -> Unit = { code ->
        withContext(appScopeProvider().coroutineContext) { readingPlanControlProvider().reset(code) }
    },
) {
    private val readingPlanControl: ReadingPlanControl by lazy(readingPlanControlProvider)
    private val speakControl: SpeakControl by lazy(speakControlProvider)

    /** Reading-plan writes that must land even if this screen goes away mid-way (app scope). */
    private val readingPlanWrites by lazy { ReadingPlanDayWrites(readingPlanControl, appScopeProvider().coroutineContext) }

    private var navController: NavHostController? = null

    /**
     * The live [DailyReadingController] the graph built for the destination currently on screen.
     * Captured here (rather than created here) because the controller needs the graph's two
     * navigation edges, while [pushReadingPlanUi]/[pushReadingPlanSpeakState] need to push INTO it
     * from host code, and because navigation-compose disposes this destination's composition while
     * a child is on top, a new instance replaces the old one on every re-entry.
     *
     * What keeps the field pointing at the instance the user can see is NOT that only one
     * daily-reading entry exists: a new intent can push a second one while the day list
     * or selector is on top, giving `[dailyReading, dayList, dailyReading]`. It is that
     * navigation-compose composes only the VISIBLE entries: `controllerFor` runs as an entry becomes
     * visible, so the last write always comes from the entry now on top, and an entry further down
     * (whose composition is disposed, and whose controller nothing can reach) can never write again
     * until it is composed once more, at which point it IS the visible one. During a transition
     * both are briefly composed; the entering one composes second, so it wins.
     */
    var dailyReadingController: DailyReadingController? = null
        private set
    private var readingsDto: OneDaysReadingsDto? = null
    var dayLoaded: Int = 0
        private set
    var planCodeLoaded: String? = null
        internal set // test seam: ReadingPlanHostTest seeds the loaded plan

    /**
     * The plan's current day as of the last load or sync. A synced current day moves the screen only when
     * [dayLoaded] is still this day, so a day the user opened explicitly stays open.
     */
    private var currentDayAtLoad: Int = 0

    /** Classic's "the selector was already offered once" memory, see [offerReadingPlanSelector]. */
    private var readingPlanSelectorOffered = false

    /**
     * Set by Done: the day list it shows goes to the current day even if it kept the user's place otherwise. The list
     * consumes it, so it is not part of [ReadingPlanRecreationState]: a restored list never jumps again.
     */
    private var dayListReturnRequested by mutableStateOf(false)

    /** What [loadReadingPlanDay] last landed on; the graph turns it into the history route. */
    val loadedReadingDay = MutableStateFlow<LoadedReadingDay?>(null)

    /** Child -> parent channel for the day list / selector, see [ReadingPlanSelection]. */
    private val pendingReadingPlanSelection = MutableStateFlow<ReadingPlanSelection?>(null)

    /**
     * Plans reset since they were last chosen in the selector. `reset()` only clears progress, so the plan still
     * "exists": without this, popping back onto a daily-reading entry whose route arguments name the reset plan
     * reloads it and selects it again. Such a load falls to the selector like a missing plan.
     */
    val resetReadingPlanCodes: MutableSet<String> = restored?.resetPlanCodes.orEmpty().toMutableSet()

    /** The state to persist across recreation. The empty snapshot means "nothing to restore". */
    fun recreationSnapshot() = ReadingPlanRecreationState(resetReadingPlanCodes.toSet())

    /** Replaces the reset codes with a restored snapshot. */
    fun restore(state: ReadingPlanRecreationState?) {
        resetReadingPlanCodes.clear()
        resetReadingPlanCodes += state?.resetPlanCodes.orEmpty()
    }

    fun navDeps(navController: NavHostController): ReadingPlanNavDeps {
        this.navController = navController
        return ReadingPlanNavDeps(
            exitHost = { shell.exitHost() },
            setWindowTitle = { title -> shell.setWindowTitle(title) },
            setHistoryRoute = { owner, route -> shell.setHistoryRoute(owner, route) },
            clearHistoryRoute = { owner -> shell.clearHistoryRoute(owner) },
            goBackInHistory = { shell.goBackInHistory() },
            historyBackEnabled = shell.separateHistoryBack,
            pendingSelection = pendingReadingPlanSelection,
            dailyReading = DailyReadingDeps(
                controllerFor = { onChangePlan, onChangeDay -> buildDailyReadingController(onChangePlan, onChangeDay) },
                loadDay = { plan, day -> loadReadingPlanDay(plan, day) },
                loaded = loadedReadingDay,
                subscribeEvents = { subscribeDailyReadingEvents() },
                onImportPlan = { importPlan() },
                onPlanMissing = { offerReadingPlanSelector() },
                title = strings.readingPlanTitle,
                refreshMetadata = { controller -> refreshReadingPlanMetadata {
                    val dto = readingsDto
                    val code = planCodeLoaded
                    if (dto != null && code != null) {
                        val name = readingPlanControl.readingPlanList().firstOrNull { it.planCode == code }?.planName
                        if (readingsDto === dto && planCodeLoaded == code) {
                            applyLoadedDayMetadata(controller, dto, name)
                        }
                    }
                } },
            ),
            dayList = DayListDeps(
                controllerFor = { scope, onSelect ->
                    DailyReadingListController(
                        scope = scope,
                        loadDays = {
                            val planCode = readingPlanControl.currentPlanCode
                            val currentDay = readingPlanControl.currentPlanDayOrNull(planCode)
                            readingPlanControl.currentPlansReadingList().map {
                                DayEntry(it.day, readingPlanDayPrimaryText(it), it.readingsDesc, it.day == currentDay, planCode)
                            }
                        },
                        onSelect = onSelect,
                    )
                },
                subscribeEvents = { onReadingPlansChanged -> subscribeReadingPlansUpdated(onReadingPlansChanged) },
                title = strings.readingPlanTitle,
                consumeReturnToCurrentDay = { dayListReturnRequested.also { dayListReturnRequested = false } },
            ),
            selector = SelectorDeps(
                refreshMetadata = { controller -> refreshReadingPlanMetadata {
                    val metadata = readingPlanControl.readingPlanList().associateBy { it.planCode }
                    controller.updateMetadata { entry ->
                        metadata[entry.planCode]?.let { entry.copy(name = it.planName.orEmpty(), description = it.planDescription.orEmpty()) } ?: entry
                    }
                } },
                controllerFor = { scope, onSelect ->
                    ReadingPlanSelectorController(
                        scope = scope,
                        loadPlans = {
                            readingPlanControl.readingPlanList().map {
                                PlanEntry(it.planCode, it.planName ?: "", it.planDescription ?: "")
                            }
                        },
                        hasDuplicates = { readingPlanControl.readingPlanUserDuplicates },
                        onSelect = { planCode ->
                            // Classic's guard, kept host-side: the plan may have
                            // vanished (sync) between the list load and the tap.
                            shell.hostScope.launch {
                                val dto = readingPlanControl.readingPlanList().firstOrNull { it.planCode == planCode }
                                if (dto != null) {
                                    // the start write must land even if the screen goes away; the next
                                    // screen reads it, so report the selection only after it
                                    // Starting keeps a plan that has progress: also right once the copy has finished.
                                    val start: suspend () -> Unit = {
                                        withContext(appScopeProvider().coroutineContext) { readingPlanControl.startReadingPlan(dto) }
                                    }
                                    askingWhenCopyIncomplete(planCode, whenFinished = start, write = start) ?: return@launch
                                    resetReadingPlanCodes.remove(planCode) // chosen again: loadable again
                                    onSelect(planCode)
                                }
                            }
                        },
                        onReset = { planCode -> onSelectorReset(planCode) },
                    )
                },
                subscribeEvents = { onReadingPlansChanged -> subscribeReadingPlansUpdated(onReadingPlansChanged) },
                title = strings.readingPlanSelectorTitle,
            ),
        )
    }

    /** The selector's Reset of [planCode]: clears its progress, then forgets it (see [forgetResetReadingPlan]). */
    internal fun onSelectorReset(planCode: String) = resetReadingPlan(planCode) { wasLoaded ->
        // the selector is already on screen: the day view that Back reveals, now
        // plan-less, goes to the reader instead of offering the selector again
        if (wasLoaded) readingPlanSelectorOffered = true
    }

    /**
     * Resets [planCode], which the user has confirmed, and forgets it; [onReset] hears whether it was the loaded plan. While
     * a "Copy from cloud" is unfinished the user is asked first. A copy that finishes meanwhile changes nothing about the
     * answer: they want the progress gone, whatever it is.
     */
    private fun resetReadingPlan(planCode: String, onReset: (wasLoaded: Boolean) -> Unit) {
        shell.hostScope.launch {
            try {
                val reset: suspend () -> Unit = { resetPlan(planCode) }
                askingWhenCopyIncomplete(planCode, strings.readingPlanUnfinishedCopyResetLead, whenFinished = reset, write = reset) ?: return@launch
                onReset(forgetResetReadingPlan(planCode))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG_READING_PLAN, "Error resetting plan $planCode", e)
                UserMessages.errorNotification(strings.errorOccurred, cause = e)
            }
        }
    }

    /**
     * Back to the reading destination when it is on the back stack; finish only when this host was started on the
     * day itself (nothing beneath to return to). Daily reading's Passage/Reset/Done were classic's `finish()`, which
     * would close the reading view's own host now that it is pushed above `reading` in the same host.
     */
    private fun returnToReadingOrFinish() {
        val controller = navController
        val readingOnStack = controller?.currentBackStack?.value
            ?.any { it.destination.route?.substringBefore('?') == NavRoutes.READING } == true
        if (controller != null && readingOnStack) controller.popBackStack(NavRoutes.READING, inclusive = false)
        else shell.exitHost()
    }

    /** Done with no next day to show: the day list, popping to it when the user came through it. */
    private fun showDayList() {
        val controller = navController
        dayListReturnRequested = controller != null
        if (controller != null) controller.showPlanListOrPopTo(NavRoutes.READING_PLAN_DAY_LIST) else returnToReadingOrFinish()
    }

    private fun buildDailyReadingController(
        onChangePlan: () -> Unit,
        onChangeDay: () -> Unit,
    ): DailyReadingController = DailyReadingController(
        onToggleRead = { readingNo ->
            shell.hostScope.launch {
                readingPlanWrites.toggleRead(dayLoaded, readingNo)
                pushReadingPlanUi()
            }
        },
        onRead = { readingNo ->
            val dto = readingsDto ?: return@DailyReadingController
            val key = dto.getReadingKey(readingNo)
            // read() makes a direct `HistoryManager.recordIfCreated` call synchronously, and HistoryManager then reads
            // isIntegrateWithHistoryManager + intentForHistoryList off the host, both already
            // pointing at the day on screen, because the destination set the history route when it
            // loaded. Classic's belt-and-braces `isIntegrateWithHistoryManager = true` here is NOT
            // ported: on classic it was a no-op on an already-true val, but here it would set the
            // flag independently of `historyRoute`, and a true flag with a null route falls back to
            // super.intentForHistoryList, i.e. the argument-free route, the wrong day. The two
            // halves of the seam only ever move together, through setHistoryRoute.
            shell.hostScope.launch {
                readingPlanControl.read(dayLoaded, readingNo, key)
                returnToReadingOrFinish()
            }
        },
        onSpeak = { readingNo ->
            val dto = readingsDto ?: return@DailyReadingController
            shell.hostScope.launch {
                readingPlanControl.speak(dayLoaded, readingNo, dto.getReadingKey(readingNo))
                pushReadingPlanUi()
            }
        },
        onSpeakAll = {
            val dto = readingsDto ?: return@DailyReadingController
            shell.hostScope.launch {
                readingPlanControl.speak(dayLoaded, dto.getReadingKeys)
                pushReadingPlanUi()
            }
        },
        onDone = { onReadingPlanDone() },
        onPauseSpeak = { if (speakControl.isPaused) speakControl.continueAfterPause() else speakControl.pause() },
        onStopSpeak = { speakControl.stop() },
        onChangePlan = onChangePlan,
        onChangeDay = onChangeDay,
        onSetCurrentDay = { setReadingPlanCurrentDay() },
        onReset = {
            val code = planCodeLoaded
            if (code.isNullOrEmpty()) dailyReadingController?.showError()
            else resetReadingPlan(code) { returnToReadingOrFinish() }
        },
        onSetStartDate = { showReadingPlanStartDatePicker() },
        onConfirmStartDate = { year, month1to12, day -> confirmReadingPlanStartDate(year, month1to12, day) },
        onImportPlan = { importPlan() },
    ).also { dailyReadingController = it }

    private var readingDayLoadGeneration = 0L

    /**
     * Classic `DailyReadingComposeActivity.onCreate`'s plan gate and its `loadDailyReading(plan,
     * day)` in one call, the graph has no other way to reach `ReadingPlanControl`. The gate runs
     * unconditionally, exactly as classic's did: by the time a plan code arrives here (from the
     * selector, or from a history re-launch) a plan IS selected, because the selector calls
     * `startReadingPlan` before reporting the code back.
     */
    suspend fun loadReadingPlanDay(
        plan: String?, day: Int?, applicable: () -> Boolean = { true },
    ): DailyReadingLoad {
        val generation = ++readingDayLoadGeneration
        fun current() = generation == readingDayLoadGeneration && applicable()
        val code = plan ?: readingPlanControl.currentPlanCode
        if (code.isEmpty() || code in resetReadingPlanCodes) return DailyReadingLoad.NO_PLAN
        return try {
            if (!readingPlanControl.currentPlanExists(code)) {
                if (!current()) throw CancellationException("Superseded reading day")
                return DailyReadingLoad.NO_PLAN
            }
            val currentDay = readingPlanControl.currentPlanDay(code)
            val loadedDay = day ?: currentDay
            val dto = readingPlanControl.getDaysReading(loadedDay, code)
            val status = readingPlanControl.getReadingStatus(loadedDay, code)
            val ui = readingPlanUi(dto, status)
            // No host or selected-plan mutation until all suspend reads have finished.
            if (!current()) throw CancellationException("Superseded reading day")
            readingPlanControl.setReadingPlan(code)
            dayLoaded = loadedDay
            currentDayAtLoad = currentDay
            planCodeLoaded = code
            readingsDto = dto
            dailyReadingController?.setUi(ui)
            loadedReadingDay.value = LoadedReadingDay(code, loadedDay)
            readingPlanSelectorOffered = false // a plan is in use: a later removal must offer the selector again
            DailyReadingLoad.LOADED
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!current()) throw CancellationException("Superseded reading day", e)
            Log.e(TAG_READING_PLAN, "Error showing daily readings", e)
            dailyReadingController?.showError()
            DailyReadingLoad.FAILED
        }
    }

    /**
     * Classic's two-step "no plan" behaviour, collapsed into one host-owned decision, see
     * [DailyReadingDeps.onPlanMissing]. True = the caller should offer the selector; false = the
     * selector was already declined once, so the flag is reset and the user is returned to the reader
     * (classic's `if (!readingPlanControl.isReadingPlanSelected) finish()`; the host only finishes when
     * it started on the day itself). The reset lets a later "Reading plan" open offer the selector again.
     */
    private fun offerReadingPlanSelector(): Boolean {
        if (readingPlanSelectorOffered) {
            readingPlanSelectorOffered = false
            returnToReadingOrFinish() // not finish(): in the single host that would close the reader too
            return false
        }
        readingPlanSelectorOffered = true
        return true
    }

    /** Classic's `pushUi()`: the DTO + ReadingStatus snapshot, passage names formatted host-side. */
    private suspend fun pushReadingPlanUi() {
        val dto = readingsDto ?: return
        val code = planCodeLoaded ?: return
        val generation = readingDayLoadGeneration
        val controller = dailyReadingController
        val status = readingPlanControl.getReadingStatus(dayLoaded, code)
        if (generation == readingDayLoadGeneration && readingsDto === dto && dailyReadingController === controller) {
            controller?.setUi(readingPlanUi(dto, status))
        }
    }

    private fun readingPlanUi(dto: OneDaysReadingsDto, status: ReadingStatus): DailyReadingUi {
        val readings = withMonitor(bookNameMonitor) {
            val save = BookName.isFullBookName()
            BookName.setFullBookName(!platform.isPortrait)
            try {
                (1..dto.numReadings).map { i ->
                    ReadingItem(i, dto.getReadingKey(i).getName(), status.isRead(i))
                }
            } finally {
                BookName.setFullBookName(save)
            }
        }
        return DailyReadingUi(
            planName = dto.readingPlanInfo.planName ?: "",
            dayDesc = dto.dayDesc,
            dateString = dto.readingDateString,
            readings = readings,
            showSpeakAll = dto.numReadings > 1,
            allRead = status.isAllRead,
            isDateBasedPlan = dto.isDateBasedPlan,
            speakSupported = speakControl.isSupported,
        )
    }

    private fun pushReadingPlanSpeakState() {
        dailyReadingController?.pushSpeakState(
            when {
                speakControl.isPaused -> SpeakState.PAUSED
                speakControl.isSpeaking -> SpeakState.SPEAKING
                else -> SpeakState.NONE
            }
        )
    }

    /**
     * After a reset of [code] (selector or day view): never reload it, and drop it if it is the loaded one.
     * Returns whether it was the loaded one.
     */
    private fun forgetResetReadingPlan(code: String): Boolean {
        resetReadingPlanCodes += code
        val wasLoaded = planCodeLoaded == code
        if (wasLoaded) forgetLoadedReadingPlan()
        return wasLoaded
    }

    /** SU-15g I1: drops the host-wide last-loaded (plan, day) and readings once their plan was reset/removed. */
    private fun forgetLoadedReadingPlan() {
        readingDayLoadGeneration++ // an in-flight load of the removed plan must not re-select it when it lands
        readingsDto = null
        planCodeLoaded = null
        loadedReadingDay.value = null
    }

    /**
     * Runs [write], which refuses to change the progress of [planCode] while a "Copy from cloud" is unfinished (#4372):
     * the user is then asked with [lead], and it runs again if they continue without the copy. Null when they do not.
     *
     * The copy can finish while the question is open. The answer was then given about progress that is no longer on the
     * screen: [whenFinished] runs instead, by default showing the plan's real day and changing nothing.
     */
    private suspend fun <T : Any> askingWhenCopyIncomplete(
        planCode: String,
        lead: String = strings.readingPlanUnfinishedCopyChangeLead,
        whenFinished: suspend () -> T? = { loadReadingPlanDay(planCode, null); null },
        write: suspend () -> T,
    ): T? {
        while (true) {
            try {
                return write()
            } catch (e: ReadingPlanAwaitsCopyException) {
                Log.i(TAG_READING_PLAN, "Asking before changing a plan of an incomplete copy: ${e.message}")
            }
            val answer = dialogsProvider().await(AppDialogRequest.Confirm(
                title = null,
                message = lead,
                detail = strings.readingPlanUnfinishedCopyDetail,
                confirmText = strings.readingPlanAwaitsCopyContinue,
                dismissText = strings.cancel,
                destructive = true,
            ))
            if (answer != AppDialogResult.Ok) return null
            if (!readingPlanControl.awaitsCopy(planCode)) return whenFinished()
            withContext(appScopeProvider().coroutineContext) { readingPlanControl.continueWithoutCopy(planCode) }
        }
    }

    private fun onReadingPlanDone() {
        val dto = readingsDto ?: return
        val donePlanCode = planCodeLoaded
        val day = dayLoaded // a sync may move the screen to another day meanwhile
        shell.hostScope.launch {
            try {
                val nextDayToShow = askingWhenCopyIncomplete(dto.readingPlanInfo.planCode) {
                    readingPlanWrites.done(dto.readingPlanInfo, day)
                } ?: return@launch
                if (nextDayToShow > 0) loadReadingPlanDay(planCodeLoaded, nextDayToShow)
                // -1: plan finished or user up to date. Classic finish()ed its own Activity back to the
                // reader; here that closes the reader's host (SU-15g D1), so pop to it instead.
                else {
                    // done() reset the plan on its last day: forget it, or the next open reloads it
                    if (readingPlanControl.currentPlanCode.isEmpty()) {
                        if (donePlanCode != null) forgetResetReadingPlan(donePlanCode) else forgetLoadedReadingPlan()
                    }
                    // The plan goes on: stay inside it, on the day list. A finished (reset) plan has no list.
                    if (readingPlanControl.currentPlanCode.isEmpty()) returnToReadingOrFinish() else showDayList()
                }
            } catch (e: Exception) {
                Log.e(TAG_READING_PLAN, "Error when Done daily reading", e)
                dailyReadingController?.showError()
            }
        }
    }

    private fun setReadingPlanCurrentDay() {
        val dto = readingsDto ?: return
        val day = dayLoaded // the day the user confirmed
        shell.hostScope.launch {
            try {
                askingWhenCopyIncomplete(dto.readingPlanInfo.planCode) {
                    readingPlanWrites.setCurrentDay(dto.readingPlanInfo, day)
                } ?: return@launch
                loadReadingPlanDay(planCodeLoaded, day)
            } catch (e: Exception) {
                Log.e(TAG_READING_PLAN, "Error setting current day", e)
                dailyReadingController?.showError()
            }
        }
    }

    /**
     * Classic's `android.app.DatePickerDialog` (`:245-256`) is ported to
     * [net.bible.sharedui.components.AbDatePickerDialog] via [DailyReadingController.showStartDatePicker]. This
     * function keeps only computing the initial/max dates from [readingsDto] and hands them over as UTC-midnight
     * millis ([ymdToUtcMidnightMillis]). Both are read off the LOCAL calendar fields (never a raw instant)
     * so the round trip through [confirmReadingPlanStartDate] reproduces exactly the same
     * year/month/day classic's `Calendar.get(YEAR/MONTH/DAY_OF_MONTH)` did, see
     * [ymdToUtcMidnightMillis]'s kdoc for why this sidesteps any real timezone conversion.
     */
    private fun showReadingPlanStartDatePicker() {
        val dto = readingsDto ?: return
        val nowTime = currentTimeMillis()
        val (startYear, startMonth, startDay) = platform.localYmd(dto.readingPlanInfo.startDate?.getTime() ?: nowTime)
        val (nowYear, nowMonth, nowDay) = platform.localYmd(nowTime)
        val initialUtcMillis = ymdToUtcMidnightMillis(startYear, startMonth, startDay)
        val maxUtcMillis = ymdToUtcMidnightMillis(nowYear, nowMonth, nowDay)
        dailyReadingController?.showStartDatePicker(initialUtcMillis, maxUtcMillis)
    }

    /**
     * [DailyReadingController.confirmStartDate]'s host callback: classic's picker-listener body
     * verbatim (`:245-256`). Re-derives the SAME starting instant [showReadingPlanStartDatePicker] built (existing
     * start date, or now's time-of-day) before moving it to the picked local date: classic's listener closed over
     * that exact `planStartDate` instance, so its time-of-day fields (untouched by `.set(y, m, d)`) came from
     * there, not from "now" at confirm time.
     */
    private fun confirmReadingPlanStartDate(year: Int, month1to12: Int, day: Int) {
        val dto = readingsDto ?: return
        val start = dto.readingPlanInfo.startDate?.getTime() ?: currentTimeMillis()
        val planStartDate = platform.withLocalYmd(start, year, month1to12, day)
        shell.hostScope.launch {
            askingWhenCopyIncomplete(dto.readingPlanInfo.planCode) {
                readingPlanWrites.setStartDate(dto.readingPlanInfo, DbDate(planStartDate))
            } ?: return@launch
            loadReadingPlanDay(planCodeLoaded, dayLoaded)
        }
    }

    /** Classic's day-row primary line (date for a date-based plan, otherwise the day description). */
    private fun readingPlanDayPrimaryText(dto: OneDaysReadingsDto): String =
        if (dto.isDateBasedPlan && dto.readingDate != null) dto.readingDateString else dto.dayDesc

    /**
     * Classic `DailyReadingComposeActivity`'s bus `register(this) { ... }` pair (now the `SpeakChanges` state
     * subscription plus `DatabaseContainer.readingPlansSynced`), registered per DESTINATION rather than per host
     * (see [DailyReadingDeps.subscribeEvents]). Sync pushes fresh state into the visible controller; host
     * recreation is neither necessary nor sufficient on platforms that keep the navigation destination alive.
     */
    private fun subscribeDailyReadingEvents(): () -> Unit {
        val speak = SpeakChanges.changes.subscribeOnMain { if (it is SpeakChange.State) pushReadingPlanSpeakState() }
        val unsubscribePlans = subscribeToReadingPlanSync {
            shell.hostScope.launch {
                val code = planCodeLoaded ?: return@launch
                // The reading-plan reconcile has already cleared the selection of a reset plan before this fires.
                if (readingPlanControl.currentPlanCode.isEmpty()) {
                    forgetResetReadingPlan(code)
                    navController?.navigate(NavRoutes.READING_PLAN_SELECTOR)
                } else try {
                    val current = readingPlanControl.currentPlanDay(code)
                    if (dayLoaded == currentDayAtLoad && current != dayLoaded) {
                        // Another device moved the plan on while the user was on its current day: follow it.
                        loadReadingPlanDay(code, null)
                    } else {
                        currentDayAtLoad = current
                        pushReadingPlanUi()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG_READING_PLAN, "Error refreshing daily readings after a sync", e)
                }
            }
        }
        // Seed the fresh controller with the CURRENT speak state. Classic never needed this: its
        // Activity (and its controller) merely paused behind the selector / day list, so the state
        // pushed by the last SpeakChanges notification was still there on return. Here the arm's composition is
        // disposed and the controller rebuilt, so without this seed the screen would sit at
        // SpeakState.NONE, and the screen gates the pause/play and stop buttons on
        // `speakState != NONE`, so a user who changed day or plan mid-speech would lose the
        // transport controls until the next SpeakChanges notification.
        pushReadingPlanSpeakState()
        return { speak.cancel(); unsubscribePlans() }
    }

    /** The day list's / selector's reaction to `DatabaseContainer.readingPlansSynced` (`controller.load()`). */
    private fun subscribeReadingPlansUpdated(onReadingPlansChanged: () -> Unit): () -> Unit =
        subscribeToReadingPlanSync {
            // A child destination may cover the day when its plan is reset elsewhere. Back must not
            // reload the old route arguments and select that reset plan again. This relies on the sync
            // reconcile having cleared the selection before readingPlansSynced is emitted.
            if (readingPlanControl.currentPlanCode.isEmpty()) {
                planCodeLoaded?.let { forgetResetReadingPlan(it) }
            }
            onReadingPlansChanged()
        }

    /**
     * The plan import seam, ported from classic `:268-271`. The picked file goes straight to the InstallZip
     * destination as an ACTION_VIEW entry (confirm first), exactly the Intent classic built. Its result was ignored
     * (the imported plan is not auto-loaded), so no onResult.
     */
    private fun importPlan() {
        shell.hostScope.launch {
            val refs = documentPicker.openDocuments(listOf("application/zip"), multiple = false)
            if (refs.isNotEmpty()) openInstallZip(INSTALL_ZIP_ACTION_VIEW, refs) {}
        }
    }
}

/**
 * Subscribes [onChanged] to reading-plan cloud syncs, run on the main thread. Returns the unsubscribe function.
 * Each destination holds its own subscription, so unsubscribing one never affects another. Shared by the host and
 * covered by `ReadingPlanSyncSubscriptionTest` in `:app` (it needs the real `DatabaseContainer`).
 */
@kotlin.native.HiddenFromObjC
fun subscribeToReadingPlanSync(onChanged: () -> Unit): () -> Unit {
    val subscription = DatabaseContainer.readingPlansSynced.subscribeOnMain { onChanged() }
    return { subscription.cancel() }
}
