package net.bible.sharedui.reading.host.slots

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import net.bible.sharedcore.navigation.BookPick
import net.bible.sharedcore.navigation.ChapterPick
import net.bible.sharedcore.navigation.GridButton
import net.bible.sharedcore.navigation.GridChoosePassageController
import net.bible.sharedcore.navigation.GridOptions
import net.bible.sharedcore.navigation.GridStep
import net.bible.sharedcore.navigation.GridUi
import net.bible.sharedui.HostBackDispatcher
import net.bible.sharedui.PlatformBackHandler
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.iosStrings
import net.bible.sharedui.theme.AbTheme
import org.junit.Assume.assumeTrue
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.awt.Robot
import java.awt.Window
import java.awt.event.KeyEvent
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Exercises the AWT window input path, which headless Compose test scenes do not provide. */
@OptIn(ExperimentalComposeUiApi::class)
class GridChooserWindowLiveTest {
    @Test
    fun escapeReturnsFromChapterToBooksWithoutClosing() {
        assumeTrue("Requires DISPLAY with a running window manager (e.g. openbox under Xvfb)",
            !System.getenv("DISPLAY").isNullOrEmpty())
        assumeTrue("Requires non-headless AWT", !GraphicsEnvironment.isHeadless())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = GridChoosePassageController(
            scope = scope,
            initialOptions = GridOptions(true, false, false, false, false, false, fullScreen = true),
            buildStep = { step, _ ->
                val buttons = (0 until if (step == GridStep.BOOK) 66 else 150)
                    .map { GridButton(it, "$step-$it") }
                GridUi(step, "Title-$step", 6, false, false, true, buttons)
            },
            onPersistOptions = {},
            onPickBook = { BookPick.GoChapter },
            onPickChapter = { ChapterPick.GoVerse },
            onPickVerse = { "result" },
            onFinish = {},
        )
        controller.pick(0)
        val closed = AtomicInteger()
        val outer = AtomicInteger()
        val composed = AtomicBoolean()
        var window: ComposeWindow? = null
        try {
            onEdt {
                window = ComposeWindow()
                window!!.apply {
                    title = "Chooser keyboard regression"
                    setSize(640, 800)
                    setContent {
                        CompositionLocalProvider(LocalStrings provides iosStrings("en")) {
                            AbTheme(darkTheme = false, disableAnimations = true) {
                                HostBackDispatcher.Attach()
                                PlatformBackHandler(true) { outer.incrementAndGet() }
                                GridKeyChooserSheetFor(controller, "Fallback") { closed.incrementAndGet() }
                                SideEffect { composed.set(true) }
                            }
                        }
                    }
                    isVisible = true
                    toFront()
                }
            }
            val host = checkNotNull(window)
            await("chooser window to become focused (a running window manager such as openbox is required under Xvfb)") {
                val manager = KeyboardFocusManager.getCurrentKeyboardFocusManager()
                val active = manager.focusedWindow
                composed.get() && active != null && isOwnedBy(active, host) && manager.focusOwner != null
            }
            assertEquals(GridStep.CHAPTER, controller.step.value)
            onEdt {
                val nodes = host.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.TestTag) == "gridKeyChooserFullScreen" })
                assertTrue(nodes.none { it.config.getOrNull(SemanticsProperties.Focused) == true },
                    "no Compose child should hold keyboard focus before Escape")
            }
            val robot = Robot()
            robot.keyPress(KeyEvent.VK_ESCAPE)
            robot.keyRelease(KeyEvent.VK_ESCAPE)
            await("Escape to return to books") { controller.step.value == GridStep.BOOK || closed.get() != 0 }
            // Drain the AWT queue before checking for another handler of the same key.
            onEdt { }
            assertEquals(GridStep.BOOK, controller.step.value)
            assertEquals(0, closed.get(), "one Escape must not close the chooser")
            assertEquals(0, outer.get(), "Escape must not reach the outer back handler")
        } finally {
            try {
                onEdt { window?.dispose() }
            } finally {
                scope.cancel()
            }
        }
    }

    private fun onEdt(block: () -> Unit) {
        val task = FutureTask(block, Unit)
        SwingUtilities.invokeLater(task)
        task.get(10, TimeUnit.SECONDS)
    }

    private fun isOwnedBy(window: Window, host: Window): Boolean {
        var current: Window? = window
        while (current != null) {
            if (current === host) return true
            current = current.owner
        }
        return false
    }

    private fun await(description: String, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            if (predicate()) return
            Thread.sleep(25)
        }
        assertTrue(predicate(), "Timed out waiting for $description")
    }
}
