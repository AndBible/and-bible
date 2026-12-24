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
package net.bible.android.view.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Parcel
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.annotation.ColorRes
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.toArgb
import androidx.glance.color.ColorProviders
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.bible.android.activity.R
import net.bible.android.activity.SpeakWidgetManager
import net.bible.android.control.report.StartupCrashGuard
import net.bible.android.control.widget.ListeningRow
import net.bible.android.control.widget.SpeakWidgetStateProducer
import net.bible.service.db.blockingAtEdge
import net.bible.sharedcore.log.Log
import org.koin.mp.KoinPlatform

private const val TAG = "ListeningListRows"

/** How long a row load waits for the speak bookmarks of a process that has just started. */
private const val FIRST_STATE_TIMEOUT_MS = 4_000L

/**
 * The most bytes of rows one update carries where the platform puts them in the update (see [fittingRows]). The system
 * passes an update on in a one-way binder transaction; those share about 500 kB, and an update that does not fit
 * freezes the launcher's widgets.
 */
internal const val ROWS_BYTE_BUDGET = 150_000

/**
 * The rows of the Listening list widget. They are not part of the widget's Glance composition: a `RemoteViewsService`
 * ([ListeningListRowsService]) hands them to the launcher as it scrolls, so an update does not carry them and every
 * bookmark can be reached (#4345). A tap sends its broadcast straight to [ListeningRowReceiver]; Glance's own lazy
 * list would go through an invisible activity.
 */
internal object ListeningListRows {
    /** The scrolling list of widget [appWidgetId], filled by the service. */
    fun list(context: Context, appWidgetId: Int, compact: Boolean): RemoteViews = frame(context).apply {
        @Suppress("DEPRECATION") // The replacement carries every row in the update.
        setRemoteAdapter(R.id.listening_rows, serviceIntent(context, appWidgetId, compact))
    }

    /** The list without rows: only the click template that each row's fill-in intent completes. */
    fun frame(context: Context): RemoteViews = RemoteViews(context.packageName, R.layout.listening_list).apply {
        setPendingIntentTemplate(R.id.listening_rows, ListeningRowReceiver.template(context))
    }

    /** The data tells the lists apart: the platform ignores extras when it compares adapter intents. */
    fun serviceIntent(context: Context, appWidgetId: Int, compact: Boolean) =
        Intent(context, ListeningListRowsService::class.java)
            .setData(Uri.parse("listening://$appWidgetId/${if (compact) COMPACT else WIDE}"))

    fun isCompact(intent: Intent): Boolean = intent.data?.lastPathSegment == COMPACT

    private const val COMPACT = "compact"
    private const val WIDE = "wide"

    /** Makes the placed lists fetch their rows again, keeping their scroll position. */
    suspend fun refresh(context: Context) = withContext(Dispatchers.IO) { // Android 15+ collects the rows in this call
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, SpeakWidgetManager.SpeakBookmarkWidget::class.java))
        @Suppress("DEPRECATION")
        if (ids.isNotEmpty()) manager.notifyAppWidgetViewDataChanged(ids, R.id.listening_rows)
    }

    /** The current rows, opening the app headlessly when the launcher asks a process that has just started. */
    suspend fun load(context: Context): List<ListeningRow> {
        if (StartupCrashGuard.safeMode) return emptyList() // #4176: no Koin
        val entry = widgetEntry()
        if (!entry.appOpens) return emptyList()
        WidgetUpdater.mono.value = entry.mono
        WidgetUpdater.start(context)
        val producer = KoinPlatform.getKoin().get<SpeakWidgetStateProducer>()
        withTimeoutOrNull(FIRST_STATE_TIMEOUT_MS) { producer.awaitFirstState() }
        return producer.state.value.listening
    }
}

/** Serves the Listening list rows to the launcher. */
class ListeningListRowsService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val context = applicationContext
        return ListeningListRowsFactory(
            context, ListeningListRows.isCompact(intent),
            load = { blockingAtEdge { ListeningListRows.load(context) } }, // L1-edge: RemoteViewsFactory callback on a binder thread
            colors = { widgetRowColors(WidgetUpdater.mono.value) },
        )
    }
}

