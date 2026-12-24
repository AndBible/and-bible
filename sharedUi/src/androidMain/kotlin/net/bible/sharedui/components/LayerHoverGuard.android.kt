package net.bible.sharedui.components

/** Android dialogs are platform windows without Compose's layer hover recognizers. */
internal actual fun platformLayerHoverPort(): LayerHoverPort? = null
