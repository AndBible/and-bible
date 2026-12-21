@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package net.bible.sharedui.components

import platform.Foundation.NSClassFromString
import platform.UIKit.UIApplication
import platform.UIKit.UIGestureRecognizer
import platform.UIKit.UIView
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.WebKit.WKWebView

internal actual fun platformLayerHoverPort(): LayerHoverPort? = IosLayerHoverPort { appWindows() }

private fun appWindows(): List<UIView> =
    UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>()
        .flatMap { scene -> scene.windows.filterIsInstance<UIWindow>() }

/**
 * Finds Compose's input views by the action Compose gives their hover recognizer (`onHover:` on
 * `OverlayInputView`) and takes only Compose's recognizer class on them, so a WebView's or other UIKit view's own hover
 * recognizers are never touched. Both names are pinned by the simulator test `IosLayerHoverPortTest`.
 * [roots] gives the views to search (the app's windows); the iOS test passes its own window.
 */
internal class IosLayerHoverPort(private val roots: () -> List<UIView>) : LayerHoverPort {
    override fun hoverHandles(): Set<Any> {
        val found = LinkedHashSet<Any>()
        roots().forEach { collect(it, found) }
        return found
    }

    private fun collect(view: UIView, into: MutableSet<Any>) {
        if (view.respondsToSelector(ON_HOVER)) {
            view.gestureRecognizers?.filterIsInstance<UIGestureRecognizer>()?.filter { it.isComposeHover() }
                ?.let(into::addAll)
        }
        // A WebView's subtree (every BibleView window) holds no Compose view; skip it, this runs on each layer open.
        if (view is WKWebView) return
        view.subviews.filterIsInstance<UIView>().forEach { collect(it, into) }
    }

    /**
     * Compose's own recognizer only: the input view is a `UIScrollView`, which also carries UIKit's scroll-indicator
     * hover recognizer (`_handleKnobHoverGesture:`). That one calls nothing in Compose and is left alone.
     */
    private fun UIGestureRecognizer.isComposeHover(): Boolean =
        composeHoverClass?.let { isKindOfClass(it) } == true

    override fun silence(handle: Any) {
        (handle as UIGestureRecognizer).removeTarget(null, action = null)
    }

    /**
     * Compose gives the recognizer its own input view as target (`OverlayInputView.onHover:`), which is the view the
     * recognizer sits on. Nothing is recorded at [silence] (a map there would keep every closed layer's views alive for
     * the app's lifetime): the target is read from the recognizer now, and only while it is still on a Compose input
     * view, so a recognizer whose layer is gone or whose view is no longer Compose's is left alone.
     */
    override fun restore(handle: Any) {
        val recognizer = handle as UIGestureRecognizer
        val target = recognizer.view?.takeIf { it.respondsToSelector(ON_HOVER) } ?: return
        recognizer.addTarget(target, action = ON_HOVER)
    }

    companion object {
        /** The action of Compose Multiplatform's hover recognizer (`OverlayInputView.onHover`, checked in 1.11.1). */
        val ON_HOVER = platform.objc.sel_registerName("onHover:")

        /** The class of that recognizer (`androidx.compose.ui.uikit.utils.CMPHoverGestureRecognizer`). */
        const val COMPOSE_HOVER_CLASS = "CMPHoverGestureRecognizer"

        /** Matched with `isKindOfClass`, so a KVO or other isa-swizzled subclass still counts. */
        private val composeHoverClass = NSClassFromString(COMPOSE_HOVER_CLASS)
    }
}
