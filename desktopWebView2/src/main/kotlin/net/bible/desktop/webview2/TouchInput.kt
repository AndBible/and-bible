package net.bible.desktop.webview2

import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import java.awt.event.MouseEvent

/** A step of a finger's gesture as WebView2 wants it: the `COREWEBVIEW2_POINTER_EVENT_KIND` and the `POINTER_FLAG_*` bits. */
internal enum class TouchPhase(val kind: Int, val flags: Int) {
    DOWN(Wv2.PointerEvent.DOWN, PRIMARY or 0x10000 or IN_CONTACT),
    UPDATE(Wv2.PointerEvent.UPDATE, PRIMARY or 0x20000 or IN_CONTACT),
    UP(Wv2.PointerEvent.UP, PRIMARY or 0x40000),
    CANCEL(Wv2.PointerEvent.UP, PRIMARY or 0x40000 or 0x8000),

    /** Not pointer input: the page is told of a long press that is already over. */
    LONG_PRESS(0, 0),
}

/** POINTER_FLAG_PRIMARY; POINTER_FLAG_INRANGE and POINTER_FLAG_INCONTACT. */
private const val PRIMARY = 0x2000
private const val IN_CONTACT = 0x2 or 0x4

/**
 * Decides which of a pane's mouse events are a finger (#4438) and [send]s the page its touch steps. Each function returns true
 * for a finger's event; false means the mouse, whose events go their own way unchanged.
 *
 * Windows marks only the press and the release of a finger, so the press decides for the moves up to the release. A press
 * with the right button is a long press that Windows' own press-and-hold took (see [Win32.setPressAndHold]), such as the first
 * one after the app started: it comes when the finger is lifted, too late to be passed on as touch.
 *
 * The release can get lost (the screen is locked, another window takes the mouse). The page then gets a cancel with the next
 * event that shows it, a move without a button or a new press, and that event counts for itself.
 */
internal class TouchRoute(private val send: (TouchPhase) -> Unit) {
    private var touching = false
    private var held = false

    fun onPress(touch: Boolean, button: Int): Boolean {
        cancel()
        if (!touch) return false
        when (button) {
            MouseEvent.BUTTON1 -> touching = true
            MouseEvent.BUTTON3 -> held = true
            else -> return false
        }
        send(if (touching) TouchPhase.DOWN else TouchPhase.LONG_PRESS)
        return true
    }

    /** @param buttonDown whether the event has a mouse button down, as every move of a finger does */
    fun onMove(buttonDown: Boolean): Boolean {
        if (!buttonDown) cancel()
        if (touching) send(TouchPhase.UPDATE)
        return touching || held
    }

    fun onRelease(): Boolean {
        val finger = touching || held
        if (touching) send(TouchPhase.UP)
        touching = false
        held = false
        return finger
    }

    /** Also when the pane stops getting the gesture's events: the page must not keep a finger that is never lifted. */
    fun cancel() {
        if (touching) send(TouchPhase.CANCEL)
        touching = false
        held = false
    }
}

/**
 * Passes touch steps to [send] and copes with its failures (a [ComException]). After one the page gets nothing more of that
 * finger but a cancel, and the next finger is tried again. After [MAX_FAILED_FINGERS] in a row the page takes no touch at
 * all: [giveUp] is called once, and nothing is sent any more. STA thread only.
 */
internal class TouchFailures<E>(
    private val send: (TouchPhase, E) -> Unit,
    private val log: (String) -> Unit,
    private val giveUp: () -> Unit,
) {
    private var failed = 0
    private var skipping = false

    fun step(phase: TouchPhase, event: E) {
        if (failed >= MAX_FAILED_FINGERS) return
        if (phase == TouchPhase.DOWN) skipping = false
        if (skipping) return
        try {
            send(phase, event)
            if (phase == TouchPhase.UP) failed = 0
        } catch (e: ComException) {
            log("touch input failed: $e")
            skipping = true
            if (phase == TouchPhase.UPDATE || phase == TouchPhase.UP) runCatching { send(TouchPhase.CANCEL, event) }
            if (++failed == MAX_FAILED_FINGERS) giveUp()
        }
    }

    companion object {
        const val MAX_FAILED_FINGERS = 3
    }
}

