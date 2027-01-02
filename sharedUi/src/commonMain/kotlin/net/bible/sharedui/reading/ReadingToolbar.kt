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

package net.bible.sharedui.reading

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import net.bible.sharedui.components.platformDesktopScrolling
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import net.bible.sharedui.components.menuButtonSemantics
import net.bible.sharedui.components.contextMenuKey
import net.bible.sharedui.components.keyboardButton
import net.bible.sharedui.components.keyboardFocusMark
import net.bible.sharedui.theme.isPureMonochrome
import net.bible.sharedui.theme.readableSecondaryColor
import net.bible.sharedui.theme.LocalAbColors
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import net.bible.sharedui.components.AbDropdownMenu
import net.bible.sharedui.reading.activity.ActivityMenuSection
import net.bible.sharedui.reading.activity.ActivityMenuState
import net.bible.sharedui.reading.activity.ActivityOverflowButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.text.BasicTextField
import net.bible.sharedui.components.CappedBarFontScale
import net.bible.sharedui.components.TWO_ROW_BAR_FONT_SCALE_CAP
import net.bible.sharedui.components.UncappedFontScale
import net.bible.sharedui.components.rememberControllerText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.key.onPreviewKeyEvent
import net.bible.sharedui.search.trackFindKeyboardInput
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.bible.sharedcore.docs.DocsLink
import net.bible.sharedcore.docs.HelpLinks
import net.bible.sharedcore.reading.OptionsMenuItem
import net.bible.sharedcore.reading.ReadingSearchBarState
import net.bible.sharedcore.reading.SearchBarAction
import net.bible.sharedcore.reading.SearchFieldImeRequest
import net.bible.sharedcore.reading.ToolbarButton
import net.bible.sharedcore.reading.ToolbarState
import net.bible.sharedcore.reading.TOOLBAR_BUTTON_WIDTH_DP
import net.bible.sharedcore.reading.fitToolbarButtons
import net.bible.sharedui.components.AbActionIconSize
import net.bible.sharedui.components.toggleStateSemantics
import net.bible.sharedui.components.AbHelpMenuIcon
import net.bible.sharedui.components.AbInfoDialog
import net.bible.sharedui.components.AbMenuItem
import net.bible.sharedui.components.AbSearchField
import net.bible.sharedui.components.topBarCutoutSides
import net.bible.sharedui.components.windowControlsSides
import net.bible.sharedui.components.topBarCutoutTop
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.theme.LocalDisableAnimations
import net.bible.sharedui.theme.SyncSystemBars
import kotlin.math.abs

/**
 * The set of icons [ReadingToolbar] draws, supplied by the host as [Painter]s (never
 * `R.drawable`/`ImageVector` resource ids) so this file stays iOS-clean. The host (Task 5) wires
 * these to the same drawables the classic View toolbar uses (`main_bible_view.xml`).
 */
data class ReadingToolbarIcons(
    val home: Painter,
    val search: Painter,
    val speak: Painter,
    /** Strong's button glyph for the Old Testament (Hebrew); also the fallback when [strongsGreek] is null. */
    val strongs: Painter,
    val bible: Painter,
    val commentary: Painter,
    val workspace: Painter,
    val overflow: Painter,
    /** Background (cloud) sync glyph shown beside the document title while [ToolbarState.syncRunning]. */
    val sync: Painter,
    /** Strong's button glyph for the New Testament (Greek); `null` draws [strongs] everywhere. */
    val strongsGreek: Painter? = null,
) {
    /**
     * The Strong's button glyph for the active verse's testament ([ToolbarState.isNewTestament]):
     * Greek in the New Testament, Hebrew in the Old (issue #4041; the classic
     * `MainBibleActivity.updateStrongsButton` swap).
     */
    fun strongsFor(isNewTestament: Boolean): Painter = if (isNewTestament) strongsGreek ?: strongs else strongs
}

/**
 * All the interaction callbacks [ReadingToolbar] can invoke. Mirrors the classic
 * `MainBibleActivity` toolbar's click/long-click/fling handlers 1:1 (see `updateActions()` and
 * `setupToolbarFlingDetection()`), minus anything view-specific (no `View`/`MotionEvent` in the
 * signatures — the host resolves those on the Android side).
 */
data class ReadingToolbarCallbacks(
    val onHome: () -> Unit,
    val onTitleTap: () -> Unit,
    val onTitleLongPress: () -> Unit,
    val onTitleFlingVertical: () -> Unit,
    val onTitleFlingHorizontal: (forward: Boolean) -> Unit,
    val onBible: () -> Unit,
    val onBibleLong: () -> Unit,
    val onCommentary: () -> Unit,
    val onCommentaryLong: () -> Unit,
    val onStrongs: () -> Unit,
    val onStrongsLong: () -> Unit,
    val onSearch: () -> Unit,
    val onSpeak: () -> Unit,
    val onSpeakLong: () -> Unit,
    val onWorkspace: () -> Unit,
    val onOverflow: () -> Unit,
)

