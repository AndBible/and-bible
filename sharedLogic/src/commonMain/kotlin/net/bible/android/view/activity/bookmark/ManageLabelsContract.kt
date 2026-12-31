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
package net.bible.android.view.activity.bookmark

import net.bible.android.control.page.window.WorkspaceChanges
import net.bible.android.database.IdType
import net.bible.android.database.WorkspaceEntities
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.AppJson
import kotlinx.serialization.Serializable

/**
 * The `ManageLabels` intent contract, lifted out of the activity itself because the classic
 * `ManageLabels` screen is being deleted (Batch Z-late phase 1) while four Compose screens and the
 * reading view still exchange this payload.
 *
 * Wrapped in an object rather than declared at top level so that `Mode` — a name far too generic
 * for a shared package — stays qualified at every call site, exactly as it was when nested in the
 * activity.
 *
 * The payload is encoded and decoded with the shared `AppJson` (`net.bible.sharedcore.platform`),
 * named explicitly in `toJSON`/`fromJSON`. The old `ManageLabels.kt` imported `AppJson` and also
 * declared a same-package `val json` with different settings; the import won, but relying on that
 * resolution rule is how a payload quietly starts rejecting unknown properties, so no competing
 * `json` is declared here. Same shape as `RepositoryData` in `download/CustomRepositoryEditor.kt`.
 */
object ManageLabelsContract {
    enum class Mode {STUDYPAD, WORKSPACE, ASSIGN, HIDELABELS}

    @Serializable
    data class ManageLabelsData(
        val mode: Mode,
        val selectedLabels: MutableSet<IdType> = mutableSetOf(),
        val autoAssignLabels: MutableSet<IdType> = mutableSetOf(),
        val deletedLabels: MutableSet<IdType> = mutableSetOf(),
        val deletedLabelsWithOrphanedBookmarks: MutableSet<IdType> = mutableSetOf(),
        val changedLabels: MutableSet<IdType> = mutableSetOf(),

        var autoAssignPrimaryLabel: IdType? = null,
        var bookmarkPrimaryLabel: IdType? = null,

        val isWindow: Boolean = false,

        /** False when the labelled bookmarks take no primary label from this payload (the bookmark list): the editor hides its "main label" switch. */
        val bookmarkPrimaryApplies: Boolean = true,

        /**
         * What [selectedLabels] was when the bookmark list asked, less the labels deleted since. Unlike the controller's
         * seeds it survives "Edit labels", where the full screen starts from the sheet's ticks. Null: not asked by the list.
         */
        var originalLabels: Set<IdType>? = null,

        var reset: Boolean = false,
    ) {
        /**
         * False when the ticks are back where they started: the bookmarks of a mixed selection then keep their own labels
         * instead of each getting the labels of all.
         */
        val bookmarkLabelsChanged: Boolean get() = selectedLabels != originalLabels

        val showUnassigned: Boolean get() = setOf(Mode.HIDELABELS, Mode.WORKSPACE).contains(mode)
        val showCheckboxes: Boolean get() = setOf(Mode.HIDELABELS, Mode.ASSIGN).contains(mode)
        val hasResetButton: Boolean get() = setOf(Mode.WORKSPACE, Mode.HIDELABELS).contains(mode)
        val hasReOrderButton: Boolean get() = setOf(Mode.HIDELABELS, Mode.ASSIGN, Mode.WORKSPACE).contains(mode)
        val workspaceEdits: Boolean get() = setOf(Mode.WORKSPACE, Mode.ASSIGN).contains(mode)
        val primaryShown: Boolean get() = setOf(Mode.WORKSPACE, Mode.ASSIGN).contains(mode)
        val showActiveCategory: Boolean get() = setOf(Mode.WORKSPACE, Mode.ASSIGN, Mode.HIDELABELS).contains(mode)
        val hideCategories: Boolean get() = setOf(Mode.STUDYPAD).contains(mode)

        val contextSelectedItems: MutableSet<IdType> get() =
            when (mode) {
                Mode.WORKSPACE -> autoAssignLabels
                else -> selectedLabels
            }

        var contextPrimaryLabel: IdType? get() =
            when (mode) {
                Mode.WORKSPACE -> autoAssignPrimaryLabel
                Mode.ASSIGN -> bookmarkPrimaryLabel
                else -> null
            }
            set(value) =
                when (mode) {
                    Mode.WORKSPACE -> autoAssignPrimaryLabel = value
                    Mode.ASSIGN -> bookmarkPrimaryLabel = value
                    else -> {}
                }

        fun toJSON(): String = AppJson.encodeToString(serializer(), this)
        fun applyFrom(workspaceSettings: WorkspaceEntities.WorkspaceSettings?): ManageLabelsData {
            workspaceSettings?: return this
            autoAssignLabels.addAll(workspaceSettings.autoAssignLabels)
            autoAssignPrimaryLabel = workspaceSettings.autoAssignPrimaryLabel
            return this
        }

        companion object {
            fun fromJSON(str: String): ManageLabelsData = AppJson.decodeFromString(serializer(), str)
        }
    }
}

fun WorkspaceEntities.WorkspaceSettings.updateFrom(resultData: ManageLabelsContract.ManageLabelsData) {
    Log.i("ManageLabels", "WorkspaceEntities.updateRecentLabels")
    autoAssignLabels = resultData.autoAssignLabels.toSet()
    autoAssignPrimaryLabel = resultData.autoAssignPrimaryLabel
    WorkspaceChanges.notifySettingsEdited()
}
