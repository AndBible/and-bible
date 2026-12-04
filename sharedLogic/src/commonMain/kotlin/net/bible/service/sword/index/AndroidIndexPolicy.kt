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
package net.bible.service.sword.index

import net.bible.sharedcore.platform.CoreStrings
import org.crosswire.jsword.index.IndexManager
import org.crosswire.jsword.index.IndexPolicyAdapter
import org.crosswire.jsword.index.fts.FtsIndexManager

/**
 * @author Martin Denham [mjdenham at gmail dot com]
 */
class AndroidIndexPolicy : IndexPolicyAdapter() {
    override fun getRAMBufferSize(): Int {
        return 1
    }

    override fun isSerial(): Boolean {
        return true
    }
}

/**
 * Prepares [this] manager for an app-driven index build: the low-memory serial [AndroidIndexPolicy], and the progress
 * job name ("Creating index for X…") taken from the app's translatable [CoreStrings] instead of JSword's untranslatable
 * `JSMsg` text. Every app entry point that schedules an index build calls this first.
 */
fun IndexManager.configureForApp(strings: () -> CoreStrings) {
    indexPolicy = AndroidIndexPolicy()
    (this as? FtsIndexManager)?.jobNameProvider = { book -> strings().creatingIndexFor(book.name) }
}
