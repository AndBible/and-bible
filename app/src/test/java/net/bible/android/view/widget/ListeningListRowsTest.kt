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

import android.app.Activity
import android.app.Application
import android.appwidget.AppWidgetHostView
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.RemoteViews
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.activity.R
import net.bible.android.control.widget.ListeningRow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPendingIntent

private fun rows(count: Int, current: Int? = null) = (1..count).map {
    row("1 Thessalonians 5:$it", "FinRK", it % 101, repeats = true, current = it == current, id = "0f8fad5b-d9cb-469f-a165-${100000000000 + it}")
}

private fun factory(context: Context, rows: List<ListeningRow>, compact: Boolean = false) =
    ListeningListRowsFactory(context, compact, load = { rows }, colors = { WidgetColors.light }).apply { onDataSetChanged() }

/** The rows factory of the Listening list and how the launcher reaches it (#4345). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [TEST_SDK], application = Application::class)
class ListeningListRowsTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    private fun RemoteViews.inflate(): View = apply(context, android.widget.FrameLayout(context))
    private fun View.text(id: Int) = findViewById<TextView>(id).text.toString()

    @Test fun everyBookmarkIsServedInOrder() {
        for (count in listOf(0, 9, 10, 30, 60, 500)) {
            val rows = rows(count)
            val f = factory(context, rows)
            assertEquals(count, f.count)
            assertEquals(rows.map { it.reference }, (0 until f.count).map { f.getViewAt(it).inflate().text(R.id.listening_row_reference) })
            assertEquals("stable ids are distinct", count, (0 until f.count).map { f.getItemId(it) }.toSet().size)
        }
    }

    @Test fun aRowKeepsItsIdWhenRowsBeforeItGoAway() {
        val rows = rows(10)
        assertEquals(factory(context, rows).getItemId(7), factory(context, rows.drop(3)).getItemId(4))
    }

    /** The launcher reuses a row view for another row: nothing of the earlier one may stay. */
    @Test fun aReusedRowShowsNothingOfTheEarlierOne() {
        val f = factory(context, listOf(row("Psalm 23:1", "WEB", 34, repeats = true, current = true), row("Notes", "", null)))
        val view = f.getViewAt(0).inflate()
        f.getViewAt(1).reapply(context, view)
        assertEquals("Notes", view.text(R.id.listening_row_reference))
        for (id in listOf(R.id.listening_row_highlight, R.id.listening_row_pause, R.id.listening_row_repeat, R.id.listening_row_progress)) {
            assertFalse(context.resources.getResourceEntryName(id), view.findViewById<View>(id).visibility == View.VISIBLE)
        }
    }

    @Test fun aFailingLoadKeepsTheRowsAndAShrunkListAnswersOldPositions() {
        var load: () -> List<ListeningRow> = { rows(3) }
        val f = ListeningListRowsFactory(context, false, load = { load() }, colors = { null })
        f.onDataSetChanged()
        load = { error("database is locked") }
        f.onDataSetChanged()
        assertEquals(3, f.count)
        assertEquals("", f.getViewAt(9).inflate().text(R.id.listening_row_reference))
        assertEquals("", f.loadingView.inflate().text(R.id.listening_row_reference))
    }

    /** What the update itself carries before Android 15: the frame, whatever the number of bookmarks. */
    @Test fun theUpdateDoesNotCarryTheRows() {
        val views = ListeningListWidget.frame(context, net.bible.android.platform.AndroidWidgetStrings(context), false, false, null)
        ListeningListRows.attach(views, context, 1, compact = false)
        val size = parcelSize(views)
        assertTrue("$size bytes", size < 10_000)
    }

    @Test fun sixtyRowsFitWhereThePlatformPutsThemInTheUpdate() {
        val renderer = ListeningRowRenderer(context, false, null)
        val size = parcelSize(listWithRows(context, rows(60, current = 5).map { renderer.row(it) }))
        println("LISTENING 60 rows: $size bytes")
        assertTrue("$size bytes", size <= ROWS_BYTE_BUDGET)
        assertEquals(60, fittingRows(context, rows(60), renderer).size)
    }

    @Test fun aListOverTheBudgetIsCutToIt() {
        val renderer = ListeningRowRenderer(context, false, null)
        val all = rows(1000)
        val shown = fittingRows(context, all, renderer)
        println("LISTENING rows in the budget: ${shown.size}")
        assertEquals("the first ones, in order", all.take(shown.size), shown)
        assertTrue("${shown.size}", shown.size in 60..999)
        assertTrue(parcelSize(listWithRows(context, shown.map { renderer.row(it) })) <= ROWS_BYTE_BUDGET)
    }

    @Config(sdk = [35])
    @Test fun aCutListEndsWithShownAndTotal() {
        val f = factory(context, rows(1000))
        val shown = f.count - 1
        assertTrue("$shown", shown in 60..999)
        assertEquals("$shown/1000", f.getViewAt(shown).inflate().text(R.id.listening_row_reference))
        assertEquals("nothing is cut from a list that fits", 60, factory(context, rows(60)).count)
    }

    /** The rows are in Bible order: without this a long list never shows the row being read near its end. */
    @Config(sdk = [35])
    @Test fun aCutListKeepsTheRowBeingReadInTheLastPlace() {
        val current = row("Song of the Three Young Men 1:".repeat(20), "FinRK", 40, repeats = true, current = true, id = "current") // larger than the others
        val f = factory(context, rows(999) + current)
        val shown = f.count - 1
        val last = f.getViewAt(shown - 1).inflate()
        assertEquals(current.reference, last.text(R.id.listening_row_reference))
        assertEquals("highlighted, with its pause", View.VISIBLE, last.findViewById<View>(R.id.listening_row_pause).visibility)
        assertEquals("the rest from the start, in order", rows(shown - 1).map { it.reference },
            (0 until shown - 1).map { f.getViewAt(it).inflate().text(R.id.listening_row_reference) })
        assertEquals("$shown/1000", f.getViewAt(shown).inflate().text(R.id.listening_row_reference))
        val bytes = parcelSize(listWithRows(context, (0 until shown).map { f.getViewAt(it) }))
        assertTrue("$bytes bytes", bytes <= ROWS_BYTE_BUDGET)
    }

    @Test fun aRowBeingReadThatFitsAnywayStaysInItsPlace() {
        val renderer = ListeningRowRenderer(context, false, null)
        val all = rows(1000, current = 7)
        val shown = fittingRows(context, all, renderer)
        assertEquals(all.take(shown.size), shown)
        assertTrue("${shown.size}", shown.size > 7)
    }

    /** The user documentation says how long a list Android 15+ can show; long names, in every palette. */
    @Test fun moreThanAHundredRowsFitInOneUpdate() {
        for (compact in listOf(true, false)) for (mono in listOf(true, false)) {
            val shown = fittingRows(context, rows(1000), ListeningRowRenderer(context, compact, widgetRowColors(mono))).size
            println("LISTENING rows in the budget, compact=$compact mono=$mono: $shown")
            assertTrue("compact=$compact mono=$mono: $shown", shown > 120)
        }
    }

    /** Android 6 to 11 have no launcher-side colours: the row carries the palette of the current night mode. */
    @Config(sdk = [30])
    @Test fun olderAndroidGetsTheFixedPalette() {
        fun textColor() = ListeningRowRenderer(context, false, widgetRowColors(mono = false)).row(row("Psalm 23:1", "WEB"))
            .inflate().findViewById<TextView>(R.id.listening_row_reference).currentTextColor
        assertEquals(WidgetColors.light.onSurface.getColor(context).toArgb(), textColor())
        org.robolectric.RuntimeEnvironment.setQualifiers("+night")
        assertEquals(WidgetColors.dark.onSurface.getColor(context).toArgb(), textColor())
    }

    @Test fun monochromeRowsAreGrey() {
        val view = ListeningRowRenderer(context, false, widgetRowColors(mono = true)).row(row("Psalm 23:1", "WEB")).inflate()
        for (id in listOf(R.id.listening_row_reference, R.id.listening_row_translation)) {
            val c = view.findViewById<TextView>(id).currentTextColor
            assertTrue(Color.red(c) == Color.green(c) && Color.green(c) == Color.blue(c))
        }
    }

    /** The platform keeps one factory per intent, extras ignored: widgets and widths must differ in more than those. */
    @Test fun eachWidgetAndWidthHasItsOwnListIntent() {
        val service = ComponentName(context, ListeningListRowsService::class.java)
        val info = context.packageManager.getServiceInfo(service, PackageManager.GET_META_DATA)
        assertEquals("only the system may bind it", android.Manifest.permission.BIND_REMOTEVIEWS, info.permission)
        val intents = listOf(1 to true, 1 to false, 2 to true, 2 to false).map { (id, compact) ->
            ListeningListRows.serviceIntent(context, id, compact).also {
                assertEquals(service, it.component)
                assertEquals(compact, ListeningListRows.isCompact(it))
            }
        }
        assertEquals(4, intents.map { Intent.FilterComparison(it) }.toSet().size)
    }
}

