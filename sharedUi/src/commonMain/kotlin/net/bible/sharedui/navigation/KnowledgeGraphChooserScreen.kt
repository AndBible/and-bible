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

package net.bible.sharedui.navigation

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Flare
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import net.bible.sharedlogic.knowledgegraph.KgKey
import net.bible.sharedui.components.AbLoadingIndicator
import net.bible.sharedui.components.AbScaffold
import net.bible.sharedui.components.AbSearchField
import net.bible.sharedui.components.abFilterChipColors
import net.bible.sharedui.components.menuButtonSemantics
import net.bible.sharedui.components.rememberControllerText
import net.bible.sharedui.components.volumeScrollTarget
import net.bible.sharedui.strings.LocalStrings
import net.bible.sharedui.strings.Strings
import net.bible.sharedui.theme.LocalDisableAnimations

/** Deeper levels of the theme tree are not indented further. */
private const val MAX_INDENT = 5

internal const val CHIPS_BEFORE = "chipsBefore"
internal const val CHIPS_AFTER = "chipsAfter"

@Composable
fun KnowledgeGraphChooserScreen(
    title: String,
    state: KgChooserState,
    onQueryChange: (String) -> Unit,
    onTypeChange: (String?) -> Unit,
    onToggle: (String) -> Unit,
    onSelect: (KgKey) -> Unit,
    onBack: () -> Unit,
) {
    val strings = LocalStrings.current
    val queryText = rememberControllerText(state.query)
    val listState = rememberLazyListState()
    // A LazyColumn keeps its first visible key in place. Saved, so that coming back does not scroll.
    val results = state.shown?.toString()
    var scrolledFor by rememberSaveable { mutableStateOf(results) }
    LaunchedEffect(results) {
        if (results != null && results != scrolledFor) {
            scrolledFor = results
            listState.scrollToItem(0)
        }
    }
    AbScaffold(title = title, onNavigateUp = onBack) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            AbSearchField(
                value = queryText.text,
                onValueChange = { queryText.edit(cutQuery(it), onQueryChange) },
                placeholder = strings.knowledgeGraphSearchHint,
            )
            if (state.isAvailable) TypeChips(state, onTypeChange)
            if (state.isLoading) {
                // Not in the list: without its rows that one would lose the scroll position that was saved.
                AbLoadingIndicator(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                return@Column
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().volumeScrollTarget(listState)) {
                // Int keys, so that they cannot be the id of a row. The first item keeps a list that is at its top there.
                item(key = 0) { Spacer(Modifier.height(1.dp)) }
                when {
                    !state.isAvailable -> item(key = 1) { Message(strings.knowledgeGraphNotInstalled) }
                    state.rows.isEmpty() -> item(key = 2) { Message(strings.knowledgeGraphNoMatches) }
                }
                items(state.rows, key = { it.id }) { row ->
                    val select = { onSelect(KgKey.Entity(row.ref.key)) }
                    if (state.isTree) ThemeRow(row, select, onToggle) else ResultRow(row, select)
                }
                state.cutAt?.let { item(key = 3) {
                    Text(
                        if (state.isTree) strings.knowledgeGraphThemesCut(it) else strings.knowledgeGraphResultsCut(it),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                } }
            }
        }
    }
}

/**
 * The types on one row that scrolls sideways. An arrow on each side where the row goes on says so, and scrolls there. It
 * covers a part of the row, so the chosen and the focused chip are kept clear of it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TypeChips(state: KgChooserState, onTypeChange: (String?) -> Unit) {
    val strings = LocalStrings.current
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val isInstant = LocalDisableAnimations.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val arrowWidth = with(LocalDensity.current) { ARROW_WIDTH.toPx() }
    val padding = with(LocalDensity.current) { 16.dp.toPx() }
    var width by remember { mutableIntStateOf(0) }
    var rowWidth by remember { mutableIntStateOf(0) }
    val places = remember { mutableMapOf<String?, Rect>() }

    suspend fun show(type: String?) {
        val place = places[type] ?: return
        val start = padding + if (isRtl) rowWidth - place.right else place.left
        // A chip in a large font can need the whole width.
        val margin = ((width - place.width) / 2).coerceIn(0f, arrowWidth)
        val first = start + place.width + margin - width
        val last = start - margin
        val target = (if (first < last) scroll.value.toFloat().coerceIn(first, last) else last).roundToInt()
        if (target == scroll.value) return
        if (isInstant) scroll.scrollTo(target) else scroll.animateScrollTo(target)
    }

    // Also when the screen comes back, which can be in another width.
    LaunchedEffect(state.type, width, rowWidth) { if (width > 0 && rowWidth > 0) show(state.type) }
    CompositionLocalProvider(LocalBringIntoViewSpec provides NoScroll) {
        Box(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min).onSizeChanged { width = it.width }
                // A swipe can also start on an arrow, which is not in the row.
                .scrollable(
                    scroll, Orientation.Horizontal,
                    reverseDirection = ScrollableDefaults.reverseDirection(LocalLayoutDirection.current, Orientation.Horizontal, false),
                )
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().horizontalScroll(scroll)
                    .padding(horizontal = 16.dp).onSizeChanged { rowWidth = it.width },
            ) {
                for (type in listOf(null) + state.types) {
                    FilterChip(
                        selected = state.type == type,
                        onClick = { onTypeChange(type) },
                        label = { Text(if (type == null) strings.all else strings.plural(type), maxLines = 1) },
                        colors = abFilterChipColors(),
                        modifier = Modifier.onPlaced { places[type] = it.boundsInParent() }
                            .onFocusChanged { if (it.isFocused) scope.launch { show(type) } },
                    )
                }
            }
            if (rowWidth > 0) { // not before it is known how far the row goes
                if (scroll.canScrollBackward) ScrollArrow(scroll, isForward = false, Modifier.align(Alignment.CenterStart))
                if (scroll.canScrollForward) ScrollArrow(scroll, isForward = true, Modifier.align(Alignment.CenterEnd))
            }
        }
    }
}

private val ARROW_WIDTH = 48.dp

/** The row's own scrolling knows nothing of the arrows, and animates also when animations are off. */
@OptIn(ExperimentalFoundationApi::class)
private object NoScroll : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = 0f
}