/**
 * The interactions [ReadingToolbar]'s search mode can invoke (F6 Task 4). Paired with a non-null
 * [ReadingSearchBarState]; Task 8 wires both to `ReadingSearchController`.
 */
data class ReadingSearchBarCallbacks(
    val onQueryChange: (String) -> Unit,
    val onSubmit: () -> Unit,
    val onRecentTermsOpen: () -> Unit,
    val onRecentTermsDismiss: () -> Unit,
    val onRecentTermSelected: (String) -> Unit,
    val onOpenSettings: () -> Unit,
    val onClose: () -> Unit,
    /** The field has been focused or released as [ReadingSearchBarState.imeRequest] asked. */
    val onImeRequestHandled: () -> Unit,
    /**
     * The field gained or lost focus. Reported because `MainBibleActivity` keys its IME padding on
     * this and not on search mode being active: search mode outlives the results sheet, so a WebView
     * note editor can be opened while it is still on, and that editor must still be lifted above the
     * keyboard (spec §4).
     */
    val onFieldFocusChanged: (Boolean) -> Unit,
    /** The overflow's "Rebuild index" — see `ReadingSearchController.requestRebuildIndex`. */
    val onRebuildIndex: () -> Unit,
    /** The leading results button — see `ReadingSearchController.showResults`. */
    val onShowResults: () -> Unit,
)

/** Height of the toolbar row — matches the classic `@dimen/toolbar_height` (56dp). */
private val ToolbarHeight = 56.dp

/** Touch-target width for a single icon button (home / quick button / overflow). */
internal val ToolbarButtonWidth = TOOLBAR_BUTTON_WIDTH_DP.dp

/** The EPUB search engine's own syntax reference (`EpubSearchComposeActivity.help`'s link). */
private const val FTS5_QUERY_SYNTAX_URL = "https://www.sqlite.org/fts5.html#full_text_query_syntax"

/**
 * Stateless port of the classic `MainBibleActivity` toolbar (`main_bible_view.xml`'s
 * `toolbarLayout`): a home (drawer) button, a tappable title block (page title + document title +
 * sync indicator), the width-fitted "quick" buttons (Bible/Commentary/Strongs/Search/Speak/
 * Workspace — see [fitToolbarButtons]), and an always-present overflow button.
 *
 * The available width for [fitToolbarButtons] is measured from this composable's own laid-out
 * width via [BoxWithConstraints] (mirroring classic `updateActions()`'s
 * `resources.displayMetrics.widthPixels` full-screen-width budget).
 *
 * The overflow button anchors a [ReadingOverflowMenu] (Batch 12b-C Task 2): [overflowItems] /
 * [overflowExpanded] / [onOverflowItemClick] / [onOverflowDismiss] are host-owned state — tapping
 * the button still only calls [ReadingToolbarCallbacks.onOverflow]; it's the host's job to build
 * the item list and flip [overflowExpanded] to `true` in response. All four are defaulted
 * (empty list / collapsed / no-ops) so existing call sites and their goldens are unaffected.
 *
 * [overflowIcon] is forwarded verbatim to [ReadingOverflowMenu]'s `icon` parameter — the host
 * lambda resolving each row's [OptionsMenuItem.iconKey] to a `Painter`. Defaulted to always-`null`
 * so existing call sites and their goldens are unaffected.
 *
 * A non-null [searchBar] (with its [searchBarCallbacks]) replaces the whole normal row with the
 * search field — the F6 in-place search mode. Both default to `null`, i.e. "not searching", which is
 * why every existing call site is unchanged and the normal-mode goldens are byte-identical. The
 * field lives HERE rather than in its own composable because the three colours it needs
 * (`container`, `onContainer`, `documentTitleColor`) are computed inline below and exposed nowhere.
 */
/** [Modifier.testTag] on [ReadingSearchField], so [SearchFieldCaretTest] (`:app`) can drive it. */
const val SEARCH_FIELD_TAG = "reading-search-field"

/**
 * The bare `BasicTextField` the reading toolbar's search mode renders (F44/B2).
 *
 * Owns a local [TextFieldValue] rather than trusting [value] for the selection too: the host
 * publishes [value] through a `combine`/`stateIn` hop that can land one recomposition AFTER the
 * keystroke that produced it. A `String`-valued `BasicTextField` recomposing against that stale text
 * has its selection clamped to 0 by `TextFieldValue`'s own constructor — the caret jumps to the start
 * and the next character lands in front of the first ("ba" instead of "ab"). Keeping the
 * `TextFieldValue` here makes the field correct no matter how many hops the hoisted value takes.
 *
 * An external change (a seeded query, the clear button, a recent-term pick) is adopted with the
 * caret placed at the end; an echo of our own edit, however late or out of step with newer keystrokes
 * (see [ControllerTextState]), is left alone, selection intact.
 *
 * Extracted to its own (public, not just inlined) composable so [SearchFieldCaretTest] in `:app` can
 * drive the SAME field the toolbar renders, via [SEARCH_FIELD_TAG] — a test against a copy of this
 * field would pass while the real field stayed broken.
 */
