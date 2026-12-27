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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.provideContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.bible.android.activity.SpeakWidgetManager
import net.bible.android.control.widget.ListeningRow
import net.bible.android.control.widget.SpeakWidgetState
import net.bible.android.control.widget.SpeakWidgetStateProducer
import net.bible.android.control.widget.WidgetStrings
import net.bible.service.common.CommonUtils
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.AppCoroutineScope
import org.koin.mp.KoinPlatform

private const val TAG = "WidgetUpdater"

/** Whether the app opened for a widget draw (#4112: false means damaged data) and whether the monochrome setting is on. */
internal data class WidgetEntry(val appOpens: Boolean, val mono: Boolean)

/** Opens the app headlessly (on Main, like the earlier receivers: the speak services need a Looper thread) and reads the colour setting; damaged data (#4112) is reported as [WidgetEntry.appOpens] false, any other failure of the open propagates, an unreadable colour setting counts as off. */
internal suspend fun widgetEntry(): WidgetEntry = withContext(Dispatchers.Main.immediate) {
    val ok = CommonUtils.initializeAppForHeadlessEntry()
    WidgetEntry(ok, ok && runCatching { CommonUtils.settings.monochromeMode }.getOrDefault(false))
}

/**
 * Draws a speak-state widget: the attention card when the app's data is damaged, otherwise [content] from the live
 * [SpeakWidgetStateProducer.state].
 */
internal suspend fun GlanceAppWidget.provideWidgetContent(
    context: Context,
    content: @Composable (SpeakWidgetState, WidgetStrings) -> Unit,
) {
    val entry = widgetEntry()
    WidgetUpdater.mono.value = entry.mono
    if (entry.appOpens) WidgetUpdater.start(context)
    provideContent {
        AbWidgetTheme(WidgetUpdater.mono.collectAsState().value) {
            if (!entry.appOpens) AttentionGlanceContent() else {
                val koin = KoinPlatform.getKoin()
                val state by koin.get<SpeakWidgetStateProducer>().state.collectAsState()
                content(state, koin.get())
            }
        }
    }
}

/**
 * Keeps the speak-state widgets (Speak, Speak with text, Listening list) in step with the speak services: starts the
 * shared [SpeakWidgetStateProducer] and redraws them whenever its state changes. The producer already coalesces bursts
 * (500 ms) and never emits per word.
 */
object WidgetUpdater {
    private var job: Job? = null

    /**
     * The monochrome setting as the widgets last saw it. Read inside the composition: a Glance session that is still
     * alive (while speaking, and shortly after a draw) is recomposed by an update without running `provideGlance`
     * again, so a value captured there would stay stale.
     */
    internal val mono = MutableStateFlow(false)

    /** The Listening list rows as last sent; null until this process has sent any. */
    @Volatile internal var sentRows: List<ListeningRow>? = null

    /** Starts the producer and the redraw loop; idempotent. */
    @Synchronized
    fun start(context: Context) {
        val koin = KoinPlatform.getKoin()
        val producer = koin.get<SpeakWidgetStateProducer>()
        producer.start()
        // A job that was cancelled (the DatabaseResetter cancels the app scope's children) is not running even while it unwinds.
        if (job?.let { !it.isCompleted && !it.isCancelled } == true) return
        val app = context.applicationContext
        job = koin.get<AppCoroutineScope>().launch {
            producer.awaitFirstState() // before it the state is a placeholder without bookmarks
            producer.state.collect { state ->
                runCatching { refreshPlayers(app) }
                runCatching { followListeningList(app, state.listening) }
            }
        }
    }

    /** Whether a Speak, Speak with text or Listening list widget instance is placed; replaceable in tests. */
    internal var hasSpeakWidgets: (Context) -> Boolean = { context ->
        // The platform's own widget ids, not Glance's DataStore mapping: that is empty until a receiver got its first
        // broadcast (e.g. right after upgrading from the RemoteViews widgets).
        val manager = AppWidgetManager.getInstance(context)
        speakReceivers.any { manager.getAppWidgetIds(ComponentName(context, it)).isNotEmpty() }
    }

    private val speakReceivers = listOf(
        SpeakWidgetManager.SmallSpeakControlWidget::class.java,
        SpeakWidgetManager.MiddleSpeakControlWidget::class.java,
        SpeakWidgetManager.LargeSpeakControlWidget::class.java,
        SpeakWidgetManager.SpeakTextControlWidget::class.java,
        SpeakWidgetManager.SpeakBookmarkWidget::class.java,
    )

    /**
     * Cold-start entry: starts the producer only when a speak widget exists. Without one nothing reads the speak
     * state, and the first read builds the TTS manager and loads the window repository, which must not happen as a
     * side effect of every app start.
     */
    fun startIfSpeakWidgetsPresent(context: Context) {
        val app = context.applicationContext
        KoinPlatform.getKoin().get<AppCoroutineScope>().launch {
            if (runCatching { hasSpeakWidgets(app) }.getOrDefault(false)) start(app)
        }
    }

