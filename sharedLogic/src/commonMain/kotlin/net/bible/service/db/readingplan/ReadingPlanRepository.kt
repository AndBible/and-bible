/*
 * Copyright (c) 2020-2022 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.service.db.readingplan

import net.bible.service.cloudsync.COPY_CONTINUED_KEY_PREFIX
import net.bible.service.cloudsync.COPY_UNTOLD_KEY
import net.bible.service.cloudsync.canonical.canonicalReadingPlanStatusId
import net.bible.service.cloudsync.canonical.canonicalReadingPlanId
import net.bible.sharedcore.log.Log
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.bible.android.database.readingplan.ReadingPlanDao
import net.bible.android.database.readingplan.ReadingPlanEntities.ReadingPlan
import net.bible.android.database.readingplan.ReadingPlanEntities.ReadingPlanStatus
import net.bible.android.database.DbDate
import net.bible.sharedlogic.platform.LocalCalendar
import net.bible.sharedlogic.util.currentTimeMillis
import net.bible.service.readingplan.ReadingPlanInfoDto
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.OrderedLauncher
import kotlin.math.max

/**
 * The progress of the plan was not changed: a "Copy from cloud" is unfinished ([ReadingPlanRepository.awaitsCopy]).
 * Thrown before anything is written; the user decides ([ReadingPlanRepository.continueWithoutCopy]).
 */
class ReadingPlanAwaitsCopyException(planCode: String) : Exception("The copy from the cloud is not finished: $planCode")

/**
 * The fire-and-forget writes ([deleteOldStatuses], [setReadingStatus], [resetPlan], [setCurrentDay]) run in the
 * application scope (they outlive the screen; a failure is logged, not a crash) and land in call order: a status
 * write queued before a reset cannot resurrect a status after it, and two quick ticks cannot land out of order.
 */
