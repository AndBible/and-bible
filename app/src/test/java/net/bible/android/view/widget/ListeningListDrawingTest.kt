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
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.RemoteViews
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.activity.R
import net.bible.android.activity.SpeakWidgetManager
import net.bible.android.control.widget.ListeningRow
import net.bible.android.control.widget.SpeakFacts
import net.bible.android.control.widget.SpeakPhase
import net.bible.android.control.widget.SpeakWidgetSource
import net.bible.android.control.widget.SpeakWidgetStateProducer
import net.bible.android.platform.AndroidWidgetStrings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.loadKoinModules
import org.koin.core.context.unloadKoinModules
import org.koin.dsl.module
import org.koin.mp.KoinPlatform
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAppWidgetManager

private const val WIDGET = 7

/** From the system's broadcast to what `AppWidgetManager` gets, and the rows the launcher then asks for (#4345). */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK], shadows = [ListeningListDrawingTest.SentUpdates::class])
class ListeningListDrawingTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val manager get() = AppWidgetManager.getInstance(context)
    private val originalUpdateAll = ListeningListWidget.updateAll
    private val sentBefore = WidgetUpdater.sentRows
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var rows = listOf(row("Genesis 1:1", "KJV", id = "a"), row("Psalm 23:1", "KJV", id = "b"))

    private val source = object : SpeakWidgetSource {
        override val changes: Flow<Unit> = MutableSharedFlow()
        override fun sleepActivationTimeMs(): Long? = null
        override fun nowMs() = 0L
        override suspend fun facts() = SpeakFacts(SpeakPhase.STOPPED, null, null, null, null, "", null, false, rows, "b")
    }
    private val replacement = module { single { SpeakWidgetStateProducer(scope, source, AndroidWidgetStrings(context)) } }

    @Before fun setUp() {
        WidgetUpdater.stop()
        // The updater also draws placed widgets when the state changes: only the receiver's own drawing counts here.
        ListeningListWidget.updateAll = {}
        loadKoinModules(replacement)
        context.placeWidget(WIDGET, SpeakWidgetManager.SpeakBookmarkWidget::class.java)
    }

    @After fun tearDown() {
        WidgetUpdater.stop()
        scope.cancel()
        unloadKoinModules(replacement)
        rebindSpeakWidgetStateProducer()
        SentUpdates.last = null
        ListeningListWidget.updateAll = originalUpdateAll
        WidgetUpdater.sentRows = sentBefore
    }

    private fun widths(portrait: Int, landscape: Int) = Bundle().apply {
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, portrait)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, landscape)
    }

    /** Keeps what the app sends. Robolectric's own shadow inflates it at once, which a list cannot stand off the main thread. */
    @Implements(AppWidgetManager::class)
    class SentUpdates : ShadowAppWidgetManager() {
        @Implementation
        override fun updateAppWidget(appWidgetId: Int, views: RemoteViews) { if (appWidgetId == WIDGET) last = views }

        companion object { @Volatile var last: RemoteViews? = null }
    }

    /** What `AppWidgetManager` last got for the widget, as a launcher shows it. */
    private fun sent(): View = renderAsLauncher(context, 334, 278, SentUpdates.last!!)

    private fun waitUntil(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 15_000_000_000
        while (!done()) {
            assertTrue("timed out: $what", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle() // the receiver works on the main thread
            Thread.sleep(10)
        }
    }

    /** Delivers a broadcast and waits until the receiver has finished it. */
    private fun broadcast(action: String, extras: Intent.() -> Unit) {
        val receiver = SpeakWidgetManager.SpeakBookmarkWidget()
        receiver.callAsBroadcast { receiver.onReceive(context, Intent(action).apply(extras)) }
    }

    private fun update() = broadcast(AppWidgetManager.ACTION_APPWIDGET_UPDATE) {
        putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(WIDGET))
    }

    private fun resize(portrait: Int, landscape: Int) {
        manager.updateAppWidgetOptions(WIDGET, widths(portrait, landscape))
        broadcast(AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED) {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, WIDGET)
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_OPTIONS, widths(portrait, landscape))
        }
    }

    @Test fun anUpdateBroadcastDrawsTheListAndAResizeChangesItsRows() {
        manager.updateAppWidgetOptions(WIDGET, widths(162, 162))
        assertNull(SentUpdates.last)
        update()
        assertNotNull("the update draws the widget", SentUpdates.last)
        val drawn = sent()
        assertEquals(AndroidWidgetStrings(context).listeningListName, drawn.findViewById<TextView>(R.id.listening_name).text.toString())
        assertEquals(View.VISIBLE, drawn.findViewById<View>(R.id.listening_rows).visibility)
        assertEquals("listening://$WIDGET/compact", drawn.listServiceUri())
        SentUpdates.last = null
        resize(334, 334)
        assertNotNull("the resize draws the widget", SentUpdates.last)
        assertEquals("listening://$WIDGET/wide", sent().listServiceUri())
    }

    @Test fun anUpdateBroadcastWithoutBookmarksDrawsTheExplanation() {
        rows = emptyList()
        update()
        assertNotNull("the update draws the widget", SentUpdates.last)
        val drawn = sent()
        assertEquals(View.GONE, drawn.findViewById<View>(R.id.listening_rows).visibility)
        assertEquals(View.VISIBLE, drawn.findViewById<View>(R.id.listening_empty_text).visibility)
    }

    /** The launcher may ask a process that has just started, before anything has read the bookmarks. */
    @Test fun loadStartsTheAppAndWaitsForTheBookmarks() {
        val loaded = scope.async { ListeningListRows.load(context) }
        waitUntil("the rows load") { loaded.isCompleted }
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        val result: List<ListeningRow> = loaded.getCompleted()
        assertEquals(listOf("Genesis 1:1" to false, "Psalm 23:1" to true), result.map { it.reference to it.current })
        assertTrue("the widgets now follow speech", KoinPlatform.getKoin().get<SpeakWidgetStateProducer>().isRunning)
    }
}
