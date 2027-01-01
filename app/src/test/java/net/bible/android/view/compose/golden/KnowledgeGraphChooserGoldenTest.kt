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

package net.bible.android.view.compose.golden

import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeSizeOption
import net.bible.android.TEST_SDK
import net.bible.sharedlogic.knowledgegraph.KgEntitySummary
import net.bible.sharedui.navigation.KgChooserRow
import net.bible.sharedui.navigation.KgChooserState
import net.bible.sharedui.navigation.KnowledgeGraphChooserScreen
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [TEST_SDK], application = android.app.Application::class)
class KnowledgeGraphChooserGoldenTest {
    private val types = listOf("person", "place", "event", "theme", "group", "being", "thing")

    private fun row(type: String, name: String, summary: String?, depth: Int = 0, isExpanded: Boolean? = null) =
        KgChooserRow("$depth $name", KgEntitySummary("$type:$name", type, name, summary), depth, isExpanded)

    private val results = listOf(
        row("person", "Abraham", "Father of Isaac, who left Ur for the land of Canaan, where he lived in tents " +
            "and built altars to the LORD."),
        row("place", "Abel-beth-maacah", "Fortified town in the north of Israel."),
        row("event", "Abraham's sacrifice", null),
        row("theme", "Covenant", "Promises that bind God and his people."),
        row("group", "Amalekites", "Nomads of the Negev."),
    )

    private val tree = listOf(
        row("theme", "Covenant", "Promises that bind God and his people.", isExpanded = true),
        row("theme", "Covenant with Abraham", "Land and offspring.", depth = 1, isExpanded = true),
        row("theme", "Circumcision", null, depth = 2),
        row("theme", "Covenant at Sinai", "The law given to Israel.", depth = 1, isExpanded = false),
        row("theme", "Creation", null, isExpanded = false),
    )

    private fun state(
        rows: List<KgChooserRow>,
        type: String? = null,
        query: String = "",
        isAvailable: Boolean = true,
        isTree: Boolean = false,
    ) = KgChooserState(
        isAvailable = isAvailable, isLoading = false, types = if (isAvailable) types else emptyList(), type = type,
        query = query, rows = rows, isTree = isTree, cutAt = null, shown = query to type,
    )

    private fun screen(state: KgChooserState): @Composable () -> Unit = {
        KnowledgeGraphChooserScreen(
            "Bible Knowledge Graph", state, onQueryChange = {}, onTypeChange = {}, onToggle = {}, onSelect = {},
            onBack = {},
        )
    }

    @Test fun results() = captureMatrix("KnowledgeGraphChooser", "results", content = screen(state(results)))

    @Test
    @Config(sdk = [TEST_SDK], application = android.app.Application::class, qualifiers = "ar")
    fun results_rtl() = captureRtl("KnowledgeGraphChooser", "results", content = screen(state(results)))

    @Test fun resultsWide() = captureGolden(
        "KnowledgeGraphChooser", "resultsWide", EDGE_MODE,
        captureOptions = listOf(RoborazziComposeSizeOption(widthDp = 900, heightDp = 600)),
        content = screen(state(results)),
    )

    @Test fun themes() = captureGolden(
        "KnowledgeGraphChooser", "themes", EDGE_MODE,
        content = screen(state(tree, type = "theme", isTree = true)),
    )

    /** The last chip is chosen: the row is scrolled to its end. */
    @Test fun lastChip() = captureMatrix("KnowledgeGraphChooser", "lastChip", content = screen(state(emptyList(), type = "thing")))

    @Test fun filtered() = captureGolden(
        "KnowledgeGraphChooser", "filtered", EDGE_MODE,
        content = screen(state(results.take(1), type = "person", query = "abr")),
    )

    @Test fun empty() = captureGolden(
        "KnowledgeGraphChooser", "empty", EDGE_MODE, content = screen(state(emptyList(), query = "qqq")),
    )

    @Test fun unavailable() = captureGolden(
        "KnowledgeGraphChooser", "unavailable", EDGE_MODE,
        content = screen(state(emptyList(), isAvailable = false)),
    )
}
