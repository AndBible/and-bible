/*
 * Copyright (c) 2020-2024 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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
@file:OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)

package net.bible.android.view.activity.download

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import net.bible.android.control.download.DocumentStatus
import net.bible.android.control.download.DocumentStatus.DocumentInstallStatus
import net.bible.sharedcore.event.Events
import net.bible.sharedcore.event.Subscription
import net.bible.sharedcore.navigation.DocInstallStatus
import kotlin.concurrent.Volatile

/** Live per-row download status for one document, as consumed by the Compose Download screen. */
@kotlin.native.HiddenFromObjC
data class RowDownloadStatus(val status: DocInstallStatus, val percentDone: Int, val waiting: Boolean = false)

/**
 * Bridges `DownloadControl.progress` into a [StateFlow] the Compose Download screen observes for
 * live per-row progress. Only emissions after [register] arrive (synchronously, on the emitting thread).
 *
 * The statuses carry the Book's `repoIdentity`, so [startCatalogue] must be supplied a repoIdentity -> docId mapping;
 * statuses for unknown repoIdentities are dropped.
 */
@kotlin.native.HiddenFromObjC
class DownloadProgressBridge {
    private val _statuses = MutableStateFlow<Map<String, RowDownloadStatus>>(emptyMap())
    /** The latest status of each document since [startCatalogue], [forgetStatuses] or [forgetStatus], keyed by docId. */
    val statuses: StateFlow<Map<String, RowDownloadStatus>> = _statuses.asStateFlow()

    @Volatile
    private var repoIdentityToDocId: Map<String, String> = emptyMap()

    /**
     * Call before the statuses of a new catalogue are read. The statuses so far are forgotten: the catalogue has them,
     * and one kept here would later bring back the state of a document that has been deleted since. From here on every
     * status is kept, so none that comes while the catalogue is being built is lost.
     */
    fun startCatalogue(repoIdentityToDocId: Map<String, String>) {
        this.repoIdentityToDocId = repoIdentityToDocId
        forgetStatuses()
    }

    /** Forgets the statuses so far; the caller then reads the current ones from `DownloadControl`. */
    fun forgetStatuses() {
        _statuses.value = emptyMap()
    }

    /** Forgets the status of one document whose transfer is over; the caller then reads the current one. */
    fun forgetStatus(docId: String) {
        _statuses.update { it - docId }
    }

    private var subscription: Subscription? = null

    fun register(progress: Events<DocumentStatus>) {
        subscription?.cancel()
        subscription = progress.subscribe { status -> handle(status) }
    }

    fun unregister() {
        subscription?.cancel()
        subscription = null
    }

    private fun handle(status: DocumentStatus) {
        val docId = repoIdentityToDocId[status.id] ?: return
        val row = RowDownloadStatus(translate(status.documentInstallStatus), status.percentDone, status.waiting)
        // Atomic: several transfers run at once, each reporting on its own thread.
        _statuses.update { it + (docId to row) }
    }

    private fun translate(status: DocumentInstallStatus): DocInstallStatus = when (status) {
        DocumentInstallStatus.NOT_INSTALLED -> DocInstallStatus.NOT_INSTALLED
        DocumentInstallStatus.INSTALLED -> DocInstallStatus.INSTALLED
        DocumentInstallStatus.UPGRADE_AVAILABLE -> DocInstallStatus.UPGRADE_AVAILABLE
        DocumentInstallStatus.BEING_INSTALLED -> DocInstallStatus.BEING_INSTALLED
        DocumentInstallStatus.ERROR_DOWNLOADING -> DocInstallStatus.ERROR_DOWNLOADING
        DocumentInstallStatus.INSTALL_CANCELLED -> DocInstallStatus.INSTALL_CANCELLED
    }
}
