/*
 * Copyright (c) 2023 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.service.cloudsync

import net.bible.android.database.SyncConfiguration
import net.bible.sharedcore.platform.cloud.CloudFile
import net.bible.sharedcore.platform.cloud.CloudFileStore
import okio.Path

interface CloudAdapter : CloudFileStore {
    /**
     * Lists changed named files directly inside [folderIds], all immediate folders of [rootFolderId].
     * Providers may query the root once, but must return a complete result with exact parent matching.
     * The default retains the provider's existing per-folder listing behavior.
     */
    suspend fun listChangedFilesInFolders(
        rootFolderId: String,
        folderIds: List<String>,
        name: String,
        createdTimeAtLeast: Long,
    ): List<CloudFile> =
        listFiles(parentsIds = folderIds, name = name, createdTimeAtLeast = createdTimeAtLeast)

    /**
     * Uploads [file] as [name] into [parentId] only when no file of that name is there yet: throws
     * [CloudFileExistsException] when one is really there, where the provider can tell (WebDAV: `If-None-Match: *`, a
     * refusal checked against the path). Patches use it,
     * so a number already taken is never replaced (#4298). The default is [upload]: on Google Drive names may repeat
     * and an upload never replaces a file.
     */
    suspend fun uploadNew(name: String, file: Path, parentId: String): CloudFile = upload(name, file, parentId)

    suspend fun isSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String): Boolean
    suspend fun makeSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String)
    suspend fun getConfigs(dbDef: SyncableDatabaseAccessor<*>): List<SyncConfiguration>
}

/** [CloudAdapter.uploadNew] found a file of that name already there; nothing was written. */
class CloudFileExistsException(message: String, cause: Throwable? = null) : okio.IOException(message, cause)