/** A row tap, from the click on the list view to the speak command: template, fill-in, broadcast, receiver. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [TEST_SDK], application = TestBibleApplication::class)
class ListeningListTapTest {
    private val context get() = ApplicationProvider.getApplicationContext<TestBibleApplication>()
    private val calls = mutableListOf<String>()

    @After fun restore() { WidgetCommands.override = null }

    private fun tap(rows: List<ListeningRow>, position: Int) {
        WidgetCommands.override = object : WidgetSpeakCommands by ControlWidgetSpeakCommands() {
            override fun togglePlayPause() { calls += "play" }
            override fun speakFromBookmark(id: String) { calls += id }
        }
        val f = factory(context, rows)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val host = AppWidgetHostView(activity)
        host.addView(listWithRows(context, (0 until f.count).map { f.getViewAt(it) }).apply(activity, host), ViewGroup.LayoutParams(600, 600))
        activity.setContentView(host, ViewGroup.LayoutParams(600, 600))
        shadowOf(Looper.getMainLooper()).idle()
        val list = host.allViews().filterIsInstance<ListView>().single()
        list.setSelection(position)
        shadowOf(Looper.getMainLooper()).idle()
        val item = list.getChildAt(position - list.firstVisiblePosition)
        assertTrue(rows[position].reference in item.texts())
        assertTrue(list.performItemClick(item, position, list.getItemIdAtPosition(position)))
        val request = shadowOf(activity).lastIntentSenderRequest
        assertNotNull("the tap sends the list's template", request)
        // The recorded sender is the template itself: a broadcast to our receiver, with nothing in between.
        val template = ListeningRowReceiver.template(context)
        assertEquals(template.intentSender, request.intentSender)
        val shadow: ShadowPendingIntent = shadowOf(template)
        assertTrue("a broadcast, not an activity", shadow.isBroadcastIntent)
        assertEquals(ComponentName(context, ListeningRowReceiver::class.java), shadow.savedIntent.component)
        assertFalse("the fill-in would be ignored", template.isImmutable)
        template.send(activity, 0, request.fillInIntent)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("no activity is started", shadowOf(context).nextStartedActivity == null)
    }

    @Test fun rowTwentyFiveSpeaksFromItsBookmark() {
        val rows = rows(60)
        tap(rows, 24)
        assertEquals(listOf(rows[24].bookmarkId), calls)
    }

    @Test fun theRowBeingReadTogglesPlayback() {
        tap(rows(12, current = 11), 10)
        assertEquals(listOf("play"), calls)
    }
}
