package net.bible.sharedcore.reading

enum class ToolbarButton { BIBLE, COMMENTARY, STRONGS, SEARCH, SPEAK, WORKSPACE }

/** Touch-target width in dp of every reading-toolbar icon button: menu, quick buttons and overflow. */
const val TOOLBAR_BUTTON_WIDTH_DP = 48

/** Width in dp the title keeps before any quick button is shown (#4346). */
const val TOOLBAR_MIN_TITLE_WIDTH_DP = 112

/**
 * Which quick buttons the toolbar shows, in priority order; the ones that don't fit are dropped from the end.
 * Two limits apply: MainBibleActivity.updateActions()'s width share (half the width at 53 dp a button), and
 * whatever is left after the menu button, the overflow button and [TOOLBAR_MIN_TITLE_WIDTH_DP] (#4346).
 *
 * [screenWidthPx] is the width of the toolbar row, side insets excluded.
 */
fun fitToolbarButtons(
    state: ToolbarState,
    screenWidthPx: Int,
    density: Float,
    searchMoreRecent: Boolean,
): List<ToolbarButton> {
    val approxSize = 53f * density
    val maxByShare = if (approxSize <= 0f) 0 else ((screenWidthPx * 0.5f) / approxSize).toInt()
    val reserved = (2 * TOOLBAR_BUTTON_WIDTH_DP + TOOLBAR_MIN_TITLE_WIDTH_DP) * density
    val buttonSize = TOOLBAR_BUTTON_WIDTH_DP * density
    // Half a pixel of slack: the row width arrives rounded to whole pixels.
    val maxByTitle = if (buttonSize <= 0f) 0 else ((screenWidthPx - reserved + 0.5f) / buttonSize).toInt()
    val maxButtons = minOf(maxByShare, maxByTitle).coerceAtLeast(0)
    val result = ArrayList<ToolbarButton>()
    fun add(b: ToolbarButton) { if (result.size < maxButtons) result.add(b) }
    if (state.showBible) add(ToolbarButton.BIBLE)
    if (state.showCommentary) add(ToolbarButton.COMMENTARY)
    if (state.showStrongs) add(ToolbarButton.STRONGS)
    val addSearch = { if (state.searchable) add(ToolbarButton.SEARCH) }
    val addSpeak = { if (state.speakable && state.speakStopped) add(ToolbarButton.SPEAK) }
    if (searchMoreRecent) { addSearch(); addSpeak() } else { addSpeak(); addSearch() }
    add(ToolbarButton.WORKSPACE)
    return result
}
