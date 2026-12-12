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

package net.bible.service.cloudsync

import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update

/**
 * Passes in a row whose upload the server refused at every number ([CloudFileExistsException] after every attempt) before
 * it is shown to the user (#4294 follow-up): a fail-closed refusal would otherwise stop the uploads silently. It is shown
 * again every [UPLOAD_REFUSED_PASSES_BETWEEN_REPORTS] refused passes after that, as a toast that was missed must not
 * leave the user unaware for ever.
 */
internal const val UPLOAD_REFUSED_PASSES_BEFORE_REPORT = 3
internal const val UPLOAD_REFUSED_PASSES_BETWEEN_REPORTS = 20

/**
 * Counts, per key (a sync category), the passes whose upload the server refused at every number, since its last upload
 * that worked (or had nothing to send) and since its sync state was removed ([reset], [clear]). Other failed passes
 * neither count nor reset it. In memory only: a fail-closed refusal that lasts is met again by the passes of a new process.
 */
internal class UploadRefusalCounter<K> {
    private val counts = atomic<Map<K, Int>>(emptyMap())

    /**
     * Counts a refused pass of [key]; true for a pass that shows it: the [UPLOAD_REFUSED_PASSES_BEFORE_REPORT]th,
     * then every [UPLOAD_REFUSED_PASSES_BETWEEN_REPORTS]th refused pass after it.
     */
    fun countRefused(key: K): Boolean {
        var count = 0
        counts.update { it + (key to (it[key] ?: 0) + 1).also { (_, c) -> count = c } }
        val since = count - UPLOAD_REFUSED_PASSES_BEFORE_REPORT
        return since >= 0 && since % UPLOAD_REFUSED_PASSES_BETWEEN_REPORTS == 0
    }

    fun reset(key: K) = counts.update { it - key }
    fun clear() { counts.value = emptyMap() }
}