@Composable
fun ReadingSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    textStyle: TextStyle,
    cursorBrush: Brush,
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions,
    modifier: Modifier = Modifier,
    decorationBox: @Composable (innerTextField: @Composable () -> Unit) -> Unit = { it() },
    imeRequest: SearchFieldImeRequest? = null,
    onImeRequestHandled: () -> Unit = {},
) {
    // The host's echo can trail several keystrokes (iOS: collectAsState a dispatch later), so a stale echo of an
    // edit already shown must not overwrite the text; ControllerTextState tells it from a genuine external write.
    val controllerText = rememberControllerText(value)
    var fieldValue by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    if (fieldValue.text != controllerText.text) {
        fieldValue = TextFieldValue(controllerText.text, TextRange(controllerText.text.length))
    }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var fieldFocused by remember { mutableStateOf(false) }
    LaunchedEffect(imeRequest) {
        when (imeRequest) {
            null -> return@LaunchedEffect
            SearchFieldImeRequest.Focus -> { focusRequester.requestFocus(); keyboard?.show() }
            SearchFieldImeRequest.FocusSelectAll -> {
                fieldValue = fieldValue.copy(selection = TextRange(0, fieldValue.text.length))
                focusRequester.requestFocus()
                keyboard?.show()
            }
            // Only the field's own focus: results shown at once may have taken it already, and clearing theirs would
            // send the next key to a toolbar button, which a full-screen list hides (#4434).
            SearchFieldImeRequest.Release -> { if (fieldFocused) focusManager.clearFocus(); keyboard?.hide() }
        }
        onImeRequestHandled()
    }
    BasicTextField(
        value = fieldValue,
        onValueChange = {
            fieldValue = it
            controllerText.edit(it.text, onValueChange)
        },
        singleLine = true,
        textStyle = textStyle,
        cursorBrush = cursorBrush,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        modifier = modifier.testTag(SEARCH_FIELD_TAG).focusRequester(focusRequester)
            .onFocusChanged { fieldFocused = it.isFocused }
            // Typing the query on a hardware keyboard makes the results keyboard-focused (#4139).
            .trackFindKeyboardInput()
            .onPreviewKeyEvent { event ->
            if (readingShortcut(event, iosCommandKeys = searchFieldUsesCommandKeys) == "CtrlKeyF") {
                fieldValue = fieldValue.copy(selection = TextRange(0, fieldValue.text.length))
                true
            } else false
        },
        decorationBox = decorationBox,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReadingToolbar(
    state: ToolbarState,
    icons: ReadingToolbarIcons,
    callbacks: ReadingToolbarCallbacks,
    searchBar: ReadingSearchBarState? = null,
    searchBarCallbacks: ReadingSearchBarCallbacks? = null,
    searchMoreRecent: Boolean = true,
    overflowItems: List<OptionsMenuItem> = emptyList(),
    overflowExpanded: Boolean = false,
    onOverflowItemClick: (id: String) -> Unit = {},
    onOverflowDismiss: () -> Unit = {},
    modifier: Modifier = Modifier,
    overflowIcon: @Composable (iconKey: String) -> Painter? = { null },
    activity: ActivityMenuState? = null,
    syncRunning: kotlinx.coroutines.flow.StateFlow<Boolean>? = null,
) {
    val mono = isPureMonochrome()
    val density = LocalDensity.current
    // The container is the scheme's own primaryContainer role (a tonal tone of the workspace colour,
    // darker at night) and the content colour its matching onPrimaryContainer, so contrast is
    // guaranteed by M3. With no workspace colour the scheme is the stock one. Monochrome / e-ink
    // paper: plain surface.
    val container = if (mono) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.primaryContainer
    val onContainer = if (mono) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onPrimaryContainer
    // The document title is the content colour at reduced alpha (no "variant" token pairs with
    // primaryContainer); in pure monochrome it stays the plain content colour.
    val documentTitleColor = if (mono) onContainer else readableSecondaryColor(onContainer, container, 0.75f)
    // A/B batch 3 F1: tell the host what colour sits under the status bar so it can set
    // statusBarColor (API < 35) and the icon appearance (all API levels). fillWindowBackground is
    // false because the background modifier below already paints the strip on API 35+.
    SyncSystemBars(container = container, fillWindowBackground = false)
    // F6 search mode. Deliberately BELOW SyncSystemBars (so the status bar keeps the toolbar's
    // colour while searching) and ABOVE BoxWithConstraints (which applies `modifier`, the background,
    // the insets and the height itself, and measures the quick-button budget this row does not use).
    // Wrapped in its own LocalContentColor provider so the field, its icons and its placeholder
    // inherit the toolbar's content colour in all four display modes and on a workspace-coloured
    // toolbar, exactly as the normal row does.
    if (searchBar != null && searchBarCallbacks != null) {
        val strings = LocalStrings.current
        val hintColor = if (mono) LocalAbColors.current.monoDisabled else onContainer.copy(alpha = 0.6f)
        var searchHelpOpen by remember { mutableStateOf(false) }
        var searchMenuOpen by remember { mutableStateOf(false) }
        CompositionLocalProvider(LocalContentColor provides onContainer) {
            CappedBarFontScale {
                Box {
                    Row(
                        modifier
                            .fillMaxWidth()
                            // .background BEFORE .windowInsetsPadding, same reason as the normal row below:
                            // a background covers the padding applied after it, so the container colour
                            // extends under the status bar instead of stopping below it.
                            .background(container)
                            // Union (max), not sum, of the status bar and the top cutout. The cutout is cleared
                            // only while the status bar is visible: with it hidden (hide_status_bar) the bar
                            // draws up into the cutout, like the legacy app (see topBarCutoutTop).
                            .windowInsetsPadding(WindowInsets.statusBars.union(topBarCutoutTop()))
                            // The normal row does the same below: without it the field slides under a display
                            // cutout in landscape.
                            .windowInsetsPadding(
                                WindowInsets.systemBars.union(WindowInsets.displayCutout)
                                    .only(WindowInsetsSides.Horizontal)
                                    .union(topBarCutoutSides())
                                    .union(windowControlsSides())
                            )
                            .height(ToolbarHeight),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ToolbarVectorButton(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            strings.searchClose,
                            onClick = searchBarCallbacks.onClose,
                        )
                        Box(Modifier.weight(1f)) {
                            // Deliberately NOT AbSearchField. That is an `OutlinedTextField`, and it fails here
                            // twice over — both found by inspecting the recorded goldens zoomed, neither
                            // detectable by any assertion:
                            //
                            //  1. Its M3 minimum height is exactly [ToolbarHeight], so its outline lands flush on
                            //     the toolbar's top and bottom edges (measured: the border occupied rows 0 and 55
                            //     of a 56px capture), pressing against the status bar with no breathing room.
                            //  2. Its colours come from M3's own defaults rather than this toolbar's `onContainer`,
                            //     so on a saturated workspace colour the text and both field icons rendered dark on
                            //     purple while the neighbouring toolbar icons were white. Same defect family as
                            //     batch 3's F1.
                            //
                            // In an app bar the bar IS the container, so this is a bare field whose every colour
                            // derives from `onContainer`.
                            ReadingSearchField(
                                value = searchBar.query,
                                onValueChange = searchBarCallbacks.onQueryChange,
                                imeRequest = searchBar.imeRequest,
                                onImeRequestHandled = searchBarCallbacks.onImeRequestHandled,
                                textStyle = MaterialTheme.typography.bodyLarge.copy(color = onContainer),
                                cursorBrush = SolidColor(onContainer),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { searchBarCallbacks.onSubmit() }),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    // AWT takes no name from a field's text or its placeholder. TalkBack and VoiceOver
                                    // read both, and a description would hide them there.
                                    .then(if (platformDesktopScrolling) Modifier.semantics { contentDescription = strings.search } else Modifier)
                                    .onFocusChanged { searchBarCallbacks.onFieldFocusChanged(it.isFocused) },
                                decorationBox = { innerTextField ->
                                    // The full bar height also without the Clear button, so all of it takes a tap.
                                    Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.weight(1f)) {
                                            if (searchBar.query.isEmpty()) {
                                                Text(
                                                    strings.search,
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    color = hintColor,
                                                )
                                            }
                                            innerTextField()
                                        }
                                        if (searchBar.query.isNotEmpty()) {
                                            ToolbarVectorButton(
                                                Icons.Filled.Clear,
                                                strings.searchClear,
                                            ) { searchBarCallbacks.onQueryChange("") }
                                        }
                                    }
                                },
                            )
                        }
                        // One button for the three things the row offers beside the text, always there: the row keeps
                        // its layout when a search changes what is offered, so a double tap on Search ends on Show
                        // results and not on Clear (#4368). See ReadingSearchBarState.action.
                        Box {
                            val (icon, label, onClick) = when (searchBar.action) {
                                SearchBarAction.Search ->
                                    Triple(Icons.Filled.Search, strings.searchSubmit, searchBarCallbacks.onSubmit)
                                SearchBarAction.ShowResults -> Triple(
                                    Icons.AutoMirrored.Filled.FormatListBulleted, strings.searchShowResults,
                                    searchBarCallbacks.onShowResults,
                                )
                                SearchBarAction.RecentTerms ->
                                    Triple(Icons.Filled.History, strings.recentSearches, searchBarCallbacks.onRecentTermsOpen)
                            }
                            // One call, not one per action: the button keeps the keyboard and screen reader focus.
                            ToolbarVectorButton(
                                icon, label,
                                enabled = searchBar.action != SearchBarAction.Search || searchBar.submitEnabled,
                                disabledTint = hintColor,
                                onClick = onClick,
                            )
                            UncappedFontScale {
                                AbDropdownMenu(
                                    expanded = searchBar.recentMenuOpen,
                                    onDismissRequest = searchBarCallbacks.onRecentTermsDismiss,
                                    containerColor = if (mono) MaterialTheme.colorScheme.surface else MenuDefaults.containerColor,
                                    tonalElevation = if (mono) 0.dp else MenuDefaults.TonalElevation,
                                    shadowElevation = if (mono) 0.dp else MenuDefaults.ShadowElevation,
                                    border = if (mono) BorderStroke(1.dp, MaterialTheme.colorScheme.outline) else null,
                                ) {
                                    searchBar.recentTerms.forEach { term ->
                                        AbMenuItem(
                                            text = term,
                                            onClick = { searchBarCallbacks.onRecentTermSelected(term) },
                                            icon = { Icon(Icons.Filled.History, contentDescription = null) },
                                        )
                                    }
                                }
                            }
                        }
                        // `Tune` rather than the host's overflow painter: this opens settings, and Tune is what
                        // `AbSettingsSummarySheet` already uses for exactly that. A vertical ⋮ reads as "more
                        // actions", which this is not.
                        ToolbarVectorButton(Icons.Filled.Tune, strings.searchOptions, onClick = searchBarCallbacks.onOpenSettings)
                        // The overflow classic had on its search screen (F6-B5).
                        //
                        // Hand-rolled from ToolbarVectorButton + DropdownMenu rather than reusing
                        // AbOverflowMenu, for the same reason the recent-terms menu just above is: this row
                        // is not a TopAppBar, its buttons are fixed-width ToolbarVectorButtons, and
                        // AbOverflowMenu's IconButton would be a different width — changing the row's
                        // geometry to add a menu item.
                        Box {
                            ToolbarVectorButton(Icons.Filled.MoreVert, strings.menu) { searchMenuOpen = true }
                            UncappedFontScale {
                                AbDropdownMenu(
                                    expanded = searchMenuOpen, onDismissRequest = { searchMenuOpen = false },
                                    containerColor = if (mono) MaterialTheme.colorScheme.surface else MenuDefaults.containerColor,
                                    tonalElevation = if (mono) 0.dp else MenuDefaults.TonalElevation,
                                    shadowElevation = if (mono) 0.dp else MenuDefaults.ShadowElevation,
                                    border = if (mono) BorderStroke(1.dp, MaterialTheme.colorScheme.outline) else null,
                                ) {
                                    if (searchBar.resultsAvailable && searchBar.action != SearchBarAction.ShowResults) {
                                        AbMenuItem(
                                            text = strings.searchShowResults,
                                            onClick = { searchMenuOpen = false; searchBarCallbacks.onShowResults() },
                                            icon = { Icon(Icons.AutoMirrored.Filled.FormatListBulleted, contentDescription = null) },
                                        )
                                    }
                                    AbMenuItem(
                                        text = strings.rebuildIndex,
                                        onClick = { searchMenuOpen = false; searchBarCallbacks.onRebuildIndex() },
                                        icon = { Icon(Icons.Filled.Autorenew, contentDescription = null) },
                                    )
                                    AbMenuItem(
                                        text = strings.help,
                                        onClick = { searchMenuOpen = false; searchHelpOpen = true },
                                        icon = AbHelpMenuIcon,
                                    )
                                }
                            }
                        }
                    }
                    if (mono) HorizontalDivider(Modifier.align(Alignment.BottomCenter), thickness = 1.dp, color = onContainer)
                }
            }
        }
        if (searchHelpOpen) {
            // Round 17d: EPUB search is SQLite FTS5, not Lucene, and this dialog is where an EPUB
            // search is actually helped — the toolbar IS the EPUB search form. Showing the Lucene
            // body here documented an engine this session is not using.
            val forEpub = searchBar.forEpub
            val linkLabel = if (forEpub) strings.helpFts5 else strings.helpSearchSyntax
            AbInfoDialog(
                title = strings.help,
                body = "${strings.helpSearchStart}\n\n${if (forEpub) strings.helpSearchEpub else strings.helpSearchBible}" +
                    "\n\n${strings.helpSearchDetails(linkLabel)}",
                onDismiss = { searchHelpOpen = false },
                readMoreLabel = linkLabel,
                // The Bible search syntax link opens the in-app user guide at the Search page (#4159), where the
                // tutorial videos are too; the EPUB search is SQLite FTS5, whose syntax page is external.
                readMoreUrl = if (forEpub) FTS5_QUERY_SYNTAX_URL else HelpLinks.url(DocsLink.SEARCH_ADVANCED_SEARCH),
            )
        }
        return
    }
    val strings = LocalStrings.current
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            // A/B batch 3 F1: .background BEFORE .windowInsetsPadding — a background covers the
            // padding applied after it, so the container colour extends under the status bar
            // instead of stopping below it (the reported "light strip, white clock" bug).
            .background(container)
            .windowInsetsPadding(WindowInsets.statusBars.union(topBarCutoutTop()))
            // #3900: with the cutout band not reserved, a top cutout over an edge button is cleared sideways.
            // The window controls of the iOS app on a Mac, which the host moves out of the top inset, likewise.
            .windowInsetsPadding(
                WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal)
                    .union(topBarCutoutSides())
                    .union(windowControlsSides())
            )
            .height(ToolbarHeight),
    ) {
        val widthPx = with(density) { maxWidth.roundToPx() }
        val buttons = remember(state, widthPx, density.density, searchMoreRecent) {
            fitToolbarButtons(state, widthPx, density.density, searchMoreRecent)
        }
        CompositionLocalProvider(LocalContentColor provides onContainer) {
            CappedBarFontScale {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    ToolbarIconButton(
                        icon = icons.home,
                        contentDescription = strings.menu,
                        onClick = callbacks.onHome,
                        // The open menu covers this button, so it is only ever seen collapsed.
                        modifier = (LocalReadingFocusRegions.current?.menuButtonModifier ?: Modifier)
                            .menuButtonSemantics(expanded = false, callbacks.onHome),
                    )
                    val titleModifier = Modifier.weight(1f).fillMaxHeight()
                    // Two rows of text in a fixed-height bar: capped on every platform, or the document name is cut
                    // off (#4369).
                    CappedBarFontScale(maxScale = TWO_ROW_BAR_FONT_SCALE_CAP) {
                        ReadingToolbarTitle(
                            state, callbacks, documentTitleColor, icons.sync, titleModifier,
                            showSyncGlyph = activity == null,
                        )
                    }
                    buttons.forEach { button ->
                        QuickToolbarButton(
                            button = button,
                            state = state,
                            icons = icons,
                            callbacks = callbacks,
                        )
                    }
                    Box {
                        ActivityOverflowButton(
                            icon = icons.overflow,
                            contentDescription = strings.readingToolbarOptions,
                            activity = activity,
                            onClick = { activity?.onMenuOpened?.invoke(); callbacks.onOverflow() },
                            expanded = overflowExpanded,
                        )
                        if (activity != null) {
                            MarkReadWhileOpen(activity, overflowExpanded)
                        }
                        ReadingOverflowMenu(
                            items = overflowItems,
                            expanded = overflowExpanded,
                            onItemClick = onOverflowItemClick,
                            onDismiss = onOverflowDismiss,
                            icon = overflowIcon,
                            syncRunning = syncRunning,
                            // "Show all" closes the menu first so the list never opens over a still-open dropdown.
                            header = remember(activity, onOverflowDismiss) {
                                activity?.let { a ->
                                    val closing = a.withShowAll(
                                        onShowAll = { onOverflowDismiss(); a.onShowAll() },
                                        onOpenItem = { onOverflowDismiss(); a.onOpenItem(it) },
                                    )
                                    val section: @Composable () -> Unit = { ActivityMenuSection(closing) { onOverflowDismiss(); a.syncNow?.onClick?.invoke() } }
                                    section
                                }
                            },
                        )
                    }
                }
            }
        }
        if (mono) HorizontalDivider(Modifier.align(Alignment.BottomCenter), thickness = 1.dp, color = onContainer)
    }
}