/** For the eye and the pointer only: the keyboard and a screen reader reach every chip of the row without it. */
@Composable
private fun ScrollArrow(scroll: ScrollState, isForward: Boolean, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val isInstant = LocalDisableAnimations.current
    val background = MaterialTheme.colorScheme.background
    val fade = listOf(background.copy(alpha = 0f), background, background)
    val isAtRight = isForward == (LocalLayoutDirection.current == LayoutDirection.Ltr)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .width(ARROW_WIDTH)
            .fillMaxHeight()
            .background(Brush.horizontalGradient(if (isAtRight) fade else fade.reversed()))
            .pointerInput(scroll, isForward, isInstant) {
                detectTapGestures {
                    val distance = scroll.viewportSize * 0.6f * if (isForward) 1 else -1
                    scope.launch { if (isInstant) scroll.scrollBy(distance) else scroll.animateScrollBy(distance) }
                }
            }
            .testTag(if (isForward) CHIPS_AFTER else CHIPS_BEFORE),
    ) {
        Icon(
            if (isForward) Icons.AutoMirrored.Filled.KeyboardArrowRight else Icons.AutoMirrored.Filled.KeyboardArrowLeft,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Message(text: String) {
    Text(text, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(24.dp))
}

@Composable
private fun ResultRow(row: KgChooserRow, onSelect: () -> Unit) {
    val strings = LocalStrings.current
    val type = strings.singular(row.ref.type)
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onSelect).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon(row.ref.type),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.width(16.dp))
        Column {
            Text(row.ref.name, style = MaterialTheme.typography.bodyLarge)
            Summary(row.ref.summary?.let { "$type · $it" } ?: type)
        }
    }
}

@Composable
private fun ThemeRow(row: KgChooserRow, onSelect: () -> Unit, onToggle: (String) -> Unit) {
    val strings = LocalStrings.current
    val indent = 24.dp * minOf(row.depth, MAX_INDENT)
    Row(
        modifier = Modifier.fillMaxWidth()
            .semantics { stateDescription = strings.knowledgeGraphThemeLevel(row.depth + 1) }
            .then(
                if (row.isExpanded == null) Modifier else Modifier.menuButtonSemantics(row.isExpanded) { onToggle(row.id) }
            )
            .clickable(onClick = onSelect)
            .padding(start = 4.dp + indent, end = 16.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (row.isExpanded != null) {
            // The label follows the state too, so the button needs no other semantics.
            val (icon, label) = if (row.isExpanded) {
                Icons.Filled.ExpandLess to strings.knowledgeGraphCollapse(row.ref.name)
            } else {
                Icons.Filled.ExpandMore to strings.knowledgeGraphExpand(row.ref.name)
            }
            IconButton(onClick = { onToggle(row.id) }) { Icon(icon, contentDescription = label) }
        } else {
            Spacer(Modifier.size(48.dp))
        }
        Column(modifier = Modifier.padding(start = 4.dp)) {
            Text(row.ref.name, style = MaterialTheme.typography.bodyLarge)
            row.ref.summary?.let { Summary(it) }
        }
    }
}

@Composable
private fun Summary(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

private fun icon(type: String) = when (type) {
    "person" -> Icons.Filled.Person
    "place" -> Icons.Filled.Place
    "event" -> Icons.Filled.Event
    "theme" -> Icons.Filled.Hub
    "group" -> Icons.Filled.Groups
    "being" -> Icons.Filled.Flare
    else -> Icons.Filled.Category
}

private fun Strings.plural(type: String) = when (type) {
    "person" -> knowledgeGraphPeople
    "place" -> knowledgeGraphPlaces
    "event" -> knowledgeGraphEvents
    "theme" -> knowledgeGraphThemes
    "group" -> knowledgeGraphGroups
    "being" -> knowledgeGraphBeings
    else -> knowledgeGraphThings
}

private fun Strings.singular(type: String) = when (type) {
    "person" -> knowledgeGraphPerson
    "place" -> knowledgeGraphPlace
    "event" -> knowledgeGraphEvent
    "theme" -> knowledgeGraphTheme
    "group" -> knowledgeGraphGroup
    "being" -> knowledgeGraphBeing
    else -> knowledgeGraphThing
}
