package net.bible.desktop.webview2

/**
 * Whether the page or the frame (Compose) gets the keyboard of one pane (#4389). WebView2 moves its focus asynchronously and
 * reports it with events, so what was asked for and what the page has are kept apart. STA thread only.
 *
 * @param W the frame's window handle
 * @param focusPage asks WebView2 to take the focus; does nothing before the controller exists
 * @param post runs a block after the current event handler
 */
internal class PageFocus<W : Any>(
    private val focusPage: () -> Unit,
    private val focusFrame: (W) -> Unit,
    private val post: (() -> Unit) -> Unit,
) {
    private var wanted = false
    private var hasFocus = false
    private var attached = false

    /** Kept after [detached]: the frame that gets the focus of a page that is parked. */
    private var frame: W? = null

    fun want() {
        wanted = true
        focusPage()
    }

    /** @param toFrame false when another pane takes the keyboard itself */
    fun giveUp(toFrame: Boolean) {
        wanted = false
        if (toFrame) returnToFrame()
    }

    /** The controller exists: the focus may have been asked for while it was being created. */
    fun controllerReady() {
        if (wanted) focusPage()
    }

    /** The page got the focus: maybe after it was asked back or the page was parked already, or on the page's own account. */
    fun gotFocus() {
        hasFocus = true
        if (!mayKeep()) post { if (!mayKeep()) returnToFrame() }
    }

    fun lostFocus() {
        hasFocus = false
    }

    fun attached(frame: W) {
        this.frame = frame
        attached = true
    }

    /** Call before the page's window is parked, where no key would reach anything. */
    fun detached() {
        returnToFrame()
        attached = false
    }

    private fun mayKeep() = wanted && attached

    /** Unless it is not the page that has the keyboard, but another window or pane. */
    private fun returnToFrame() {
        if (hasFocus) frame?.let(focusFrame)
    }
}
