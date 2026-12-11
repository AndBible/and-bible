package net.bible.android.view.activity.page

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface

/** A host that answers a hardware Esc as "close what is open" (never history, never exit). */
interface EscapeBackHost {
    fun escapeBack()
}

/**
 * The `androidEscape` object the page calls for an Esc it did not use (#4203). The focused Android WebView consumes
 * a hardware Esc, so the host's key handling never sees it; the page (`bridge/reading-escape.ts`) reports the Esc that
 * no popup or editor used, and this runs it as the host's Esc-Back on the main thread. [host] is read at call time.
 */
class ReadingEscapeEndpoint(
    private val host: () -> EscapeBackHost?,
    private val runOnMain: (() -> Unit) -> Unit = { block -> Handler(Looper.getMainLooper()).post(block) },
) {
    @JavascriptInterface
    fun escape() {
        runOnMain {
            try {
                host()?.escapeBack()
            } catch (error: Throwable) {
                runCatching { Log.e("ReadingEscapeEndpoint", "escape failed", error) }
            }
        }
    }
}
