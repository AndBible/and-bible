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
package net.bible.android.view.activity.base

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.bible.sharedcore.event.EventSource
import net.bible.sharedcore.event.Events

/** Whether the app as a whole is on screen. */
enum class AppPosition { FOREGROUND, BACKGROUND }

/** Allow operations form middle tier that require a reference to the current Activity
 *
 * @author Martin Denham [mjdenham at gmail dot com]
 */

object CurrentActivityHolder {
    private val activities = ArrayList<ActivityBase>()
    private val currentActivityState = MutableStateFlow<Pair<ActivityBase?, Boolean>>(null to false)
    val currentActivityChanges = currentActivityState.asStateFlow()

    private fun publishCurrentActivity() {
        val activity = currentActivity
        currentActivityState.value = activity to (activity != null && !activity.isFinishing && !activity.isDestroyed)
    }

    fun activityFinishing(activity: ActivityBase) {
        if (activity == currentActivity) currentActivityState.value = activity to false
    }

    private var positionSource = EventSource<AppPosition>()
    /** The first activity started or the last one stopped or destroyed; synchronous on the caller's thread. */
    val appPositionChanges: Events<AppPosition> get() = positionSource

    @VisibleForTesting internal fun notifyAppPosition(position: AppPosition) {
        positionSource.emit(position)
    }

    @VisibleForTesting fun resetSubscribersForTest() { positionSource = EventSource() }

    /**
     * Test start: forgets the activities earlier tests left. Robolectric destroys a test's application but not
     * necessarily the activities a test built and never stopped, so without this a test (any class, one JVM) can
     * start with "an activity is already active" and never see its first activation as [AppPosition.FOREGROUND].
     */
    @VisibleForTesting fun forgetActivitiesForTest() {
        activities.clear()
        currentActivityState.value = null to false
    }

    /** Puts back activities saved with [liveActivitiesForTest] after [forgetActivitiesForTest], without activation side effects. */
    @VisibleForTesting fun restoreActivitiesForTest(saved: List<ActivityBase>) {
        activities.clear()
        activities.addAll(saved)
        publishCurrentActivity()
    }

    /** Activities a finished test left activated. Reset joins their owners before closing the database. */
    @VisibleForTesting fun liveActivitiesForTest(): List<ActivityBase> = activities.toList()

    val currentActivity: ActivityBase? get() = try { activities.last() } catch (e: NoSuchElementException) {null}

    /**
     * The incoming Activity is unfrozen and every Activity underneath it is frozen — see
     * [ActivityBase.freeze] for what that is and for why it is still here.
     *
     * The freeze/unfreeze hooks stay although no Activity overrides them since slice 8 deleted
     * `MainBibleActivity`: a SECOND live `NavHostComposeActivity` is still reachable (the host is `singleTop`, so a host started
     * from another Activity on top, such as `InstallZipComposeActivity`'s forward, stacks above the first), and whether that host needs a real `freeze()` (two instances each subscribed to
     * the owner `Events` streams) is an open question recorded in the slice 8 plan (Correction 11) -- not decided by deleting the hook.
     *
     * The FOREGROUND/BACKGROUND event pair is unrelated to any of this — it is about the app as a
     * whole.
     */
    fun activate(activity: ActivityBase) {
        if(activity == currentActivity) return
        val wasEmpty = activities.isEmpty()
        activities.add(activity)
        publishCurrentActivity()
        activity.unFreeze()
        if (wasEmpty) {
            notifyAppPosition(AppPosition.FOREGROUND)
        } else {
            for (a in activities.filterNot { it == activity }) {
                a.freeze()
            }
        }
    }

    /** Removes every reference to [activity] (stopped or destroyed); the current activity changes only if it was this one. */
    fun deactivate(activity: ActivityBase) {
        val wasCurrent = activity === currentActivity
        // An activity can have been brought to the top again without stopping first.
        if (!activities.removeAll { it === activity } || !wasCurrent) return
        publishCurrentActivity()
        if (activities.isEmpty()) {
            notifyAppPosition(AppPosition.BACKGROUND)
        } else {
            currentActivity!!.unFreeze()
        }
    }

    fun runOnUiThread(runnable: Runnable) {
        currentActivity?.runOnUiThread(runnable)
    }
}
