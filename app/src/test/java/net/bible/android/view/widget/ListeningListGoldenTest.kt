package net.bible.android.view.widget

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import net.bible.android.TEST_SDK
import net.bible.android.control.widget.ListeningRow
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Goldens of the Listening list at 2x2, 4x3 and the empty 4x2, with a long-name row so the column geometry is visible. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [TEST_SDK], application = Application::class, qualifiers = "w500dp-h900dp")
class ListeningListGoldenTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    private val rows = listOf(
        row("Psalm 23:1", "WEB", 34, repeats = true, current = true),
        row("Pilgrim's Progress, Part 1", "PilgrimsProgress", 61),
        row("John 3:16", "KJV", 80),
        row("Genesis 1:1", "WEB", null),
        row("Romans 8:1", "FinRK", 12, repeats = true),
    )

    private fun capture(name: String, w: Int, h: Int, mode: WidgetMode, rows: List<ListeningRow>) {
        renderAsLauncher(context, w, h, listeningViews(context, rows, w, mode)) { it.captureRoboImage(widgetGoldenPath(name, mode)) }
    }

    @Test fun listeningList_allModes() {
        for (mode in WidgetMode.entries) {
            val full = rows
            capture("listening_2x2", 162, 162, mode, full)
            capture("listening_4x3", 334, 278, mode, full)
            val stopped = rows.map { it.copy(current = false) }
            capture("listening_4x3_stopped", 334, 278, mode, stopped)
            capture("listening_minimum", 110, 110, mode, stopped)
            capture("listening_4x2_empty", 334, 182, mode, emptyList())
        }
    }
}
