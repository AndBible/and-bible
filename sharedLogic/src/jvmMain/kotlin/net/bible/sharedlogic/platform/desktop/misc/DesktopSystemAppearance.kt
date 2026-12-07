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
        // skiko's native layer can fail with UnsatisfiedLinkError / ExceptionInInitializerError; fall back to light.
        false
    }

    override fun observe(onChange: () -> Unit): () -> Unit {
        synchronized(lock) {
            listeners += onChange
            // The baseline is read here, before observe returns, so a flip right after subscribing is not missed.
            if (thread == null) thread = startPoller(isDark())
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

    private fun startPoller(baseline: Boolean): Thread = Thread({
        var last = baseline
        try {
            while (!Thread.currentThread().isInterrupted) {
                Thread.sleep(intervalMs)
                val now = isDark()
                if (now != last) {
                    last = now
                    for (listener in listeners) {
                        // One failing listener must not end the watch for the others.
                        try {
                            listener()
                        } catch (e: Throwable) {
                            System.err.println("System appearance listener failed: $e")
                        }
                    }
                }
            }
        } catch (_: InterruptedException) {
            // stopped
        }
    }, POLLER_THREAD_NAME).apply {
        isDaemon = true
        start()
    }

    companion object {
        const val POLLER_THREAD_NAME = "andbible-system-appearance"
    }
}
