@file:OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)

package net.bible.sharedui.app.ports

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.IOException

/**
 * Runs [export] for every item, then throws the first [IOException]: what can be exported is, and nothing is left
 * out in silence (#4463, #4464). The later failures are added to the first as suppressed.
 */
@kotlin.native.HiddenFromObjC
suspend fun <T> forEachThenThrow(items: Iterable<T>, export: suspend (T) -> Unit) {
    var failure: IOException? = null
    for (item in items) {
        currentCoroutineContext().ensureActive()
        try {
            export(item)
        } catch (e: IOException) {
            failure?.addSuppressed(e) ?: run { failure = e }
        }
    }
    failure?.let { throw it }
}