/**
 * The host marks failures read once the menu is seen (the badge goes, the rows stay), and again when a failure
 * arrives while the menu is still open. Its own composable so that reading the unread count recomposes only it.
 */
@Composable
private fun MarkReadWhileOpen(activity: ActivityMenuState, expanded: Boolean) {
    val unread = if (expanded) activity.unreadFailures.value else 0
    LaunchedEffect(expanded, unread) { if (expanded) activity.onMenuOpened() }
}

@Composable
private fun QuickToolbarButton(
    button: ToolbarButton,
    state: ToolbarState,
    icons: ReadingToolbarIcons,
    callbacks: ReadingToolbarCallbacks,
) {
    val strings = LocalStrings.current
    when (button) {
        ToolbarButton.BIBLE -> ToolbarIconButton(icons.bible, strings.bible, callbacks.onBible, callbacks.onBibleLong, strings.chooseDocumentAction)
        ToolbarButton.COMMENTARY -> ToolbarIconButton(icons.commentary, strings.docTypeCommentary, callbacks.onCommentary, callbacks.onCommentaryLong, strings.chooseDocumentAction)
        ToolbarButton.STRONGS -> ToolbarIconButton(
            icon = icons.strongsFor(state.isNewTestament),
            contentDescription = strings.prefsShowStrongsTitle,
            onClick = callbacks.onStrongs,
            onLongClick = callbacks.onStrongsLong,
            onLongClickLabel = strings.settings,
            modifier = Modifier.toggleStateSemantics(state.strongsMode != 0),
            alpha = if (isPureMonochrome()) 1f else if (state.strongsMode == 0) 0.5f else 1f,
            tint = if (isPureMonochrome() && state.strongsMode == 0) LocalAbColors.current.monoDisabled else LocalContentColor.current,
        )
        ToolbarButton.SEARCH -> ToolbarIconButton(icons.search, strings.search, callbacks.onSearch)
        ToolbarButton.SPEAK -> ToolbarIconButton(icons.speak, strings.speak, callbacks.onSpeak, callbacks.onSpeakLong, strings.speakSettingsTitle)
        ToolbarButton.WORKSPACE -> ToolbarIconButton(icons.workspace, strings.switchToWorkspace, callbacks.onWorkspace)
    }
}

