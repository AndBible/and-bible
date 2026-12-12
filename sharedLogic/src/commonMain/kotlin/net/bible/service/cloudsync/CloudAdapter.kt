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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import net.bible.service.common.asyncMap
import net.bible.sharedcore.platform.cloud.CloudFile
import net.bible.sharedcore.platform.cloud.CloudFileStore
import okio.Path

/**
 * Folder listings (one request each, or more) that run at once: every join adds a device folder. CloudSync shares one
 * limit ([newFolderListingSlots]) over every category of a sync pass, which lists the categories concurrently.
 */
const val MAX_PARALLEL_FOLDER_LISTINGS = 6

/** A limit of [MAX_PARALLEL_FOLDER_LISTINGS] concurrent folder listings, for [CloudAdapter.listPatchFolders]. */
fun newFolderListingSlots() = Semaphore(MAX_PARALLEL_FOLDER_LISTINGS)

/**
 * One device folder of [CloudAdapter.listPatchFolders]: its files are listed from [createdTimeAtLeast] on (null: in
 * full). [unchangedToken] is what an earlier listing of this folder returned in [PatchFolderListing.tokens]; the caller
 * passes it only when everything that listing found has been applied, and when the folder may be left out if unchanged.
 * [listingClockOffsetMs] is the [CloudAdapter.listingClockOffsetMs] the caller converted [createdTimeAtLeast] to this
 * device's clock with: an adapter that converts it back uses the same one (null: its current one), so a response that
 * moved the offset since (a node or proxy whose clock differs) cannot shift the bound (#4299 follow-up review).
 */
class PatchFolderQuery(
    val folderId: String, val createdTimeAtLeast: Long?, val unchangedToken: String? = null,
    val listingClockOffsetMs: Long? = null,
)

/**
 * The files of a [CloudAdapter.listPatchFolders] call, and per folder an opaque token that says what the folder held
 * when it was listed (see [PatchFolderQuery.unchangedToken]); an adapter that cannot tell returns none.
 */
class PatchFolderListing(val files: List<CloudFile>, val tokens: Map<String, String> = emptyMap())

interface CloudAdapter : CloudFileStore {
    /**
     * How far the clock that [listPatchFolders] filters by runs ahead of this device's clock, as last seen. The file
     * times and lower bounds this adapter exchanges are in this device's clock; an adapter that converts them from
     * another clock (WebDAV: the server's, by the `Date` header) returns that offset, so CloudSync can store its patch
     * listing watermarks in the listing's own clock, where a correction of this device's clock does not move them
     * (#4299 follow-up). 0: the times are not converted (Google Drive: the server's; Nextcloud: the uploader's).
     */
    val listingClockOffsetMs: Long get() = 0L

    /**
     * [file]'s time in the clock [listPatchFolders] filters by, as the server listed it: no conversion with
     * [listingClockOffsetMs], whose readings can disagree between responses. CloudSync stores its listing-clock
     * watermarks from it. The default is [CloudFile.createdTime] (Google Drive: the server's; Nextcloud: the uploader's
     * clock, the `modifiedTimestamp` its listing filters by, which it also hands out as [CloudFile.serverModifiedTime]).
     */
    fun listingClockTime(file: CloudFile): Long = file.createdTime

    /**
     * True when deleting a folder can delete files in it that a listing of it has not shown yet: a file-tree store whose
     * listing is a local replica that a sync daemon fills over time (iCloud Drive: deleting the directory deletes it in
     * the cloud with every file the device has not received yet). CloudSync then never deletes a superseded device
     * folder as a whole, only the patch files it listed and applied, one by one (#4300 review A I-1). False (the default)
     * for a server whose listing is the server's own (Google Drive, Nextcloud, WebDAV).
     */
    val folderDeleteMayDropUnlistedFiles: Boolean get() = false

    /**
     * Lists the patch files of several device folders, each from its own lower bound. A folder whose
     * [PatchFolderQuery.unchangedToken] the adapter recognises as unchanged may be answered with no files (nothing new
     * there). Every listing request holds one of [slots] while it runs (a caller shares them between concurrent calls
     * to bound the requests in flight over all of them). The default lists folders that share a bound together (Google
     * Drive: one query per bound, up to its parents limit per query; the chunks of one bound run one after another).
     */
    suspend fun listPatchFolders(
        folders: List<PatchFolderQuery>, slots: Semaphore = newFolderListingSlots(),
    ): PatchFolderListing = PatchFolderListing(
        folders.groupBy({ it.createdTimeAtLeast }, { it.folderId }).entries.toList()
            .asyncMap { (from, ids) -> slots.withPermit { listFiles(parentsIds = ids, createdTimeAtLeast = from) } }
            .flatten()
    )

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