/**
 * Whose turn it is to keep Windows' press-and-hold off in a frame [F] ([Win32.setPressAndHold]): the pane [P] that has the
 * focus. With two panes the one that gets the focus and the one that loses it may come in either order, and they may be in
 * different frames; a pane therefore only turns on again what it turned off itself. STA thread only.
 */
internal class PressAndHold<F : Any, P : Any>(private val set: (frame: F, enabled: Boolean) -> Unit) {
    private val offBy = HashMap<F, P>()

    fun turnOff(frame: F, pane: P) {
        if (offBy.any { (f, p) -> p === pane && f != frame }) turnOn(pane)
        offBy[frame] = pane
        set(frame, false)
    }

    fun turnOn(pane: P) {
        offBy.filterValues { it === pane }.keys.forEach { frame ->
            offBy.remove(frame)
            set(frame, true)
        }
    }
}

/** A Win32 POINT is 8 bytes, passed by value in one register: x in the low half. */
internal fun packPoint(x: Int, y: Int): Long = (x.toLong() and 0xFFFFFFFFL) or (y.toLong() shl 32)

/**
 * The Windows tick count of an event that AWT stamped [whenMillis], from both clocks read now. Chromium takes the speed of a
 * flick from it: stamped when they are sent, events held up by a busy moment would look like a very fast finger.
 */
internal fun ticksOf(whenMillis: Long, nowMillis: Long, nowTicks: Int): Int =
    nowTicks - (nowMillis - whenMillis).coerceIn(0, MAX_EVENT_AGE_MILLIS).toInt()

/** An older stamp means that the system clock was set meanwhile. */
private const val MAX_EVENT_AGE_MILLIS = 5000L

/**
 * Sends a finger to the page as real touch input, so that Chromium itself scrolls (with inertia), taps and selects on a
 * long press. STA thread only.
 */
internal class TouchSender(private val environment3: ComPtr, private val composition: ComPtr) {
    private var frame = 0

    fun close() = environment3.release()

    /** [x], [y]: physical pixels in the pane, [w], [h]: its size; [whenMillis]: the AWT time of the event. */
    fun send(phase: TouchPhase, x: Int, y: Int, w: Int, h: Int, whenMillis: Long) {
        val info = environment3.getPtr(Wv2.Env3.CreateCoreWebView2PointerInfo) ?: return
        try {
            val p = Wv2.PointerInfo
            val point = packPoint(x, y)
            // The device and the display are the pane itself, one unit per pixel.
            val pane = rect(0, 0, w, h)
            val contact = rect(x - CONTACT_RADIUS, y - CONTACT_RADIUS, x + CONTACT_RADIUS, y + CONTACT_RADIUS)
            info.call(p.put_PointerKind, PT_TOUCH)
            info.call(p.put_PointerId, POINTER_ID)
            info.call(p.put_FrameId, ++frame)
            info.call(p.put_PointerFlags, phase.flags)
            info.call(p.put_PointerDeviceRect, pane)
            info.call(p.put_DisplayRect, pane)
            info.call(p.put_PixelLocation, point)
            info.call(p.put_HimetricLocation, point)
            info.call(p.put_PixelLocationRaw, point)
            info.call(p.put_HimetricLocationRaw, point)
            info.call(p.put_Time, ticksOf(whenMillis, System.currentTimeMillis(), Kernel32.INSTANCE.GetTickCount()))
            info.call(p.put_HistoryCount, 1)
            info.call(p.put_TouchMask, TOUCH_MASK_CONTACTAREA)
            info.call(p.put_TouchContact, contact)
            info.call(p.put_TouchContactRaw, contact)
            composition.check(Wv2.Composition.SendPointerInput, "SendPointerInput", phase.kind, info.ptr)
        } finally {
            info.release()
        }
    }

    /** A RECT is larger than a register: the x64 convention passes a pointer to it. */
    private fun rect(left: Int, top: Int, right: Int, bottom: Int): Pointer = Memory(16).apply {
        setInt(0, left); setInt(4, top); setInt(8, right); setInt(12, bottom)
    }

    private companion object {
        const val PT_TOUCH = 2
        const val POINTER_ID = 1
        const val TOUCH_MASK_CONTACTAREA = 1
        const val CONTACT_RADIUS = 4
    }
}
