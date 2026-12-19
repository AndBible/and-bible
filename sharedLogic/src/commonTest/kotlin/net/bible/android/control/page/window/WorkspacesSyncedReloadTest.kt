/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 * AndBible is free software under the GNU General Public License, version 3 or later.
 */
package net.bible.android.control.page.window

import kotlinx.coroutines.test.runTest
import net.bible.android.database.IdType
import net.bible.android.database.LogEntry
import net.bible.android.database.LogEntryTypes
import kotlin.test.Test
import kotlin.test.assertEquals

/** [applyWorkspacesSynced]: which synced rows reload the current workspace, shared by Android and iOS/desktop (#4285). */
class WorkspacesSyncedReloadTest {
    private val current = IdType()
    private val first = IdType()
    private val window = IdType()

    private fun entry(table: String, id: IdType, type: LogEntryTypes = LogEntryTypes.UPSERT) =
        LogEntry(table, id, IdType.empty(), type, 0L, "other-device")

    /** Runs the decision over a fake host; returns what it did. */
    private fun run(vararg entries: LogEntry): List<String> {
        val calls = mutableListOf<String>()
        var workspace = current
        runTest {
            applyWorkspacesSynced(
                entries.toList(),
                currentWorkspaceId = { workspace },
                currentWindowIds = { if (workspace == current) listOf(window) else emptyList() },
                switchToFirstWorkspace = { workspace = first; calls += "first" },
                reloadWorkspace = { calls += "reload ${if (it == current) "current" else if (it == first) "first" else it}" },
            )
        }
        return calls
    }

    @Test fun theCurrentWorkspaceRowReloadsIt() = assertEquals(listOf("reload current"), run(entry("Workspace", current)))

    @Test fun aWindowOrPageManagerOfTheCurrentWorkspaceReloadsItOnce() =
        assertEquals(listOf("reload current"), run(entry("Window", window), entry("PageManager", window)))

    @Test fun rowsOfOtherWorkspacesAreIgnored() =
        assertEquals(emptyList(), run(entry("Workspace", IdType()), entry("Window", IdType()), entry("HistoryItem", window)))

    @Test fun aDeletedCurrentWorkspaceFallsBackToTheFirst() =
        assertEquals(listOf("first"), run(entry("Workspace", current, LogEntryTypes.DELETE), entry("Window", window)))

    @Test fun afterTheFallbackAChangeOfTheFirstWorkspaceReloadsIt() =
        assertEquals(listOf("first", "reload first"), run(entry("Workspace", current, LogEntryTypes.DELETE), entry("Workspace", first)))
}