class ReadingPlanRepository(
    private val daoProvider: () -> ReadingPlanDao,
    appScope: AppCoroutineScope,
    private val calendar: LocalCalendar,
    private val today: () -> DbDate = { DbDate(calendar.startOfToday()) },
) {
    private val readingPlanDao: ReadingPlanDao get() = daoProvider()
    private val writes = OrderedLauncher(appScope)

    /** Serialises the read-modify-write of a plan row (start date, current day). */
    private val planMutex = Mutex()

    /**
     * True while a "Copy from cloud" of the reading plans is unfinished ([COPY_UNTOLD_KEY]) and the user has not chosen to
     * go on without it. The plan's row is then missing or as old as the cloud's initial file, and a change made on it
     * would be newer than the real progress and replace it on every device (#4372). So [startPlan], [setCurrentDay] and
     * [resetPlan] write nothing. It holds whatever the state of the sync is (offline, switched off, after a restart) until the copy
     * is finished, the user signs out, or [continueWithoutCopy].
     */
    suspend fun awaitsCopy(planCode: String): Boolean = readingPlanDao.awaitsCopy(planCode)

    /** The user's decision to go on with [planCode] without the rest of the copy; it holds for this copy, over restarts. */
    suspend fun continueWithoutCopy(planCode: String) {
        Log.i(TAG, "Continuing plan $planCode without the rest of the copy from the cloud, at the user's request")
        readingPlanDao.addExemption(COPY_CONTINUED_KEY_PREFIX + planCode)
    }

    private suspend fun ReadingPlanDao.isCopyUnfinished() = isMarkedWithoutExemption(COPY_UNTOLD_KEY, exemptionKey = "")

    private suspend fun ReadingPlanDao.awaitsCopy(planCode: String) =
        isMarkedWithoutExemption(COPY_UNTOLD_KEY, COPY_CONTINUED_KEY_PREFIX + planCode)

    /**
     * Writes a plan row, unless the plan [awaitsCopy]. [change] and the check use one database: a copy that swaps it
     * meanwhile closes it, so a row based on the old one never lands in the new one.
     */
    private suspend fun writePlan(planCode: String, change: (ReadingPlan?) -> ReadingPlan) = planMutex.withLock {
        val dao = readingPlanDao
        if (dao.awaitsCopy(planCode)) throw ReadingPlanAwaitsCopyException(planCode)
        dao.updatePlan(change(dao.getPlan(planCode)))
    }

    /** The stored status, after the queued writes landed: a status reloaded right after a tick still has the tick. */
    suspend fun getReadingStatus(planCode: String, planDay: Int): String? {
        writes.join(WRITE_KEY)
        return readingPlanDao.getStatus(planCode, planDay)?.readingStatus
    }

    /**
     * The plan's start date, healing a row the pre-fix INSERT corrupted (it stored the day number
     * as the start date: see ReadingPlanDao.updatePlan). Healed to "today is the day you are on",
     * written back once; progress is untouched. While the plan [awaitsCopy] it is healed only for the caller.
     */
    suspend fun getStartDate(planCode: String): DbDate? {
        // A queued reset must land before deciding whether this plan is already started.
        writes.join(WRITE_KEY)
        val dao = readingPlanDao
        val plan = dao.getPlan(planCode) ?: return null
        if (plan.planStartDate.getTime() >= CORRUPT_START_DATE_LIMIT_MS) return plan.planStartDate
        val healed = healedStartDate(calendar, today(), plan.planCurrentDay)
        if (dao.awaitsCopy(planCode)) return healed
        Log.i(TAG, "Healing corrupt start date ${plan.planStartDate.getTime()} of plan $planCode -> $healed")
        plan.planStartDate = healed
        dao.updatePlan(plan)
        return healed
    }

    /**
     * All reading statuses will be deleted that are before the [day] parameter given.
     * Date-based plan statuses are never deleted
     * @param day The current day, all day statuses before this day will be deleted
     */
    fun deleteOldStatuses(planInfo: ReadingPlanInfoDto, day: Int) = writes.launch(WRITE_KEY) {
        if (!planInfo.isDateBasedPlan)
            readingPlanDao.deleteStatusesBeforeDay(planInfo.planCode, day)
    }

    fun setReadingStatus(planCode: String, dayNo: Int, status: String) = writes.launch(WRITE_KEY) {
        readingPlanDao.addPlanStatus(
            ReadingPlanStatus(planCode, dayNo, status, canonicalReadingPlanStatusId(planCode, dayNo))
        )
    }

    /** @throws ReadingPlanAwaitsCopyException when the plan [awaitsCopy]; nothing is written. */
    suspend fun startPlan(planCode: String, date: DbDate = today()) {
        // Join before taking the mutex: queued current-day writes also acquire it.
        writes.join(WRITE_KEY)
        writePlan(planCode) { plan ->
            plan?.apply { planStartDate = date } ?: ReadingPlan(planCode, date, id = canonicalReadingPlanId(planCode))
        }
    }

    /** Nothing is deleted when the plan [awaitsCopy]: the caller checks that first. */
    fun resetPlan(planCode: String): Job = writes.launch(WRITE_KEY) {
        val dao = readingPlanDao
        if (dao.awaitsCopy(planCode)) throw ReadingPlanAwaitsCopyException(planCode)
        Log.i(TAG, "Now resetting plan $planCode in database. Removing start date, current day, and read statuses")
        if (dao.isCopyUnfinished()) {
            // The user goes on without the copy. Its rows that have not arrived cannot be deleted yet: remembered until they have.
            dao.rememberReset(COPY_CONTINUED_KEY_PREFIX + planCode, currentTimeMillis())
            // The other devices need not wait for that: deleting a row that has not arrived would log nothing.
            if (dao.getPlan(planCode) == null)
                dao.updatePlan(ReadingPlan(planCode, today(), id = canonicalReadingPlanId(planCode)))
        }
        dao.deleteStatusesForPlan(planCode)
        dao.deletePlanInfo(planCode)
    }

    suspend fun getCurrentDay(planCode: String): Int =
        max(readingPlanDao.getPlan(planCode)?.planCurrentDay ?: 0,1)

    /**
     * The write is launched; a caller that reads the day back afterwards must join the returned [Job]. Nothing is
     * written when the plan [awaitsCopy]: the caller checks that first.
     */
    fun setCurrentDay(planCode: String, dayNo: Int): Job = writes.launch(WRITE_KEY) {
        writePlan(planCode) { plan ->
            plan?.apply { planCurrentDay = dayNo } ?: ReadingPlan(planCode, today(), dayNo, canonicalReadingPlanId(planCode))
        }
    }

    companion object {
        private val TAG = ReadingPlanRepository::class.simpleName ?: "ReadingPlanRepository"
        private const val WRITE_KEY = "reading-plan-writes"

        /** No real start date is before 2 Jan 1970; the corrupt rows hold a day number (ms). */
        const val CORRUPT_START_DATE_LIMIT_MS = 100_000_000L

        internal fun healedStartDate(calendar: LocalCalendar, today: DbDate, currentDay: Int): DbDate =
            DbDate(calendar.addDays(today.getTime(), -(max(currentDay, 1) - 1)))
    }
}