/** The rows of one list. The platform calls [onDataSetChanged] on a binder thread, where it may block. */
internal class ListeningListRowsFactory(
    private val context: Context,
    private val compact: Boolean,
    private val load: () -> List<ListeningRow>,
    private val colors: () -> ColorProviders?,
) : RemoteViewsService.RemoteViewsFactory {
    private class Snapshot(val rows: List<ListeningRow>, val total: Int, val renderer: ListeningRowRenderer)

    @Volatile private var snapshot = Snapshot(emptyList(), 0, ListeningRowRenderer(context, compact, null))

    override fun onCreate() {}
    override fun onDestroy() {}

    override fun onDataSetChanged() {
        try {
            val all = load()
            val renderer = ListeningRowRenderer(context, compact, colors())
            val shown = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) fittingRows(context, all, renderer) else all
            snapshot = Snapshot(shown, all.size, renderer)
        } catch (e: Exception) {
            Log.e(TAG, "Could not load the rows, keeping the earlier ones", e) // an escaping exception would end the app
        }
    }

    /** One more than the rows when some were left out: the last item then says how many are shown. */
    override fun getCount(): Int = snapshot.run { rows.size + if (rows.size < total) 1 else 0 }

    override fun getViewAt(position: Int): RemoteViews = snapshot.run {
        rows.getOrNull(position)?.let { renderer.row(it) }
            // The launcher may still ask for a position of a longer, earlier list.
            ?: if (position == rows.size && rows.size < total) renderer.footer("${rows.size}/$total") else renderer.blank()
    }

    /** What a row shows until it arrives; the platform's default is the word "Loading". */
    override fun getLoadingView(): RemoteViews = snapshot.renderer.blank()
    override fun getViewTypeCount() = 1
    override fun hasStableIds() = true
    override fun getItemId(position: Int): Long = snapshot.rows.getOrNull(position)?.let { stableId(it.bookmarkId) } ?: position.toLong()
}

/** A 64-bit id: a collision, which `String.hashCode` allows, would confuse two rows. */
internal fun stableId(bookmarkId: String): Long = bookmarkId.fold(1125899906842597L) { hash, c -> 31 * hash + c.code }

/**
 * The first rows of [all] that together stay within [budget] bytes. Android 15 and later may convert a service-backed
 * list into one that carries its rows in the update; the platform's own limit there (800 kB) is above what the
 * transaction to the launcher holds.
 */
@RequiresApi(Build.VERSION_CODES.S)
internal fun fittingRows(context: Context, all: List<ListeningRow>, renderer: ListeningRowRenderer, budget: Int = ROWS_BYTE_BUDGET): List<ListeningRow> {
    val views = all.map { renderer.row(it) }
    var count = all.size
    while (count > 0) {
        val bytes = parcelSize(listWithRows(context, views.take(count)))
        if (bytes <= budget) break
        count = minOf(count - 1, (count.toLong() * budget / bytes).toInt())
    }
    return all.take(count)
}

/** The list with [views] in the update itself, which is what the platform's conversion produces. */
@RequiresApi(Build.VERSION_CODES.S)
internal fun listWithRows(context: Context, views: List<RemoteViews>): RemoteViews {
    val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
    views.forEachIndexed { i, v -> items.addItem(i.toLong(), v) }
    return ListeningListRows.frame(context).apply { setRemoteAdapter(R.id.listening_rows, items.build()) }
}

internal fun parcelSize(views: RemoteViews): Int {
    val parcel = Parcel.obtain()
    return try { views.writeToParcel(parcel, 0); parcel.dataSize() } finally { parcel.recycle() }
}

/** The colour roles a row uses, with the resource Glance's dynamic theme takes each from. */
private enum class RowColor(@ColorRes val dynamic: Int, val from: (ColorProviders) -> ColorProvider) {
    TEXT(R.color.glance_colorOnSurface, { it.onSurface }),
    DIM(R.color.glance_colorOnSurfaceVariant, { it.onSurfaceVariant }),
    HIGHLIGHT(R.color.glance_colorPrimaryContainer, { it.primaryContainer }),
    ON_HIGHLIGHT(R.color.glance_colorOnPrimaryContainer, { it.onPrimaryContainer }),
    TRACK(R.color.glance_colorSurfaceVariant, { it.surfaceVariant }),
    FILL(R.color.glance_colorPrimary, { it.primary }),
}

