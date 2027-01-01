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

package net.bible.sharedlogic.knowledgegraph

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class KgKeyTest {
    private val keys = listOf(
        KgKey.Entity("person:abraham") to "entity/person:abraham",
        KgKey.Entity("person:abraham/of-ur/") to "entity/person:abraham/of-ur/",
        KgKey.Entity("/") to "entity//",
        KgKey.Verses(1022002, 1022002) to "verse/1022002-1022002",
        KgKey.Verses(1022001, 1022019) to "verse/1022001-1022019",
        KgKey.Choice(1022003, "H85") to "choice/1022003/H85",
        KgKey.Word("G5485") to "word/G5485",
        KgKey.Start to "start",
        KgKey.NoVerses to "no-verses",
        KgKey.Tree("person:abraham") to "tree/person:abraham",
        KgKey.Tree("person:a/b@c%") to "tree/person:a/b@c%",
        KgKey.Map(KgScope.Entity("place:ur")) to "map/entity/place:ur",
        KgKey.Map(KgScope.Entity("place:a/b@c%40")) to "map/entity/place:a/b@c%40",
        KgKey.Map(KgScope.Verses(44013001, 44013052)) to "map/verse/44013001-44013052",
        KgKey.Timeline(KgScope.All) to "timeline/all",
        KgKey.Timeline(KgScope.All, "event:binding-of-isaac") to "timeline/all@event:binding-of-isaac",
        KgKey.Timeline(KgScope.All, "event:a@b%40") to "timeline/all@event:a@b%40",
        KgKey.Timeline(KgScope.Entity("person:abraham")) to "timeline/entity/person:abraham",
        KgKey.Timeline(KgScope.Entity("person:abraham"), "event:x") to "timeline/entity/person:abraham@event:x",
        KgKey.Timeline(KgScope.Entity("person:a/b@c%40"), "event:d@e") to "timeline/entity/person:a/b%40c%2540@event:d@e",
    )

    @Test
    fun keyStringsGoBothWays() {
        for ((key, text) in keys) {
            assertEquals(text, key.toString())
            assertEquals(key, KgKey.parse(text), text)
        }
    }

    @Test
    fun strongNumberIsNormalised() {
        assertEquals(KgKey.Word("H430"), KgKey.parse("word/h0430a"))
        assertEquals(KgKey.Choice(1022003, "H85"), KgKey.parse("choice/1022003/strong:H085"))
    }

    @Test
    fun malformedStringsGiveNull() {
        val malformed = listOf(
            "", "/", "start/", "start/x", "no-verses/", "no-verses/x", "Start", "nothing/1",
            "entity", "entity/", "entity/  ",
            "verse", "verse/", "verse/1022002", "verse/1022002-", "verse/-1022002", "verse/1022003-1022002",
            "verse/1022002-1022002-1022002", "verse/1022002-1022002/x", "verse/+1022002-1022002", "verse/a-b",
            "verse/82001001-82001001", "verse/1000001-1022002", "verse/1022000-1022002", "verse/99999999999-99999999999",
            "choice", "choice/1022003", "choice/1022003/", "choice/1022003/85", "choice/x/H85", "choice/0/H85",
            "choice/1022003/H85/x", "tree", "tree/", "tree/ ",
            "map", "map/", "map/all", "map/entity", "map/entity/", "map/verse", "map/verse/1", "map/verse/1022003-1022002", "map/ur",
            "timeline", "timeline/", "timeline/all/", "timeline/all/x", "timeline/all@", "timeline/all@ ", "timeline/@x",
            "timeline/entity", "timeline/entity/", "timeline/entity/@x", "timeline/verse/1022002-1022002", "word", "word/", "word/abc", "word/H85/x",
        )
        for (text in malformed) assertNull(KgKey.parse(text), "'$text'")
    }
}
