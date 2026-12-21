/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */

package net.bible.sharedui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * The pointer-hover recognizers that Compose Multiplatform puts on the native views of its layer windows
 * (dialogs, popups). Only iOS has them; elsewhere the port is `null` and [SilenceLayerHoverOnClose] does nothing.
 *
 * Why this exists (issue #4335): on iOS, every Compose dialog is a separate "layer" whose input view is a
 * `UIScrollView` carrying a `UIHoverGestureRecognizer`. When the last layer closes, Compose removes that view
 * inside its frame, while it runs the coroutines queued on its `FlushCoroutineDispatcher`. With a mouse or
 * trackpad (an iOS app on a Mac, an iPad with a pointer) the hover recognizer is active, so UIKit cancels it
 * during the removal and synchronously calls its action back into Compose; that sends a pointer event, which flushes
 * the same dispatcher again from inside its own flush, and a continuation is resumed twice
 * (`CoroutinesInternalError`, caused by `ClassCastException` or "Must be called at most once"). Compose Multiplatform
 * 1.11.1 through 1.13.0 remove the view before they detach the recognizer (`UIKitComposeSceneLayer.dispose`,
 * `ComposeLayersViewController.detach`).
 *
 * Wired into every shared layer host: `AbDialogShell`, `AbDropdownMenu`, `AbDropdownField`, `AbModalBottomSheet`,
 * `AbDatePickerDialog`, `AbReleaseNoticeCard`, `AbTextPage` and the iOS `LegacyRecoveryScreen`. A new host of a raw
 * `Dialog`/`Popup` should put [rememberLayerHoverSnapshot] before it and [SilenceLayerHoverOnClose] after it.
 * The iOS port finds Compose's recognizers by their `onHover:` action and `CMPHoverGestureRecognizer` class; if Compose
 * Multiplatform renames either, the guard silently finds nothing. The simulator test `IosLayerHoverPortTest` fails
 * then: run it when upgrading Compose Multiplatform.
 */
interface LayerHoverPort {
    /** Opaque handles of the layer hover recognizers attached right now. */
    fun hoverHandles(): Set<Any>

    /** Removes every action of the recognizer [handle], so cancelling it no longer calls back into Compose. */
    fun silence(handle: Any)

    /** Gives a recognizer [silence]d earlier its action back, for a layer that is reused instead of closing. */
    fun restore(handle: Any) {}
}

/**
 * The recognizers one layer host silenced, kept across its collapses. A Material dropdown keeps its popup (and the
 * popup's recognizer) while its exit animation runs; reopened in that time, the menu reuses that popup. With this
 * history the reopened menu sees that recognizer as its own again and [LayerHoverPort.restore]s it, instead of
 * counting it as present before and leaving the popup without hover feedback. Remember it outside the `if` that
 * shows the layer: see [rememberLayerHoverHistory].
 */
class LayerHoverHistory internal constructor() {
    internal val silenced = mutableSetOf<Any>()
}

/** A [LayerHoverHistory] for a host whose layer can be shown again while it is still animating out. */
@Composable
fun rememberLayerHoverHistory(): LayerHoverHistory = remember { LayerHoverHistory() }

/** The platform's [LayerHoverPort], or `null` where layers carry no hover recognizer. */
internal expect fun platformLayerHoverPort(): LayerHoverPort?

/** The [LayerHoverPort] [SilenceLayerHoverOnClose] uses; tests provide a fake. */
val LocalLayerHoverPort = staticCompositionLocalOf { platformLayerHoverPort() }

/**
 * The layer hover recognizers present before a layer is created; call it right **before** the `Dialog` or `Popup`
 * call and pass the result to [SilenceLayerHoverOnClose] placed right **after** it.
 */
@Composable
fun rememberLayerHoverSnapshot(history: LayerHoverHistory? = null): Set<Any> {
    val port = LocalLayerHoverPort.current
    // Taken during composition, before the layer composable that follows creates (and attaches) its native view.
    // Recognizers this host silenced itself are left out, so [SilenceLayerHoverOnClose] sees them as its own and can tell
    // whether its layer was reused (see there).
    return remember(port, history) {
        val handles = port?.hoverHandles().orEmpty()
        history?.silenced?.retainAll(handles) // forget recognizers whose layers are gone
        handles - history?.silenced.orEmpty()
    }
}

/**
 * When the layer composed just before this call leaves the composition, silences the hover recognizers that
 * appeared with it (those not in [before], from [rememberLayerHoverSnapshot]) **before** the layer itself starts
 * closing. See [LayerHoverPort] for the crash this prevents.
 *
 * Order matters: this effect sits after the layer in the slot table, and Compose forgets remembered effects in
 * reverse order, so this `onDispose` runs before the layer's own one that closes it. A recognizer without actions is
 * still cancelled when its view goes, but nothing is called back. The layer is being removed anyway, so losing its
 * hover feedback costs nothing.
 *
 * With a [history] (see [LayerHoverHistory]) it also records what it silenced, and on entering restores those
 * recognizers if its layer was reused: only when every recognizer it sees as its own is one it silenced earlier. If a
 * new recognizer appeared, the host made a new layer and the old one is closing, so the old one stays silenced.
 */
@Composable
fun SilenceLayerHoverOnClose(before: Set<Any>, history: LayerHoverHistory? = null) {
    val port = LocalLayerHoverPort.current
    // Also taken during composition: the layer composed just before this call has created (and attached) its view in
    // its own `remember`, and a layer composed after this call has not yet, so only this layer's recognizers differ.
    val own = remember(port, before) { port?.hoverHandles()?.minus(before).orEmpty() }
    DisposableEffect(port, own, history) {
        if (port != null && history != null) {
            // A reused layer (reopened during its exit animation): give its recognizer the hover action back.
            if (own.isNotEmpty() && own.all { it in history.silenced }) {
                own.forEach { port.restore(it) }
                history.silenced.removeAll(own)
            }
        }
        onDispose {
            own.forEach { port?.silence(it) }
            history?.silenced?.addAll(own)
        }
    }
}