/** The rows' counterpart of [AbWidgetTheme]: a fixed palette, or null for the dynamic system colours (API 31+). */
internal fun widgetRowColors(mono: Boolean): ColorProviders? = when {
    mono -> WidgetColors.monoSystem
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> null
    else -> WidgetColors.system
}

/**
 * Draws rows as plain `RemoteViews`: every value is set on every row, as the launcher reuses the views. From API 31 the
 * colours are resolved by the launcher, so a row follows the night mode and the wallpaper without being sent again.
 */
internal class ListeningRowRenderer(private val context: Context, private val compact: Boolean, private val colors: ColorProviders?) {
    private val day = nightContext(Configuration.UI_MODE_NIGHT_NO)
    private val night = nightContext(Configuration.UI_MODE_NIGHT_YES)

    private fun nightContext(mode: Int): Context = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
    })

    private fun RemoteViews.color(viewId: Int, method: String, role: RowColor) {
        val provider = colors?.let(role.from)
        when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ->
                setInt(viewId, method, provider?.getColor(context)?.toArgb() ?: context.getColor(role.dynamic))
            provider == null -> setColor(viewId, method, role.dynamic)
            else -> setColorInt(viewId, method, provider.getColor(day).toArgb(), provider.getColor(night).toArgb())
        }
    }

    fun blank() = RemoteViews(context.packageName, if (compact) R.layout.listening_row_compact else R.layout.listening_row_wide)

    fun row(row: ListeningRow): RemoteViews = blank().apply {
        setTextViewText(R.id.listening_row_reference, row.reference)
        color(R.id.listening_row_reference, "setTextColor", RowColor.TEXT)
        setViewVisibility(R.id.listening_row_highlight, if (row.current) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.listening_row_pause, if (row.current) View.VISIBLE else View.GONE)
        if (row.current) {
            color(R.id.listening_row_highlight, "setColorFilter", RowColor.HIGHLIGHT)
            color(R.id.listening_row_pause, "setColorFilter", RowColor.ON_HIGHLIGHT)
        }
        if (!compact) {
            setTextViewText(R.id.listening_row_translation, row.translation)
            color(R.id.listening_row_translation, "setTextColor", RowColor.DIM)
            setViewVisibility(R.id.listening_row_repeat, if (row.repeats) View.VISIBLE else View.INVISIBLE)
            if (row.repeats) color(R.id.listening_row_repeat, "setColorFilter", RowColor.DIM)
        }
        // Invisible, not gone, without a percentage (non-Bible bookmarks): every row keeps the same geometry.
        val percent = row.percent
        setViewVisibility(R.id.listening_row_progress, if (percent != null) View.VISIBLE else View.INVISIBLE)
        if (percent != null) {
            color(R.id.listening_row_progress, "setBackgroundColor", RowColor.TRACK)
            color(R.id.listening_row_progress, "setColorFilter", RowColor.FILL)
            setInt(R.id.listening_row_progress, "setImageLevel", percent.coerceIn(0, 100) * 100)
        }
        setOnClickFillInIntent(R.id.listening_row, ListeningRowReceiver.fillIn(row))
    }

    /** The last item of a list that had to leave rows out: "shown/total". */
    fun footer(text: String): RemoteViews = blank().apply {
        setTextViewText(R.id.listening_row_reference, text)
        color(R.id.listening_row_reference, "setTextColor", RowColor.DIM)
        for (id in listOf(R.id.listening_row_highlight, R.id.listening_row_pause)) setViewVisibility(id, View.GONE)
        if (!compact) {
            setTextViewText(R.id.listening_row_translation, "")
            setViewVisibility(R.id.listening_row_repeat, View.INVISIBLE)
        }
        setViewVisibility(R.id.listening_row_progress, View.INVISIBLE)
        setOnClickFillInIntent(R.id.listening_row, Intent())
    }
}
