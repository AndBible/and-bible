package net.bible.sharedui.components

/** Desktop layers take hover through AWT, not a UIKit recognizer. */
internal actual fun platformLayerHoverPort(): LayerHoverPort? = null
