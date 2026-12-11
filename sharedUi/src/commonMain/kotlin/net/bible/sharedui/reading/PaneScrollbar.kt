package net.bible.sharedui.reading

/**
 * Whether a reading pane's hosted web view draws a pointer-draggable vertical scrollbar along the pane's physical right
 * edge, which a separator grab strip must then not cover (#4291, see [paneEdgeStrips]). True on desktop (CEF classic
 * scrollbars); false on Android and iOS, whose web views use overlay scrollbars that are not dragged.
 */
internal expect val platformPaneRightEdgeScrollbar: Boolean
