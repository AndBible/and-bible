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

import androidx.sqlite.execSQL
import kotlinx.coroutines.CancellationException
import net.bible.service.db.openSqlite
import net.bible.sharedlogic.platform.KnowledgeGraphAddon
import okio.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KgDatabaseValidationTest {
    private val files = KgTestFiles()
    private var addons = listOf<KnowledgeGraphAddon>()
    private val service = KnowledgeGraphService { addons }

    @AfterTest fun tearDown() = files.delete()

    /** What the app sees with these files installed, named `A`, `B` and so on. */
    private fun availability(vararg paths: Path): KgAvailability {
        addons = paths.mapIndexed { index, path -> KnowledgeGraphAddon("${'A' + index}", path.toString()) }
        service.refresh()
        return service.availability.value
    }

    private fun usable(paths: List<Path>): List<String> =
        paths.filter { availability(it) != KgAvailability.Absent }.map { it.name }

    @Test fun nothingIsAvailableBeforeTheFirstRefresh() {
        addons = listOf(KnowledgeGraphAddon("A", files.database("a.sqlite3").toString()))
        assertEquals(KgAvailability.Absent, service.availability.value)
        assertEquals(KgWordResult.NONE, service.lookupWord(listOf(1001001), "H1", null))
        assertTrue(service.refresh())
        val available = KgAvailability.Available(setOf("person", "theme"), setOf("times"), "1.0")
        assertEquals(available, service.availability.value)
        assertEquals("A", service.moduleInitials)
        assertFalse(service.refresh(), "nothing changed")
        addons = emptyList()
        assertTrue(service.refresh())
        assertNull(service.moduleInitials)
        assertEquals(KgAvailability.Absent, service.availability.value)
        assertFalse(service.refresh())
    }

    @Test fun anotherFormatIsRefused() {
        val formats = listOf("2", "0", "-1", "one", "", "1.5", "99999999999999999999", null)
        val databases = formats.mapIndexed { i, format ->
            files.database("$i-$format.sqlite3", mapOf("format" to format))
        }
        assertEquals(emptyList(), usable(databases))
    }

    /** Their SQL is that of the file's author, which can take for ever or fill the memory. */
    @Test fun aFileWithViewsOrTriggersIsRefused() {
        assertEquals(emptyList(), usable(listOf(
            files.database("view.sqlite3", sql = listOf("CREATE VIEW extra AS SELECT 1 AS x")),
            files.database("entity-view.sqlite3", tables = mapOf(
                "entity" to "CREATE VIEW entity AS SELECT 1 AS id, 'a' AS key, 'person' AS type, 'm' AS gender")),
            files.database("trigger.sqlite3", sql = listOf(
                "CREATE TRIGGER t AFTER INSERT ON name BEGIN DELETE FROM text; END")),
            // SQLite itself refuses this one ("malformed database schema"), so the reader needs no check for it.
            files.database("disguised-view.sqlite3", sql = listOf(
                "CREATE VIEW extra AS SELECT 1 AS x", "PRAGMA writable_schema = ON",
                "UPDATE sqlite_master SET type = 'table' WHERE name = 'extra'")),
        )))
    }

    @Test fun tablesOfTheFormatMustBePlain() {
        assertEquals(emptyList(), usable(listOf(
            files.database("generated-meta.sqlite3",
                tables = mapOf("meta" to "CREATE TABLE meta (key TEXT, value TEXT AS ('1'))"),
                sql = listOf("INSERT INTO meta VALUES ('format')")),
            files.database("generated-entity.sqlite3", tables = mapOf("entity" to
                "CREATE TABLE entity (id INTEGER PRIMARY KEY, key TEXT, type TEXT, gender TEXT AS (hex(zeroblob(9))))")),
            files.database("virtual-meta.sqlite3",
                tables = mapOf("meta" to "CREATE VIRTUAL TABLE meta USING fts5(key, value)"),
                sql = listOf("INSERT INTO meta VALUES ('format', '1')")),
            files.database("virtual-entity.sqlite3",
                tables = mapOf("entity" to "CREATE VIRTUAL TABLE entity USING fts5(id, key, type, gender)")),
        )))
    }

    @Test fun everyTableAndColumnOfTheFormatIsNeeded() {
        val withoutTable = KgTestFiles.TABLES.keys.map { table ->
            val meta = if (table == "meta") null else KgTestFiles.TABLES["meta"]
            files.database("no-$table.sqlite3", tables = mapOf("meta" to meta, table to null),
                sql = if (meta == null) emptyList() else listOf("INSERT INTO meta VALUES ('format', '1')"))
        }
        val withoutColumn = files.database("no-gender.sqlite3", tables = mapOf(
            "entity" to "CREATE TABLE entity (id INTEGER PRIMARY KEY, key TEXT NOT NULL, type TEXT NOT NULL)"))
        assertEquals(14, withoutTable.size)
        assertEquals(emptyList(), usable(withoutTable + withoutColumn))
    }

    /** With one id in thousands of rows a join by it takes for ever. */
    @Test fun theKeysOfTheFormatAreNeeded() {
        fun changed(name: String, table: String, from: String, to: String): Path {
            val sql = KgTestFiles.TABLES.getValue(table)
            check(from in sql)
            val indexes = KgTestFiles.INDEXES.filter { " ON $table(" in it }
            return files.database("$name.sqlite3", tables = mapOf(table to sql.replace(from, to)), sql = indexes)
        }
        val id = "id INTEGER PRIMARY KEY"
        assertEquals(listOf("same.sqlite3", "lower-case.sqlite3"), usable(listOf(
            changed("same", "entity", id, id),
            changed("lower-case", "entity", id, "id integer primary key"),
            changed("entity", "entity", id, "id INTEGER"),
            changed("entity-text", "entity", id, "id TEXT PRIMARY KEY"),
            changed("entity-pair", "entity", "$id, key TEXT NOT NULL UNIQUE, type TEXT NOT NULL, gender TEXT",
                "id INTEGER, key TEXT NOT NULL UNIQUE, type TEXT NOT NULL, gender TEXT, PRIMARY KEY (id, key)"),
            changed("source", "source", id, "id INTEGER"),
            changed("relation", "relation", id, "id INTEGER"),
            changed("text", "text", ", PRIMARY KEY (entity, lang, kind)) WITHOUT ROWID", ")"),
            changed("text-order", "text", "(entity, lang, kind)", "(lang, kind, entity)"),
            changed("text-nocase", "text", "entity INTEGER NOT NULL", "entity INTEGER NOT NULL COLLATE NOCASE"),
            changed("entity-nocase", "entity", "$id, key TEXT NOT NULL UNIQUE, type TEXT NOT NULL, gender TEXT)",
                "id INTEGER COLLATE NOCASE PRIMARY KEY, key TEXT NOT NULL, type TEXT NOT NULL, gender TEXT) WITHOUT ROWID"),
            changed("note", "relation_note", ", PRIMARY KEY (relation, lang)) WITHOUT ROWID", ")"),
        )))
    }

    /** Without them each of thousands of ids takes a look at a whole table. */
    @Test fun theIndexesByEntityAreNeeded() {
        val needed = listOf(
            "name_entity", "mention_entity", "passage_entity", "time_entity", "relation_subj", "relation_obj",
        )
        fun without(name: String, sql: String? = null) = files.database(
            "$name-${sql?.split(' ')?.get(2) ?: "none"}.sqlite3", sql = listOfNotNull(sql),
            indexes = KgTestFiles.INDEXES.filter { !it.startsWith("CREATE INDEX $name ") })
        val names = KgTestFiles.INDEXES.map { it.split(' ')[2] }
        assertEquals((names - needed.toSet()).map { "$it-none.sqlite3" }, usable(names.map { without(it) }))
        assertEquals(listOf("relation_subj-other.sqlite3"), usable(listOf(
            without("relation_subj", "CREATE INDEX other ON relation(subject)"),
            without("relation_obj", "CREATE INDEX part ON relation(object) WHERE seq IS NULL"),
            without("relation_subj", "CREATE INDEX nocase ON relation(subject COLLATE NOCASE)"),
            without("time_entity", "CREATE INDEX second ON time(sort, entity)"),
        )))
    }

    /** SQLite takes them for better ones than those of the format, and reads all rows of a predicate for every id. */
    @Test fun indexesThatBeginWithAnotherColumnAreRefused() {
        fun with(name: String, sql: String) = files.database("$name.sqlite3", sql = listOf("CREATE INDEX extra ON $sql"))
        assertEquals(listOf("same-start.sqlite3", "same-start-2.sqlite3"), usable(listOf(
            with("same-start", "relation(subject, certainty)"), with("same-start-2", "name(name)"),
            with("predicate", "relation(predicate, certainty, object, subject)"), with("kind", "name(kind, name, entity)"),
            with("partial", "time(kind) WHERE kind = 'event'"), with("expression", "name(octet_length(name))"),
            // SQLite finds a column in any letter case.
            files.database("capitals.sqlite3",
                tables = mapOf("relation" to KgTestFiles.TABLES.getValue("relation").replace("predicate", "PREDICATE")),
                sql = KgTestFiles.INDEXES.filter { " ON relation(" in it } + "CREATE INDEX extra ON relation(predicate, object, subject)"),
        )))
    }

    /** The page of one of thousands of entities with the same key would have to choose, and a search would find all. */
    @Test fun keysOfEntitiesMustBeUnique() {
        val sql = KgTestFiles.TABLES.getValue("entity")
        val table = mapOf("entity" to sql.replace("key TEXT NOT NULL UNIQUE", "key TEXT NOT NULL").also { check(it != sql) })
        fun with(name: String, vararg sql: String) = files.database("$name.sqlite3", tables = table, sql = sql.toList())
        assertEquals(listOf("index.sqlite3"), usable(listOf(
            with("index", "CREATE UNIQUE INDEX k ON entity(key)"), with("none"), with("plain", "CREATE INDEX k ON entity(key)"),
            with("partial", "CREATE UNIQUE INDEX k ON entity(key) WHERE type = 'person'"),
            with("pair", "CREATE UNIQUE INDEX k ON entity(key, type)"),
        )))
    }

    @Test fun unknownTablesColumnsAndIndexesAreIgnored() {
        val path = files.database("more.sqlite3", mapOf("extra" to "x"),
            tables = mapOf("entity" to "CREATE TABLE entity (more TEXT UNIQUE, id INTEGER PRIMARY KEY, " +
                "key TEXT NOT NULL UNIQUE, type TEXT NOT NULL, gender TEXT)"),
            sql = listOf(
                "CREATE TABLE extra (x TEXT)", "CREATE UNIQUE INDEX extra_x ON extra(x)",
                "CREATE VIRTUAL TABLE words USING fts5(word)", "CREATE INDEX \"it's\" ON extra(lower(x))",
            ))
        assertIs<KgAvailability.Available>(availability(path))
    }

    @Test fun unknownTypesAndFeaturesAreLeftOut() {
        val path = files.database("a.sqlite3", mapOf(
            "types" to "place,relic, event,person,,Theme", "features" to "routes,smells,locations",
            "datasetVersion" to "2.3"))
        assertEquals(
            KgAvailability.Available(setOf("place", "event", "person"), setOf("routes", "locations"), "2.3"),
            availability(path),
        )
    }

    @Test fun missingOrHugeMetaValuesCountAsEmpty() {
        val absent = mapOf("types" to null, "features" to null, "created" to null)
        val path = files.database("a.sqlite3", absent, sql = listOf(
            "UPDATE meta SET value = hex(zeroblob(1000000)) WHERE key = 'datasetVersion'"))
        assertEquals(KgAvailability.Available(emptySet(), emptySet(), ""), availability(path))
    }

    @Test fun anUnreadableFileIsRefused() {
        val garbage = files.root / "garbage.sqlite3"
        files.fs.write(garbage) { writeUtf8("not a database ".repeat(1000)) }
        val empty = files.root / "empty.sqlite3"
        files.fs.write(empty) {}
        val missing = files.root / "missing.sqlite3"
        assertEquals(emptyList(), usable(listOf(garbage, empty, missing, files.root)))
        assertFalse(files.fs.exists(missing), "reading must not create a file")
    }

    @Test fun aTruncatedFileIsRefused() {
        val bytes = files.fs.read(files.database("whole.sqlite3")) { readByteArray() }
        assertEquals(emptyList(), usable(listOf(bytes.size / 2, bytes.size - 1).map { size ->
            (files.root / "cut-$size.sqlite3").also { files.fs.write(it) { write(bytes, 0, size) } }
        }))
    }

    @Test fun aTooBigFileIsRefused() {
        val path = files.database("big.sqlite3", sql = listOf("CREATE TABLE extra (x BLOB)"))
        assertIs<KgAvailability.Available>(availability(path))
        openSqlite(path.toString()).use { it.execSQL("INSERT INTO extra VALUES (zeroblob(65 * 1024 * 1024))") }
        assertEquals(KgAvailability.Absent, availability(path))
    }

    private fun versioned(version: String, created: String?, format: String = "1") =
        files.database("$version.sqlite3", mapOf("datasetVersion" to version, "created" to created, "format" to format))

    private fun versionUsed(vararg paths: Path) = (availability(*paths) as? KgAvailability.Available)?.datasetVersion

    @Test fun theUsableBaseWithTheNewestDataIsUsed() {
        val old = versioned("old", "2026-09-30")
        val new = versioned("new", "2026-10-01")
        assertEquals("new", versionUsed(old, new))
        assertEquals("new", versionUsed(new, old))
        assertEquals("new", versionUsed(new, versioned("newer-format", "2027-01-01", format = "2"), old))
        assertEquals("new", versionUsed(versioned("no-date", null), versioned("nonsense", "yesterday"), new))
    }

    @Test fun ofBasesFromTheSameDayTheInitialsDecide() {
        val first = versioned("first", "2026-10-01")
        val second = versioned("second", "2026-10-01")
        addons = listOf(KnowledgeGraphAddon("B", second.toString()), KnowledgeGraphAddon("A", first.toString()))
        service.refresh()
        assertEquals("first", (service.availability.value as KgAvailability.Available).datasetVersion)
    }

    @Test fun aFailingListOfAddonsMeansNoGraphButCancellationPasses() {
        var failure: Exception? = null
        val path = files.database("a.sqlite3").toString()
        val service = KnowledgeGraphService { failure?.let { throw it } ?: listOf(KnowledgeGraphAddon("A", path)) }
        service.refresh()
        failure = IllegalStateException("broken module list")
        assertTrue(service.refresh())
        assertEquals(KgAvailability.Absent, service.availability.value)
        failure = CancellationException("cancelled")
        assertFailsWith<CancellationException> { service.refresh() }
    }

    /** Another refresh starts, and ends, between the moment this one lists the add-ons and the moment it is done. */
    @Test fun aRefreshWithAnOlderListDoesNotWin() {
        val path = files.database("a.sqlite3").toString()
        var installed = listOf(KnowledgeGraphAddon("A", path))
        var meanwhile: (() -> Unit)? = null
        val service = KnowledgeGraphService { installed.also { meanwhile?.also { meanwhile = null }?.invoke() } }
        var inner = false
        meanwhile = {
            installed = emptyList()
            inner = service.refresh()
        }
        assertFalse(service.refresh(), "the old list")
        assertFalse(inner)
        assertEquals(KgAvailability.Absent, service.availability.value)
        meanwhile = {
            installed = listOf(KnowledgeGraphAddon("A", path))
            inner = service.refresh()
        }
        assertFalse(service.refresh(), "the other one has reported the change")
        assertTrue(inner)
        assertIs<KgAvailability.Available>(service.availability.value)
    }

    /** The mirror case: the other refresh used an older list than this one is about to get. */
    @Test fun aRefreshThatListsLaterThanTheOtherWins() {
        val path = files.database("a.sqlite3").toString()
        var installed = emptyList<KnowledgeGraphAddon>()
        var before: (() -> Unit)? = null
        val service = KnowledgeGraphService { before?.also { before = null }?.invoke(); installed }
        before = {
            service.refresh()
            installed = listOf(KnowledgeGraphAddon("A", path))
        }
        assertTrue(service.refresh())
        assertIs<KgAvailability.Available>(service.availability.value)
    }
}
