package net.bible.android.view.widget

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import net.bible.android.TEST_SDK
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

    @Test fun listeningList_allModes() {
        for (mode in WidgetMode.entries) {
            val full = rows
            captureWidget(context, "listening_2x2", 162, 162, mode) { listeningContent(context, full, 162, mode)() }
            captureWidget(context, "listening_4x3", 334, 278, mode) { listeningContent(context, full, 334, mode)() }
            val stopped = rows.map { it.copy(current = false) }
            captureWidget(context, "listening_4x3_stopped", 334, 278, mode) { listeningContent(context, stopped, 334, mode)() }
            captureWidget(context, "listening_minimum", 110, 110, mode) { listeningContent(context, stopped, 110, mode)() }
            captureWidget(context, "listening_4x2_empty", 334, 182, mode) { listeningContent(context, emptyList(), 334, mode)() }
        }
    }
}