/**
 * [ToolbarIconButton] for a Material vector icon rather than a host-supplied [Painter]. The search row
 * uses vectors throughout: its affordances (back, recent searches, clear, settings, submit) are generic
 * Material ones, so routing them through [ReadingToolbarIcons] would mean five new host resources for no
 * gain.
 */
@Composable
private fun ToolbarVectorButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
    disabledTint: Color = LocalContentColor.current,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxHeight()
            .width(ToolbarButtonWidth)
            .keyboardFocusMark()
            .combinedClickable(enabled = enabled, role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) LocalContentColor.current else disabledTint,
            modifier = Modifier.size(AbActionIconSize),
        )
    }
}

/** A single toolbar icon button: fixed touch-target width, full-height, tap + optional long-press. */
@Composable
internal fun ToolbarIconButton(
    icon: Painter,
    contentDescription: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    alpha: Float = 1f,
    tint: Color = LocalContentColor.current,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxHeight()
            .width(ToolbarButtonWidth)
            .keyboardFocusMark()
            .contextMenuKey(onLongClick)
            .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick, onLongClickLabel = onLongClickLabel),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(AbActionIconSize).alpha(alpha),
            tint = tint,
        )
    }
}

/**
 * The tappable title block: page title (large, single line, ellipsized) over the document title
 * (small, secondary) with a sync glyph alongside it while [ToolbarState.syncRunning]. Gestures
 * mirror classic `setupToolbarFlingDetection()`: a plain tap re-opens the key chooser, a long-press
 * opens the document chooser, and a fling is routed to a vertical (workspace selector) or
 * horizontal (cycle workspace) callback depending on its dominant axis — see [detectTitleGestures].
 */
