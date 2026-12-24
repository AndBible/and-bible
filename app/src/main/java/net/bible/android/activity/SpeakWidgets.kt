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

package net.bible.android.activity

import net.bible.android.BibleApplication
import net.bible.android.view.activity.page.application
import net.bible.android.view.widget.ListeningListReceiver
import net.bible.android.view.widget.SpeakGlanceWidget
import net.bible.android.view.widget.SpeakTextGlanceWidget
import net.bible.android.view.widget.WidgetUpdater
import android.content.Context
import kotlinx.coroutines.launch
import net.bible.sharedcore.platform.AppCoroutineScope
import org.koin.mp.KoinPlatform
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver

/**
 * Lifecycle shell of the home-screen widgets. The widgets themselves are in `view/widget`, all but the Listening list Glance widgets; this class
 * starts the speak-state producer that keeps them current ([WidgetUpdater]) and holds the five provider classes
 * of the earlier widgets under their old names, so widgets placed before the redesign keep working (they render the
 * new Speak, Speak with text and Listening list widgets they map to).
 */
class SpeakWidgetManager {
    /** A speak-state widget provider; stops the producer when its last instance was removed. */
    abstract class SpeakWidgetReceiver : GlanceAppWidgetReceiver() {
        override fun onReceive(context: Context, intent: android.content.Intent) {
            // #4176: the crash safe mode switched off androidx.startup (no WorkManager): Glance cannot draw.
            if (net.bible.android.control.report.StartupCrashGuard.safeModeWithoutProviders(context)) return
            super.onReceive(context, intent)
        }

        override fun onDeleted(context: Context, appWidgetIds: IntArray) {
            super.onDeleted(context, appWidgetIds)
            stopWhenLast(context)
        }
    }

    companion object {
        var instance: SpeakWidgetManager? = null
        const val TAG = "SpeakWidget"

        private fun stopWhenLast(context: Context) {
            // #4176: a safe-mode process has no Koin; nothing was started there.
            if (net.bible.android.control.report.StartupCrashGuard.safeMode) return
            // No goAsync(): Glance's own onDeleted already took the broadcast's PendingResult. Stopping the producer
            // is best effort; a process killed before it ran has nothing left to stop.
            KoinPlatform.getKoin().get<AppCoroutineScope>().launch { WidgetUpdater.stopIfNoSpeakWidgets(context) }
        }
    }

    private val app = BibleApplication.application

    init {
        if (instance != null) {
            throw IllegalStateException("This is singleton!")
        }
        instance = this
        WidgetUpdater.startIfSpeakWidgetsPresent(app)
    }

    /** Re-draws the widget texts from the current resources (called when the app language changes). */
    fun refreshTexts() = WidgetUpdater.refreshForLocale(app)

    fun destroy() {
        WidgetUpdater.stop()
        instance = null
    }

    /** The old Small widget; renders the Speak widget. Hidden from the widget picker. */
    class SmallSpeakControlWidget : SpeakWidgetReceiver() {
        override val glanceAppWidget: GlanceAppWidget = SpeakGlanceWidget()
    }

    /** The old Middle widget; renders the Speak widget. Hidden from the widget picker. */
    class MiddleSpeakControlWidget : SpeakWidgetReceiver() {
        override val glanceAppWidget: GlanceAppWidget = SpeakGlanceWidget()
    }

    /** The Speak widget (the old Large widget's class). */
    class LargeSpeakControlWidget : SpeakWidgetReceiver() {
        override val glanceAppWidget: GlanceAppWidget = SpeakGlanceWidget()
    }

    /** The Speak with text widget (the old Text widget's class). */
    class SpeakTextControlWidget : SpeakWidgetReceiver() {
        override val glanceAppWidget: GlanceAppWidget = SpeakTextGlanceWidget()
    }

    /** The Listening list widget (the old speak bookmarks widget's class). */
    class SpeakBookmarkWidget : ListeningListReceiver() {
        override fun onDeleted(context: Context, appWidgetIds: IntArray) = stopWhenLast(context)
    }
}
