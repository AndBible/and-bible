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
package net.bible.service.download

import okio.FileSystem
import okio.IOException
import okio.Path
import org.crosswire.common.progress.Progress
import org.crosswire.common.util.KFiles
import org.crosswire.common.util.KUri
import org.crosswire.common.util.NetUtil
import org.crosswire.jsword.book.install.InstallException
import org.crosswire.jsword.book.install.SwordArchive
import org.crosswire.jsword.book.install.sword.HttpsSwordInstaller

/**
 * A SWORD repository whose catalog on the device is replaced only by a readable one. The base class writes the
 * answer of the server over it first, also when that is the block page of a network filter, and only logs that
 * it cannot be read (#4408).
 */
class ValidatingSwordInstaller : HttpsSwordInstaller() {
    override suspend fun download(job: Progress?, dir: String?, file: String?, dest: KUri?) {
        if (file != FILE_LIST_GZ) return super.download(job, dir, file, dest)
        val temporaries = mutableListOf<Path>()
        try {
            val catalog = NetUtil.getTemporaryURI("swd", ".tar.gz")
            temporaries += NetUtil.toPath(catalog)
            super.download(job, dir, file, catalog)
            val unpacked = NetUtil.toPath(NetUtil.getTemporaryURI("swd", ".zip"))
            temporaries += unpacked
            SwordArchive.tarGzConfsToZip(NetUtil.toPath(catalog), unpacked)
            FileSystem.SYSTEM.copy(NetUtil.toPath(catalog), NetUtil.toPath(dest!!))
        } catch (e: IOException) {
            throw InstallException("Unreadable catalog of $host", e)
        } finally {
            temporaries.forEach { KFiles.delete(it) }
        }
    }

    companion object {
        /** An installer for the same repository as [installer]. */
        fun replacing(installer: HttpsSwordInstaller) = ValidatingSwordInstaller().apply {
            setHost(installer.getHost())
            setPackageDirectory(installer.getPackageDirectory())
            setCatalogDirectory(installer.getCatalogDirectory())
            setIndexDirectory(installer.getIndexDirectory())
            setProxyHost(installer.getProxyHost())
            setProxyPort(installer.getProxyPort())
        }
    }
}
