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

package net.bible.service.common

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import net.bible.android.database.progress.GlobalReadingProgressSettings
import net.bible.sharedcore.event.EventSource
import net.bible.sharedcore.event.Events

/**
 * Serializable bundle of all reading progress settings, used for communication with Vue.js.
 */
@Serializable
data class ReadingProgressSettingsBundle(
    val autoMarkMemorized: Boolean = true,
    val memorizeTypeFullWords: Boolean = false,
    val memorizeWordVisibility: String = "light",
    val memorizeErrorHeatmap: Boolean = true,
    val memorizeScrambleHideUsed: Boolean = false,
    val memorizeIncludeReference: Boolean = true,
)

/** What a page changed: a field it left out is null and keeps its stored value. */
@Serializable
private data class ReadingProgressSettingsChanges(
    val autoMarkMemorized: Boolean? = null,
    val memorizeTypeFullWords: Boolean? = null,
    val memorizeWordVisibility: String? = null,
    val memorizeErrorHeatmap: Boolean? = null,
    val memorizeScrambleHideUsed: Boolean? = null,
    val memorizeIncludeReference: Boolean? = null,
)

/**
 * Accessor for global reading progress settings stored in the syncable ProgressDatabase.
 * Each property reads and writes the [ReadingProgressSettingsStore] snapshot of the
 * [GlobalReadingProgressSettings] singleton row; the store persists writes in submission order.
 */
object ReadingProgressSettings {
    private val _changed = EventSource<Unit>()

    /**
     * Fires after a write that open BibleViews must re-read: the settings screen and the JS bridge call
     * [notifyChanged]. The property setters do not notify, as before (replaces `ReadingProgressSettingsChangedEvent`).
     */
    val changed: Events<Unit> get() = _changed

    fun notifyChanged() = _changed.emit(Unit)

    private val store: ReadingProgressSettingsStore get() = org.koin.mp.KoinPlatform.getKoin().get<ReadingProgressSettingsStore>()

    /** Re-reads the row after a cloud sync wrote it below the store. */
    suspend fun reloadAfterSync() = store.reloadAndAwait()

    private fun getOrDefault(): GlobalReadingProgressSettings = store.current

    private fun update(transform: GlobalReadingProgressSettings.() -> GlobalReadingProgressSettings) {
        // Atomic read-modify-write: concurrent setters must not lose each other's fields.
        store.update(transform)
    }

    var autoMarkMemorized: Boolean
        get() = getOrDefault().autoMarkMemorized
        set(value) = update { copy(autoMarkMemorized = value) }

    var memorizeTypeFullWords: Boolean
        get() = getOrDefault().memorizeTypeFullWords
        set(value) = update { copy(memorizeTypeFullWords = value) }

    var memorizeWordVisibility: String
        get() = getOrDefault().memorizeWordVisibility
        set(value) = update { copy(memorizeWordVisibility = value) }

    var memorizeErrorHeatmap: Boolean
        get() = getOrDefault().memorizeErrorHeatmap
        set(value) = update { copy(memorizeErrorHeatmap = value) }

    var memorizeScrambleHideUsed: Boolean
        get() = getOrDefault().memorizeScrambleHideUsed
        set(value) = update { copy(memorizeScrambleHideUsed = value) }

    var memorizeIncludeReference: Boolean
        get() = getOrDefault().memorizeIncludeReference
        set(value) = update { copy(memorizeIncludeReference = value) }

    var activeCycle: Int
        get() = getOrDefault().activeCycle
        set(value) = update { copy(activeCycle = value) }

    fun getBundle(): ReadingProgressSettingsBundle {
        val s = getOrDefault()
        return ReadingProgressSettingsBundle(
            autoMarkMemorized = s.autoMarkMemorized,
            memorizeTypeFullWords = s.memorizeTypeFullWords,
            memorizeWordVisibility = s.memorizeWordVisibility,
            memorizeErrorHeatmap = s.memorizeErrorHeatmap,
            memorizeScrambleHideUsed = s.memorizeScrambleHideUsed,
            memorizeIncludeReference = s.memorizeIncludeReference,
        )
    }

    /**
     * Applies the fields present in [json], a partial [ReadingProgressSettingsBundle]. The page sends only what its user
     * changed, because its other values can be older than a sync that is already stored here (#4356).
     */
    fun setBundleFromJson(json: String) {
        val changes = Json.decodeFromString<ReadingProgressSettingsChanges>(json)
        update {
            copy(
                autoMarkMemorized = changes.autoMarkMemorized ?: autoMarkMemorized,
                memorizeTypeFullWords = changes.memorizeTypeFullWords ?: memorizeTypeFullWords,
                memorizeWordVisibility = changes.memorizeWordVisibility ?: memorizeWordVisibility,
                memorizeErrorHeatmap = changes.memorizeErrorHeatmap ?: memorizeErrorHeatmap,
                memorizeScrambleHideUsed = changes.memorizeScrambleHideUsed ?: memorizeScrambleHideUsed,
                memorizeIncludeReference = changes.memorizeIncludeReference ?: memorizeIncludeReference,
            )
        }
    }

    /** Encodes defaults too: the JS update listener merges with `Object.assign`, so omitted fields could never be reset. */
    private val fullBundleJson = Json { encodeDefaults = true }

    fun getBundleAsJson(): String {
        return fullBundleJson.encodeToString(ReadingProgressSettingsBundle.serializer(), getBundle())
    }
}