    /** Stops the producer when the last speak widget was removed. */
    suspend fun stopIfNoSpeakWidgets(context: Context) {
        val app = context.applicationContext
        if (runCatching { hasSpeakWidgets(app) }.getOrDefault(true)) return
        // Re-check under the lock so a widget added meanwhile (whose start() waits for it) is not stopped after it started.
        stopUnless(app)
    }

    @Synchronized
    private fun stopUnless(app: Context) {
        val still = runCatching { hasSpeakWidgets(app) }.getOrDefault(true)
        if (!still) stop()
    }

    /**
     * Stops following the speak services; the widgets keep their last drawing. Does nothing when [start] never ran:
     * resolving the producer builds the speak services, which a cold start without a speak widget must not do (#184).
     */
    @Synchronized
    fun stop() {
        val running = job ?: return
        running.cancel(); job = null
        runCatching { KoinPlatform.getKoin().get<SpeakWidgetStateProducer>().stop() }
    }

    /** Redraws every widget with the current resources, e.g. after an in-app language change. */
    fun refreshForLocale(context: Context) {
        val app = context.applicationContext
        val koin = KoinPlatform.getKoin()
        koin.get<SpeakWidgetStateProducer>().refreshForLocale()
        koin.get<AppCoroutineScope>().launch { runCatching { refreshAll(app) } }
    }

    /** Redraws every widget after the display colour mode changed (monochrome widgets are drawn in grey scale). */
    fun refreshForColorMode() {
        runCatching {
            val app = net.bible.android.BibleApplication.application
            mono.value = CommonUtils.settings.monochromeMode
            KoinPlatform.getKoin().get<AppCoroutineScope>().launch { runCatching { refreshAll(app) } }
        }
    }

    private suspend fun refreshPlayers(context: Context) {
        attempt("Speak") {
            redrawPlaced(
                context, SpeakGlanceWidget(), SpeakWidgetManager.SmallSpeakControlWidget::class.java,
                SpeakWidgetManager.MiddleSpeakControlWidget::class.java, SpeakWidgetManager.LargeSpeakControlWidget::class.java,
            )
        }
        attempt("Speak with text") {
            redrawPlaced(context, SpeakTextGlanceWidget(), SpeakWidgetManager.SpeakTextControlWidget::class.java)
        }
    }

    /** Runs [draw], which draws the widgets of one [kind]; a failure is logged, so the other kinds are still drawn. */
    private suspend fun attempt(kind: String, draw: suspend () -> Unit) {
        try {
            draw()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Could not redraw the $kind widgets", e)
        }
    }

    /** Redraws one placed widget; replaceable in tests. */
    internal var redraw: suspend (GlanceAppWidget, Context, GlanceId) -> Unit = { widget, context, id -> widget.update(context, id) }

    /**
     * Redraws the instances of [widget] placed under [receivers]. Not Glance's `updateAll`: Glance 1.1 remembers a
     * receiver by its dotted name (`SpeakWidgetManager.Large...`), which is not the component name of a nested class
     * (`SpeakWidgetManager$Large...`), so it finds no instances and draws nothing.
     * Here a widget that cannot be drawn does not stop the others either.
     */
    private suspend fun redrawPlaced(context: Context, widget: GlanceAppWidget, vararg receivers: Class<*>) {
        val glance = GlanceAppWidgetManager(context)
        for (receiver in receivers) {
            for (id in AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, receiver))) {
                try {
                    redraw(widget, context, glance.getGlanceIdBy(id))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) { // e.g. removed meanwhile; the others still need their drawing
                    Log.e(TAG, "Could not redraw widget $id", e)
                }
            }
        }
    }

    /** What a change to [rows] needs: a new drawing when the list appears or disappears, otherwise only new rows. */
    internal suspend fun followListeningList(context: Context, rows: List<ListeningRow>) {
        val before = sentRows
        when {
            before == null || before.isEmpty() != rows.isEmpty() -> refreshListeningList(context, rows.isNotEmpty())
            before != rows -> ListeningListRows.refresh(context)
        }
        sentRows = rows // only now: a failed update is sent again with the next state
    }

    /**
     * Redraws the Listening list. Its rows are fetched apart: a list that is already on screen keeps the ones it has.
     *
     * On Android 15+ that can send the rows twice. The drawing carries them only where the platform's
     * `remoteAdapterConversion` flag is on; it is off in AOSP's first Android 15 release, and an app cannot read it.
     */
    private suspend fun refreshListeningList(context: Context, hasRows: Boolean) {
        ListeningListWidget.updateAll(context)
        if (hasRows) ListeningListRows.refresh(context)
    }

    /** Redraws all four widgets. */
    suspend fun refreshAll(context: Context) {
        refreshPlayers(context)
        attempt("Listening list") { refreshListeningList(context, hasRows = true) }
        attempt("Verse") { redrawPlaced(context, VerseGlanceWidget(), VerseWidgetReceiver::class.java) }
    }
}
