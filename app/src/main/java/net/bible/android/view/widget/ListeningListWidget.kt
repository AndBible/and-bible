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

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.glance.color.ColorProviders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.bible.android.activity.R
import net.bible.android.activity.SpeakWidgetManager
import net.bible.android.control.report.StartupCrashGuard
import net.bible.android.control.widget.SpeakWidgetStateProducer
import net.bible.android.control.widget.WidgetStrings
import net.bible.sharedcore.log.Log
import org.koin.mp.KoinPlatform

private const val TAG = "ListeningListWidget"

/** Width below which a listening row shows only its reference and bar (2x2 cells). */
internal const val LISTENING_WIDE_DP = 180

/** How long the first drawing of a new process waits for the bookmarks, so it does not show an empty list first. */
private const val FIRST_DRAWING_TIMEOUT_MS = 4_000L

/** How long a broadcast is kept open for its work; the system counts one of 10 s as not responding. */
internal const val BROADCAST_TIMEOUT_MS = 8_000L

/** Ends the broadcast when [job] is done, or after [BROADCAST_TIMEOUT_MS]: slower work goes on without it. */
internal fun CoroutineScope.finishAfter(job: Job, finish: () -> Unit) = launch {
    withTimeoutOrNull(BROADCAST_TIMEOUT_MS) { job.join() }
    finish()
}

/**
 * Draws the Listening list widget: the speak bookmarks as a list, tap a row to speak from it.
 *
 * Unlike the other widgets this one is plain `RemoteViews`, not Glance. A launcher that draws widgets in the background
 * (the usual one does) drops the adapter of a list that is inside *nested* `RemoteViews` ("setRemoteAdapter can only be
 * used for AppWidgets"), and Glance can only nest views of our own. Its own lazy list would carry every row in the
 * update and send the taps through an invisible activity (#4345).
 */
internal object ListeningListWidget {
    /** Keeps a drawing made from an older state from being sent after a newer one. */
    internal val drawing = Mutex()

    /** Redraws every placed widget; replaceable in tests. */
    internal var updateAll: suspend (Context) -> Unit = { update(it, placed(it)) }

    fun placed(context: Context): IntArray = AppWidgetManager.getInstance(context)
        .getAppWidgetIds(ComponentName(context, SpeakWidgetManager.SpeakBookmarkWidget::class.java))

    /** Draws [ids], opening the app headlessly when needed. The rows come from [ListeningListRowsService]. */
    suspend fun update(context: Context, ids: IntArray) {
        if (ids.isEmpty()) return
        val entry = widgetEntry()
        WidgetUpdater.mono.value = entry.mono
        val producer = if (entry.appOpens) KoinPlatform.getKoin().get<SpeakWidgetStateProducer>() else null
        if (producer != null) {
            WidgetUpdater.start(context)
            withTimeoutOrNull(FIRST_DRAWING_TIMEOUT_MS) { producer.awaitFirstState() }
        }
        val manager = AppWidgetManager.getInstance(context)
        drawing.withLock {
            withContext(Dispatchers.IO) { // Android 15+ collects the rows in updateAppWidget
                val colors = widgetRowColors(entry.mono)
                for (id in ids) manager.updateAppWidget(id, when (producer) {
                    null -> attention(context, colors)
                    else -> views(context, id, manager.getAppWidgetOptions(id), producer.state.value.listening.isEmpty(), KoinPlatform.getKoin().get(), colors)
                })
            }
        }
    }

