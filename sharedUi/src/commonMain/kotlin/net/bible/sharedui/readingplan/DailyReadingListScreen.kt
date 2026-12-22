package net.bible.sharedui.readingplan

import net.bible.sharedcore.docs.DocsLink
import net.bible.sharedui.components.AbHelpOverflowMenu
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import net.bible.sharedcore.readingplan.DayEntry
import net.bible.sharedcore.readingplan.ReadingPlanError
import net.bible.sharedui.components.AbErrorDialog
import net.bible.sharedui.components.AbScaffold
import net.bible.sharedui.components.TwoLineListItem
import net.bible.sharedui.strings.LocalStrings
import androidx.compose.foundation.lazy.rememberLazyListState
import net.bible.sharedui.components.volumeScrollTarget
import net.bible.sharedui.components.currentRowHighlight

/** Rows left visible above the current day when the list opens at it. */
private const val ROWS_ABOVE_CURRENT_DAY = 2

/**
 * The plan's day list. It opens at the current day ([DayEntry.isCurrent]) and then leaves the scroll position to the
 * user: it is moved again only when the screen is entered anew and the current day (or the plan) is no longer the one
 * it was positioned for (Done popping back onto a retained list).
 */
@Composable
fun DailyReadingListScreen(
    title: String,
    days: List<DayEntry>,
    error: ReadingPlanError?,
    onSelect: (Int) -> Unit,
    onDismissError: () -> Unit,
    onNavigateUp: () -> Unit,
) {
    val strings = LocalStrings.current
    AbScaffold(title = title, onNavigateUp = onNavigateUp, actions = { AbHelpOverflowMenu(DocsLink.READING_PLANS) }) { padding ->
        val listState = rememberLazyListState()
        var positionedFor by rememberSaveable { mutableStateOf<String?>(null) }
        val currentIndex = days.indexOfFirst { it.isCurrent }
        if (currentIndex >= 0) {
            // Once per composition, when the rows first arrive: requested before they are measured, so the
            // list is never drawn at day 1 first.
            remember {
                val current = days[currentIndex].let { "${it.planCode}/${it.day}" }
                if (positionedFor != current) {
                    listState.requestScrollToItem((currentIndex - ROWS_ABOVE_CURRENT_DAY).coerceAtLeast(0))
                    positionedFor = current
                }
            }
        }
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(padding).volumeScrollTarget(listState)) {
            items(days, key = { it.day }) { day ->
                TwoLineListItem(
                    title = day.primary,
                    subtitle = day.secondary,
                    onClick = { onSelect(day.day) },
                    modifier = Modifier
                        .currentRowHighlight(day.isCurrent)
                        .then(if (day.isCurrent) Modifier.semantics { selected = true } else Modifier),
                )
            }
        }
    }
    if (error != null) {
        AbErrorDialog(message = strings.errorOccurred, confirmText = strings.okay, onDismiss = onDismissError)
    }
}
