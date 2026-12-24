package net.bible.android.view.widget

import android.app.Application
import android.view.View
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import net.bible.android.TEST_SDK
import net.bible.android.activity.R
import net.bible.android.control.widget.ListeningRow
import net.bible.android.platform.AndroidWidgetStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [TEST_SDK], application = Application::class)
class ListeningListWidgetTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val strings get() = AndroidWidgetStrings(context)

    private fun list(w: Int, h: Int, rows: List<ListeningRow>) =
        renderAsLauncher(context, w, h, listeningViews(context, rows, w))

    /** The visible progress bars of the rows; their window x and width. */
    private fun bars(v: View): List<Pair<Int, Int>> = v.allViews().filterIsInstance<ImageView>()
        .filter { it.id == R.id.listening_row_progress && it.visibility == View.VISIBLE }
        .map { bar ->
            var x = 0; var p: View? = bar
            while (p != null && p !== v) { x += p.left; p = p.parent as? View }
            x to bar.width
        }

    @Test fun rowsShowReferenceTranslationRepeatAndBar() {
        val v = list(334, 278, listOf(row("Psalm 23:1", "WEB", 34, repeats = true), row("John 3:16", "KJV", 80)))
        assertTrue(v.texts().containsAll(listOf("Psalm 23:1", "WEB", "John 3:16", "KJV")))
        assertEquals(listOf(true, false), v.listRows().map { it.findViewById<View>(R.id.listening_row_repeat).visibility == View.VISIBLE })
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
        val tv = v.allViews().filterIsInstance<TextView>().first { it.text.toString() == "PilgrimsProgress" }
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
            val v = renderAsLauncher(context, 250, 278, listeningViews(context, rows, 250, mode))
            for (row in rows) {
                val reference = v.allViews().filterIsInstance<TextView>()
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
        assertEquals(1, v.allViews().count { it.visibility == View.VISIBLE && it.contentDescription?.toString() == context.getString(R.string.pause) })
        assertEquals(View.GONE, list(334, 278, listOf(row("John 3:16", "KJV"))).byDescription(context.getString(R.string.pause))!!.visibility)
    }

    /** #4345: a Glance container keeps only ten children, so the header and nine rows were all that ever showed. */
    @Test fun allBookmarksAreReachableByScrolling() {
        for (count in listOf(9, 10, 30, 60)) {
            val rows = (1..count).map { row("Psalm $it:1", "WEB", id = "r$it") }
            for ((w, h) in listOf(334 to 278, 162 to 162)) {
                val v = list(w, h, rows)
                assertEquals("$count bookmarks at ${w}x$h", rows.map { it.reference }, v.listRows().map { it.reference() })
                assertTrue("the header stays outside the list", v.texts().contains(strings.listeningListName))
                assertFalse("no shown/total count: the list scrolls", v.texts().any { it.contains("/$count") })
            }
        }
    }

    @Test fun emptyListHasNoScrollingList() {
        assertEquals(View.GONE, list(334, 278, emptyList()).allViews().filterIsInstance<ListView>().single().visibility)
    }

    /** The scroll bar has a strip of its own beside the rows, clear of the pause icon. */
    @Test fun scrollBarDoesNotCoverTheRows() {
        val v = list(162, 162, (1..30).map { row("Psalm $it:1", "WEB", current = it == 1, id = "r$it") })
        val listView = v.allViews().filterIsInstance<ListView>().single()
        assertTrue(listView.width - listView.getChildAt(0).right >= listView.verticalScrollbarWidth)
    }

    /**
     * The launcher's background drawing drops the adapter of a list in nested RemoteViews: header, but no rows. This is
     * why the widget is not a Glance widget; it also shows that the other tests here would see that defect.
     */
    @Test fun aNestedListWouldStayEmptyInTheLauncher() {
        val rows = listOf(row("Psalm 23:1", "WEB"))
        assertEquals(1, list(334, 278, rows).allViews().filterIsInstance<ListView>().single().adapter?.count)
        val nested = android.widget.RemoteViews(context.packageName, R.layout.listening_attention).apply {
            removeAllViews(android.R.id.background)
            addView(android.R.id.background, listeningViews(context, rows, 334))
        }
        val list = renderAsLauncher(context, 334, 278, nested).allViews().filterIsInstance<ListView>().single()
        assertEquals(0, list.adapter?.count ?: 0)
    }

    private fun drawing(min: Int, max: Int, isEmpty: Boolean = false) = ListeningListWidget.views(
        context, 7, android.os.Bundle().apply { putInt("appWidgetMinWidth", min); putInt("appWidgetMaxWidth", max) }, isEmpty, strings, WidgetColors.light,
    )

    /** What the provider sends: the service's list, in the widget's own layout and not in views nested in it. */
    @Test fun theProviderDrawingHasTheServiceListAtItsRoot() {
        fun shown(views: android.widget.RemoteViews) = renderAsLauncher(context, 334, 278, views).listServiceUri()
        assertEquals("listening://7/compact", shown(drawing(162, 162)))
        assertEquals("listening://7/wide", shown(drawing(334, 334)))
        assertEquals("a compact portrait and a wide landscape", "listening://7/compact", shown(drawing(162, 334)))
        org.robolectric.RuntimeEnvironment.setQualifiers("+land")
        assertEquals("listening://7/wide", shown(drawing(162, 334)))
        assertEquals(null, shown(drawing(334, 334, isEmpty = true)))
    }

    /** There the update may carry the rows: a second list for landscape would halve how many fit. */
    @Config(sdk = [35])
    @Test fun android15GetsOneListChosenByThePortraitWidth() {
        for (orientation in listOf("+port", "+land")) {
            org.robolectric.RuntimeEnvironment.setQualifiers(orientation)
            assertEquals(orientation, "listening://7/compact", renderAsLauncher(context, 334, 278, drawing(162, 334)).listServiceUri())
            assertEquals(orientation, "listening://7/wide", renderAsLauncher(context, 334, 278, drawing(334, 600)).listServiceUri())
        }
    }

    /** The bookmarks go away and come back in one placed widget: nothing of the other state may stay visible. */
    @Test fun aPlacedWidgetSwitchesBetweenRowsAndExplanation() {
        val rows = listOf(row("Psalm 23:1", "WEB"))
        val host = renderAsLauncher(context, 334, 278, listeningViews(context, rows, 334))
        fun visible() = host.allViews().filter { it.isShown }.filterIsInstance<TextView>().map { it.text.toString() }
        for (shown in listOf(emptyList(), rows)) {
            host.updateLikeLauncher(listeningViews(context, shown, 334))
            assertEquals(shown.isEmpty(), strings.listeningListEmptyText in visible())
            assertEquals(if (shown.isEmpty()) View.GONE else View.VISIBLE, host.findViewById<View>(R.id.listening_rows).visibility)
        }
    }

    @Test fun anAppThatCannotOpenShowsTheAttentionCard() {
        val v = renderAsLauncher(context, 162, 162, ListeningListWidget.attention(context, WidgetColors.light))
        assertEquals(listOf(context.getString(R.string.damaged_data_needs_attention)), v.texts())
        assertTrue(v.rootClickable()!!.performClick())
        assertEquals("net.bible.android.view.activity.StartupActivity", org.robolectric.Shadows.shadowOf(context).nextStartedActivity.component!!.className)
    }

    @Test fun largeFontGrowsTheRowInsteadOfClippingIt() {
        org.robolectric.RuntimeEnvironment.setFontScale(2f)
        val v = list(334, 278, listOf(row("Psalm 23:1", "WEB", 34, repeats = true, current = true)))
        val row = v.allViews().filterIsInstance<ListView>().single().getChildAt(0) // laid out, unlike an adapter's view
        for (text in row.allViews().filterIsInstance<TextView>()) {
            assertTrue("${text.text}: ${text.height} < ${text.layout.height}", text.height >= text.layout.height)
        }
        assertTrue(row.height > 44 * context.resources.displayMetrics.density)
    }
}

/** The intent data of the rows service the widget's list was given, or null when it has none. */
internal fun View.listServiceUri(): String? {
    val adapter = org.robolectric.util.ReflectionHelpers.getField<Any?>(allViews().filterIsInstance<ListView>().single(), "mRemoteAdapter") ?: return null
    return org.robolectric.util.ReflectionHelpers.getField<android.content.Intent>(adapter, "mIntent").dataString
}

/** The rows of the widget's scrolling list, all of them: the adapter holds those that are scrolled out of view too. */
internal fun View.listRows(): List<View> {
    val list = allViews().filterIsInstance<ListView>().single()
    return (0 until list.adapter.count).map { list.adapter.getView(it, null, list) }
}

private fun View.reference(): String = texts().first()