    /**
     * The drawing of widget [id]: one, or one per orientation when only one of them is wide enough for full rows.
     *
     * On Android 15+ always one, chosen by the portrait width: the update may carry the rows there (see [fittingRows]),
     * and a second list would halve how many fit. Compact rows also work in a wide widget.
     */
    internal fun views(context: Context, id: Int, options: Bundle, isEmpty: Boolean, strings: WidgetStrings, colors: ColorProviders?): RemoteViews {
        // The launcher reports the portrait width as the minimum and the landscape width as the maximum.
        val portrait = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
        val landscape = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH).takeIf { it > 0 } ?: portrait
        val (compact, compactLandscape) = (portrait < LISTENING_WIDE_DP) to (landscape < LISTENING_WIDE_DP)
        val both = compact != compactLandscape && Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM
        fun one(compact: Boolean) = frame(context, strings, isEmpty, compact, colors).apply {
            if (!isEmpty) ListeningListRows.attach(this, context, id, compact)
        }
        return if (both) RemoteViews(one(compactLandscape), one(compact)) else one(compact)
    }

    /** Header (speaker, name) above the list, which has no rows yet; or how to get some bookmarks when [isEmpty]. */
    internal fun frame(context: Context, strings: WidgetStrings, isEmpty: Boolean, compact: Boolean, colors: ColorProviders?): RemoteViews =
        card(context, R.layout.listening_list, strings.listeningListName, colors).apply {
            setOnClickPendingIntent(android.R.id.background, activity(context, launchIntent(context)))
            setViewVisibility(R.id.listening_rows, if (isEmpty) View.GONE else View.VISIBLE)
            for (text in listOf(R.id.listening_empty_title, R.id.listening_empty_text)) setViewVisibility(text, if (isEmpty) View.VISIBLE else View.GONE)
            if (isEmpty) {
                val palette = RemoteViewsPalette(context, colors)
                setTextViewText(R.id.listening_empty_title, strings.listeningListEmptyTitle)
                palette.run { color(R.id.listening_empty_title, "setTextColor", WidgetColor.TEXT) }
                setTextViewText(R.id.listening_empty_text, strings.listeningListEmptyText)
                palette.run { color(R.id.listening_empty_text, "setTextColor", WidgetColor.DIM) }
                setInt(R.id.listening_empty_text, "setMaxLines", if (compact) 4 else 5)
            }
        }

    /** The app could not open (#4112, #4176); the counterpart of [AttentionGlanceContent]. */
    internal fun attention(context: Context, colors: ColorProviders?): RemoteViews =
        card(context, R.layout.listening_attention, context.getString(attentionText()), colors).apply {
            setOnClickPendingIntent(android.R.id.background, activity(context, recoveryIntent(context)))
        }

    private fun card(context: Context, layout: Int, name: String, colors: ColorProviders?) = RemoteViews(context.packageName, layout).apply {
        RemoteViewsPalette(context, colors).run {
            color(android.R.id.background, "setBackgroundColor", WidgetColor.SURFACE)
            color(R.id.listening_icon, "setColorFilter", WidgetColor.FILL)
            color(R.id.listening_name, "setTextColor", WidgetColor.TEXT)
        }
        // Like Glance's cornerRadius: earlier versions have square cards.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setViewOutlinePreferredRadius(android.R.id.background, WIDGET_CORNER_RADIUS.value, TypedValue.COMPLEX_UNIT_DIP)
            setBoolean(android.R.id.background, "setClipToOutline", true)
        }
        setTextViewText(R.id.listening_name, name)
    }

    private fun activity(context: Context, intent: Intent) =
        PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

/** The provider side of [ListeningListWidget]. */
abstract class ListeningListReceiver : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = draw(context, ids)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = draw(context, intArrayOf(id))

    private fun draw(context: Context, ids: IntArray) {
        // #4176: the crash safe mode switched off the app's providers; like the other widgets, keep the last drawing.
        if (StartupCrashGuard.safeModeWithoutProviders(context)) return
        // goAsync() is null when the receiver is not run by a broadcast (a direct call, a test).
        val pending = goAsync()
        val job = scope.launch {
            try {
                ListeningListWidget.update(context.applicationContext, ids)
            } catch (e: Exception) {
                Log.e(TAG, "Could not draw the Listening list", e)
            }
        }
        scope.finishAfter(job) { pending?.finish() }
    }

    private companion object {
        /** Not the app's own scope: that needs Koin, which a process in crash safe mode does not have. */
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }
}
