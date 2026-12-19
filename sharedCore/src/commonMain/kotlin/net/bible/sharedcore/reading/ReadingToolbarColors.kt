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

package net.bible.sharedcore.reading

/**
 * Classic's `defaultWorkspaceColor` (`app/.../database/WorkspaceEntities.kt:41`), duplicated here
 * because `:sharedCore` cannot see the Android database module. It doubles as the **"not set"
 * sentinel** — see [isWorkspaceColorSet].
 */
const val DEFAULT_WORKSPACE_COLOR_ARGB: Int = 0xFF444444.toInt()

/**
 * Whether the user actually chose a workspace colour.
 *
 * The column default is `NULL` but the Kotlin field default — and what "reset to default" writes
 * (`WorkspaceServiceImpl.kt:125-126`, `WorkspaceSelectorActivity.kt:566`) — is
 * [DEFAULT_WORKSPACE_COLOR_ARGB], so BOTH count as not set. Accepted side effect: a user who
 * deliberately picks `#444444` gets the untinted default look; in exchange "reset to default"
 * behaves correctly with no migration.
 * `abColorScheme` uses this in NORMAL mode to select the stock Material 3 scheme; MONOCHROME and
 * COLOR_EINK ignore it.
 */
fun isWorkspaceColorSet(workspaceArgb: Int?): Boolean =
    workspaceArgb != null && workspaceArgb != DEFAULT_WORKSPACE_COLOR_ARGB
