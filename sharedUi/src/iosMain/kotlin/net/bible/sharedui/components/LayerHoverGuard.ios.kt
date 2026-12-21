@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package net.bible.sharedui.components

import platform.Foundation.NSStringFromClass
import platform.UIKit.UIApplication
import platform.UIKit.UIGestureRecognizer
import platform.UIKit.UIHoverGestureRecognizer
import platform.UIKit.UIView
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.WebKit.WKWebView
import platform.objc.object_getClass

internal actual fun platformLayerHoverPort(): LayerHoverPort? = IosLayerHoverPort

/**
 * Finds Compose's input views by the action Compose gives their hover recognizer (`onHover:` on
 * `OverlayInputView`), so a WebView's or other UIKit view's own hover recognizers are never touched.
 */
private object IosLayerHoverPort : LayerHoverPort {
    private val onHover = platform.objc.sel_registerName("onHover:")

    override fun hoverHandles(): Set<Any> {
        val found = LinkedHashSet<Any>()
        UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>().forEach { scene ->
            scene.windows.filterIsInstance<UIWindow>().forEach { collect(it, found) }
        }
        return found
    }

    private fun collect(view: UIView, into: MutableSet<Any>) {
        if (view.respondsToSelector(onHover)) {
            view.gestureRecognizers?.filterIsInstance<UIGestureRecognizer>()?.filter { it.isHover() }?.let(into::addAll)
        }
        // A WebView's subtree (every BibleView window) holds no Compose view; skip it, this runs on each layer open.
        if (view is WKWebView) return
        view.subviews.filterIsInstance<UIView>().forEach { collect(it, into) }
    }

    private fun UIGestureRecognizer.isHover(): Boolean =
        this is UIHoverGestureRecognizer || NSStringFromClass(object_getClass(this)!!).contains("Hover")

    override fun silence(handle: Any) {
        (handle as UIGestureRecognizer).removeTarget(null, action = null)
    }
}
