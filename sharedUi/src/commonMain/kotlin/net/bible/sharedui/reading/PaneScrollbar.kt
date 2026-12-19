package net.bible.sharedui.reading

/**
 * Whether a reading pane's hosted web view draws a pointer-draggable vertical scrollbar along the pane's physical right
 * edge, which a separator grab strip must then not cover (#4291, see [paneEdgeStrips]). True on desktop: BibleView-JS
 * gives `html.desktop-host` a custom 6px `::-webkit-scrollbar` (`app/bibleview-js/src/common.scss`), which is a
 * classic, pointer-draggable scrollbar (it also makes macOS non-overlay). False on Android and iOS, whose web views
 * use overlay scrollbars that are not dragged.
 */
internal expect val platformPaneRightEdgeScrollbar: Boolean
