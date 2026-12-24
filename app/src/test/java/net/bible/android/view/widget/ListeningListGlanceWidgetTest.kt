package net.bible.android.view.widget

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import android.os.Parcel
import android.view.View
import android.widget.ImageView
import android.widget.ListView
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.LocalSize
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.provideContent
import androidx.test.core.app.ApplicationProvider
import net.bible.android.TEST_SDK
import net.bible.android.activity.R
import net.bible.android.control.widget.ListeningRow
import net.bible.android.platform.AndroidWidgetStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [TEST_SDK], application = Application::class)
class ListeningListGlanceWidgetTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val strings get() = AndroidWidgetStrings(context)

    private fun list(w: Int, h: Int, rows: List<ListeningRow>) =
        renderWidget(context, w, h) { ListeningListContent(stoppedState().copy(listening = rows), strings, w.dp) }

    /** Progress bars are the only FIT_XY images; their window x and width. */
    private fun bars(v: View): List<Pair<Int, Int>> = v.allViews().filterIsInstance<ImageView>()
        .filter { it.scaleType == ImageView.ScaleType.FIT_XY }
        .map { bar ->
            var x = 0; var p: View? = bar
            while (p != null && p !== v) { x += p.left; p = p.parent as? View }
            x to bar.width
        }

    @Test fun rowsShowReferenceTranslationRepeatAndBar() {
        val v = list(334, 278, listOf(row("Psalm 23:1", "WEB", 34, repeats = true), row("John 3:16", "KJV", 80)))
        assertTrue(v.texts().containsAll(listOf("Psalm 23:1", "WEB", "John 3:16", "KJV")))
        assertEquals(2, bars(v).size)
        assertFalse("no count badge when every row is shown", v.texts().contains("2"))
    }

    /** Review Focus 3: long names never move or resize the bar. */
    @Test fun longNamesDoNotChangeBarGeometry() {
        val v = list(334, 278, listOf(
            row("Psalm 23:1", "WEB", 34, id = "a"),
            row("Pilgrim's Progress, Part 1", "PilgrimsProgress", 34, id = "b"),
            row("Genesis 1:1", "WEB", null, id = "c"),
            row("Romans 8:1", "FinRK", 12, repeats = true, current = true, id = "d"),
        ))
        val bars = bars(v)
        assertEquals("the generic bookmark draws no bar", 3, bars.size)
        assertEquals("bar start and length are identical on every row", 1, bars.toSet().size)
        val tv = v.allViews().filterIsInstance<android.widget.TextView>().first { it.text.toString() == "PilgrimsProgress" }
        assertEquals("one-line ellipsised translation", 1, tv.maxLines)
    }

    @Test fun compactShowsNoTranslation() {
        val v = list(162, 162, listOf(row("Psalm 23:1", "WEB", 34)))
        assertTrue(v.texts().contains("Psalm 23:1"))
        assertFalse(v.texts().contains("WEB"))
        assertEquals(1, bars(v).size)
    }

    /** Static layout regression net, not coverage of the unreproduced launcher first-placement issue. */
    @Test fun stoppedListRowsFitWithoutClipping() {
        val rows = (1..5).map { row("Genesis $it:1", "KJV", id = "r$it") }
        for (mode in WidgetMode.entries) {
            val v = renderWidget(context, 250, 278, mode) {
                ListeningListContent(stoppedState().copy(listening = rows), strings, 250.dp)
            }
            for (row in rows) {
                val reference = v.allViews().filterIsInstance<android.widget.TextView>()
                    .single { it.text.toString() == row.reference }
                val bounds = android.graphics.Rect()
                assertTrue("$mode ${row.reference} visible", reference.getGlobalVisibleRect(bounds))
                assertTrue("$mode ${row.reference} has nonzero width", bounds.width() > 0)
                assertEquals("$mode ${row.reference} not vertically clipped", reference.height, bounds.height())
            }
        }
    }

    @Test fun emptyListShowsExplanation() {
        val v = list(334, 182, emptyList())
        assertTrue(v.texts().contains(strings.listeningListEmptyTitle))
        assertTrue(v.texts().contains(strings.listeningListEmptyText))
        assertNotNull("tapping the empty widget opens the app", v.rootClickable())
    }

    @Test fun currentRowShowsPause() {
        val v = list(334, 278, listOf(row("Psalm 23:1", "WEB", current = true), row("John 3:16", "KJV")))
        assertEquals(1, v.allViews().count { it.contentDescription?.toString() == context.getString(R.string.pause) })
        assertNull(list(334, 278, listOf(row("John 3:16", "KJV"))).byDescription(context.getString(R.string.pause)))
    }

    /** #4191: a widget is compact or wide by its real width; the list scrolls, so nothing depends on its height. */
    @Test fun widgetHasOneCompactAndOneWideLayout() {
        assertEquals(androidx.glance.appwidget.SizeMode.Responsive(LISTENING_SIZES), ListeningListGlanceWidget().sizeMode)
        assertEquals(listOf(true, false), LISTENING_SIZES.map { it.width < LISTENING_WIDE_DP.dp }.sortedDescending())
    }

    /** The system hands an update to the launcher in a one-way binder transaction, which holds about 500 kB. */
    @Test fun aFullListFitsInOneWidgetUpdate() {
        val rows = (1..200).map { row("1 Thessalonians 5:$it", "FinRK", it % 101, repeats = true, id = "0f8fad5b-d9cb-469f-a165-70867728950e-$it") }
        val widget = object : GlanceAppWidget() {
            override suspend fun provideGlance(context: Context, id: GlanceId) = provideContent {
                AbWidgetTheme(WidgetColors.light) {
                    ListeningListContent(stoppedState().copy(listening = rows), strings, LocalSize.current.width)
                }
            }
        }
        val update = renderToRemoteViews(widget, context, Bundle(), LISTENING_SIZES.toList())
        val parcel = Parcel.obtain()
        try {
            update.writeToParcel(parcel, 0)
            assertTrue("update is ${parcel.dataSize()} bytes", parcel.dataSize() < 500_000)
        } finally {
            parcel.recycle()
        }
    }

    /** #4345: a Glance container keeps only ten children, so the header and nine rows were all that ever showed. */
    @Test fun allBookmarksAreReachableByScrolling() {
        for (count in listOf(9, 10, 30, LISTENING_MAX_ROWS)) {
            val rows = (1..count).map { row("Psalm $it:1", "WEB", id = "r$it") }
            for ((w, h) in listOf(334 to 278, 162 to 162)) {
                val v = list(w, h, rows)
                assertEquals("$count bookmarks at ${w}x$h", rows.map { it.reference }, v.listRows().map { it.reference() })
                assertTrue("the header stays outside the list", v.texts().contains(strings.listeningListName))
                assertFalse("no shown/total count: the list scrolls", v.texts().any { it.contains("/$count") })
            }
        }
    }

    /** The whole list travels in one update, so it is capped; only then does the header count, as shown/total. */
    @Test fun aVeryLongListIsCappedAndKeepsTheRowBeingRead() {
        val rows = (1..200).map { row("Psalm $it:1", "WEB", it % 101, current = it == 150, id = "bookmark-$it") }
        val v = list(334, 278, rows)
        val shown = v.listRows().map { it.reference() }
        assertEquals(LISTENING_MAX_ROWS, shown.size)
        assertEquals(rows.take(LISTENING_MAX_ROWS - 1).map { it.reference } + "Psalm 150:1", shown)
        assertTrue(v.texts().contains("$LISTENING_MAX_ROWS/200"))
    }

    @Test fun emptyListHasNoScrollingList() {
        assertNull(list(334, 278, emptyList()).allViews().filterIsInstance<ListView>().firstOrNull())
    }

    /** The rows of a collection are not views with their own PendingIntent: the list's template and each row's fill-in. */
    @Test fun tappingARowBeyondTheTenthStartsItsAction() {
        val rows = (1..30).map { row("Psalm $it:1", "WEB", id = "bookmark-$it") }
        val v = list(334, 278, rows)
        val listView = v.allViews().filterIsInstance<ListView>().single()
        listView.setSelection(24)
        v.relayout()
        val item = (0 until listView.childCount).map { listView.getChildAt(it) }
            .first { "Psalm 25:1" in it.texts() }
        item.allViews().first { it.hasOnClickListeners() }.performClick()
        ShadowLooper.idleMainLooper()
        // The row only adds a fill-in intent to the list's template; Robolectric records both on the activity.
        val request = shadowOf(v.context.activity()).lastIntentSenderRequest
        assertNotNull("tapping a row sends the list's template intent", request)
        val fillIn = request.fillInIntent
        val extras = fillIn!!.extrasDump()
        assertTrue("it carries the bookmark id: $extras", "bookmark-25" in extras)
        assertTrue("it speaks from the bookmark: $extras", SpeakFromBookmarkAction::class.java.name in extras)
    }

    @Test fun tappingTheRowBeingReadTogglesPlayback() {
        val v = list(334, 278, listOf(row("Psalm 23:1", "WEB", current = true), row("John 3:16", "KJV")))
        v.listRows() // inflates; the click needs the row that is attached to the list
        val listView = v.allViews().filterIsInstance<ListView>().single()
        listView.getChildAt(0).allViews().first { it.hasOnClickListeners() }.performClick()
        ShadowLooper.idleMainLooper()
        val extras = shadowOf(v.context.activity()).lastIntentSenderRequest.fillInIntent!!.extrasDump()
        assertTrue("it plays or pauses: $extras", PlayPauseAction::class.java.name in extras)
    }
}

private fun Context.activity(): Activity = this as? Activity ?: (this as ContextWrapper).baseContext.activity()

/** The rows of the widget's scrolling list, all of them: the adapter holds those that are scrolled out of view too. */
internal fun View.listRows(): List<View> {
    val list = allViews().filterIsInstance<ListView>().single()
    return (0 until list.adapter.count).map { list.adapter.getView(it, null, list) }
}

private fun View.reference(): String = texts().first()

private fun View.relayout() {
    val w = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
    val h = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
    forceLayout()
    measure(w, h)
    layout(left, top, right, bottom)
    ShadowLooper.idleMainLooper()
}

/** Every extra of an intent, bundles included, as text. */
@Suppress("DEPRECATION")
private fun Intent.extrasDump(): String {
    fun dump(value: Any?): String = when (value) {
        is Bundle -> value.keySet().joinToString { "$it=${dump(value.get(it))}" }
        is Intent -> "${value.data} ${dump(value.extras)}"
        is Array<*> -> value.joinToString { dump(it) }
        else -> value.toString()
    }
    return dump(this)
}
