package net.bible.sharedlogic.platform.desktop.misc

import java.util.concurrent.CopyOnWriteArrayList

/**
 * The operating system's light/dark appearance, as the desktop night mode's `"system"` choice follows it.
 * [observe] calls back (any thread) after the appearance may have changed; the caller re-reads [isDark].
 */
interface DesktopSystemAppearance {
    fun isDark(): Boolean
    fun observe(onChange: () -> Unit): () -> Unit

    /** No known system appearance (Linux today): always light, never changes. */
    object None : DesktopSystemAppearance {
        override fun isDark() = false
        override fun observe(onChange: () -> Unit): () -> Unit = {}
    }
}

/**
 * A [DesktopSystemAppearance] over a cheap [read] of the current appearance, watched by polling every [intervalMs] on
 * one daemon thread while anyone observes. Polling, because neither Compose Desktop nor skiko report a change: Compose's
 * `isSystemInDarkTheme()` reads the appearance once per process (#4283). [isDark] reads live.
 */
class PollingSystemAppearance(
    private val read: () -> Boolean,
    private val intervalMs: Long = 2_000,
) : DesktopSystemAppearance {
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val lock = Any()
    private var thread: Thread? = null

    override fun isDark(): Boolean = try {
        read()
    } catch (e: Throwable) {
        false
    }

    override fun observe(onChange: () -> Unit): () -> Unit {
        synchronized(lock) {
            listeners += onChange
            if (thread == null) thread = startPoller()
        }
        return {
            synchronized(lock) {
                listeners -= onChange
                if (listeners.isEmpty()) {
                    thread?.interrupt()
                    thread = null
                }
            }
        }
    }

    private fun startPoller(): Thread = Thread({
        var last = isDark()
        try {
            while (!Thread.currentThread().isInterrupted) {
                Thread.sleep(intervalMs)
                val now = isDark()
                if (now != last) {
                    last = now
                    listeners.forEach { it() }
                }
            }
        } catch (_: InterruptedException) {
            // stopped
        }
    }, "andbible-system-appearance").apply {
        isDaemon = true
        start()
    }
}
