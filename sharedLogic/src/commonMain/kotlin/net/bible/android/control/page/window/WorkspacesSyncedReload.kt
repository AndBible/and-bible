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

package net.bible.android.control.page.window

import net.bible.android.database.IdType
import net.bible.android.database.LogEntry
import net.bible.android.database.LogEntryTypes

/**
 * What a host does after a cloud sync wrote workspace/window rows (`DatabaseContainer.workspacesSynced`), shared by
 * Android (`ReadingCommands.applyWorkspacesUpdatedViaSync`) and the iOS/desktop host (#4285). Classic
 * `MainBibleActivity`'s subscription, verbatim: when the current workspace was deleted on another device,
 * [switchToFirstWorkspace]; then, when the (now) current workspace row or one of its windows/page managers changed,
 * [reloadWorkspace] it from the database.
 *
 * The reload must not save the in-memory workspace first: that copy holds the pre-sync settings (StudyPad cursors,
 * labels) and would write them back over the synced row. A reload replaces the repository's saved snapshot, so a
 * later local save compares against the synced state and keeps it.
 */
suspend fun applyWorkspacesSynced(
    entries: List<LogEntry>,
    currentWorkspaceId: () -> IdType,
    currentWindowIds: () -> Collection<IdType>,
    switchToFirstWorkspace: suspend () -> Unit,
    reloadWorkspace: suspend (IdType) -> Unit,
) {
    val workspaceDeleted = entries.any {
        it.tableName == "Workspace" && it.type == LogEntryTypes.DELETE && it.entityId1 == currentWorkspaceId()
    }
    if (workspaceDeleted) switchToFirstWorkspace()

    val windowIds = currentWindowIds()
    val windowsChanged = entries.any { it.tableName in WINDOW_TABLES && it.entityId1 in windowIds }
    val workspaceChanged = entries.any {
        it.tableName == "Workspace" && it.type == LogEntryTypes.UPSERT && it.entityId1 == currentWorkspaceId()
    }
    if (windowsChanged || workspaceChanged) reloadWorkspace(currentWorkspaceId())
}

private val WINDOW_TABLES = setOf("Window", "PageManager")
