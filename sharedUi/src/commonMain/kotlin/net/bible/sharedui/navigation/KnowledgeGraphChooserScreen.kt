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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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

/** Deeper levels of the theme tree are not indented further. */
private const val MAX_INDENT = 5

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
                onValueChange = { queryText.edit(it, onQueryChange) },
                placeholder = strings.knowledgeGraphSearchHint,
            )
            if (state.isLoading) {
                // Not in the list: without its rows that one would lose the scroll position that was saved.
                if (state.isAvailable) TypeChips(state, onTypeChange)
                AbLoadingIndicator(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                return@Column
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().volumeScrollTarget(listState)) {
                // Int keys, so that they cannot be the id of a row.
                if (state.isAvailable) item(key = 0) { TypeChips(state, onTypeChange) }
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

@Composable
private fun TypeChips(state: KgChooserState, onTypeChange: (String?) -> Unit) {
    val strings = LocalStrings.current
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 16.dp)) {
        for (type in listOf(null) + state.types) {
            FilterChip(
                selected = state.type == type,
                onClick = { onTypeChange(type) },
                label = { Text(if (type == null) strings.all else strings.plural(type)) },
                colors = abFilterChipColors(),
            )
        }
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
            IconButton(onClick = { onToggle(row.id) }) {
                Icon(
                    if (row.isExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (row.isExpanded) {
                        strings.knowledgeGraphCollapse(row.ref.name)
                    } else {
                        strings.knowledgeGraphExpand(row.ref.name)
                    },
                )
            }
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
