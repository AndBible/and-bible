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

    /** The rest of a [LONG_PRESS]: nothing for the page, and not a mouse either. */
    NOTHING(0, 0),
}

/** POINTER_FLAG_PRIMARY; POINTER_FLAG_INRANGE and POINTER_FLAG_INCONTACT. */
private const val PRIMARY = 0x2000
private const val IN_CONTACT = 0x2 or 0x4

/**
 * Decides which of a pane's mouse events are a finger (#4438). Each function returns the touch step to send to the page, or
 * null for the mouse, whose events go their own way unchanged.
 *
 * Windows marks only the press and the release of a finger, so the press decides for the moves up to the release. A press
 * with the right button is a long press that Windows' own press-and-hold took (see [Win32.setPressAndHold]), such as the first
 * one after the app started: it comes when the finger is lifted, too late to be passed on as touch.
 */
internal class TouchRoute {
    private var touching = false
    private var held = false

    fun onPress(touch: Boolean, button: Int): TouchPhase? {
        if (touching) return TouchPhase.UPDATE
        if (touch && button == MouseEvent.BUTTON3) {
            held = true
            return TouchPhase.LONG_PRESS
        }
        held = false
        if (!touch || button != MouseEvent.BUTTON1) return null
        touching = true
        return TouchPhase.DOWN
    }

    fun onMove(): TouchPhase? = if (touching) TouchPhase.UPDATE else if (held) TouchPhase.NOTHING else null

    fun onRelease(): TouchPhase? {
        if (held) {
            held = false
            return TouchPhase.NOTHING
        }
        return end(TouchPhase.UP)
    }

    /** The pane stops getting the gesture's events: the page must not keep a finger that is never lifted. */
    fun onCancel(): TouchPhase? = end(TouchPhase.CANCEL)

    private fun end(phase: TouchPhase): TouchPhase? {
        if (!touching) return null
        touching = false
        return phase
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
