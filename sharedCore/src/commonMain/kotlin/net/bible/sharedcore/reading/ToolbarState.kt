package net.bible.sharedcore.reading

data class ToolbarState(
    val pageTitle: String,
    val documentTitle: String,
    val syncRunning: Boolean,
    val showBible: Boolean,
    val showCommentary: Boolean,
    val showStrongs: Boolean,
    val strongsMode: Int,
    val searchable: Boolean,
    val speakable: Boolean,
    val speakStopped: Boolean,
    /**
     * The workspace's chosen colour as raw ARGB, or `null` when the workspace has none. Interpreted
     * (including the "default = not set" sentinel) by [net.bible.sharedcore.reading.isWorkspaceColorSet].
     */
    val workspaceColorArgb: Int? = null,
    /**
     * Whether the active window's current Bible verse is in the New Testament. Selects the Strong's
     * button glyph: Greek in the New Testament, Hebrew in the Old (port of the classic
     * `MainBibleActivity.updateStrongsButton` swap, issue #4041).
     */
    val isNewTestament: Boolean = false,
    /**
     * [pageTitle] with short book names (Finnish `2Moos 1:2` for `2. Mooseksen kirja 1:2`), shown instead of it when
     * the full title does not fit the toolbar, like the classic app (#4200); null when no shorter title exists.
     */
    val pageTitleShort: String? = null,
) {
    companion object {
        val EMPTY = ToolbarState("", "", false, false, false, false, 0, false, false, true, null, false)
    }
}