@Composable
private fun ReadingToolbarTitle(
    state: ToolbarState,
    callbacks: ReadingToolbarCallbacks,
    documentTitleColor: Color,
    syncIcon: Painter,
    modifier: Modifier = Modifier,
    showSyncGlyph: Boolean = true,
) {
    // Keyed on Unit (stable) rather than `callbacks` — a recomposition mid-gesture (e.g.
    // state.syncRunning flipping) must not restart the gesture-detector coroutine and abort an
    // in-flight tap/long-press/fling. rememberUpdatedState lets the long-lived gesture block
    // always read the LATEST callbacks without needing pointerInput to be re-keyed on them.
    val currentCallbacks = rememberUpdatedState(callbacks)
    val longClickLabel = LocalStrings.current.chooseDocumentAction
    Column(
        modifier = modifier
            .keyboardFocusMark()
            .keyboardButton(onClick = callbacks.onTitleTap, onMenu = callbacks.onTitleLongPress)
            // The gesture detector alone is invisible to screen readers: one button, named by both texts.
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onClick { currentCallbacks.value.onTitleTap(); true }
                onLongClick(longClickLabel) { currentCallbacks.value.onTitleLongPress(); true }
            }
            .padding(horizontal = 8.dp)
            .pointerInput(Unit) { detectTitleGestures(currentCallbacks) },
        verticalArrangement = Arrangement.Center,
    ) {
        FittingPageTitle(state.pageTitle, state.pageTitleShort)
        Row(verticalAlignment = Alignment.CenterVertically) {
            // weight(1f, fill = false) makes this Text yield width to the trailing SyncIndicator:
            // a Row measures non-weighted children (the indicator) FIRST and subtracts their size
            // from the available width before dividing the remainder among weighted children, so
            // the indicator always gets its fixed size reserved — unlike two plain non-weighted
            // siblings, where each is measured against the FULL available width independently and
            // the ellipsized Text claims all of it, leaving the indicator no room (invisible even
            // at a non-zero progress value). `fill = false` keeps the shrink-to-content sizing this
            // Text had before (it doesn't force-expand into the weighted share when the title is
            // short).
            Text(
                text = state.documentTitle,
                style = MaterialTheme.typography.labelSmall,
                color = documentTitleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (state.syncRunning && showSyncGlyph) {
                SyncIndicator(icon = syncIcon, modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
}

/**
 * Background-sync glyph ([ReadingToolbarIcons.sync], the classic `ic_syncdb_24dp`) shown next to
 * the document title while a cloud sync is running. A dedicated sync glyph rather than a generic
 * spinner, so the user can tell it apart from in-app loading (classic `main_bible_view.xml`
 * `syncIcon` parity). It breathes slowly between [SyncIndicatorMinAlpha] and full opacity; with
 * [LocalDisableAnimations], and under [LocalInspectionMode] (Roborazzi goldens / previews, where
 * an `InfiniteTransition` would capture a non-deterministic frame), it is drawn static and opaque.
 */
@Composable
private fun SyncIndicator(icon: Painter, modifier: Modifier = Modifier) {
    val animate = !LocalDisableAnimations.current && !LocalInspectionMode.current
    val alpha = if (animate && !isPureMonochrome()) {
        rememberInfiniteTransition(label = "syncIndicator").animateFloat(
            initialValue = 1f,
            targetValue = SyncIndicatorMinAlpha,
            animationSpec = infiniteRepeatable(tween(SyncIndicatorPulseMillis), RepeatMode.Reverse),
            label = "syncIndicatorAlpha",
        ).value
    } else {
        1f
    }
    Icon(
        painter = icon,
        contentDescription = null,
        tint = LocalContentColor.current,
        modifier = modifier.size(SyncIndicatorSize).alpha(alpha),
    )
}

private val SyncIndicatorSize = 12.dp
private const val SyncIndicatorMinAlpha = 0.35f
private const val SyncIndicatorPulseMillis = 900

/** Distance (px) a drag must cover on its dominant axis before it counts as a fling, not a tap-adjacent wobble. */
private const val MinFlingDistanceDp = 40

/**
 * Single hand-rolled pointer-input gesture recognizer for the title block, combining tap,
 * long-press and directional fling detection in ONE gesture (rather than layering
 * `detectTapGestures`/`detectDragGestures` in separate `pointerInput` modifiers, which would race
 * each other for the same down event). Distance-only thresholds are used for the fling axis
 * decision (loosely mirroring classic `setupToolbarFlingDetection`'s distance+velocity check —
 * exact velocity parity is not required for this port).
 *
 * [currentCallbacks] is a [State] (from [rememberUpdatedState] at the call site) rather than a
 * plain [ReadingToolbarCallbacks], so the caller can key its `pointerInput` on a stable value
 * (`Unit`) without this long-lived gesture loop ever invoking a stale lambda.
 */
private suspend fun PointerInputScope.detectTitleGestures(currentCallbacks: State<ReadingToolbarCallbacks>) {
    val touchSlop = viewConfiguration.touchSlop
    val longPressTimeoutMillis = viewConfiguration.longPressTimeoutMillis
    val minFlingDistancePx = MinFlingDistanceDp.dp.toPx()

    coroutineScope {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val pointerId = down.id
            var totalDx = 0f
            var totalDy = 0f
            var isDrag = false
            var longPressFired = false

            // Single long-press deadline armed ONCE from the initial down (mirrors Compose
            // Foundation's `detectTapGestures`) instead of a per-pointer-event timeout that
            // measured "time since the last event" — touch jitter (ACTION_MOVE) restarted that
            // clock on every move, so it could starve the long-press indefinitely. Cancelled as
            // soon as the gesture resolves into a drag (a fling in progress is never also a
            // long-press) or the pointer lifts/cancels.
            val longPressJob = launch {
                delay(longPressTimeoutMillis)
                longPressFired = true
                currentCallbacks.value.onTitleLongPress()
            }

            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val change: PointerInputChange = event.changes.firstOrNull { it.id == pointerId } ?: break
                    if (!change.pressed) {
                        change.consume()
                        break
                    }
                    val delta = change.positionChange()
                    totalDx += delta.x
                    totalDy += delta.y
                    if (!isDrag && (abs(totalDx) > touchSlop || abs(totalDy) > touchSlop)) {
                        isDrag = true
                        longPressJob.cancel()
                    }
                    change.consume()
                }
            } finally {
                longPressJob.cancel()
            }

            if (!longPressFired) {
                if (isDrag) {
                    if (abs(totalDy) > abs(totalDx) && abs(totalDy) > minFlingDistancePx) {
                        currentCallbacks.value.onTitleFlingVertical()
                    } else if (abs(totalDx) > minFlingDistancePx) {
                        currentCallbacks.value.onTitleFlingHorizontal(totalDx < 0)
                    }
                } else {
                    currentCallbacks.value.onTitleTap()
                }
            }
        }
    }
}

/**
 * The page title, falling back to [short] (short book names) when [full] does not fit the width this block gets,
 * like the classic app's `MainBibleActivity.updateTitle` (#4200). Two tiers only; if even [short] overflows it is
 * ellipsized. Measured with the real style in the real constraints, so rotation and split-screen width changes
 * re-choose on their own.
 */
@Composable
internal fun FittingPageTitle(full: String, short: String?) {
    val style = MaterialTheme.typography.titleMedium
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val maxWidth = constraints.maxWidth
        val shown = fittingPageTitle(full, short) { candidate ->
            measurer.measure(candidate, style, softWrap = false, maxLines = 1).size.width <= maxWidth
        }
        Text(
            text = shown,
            style = style,
            color = LocalContentColor.current,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * [full] if it [fits]; else [short] when there is one and it is actually shorter than [full]; else [full]
 * (left to ellipsize). Pure, for tests.
 */
internal fun fittingPageTitle(full: String, short: String?, fits: (String) -> Boolean): String =
    if (short == null || short.length >= full.length || fits(full)) full else short
