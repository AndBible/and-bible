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

import android.content.Context
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.size
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import net.bible.android.activity.R
import net.bible.android.control.widget.SpeakWidgetStateProducer
import net.bible.android.control.widget.WidgetStrings
import org.koin.mp.KoinPlatform

/** Width below which a listening row shows only its reference and bar (2x2 cells). */
internal const val LISTENING_WIDE_DP = 180

private val HEADER_HEIGHT = 28.dp

/** How long the first drawing of a new process waits for the bookmarks, so it does not show an empty list first. */
private const val FIRST_DRAWING_TIMEOUT_MS = 4_000L

/** The speak bookmarks as a list: tap a row to speak from it. */
class ListeningListGlanceWidget : GlanceAppWidget() {
    // The rows are not in the drawing (ListeningListRows), so one drawing per launcher size costs little.
    override val sizeMode = SizeMode.Exact

    /**
     * Follows only whether there are bookmarks, not the whole speak state: below API 31 every drawing recreates the
     * list, which then jumps to its start. The rows are refreshed on their own ([ListeningListRows.refresh]).
     */
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val entry = widgetEntry()
        WidgetUpdater.mono.value = entry.mono
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        if (entry.appOpens) {
            WidgetUpdater.start(context)
            withTimeoutOrNull(FIRST_DRAWING_TIMEOUT_MS) { KoinPlatform.getKoin().get<SpeakWidgetStateProducer>().awaitFirstState() }
        }
        provideContent {
            AbWidgetTheme(WidgetUpdater.mono.collectAsState().value) {
                if (!entry.appOpens) AttentionGlanceContent() else {
                    val koin = KoinPlatform.getKoin()
                    val state = remember { koin.get<SpeakWidgetStateProducer>().state }
                    val isEmpty by remember { state.map { it.listening.isEmpty() }.distinctUntilChanged() }
                        .collectAsState(state.value.listening.isEmpty())
                    // The texts come from the resources, not from the state: a new language needs a new composition.
                    key(WidgetUpdater.locale.collectAsState().value) {
                        ListeningListContent(isEmpty, koin.get(), LocalSize.current.width) { compact ->
                            ListeningListRows.list(context, appWidgetId, compact)
                        }
                    }
                }
            }
        }
    }
}

/** Header (speaker, name) above [list], the scrolling speak bookmarks; or how to get some when [isEmpty]. */
@Composable
fun ListeningListContent(isEmpty: Boolean, strings: WidgetStrings, width: Dp, list: (compact: Boolean) -> RemoteViews) {
    val compact = width < LISTENING_WIDE_DP.dp
    WidgetRoot(openAppAction(), padding = 12.dp) {
        Column(modifier = if (isEmpty) GlanceModifier.fillMaxWidth() else GlanceModifier.fillMaxSize()) {
            Row(
                modifier = GlanceModifier.fillMaxWidth().height(HEADER_HEIGHT),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_widget_speaker),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                    modifier = GlanceModifier.size(18.dp),
                )
                Gap(6.dp)
                Column(modifier = GlanceModifier.defaultWeight()) { WidgetText(strings.listeningListName, size = 13, bold = true) }
            }
            if (isEmpty) {
                Spacer(GlanceModifier.height(4.dp))
                WidgetText(strings.listeningListEmptyTitle, size = 13, bold = true)
                WidgetText(strings.listeningListEmptyText, dim = true, maxLines = if (compact) 4 else 5)
            } else {
                AndroidRemoteViews(remember(compact) { list(compact) }, GlanceModifier.fillMaxWidth().defaultWeight())
            }
        }
    }
}
