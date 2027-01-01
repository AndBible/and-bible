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

package net.bible.sharedlogic.knowledgegraph

import kotlinx.coroutines.CancellationException
import net.bible.sharedcore.log.Log
import okio.Buffer
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.use

private const val TAG = "KgBaseMap"

/** The largest base map file that is read. */
private const val MAX_SIZE = 1_000_000L

/**
 * The text of the base map file [path], decoded as UTF-8; null when it is not a regular file of at most [MAX_SIZE] bytes
 * or cannot be read.
 */
internal fun readKgBaseMap(path: String, files: FileSystem = FileSystem.SYSTEM): String? = try {
    val file = path.toPath()
    val metadata = files.metadataOrNull(file)
    if (metadata?.isRegularFile != true || (metadata.size ?: 0) > MAX_SIZE) {
        Log.w(TAG, "No readable base map file of at most $MAX_SIZE bytes at $path")
        null
    } else {
        // The file can grow after the look at its size: one byte over the limit is enough to see that.
        val content = Buffer()
        files.source(file).use { source ->
            while (content.size <= MAX_SIZE) {
                if (source.read(content, MAX_SIZE + 1 - content.size) == -1L) break
            }
        }
        if (content.size > MAX_SIZE) {
            Log.w(TAG, "The base map $path is larger than $MAX_SIZE bytes")
            null
        } else content.readUtf8()
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Log.e(TAG, "Reading the base map $path failed", e)
    null
}
