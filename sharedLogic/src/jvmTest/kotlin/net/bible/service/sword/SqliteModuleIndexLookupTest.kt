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
package net.bible.service.sword

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement
import net.bible.service.db.exec
import net.bible.service.db.openSqlite
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.log.LogLevel
import net.bible.sharedlogic.platform.host.HostReadOnlyModuleDbOpener
import net.bible.sharedlogic.platform.ReadOnlyModuleDbOpener
import okio.Path
import okio.Path.Companion.toPath
import org.crosswire.jsword.book.sword.AbstractKeyBackend
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.system.Versifications
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import net.bible.service.sword.esword.SqliteBackend as ESwordBackend
import net.bible.service.sword.esword.SqliteVerseBackendState as ESwordState
import net.bible.service.sword.mybible.SqliteBackend as MyBibleBackend
import net.bible.service.sword.mybible.SqliteVerseBackendState as MyBibleState
import net.bible.service.sword.mysword.SqliteBackend as MySwordBackend
import net.bible.service.sword.mysword.SqliteVerseBackendState as MySwordState

/**
 * #4437: a module without its verse table (a MyBible cross-reference or subheading file is registered as a Bible) must
 * not run a failing query and log a stack trace for every verse it is asked for.
 */
class SqliteModuleIndexLookupTest {
    private lateinit var root: File
    private val prepared = mutableListOf<String>()
    private val problems = mutableListOf<String>()
    private val closers = mutableListOf<() -> Unit>()

    /** The message of the error that preparing the given SQL fails with, or null to let it through. */
    private var failure: (String) -> String? = { null }

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("module-index").toFile()
        val host = HostReadOnlyModuleDbOpener()
        startKoin { modules(module {
            single<ReadOnlyModuleDbOpener> { object : ReadOnlyModuleDbOpener {
                override fun open(path: Path): SQLiteConnection = RecordingConnection(host.open(path), prepared) { failure(it) }
            } }
        }) }
        Log.sinkOverride = { level, _, msg, tr -> if (level >= LogLevel.WARN) problems += "$msg ${tr?.message.orEmpty()}" }
    }

    @AfterTest
    fun tearDown() {
        Log.sinkOverride = null
        closers.forEach { it() }
        stopKoin()
        root.deleteRecursively()
    }

    private class RecordingConnection(
        val db: SQLiteConnection,
        val log: MutableList<String>,
        val failure: (String) -> String?,
    ) : SQLiteConnection by db {
        override fun prepare(sql: String): SQLiteStatement {
            log += sql
            failure(sql)?.let { throw SQLiteException(it) }
            return db.prepare(sql)
        }
    }

    private fun file(name: String, vararg sql: String): Path {
        val file = root.resolve(name)
        openSqlite(file.path).use { db -> sql.forEach { db.exec(it) } }
        return file.path.toPath()
    }

    private fun metadata(category: String) = SwordBookMetaData(
        "[Test]\nDescription=Test\nModDrv=zText\nBlockType=BOOK\nCategory=$category\nVersification=KJVA\n".encodeToByteArray(), "Test",
    )

    private fun myBible(path: Path, category: String = "Biblical Texts") =
        MyBibleState(path).let { closers += it::close; MyBibleBackend(it, metadata(category)) }
    private fun mySword(path: Path, category: String = "Biblical Texts") =
        MySwordState(path).let { closers += it::close; MySwordBackend(it, metadata(category)) }
    private fun eSword(path: Path) =
        ESwordState(path).let { closers += it::close; ESwordBackend(it, metadata("Biblical Texts")) }

    private fun verses() = (1..31).map { Verse(Versifications.instance().getVersification("KJV"), BibleBook.GEN, 1, it) }

    private fun assertAsksOnce(table: String, backend: AbstractKeyBackend<*>) {
        prepared.clear()
        problems.clear()
        verses().forEach { assertFalse(backend.contains(it)) }
        assertEquals(0, prepared.count { Regex("from $table\\b", RegexOption.IGNORE_CASE).containsMatchIn(it) }, "$prepared")
        assertEquals(1, prepared.size, "only the table list is read, once: $prepared")
        assertEquals(1, problems.size, "$problems")
    }

    @Test
    fun aModuleWithoutItsVerseTableIsNotQueriedAndLoggedForEveryVerse() {
        val noVerses = file("x.SQLite3", "CREATE TABLE cross_references (book INTEGER)")
        assertAsksOnce("verses", myBible(noVerses))
        assertAsksOnce("commentaries", myBible(noVerses, "Commentaries"))
        assertAsksOnce("bible", mySword(noVerses))
        assertAsksOnce("commentary", mySword(noVerses, "Commentaries"))
        assertAsksOnce("Bible", eSword(noVerses))
    }

    @Test
    fun aModuleWhoseVerseTableCannotBeQueriedIsLoggedOnce() {
        val backend = myBible(file("broken.SQLite3", "CREATE TABLE verses (something TEXT)"))
        verses().forEach { assertFalse(backend.contains(it)) }
        assertEquals(1, problems.size, "$problems")
    }

    private fun genesisBible(name: String) = myBible(file(name,
        "CREATE TABLE verses (book_number INTEGER, chapter INTEGER, verse INTEGER, text TEXT)",
        "INSERT INTO verses VALUES (10, 1, 1, 'In the beginning')"))

    @Test
    fun eachDifferentProblemIsLoggedOncePerConnection() {
        val backend = genesisBible("errors.SQLite3")
        var message = "database is locked"
        failure = { message }
        fun askAll() = verses().forEach { assertFalse(backend.contains(it)) }

        askAll()
        message = "database disk image is malformed"
        askAll()
        message = "database is locked"
        askAll()
        assertEquals(2, problems.size, "$problems")
        assertTrue("database is locked" in problems[0], "$problems")
        assertTrue("database disk image is malformed" in problems[1], "$problems")

        backend.closeModuleFile()
        askAll()
        assertEquals(3, problems.size, "a new connection logs again: $problems")
    }

    /** A message that differs on every call must not bring back a log line per verse. */
    @Test
    fun theNumberOfProblemsLoggedPerConnectionIsBounded() {
        val backend = genesisBible("endless.SQLite3")
        var count = 0
        failure = { "error ${count++}" }
        verses().forEach { assertFalse(backend.contains(it)) }
        assertEquals(8, problems.size, "$problems")
    }

    /** Nothing negative is remembered: a passing failure, of the table list or of the lookup, is over by the next call. */
    @Test
    fun aVerseIsFoundAfterAPassingFailure() {
        listOf("sqlite_master", "from verses").forEach { failing ->
            val backend = genesisBible("passing-${failing.substringAfter(' ')}.SQLite3")
            var failures = 0
            failure = { sql -> "database is locked".takeIf { failing in sql && failures++ == 0 } }
            assertFalse(backend.contains(verses().first()), failing)
            assertEquals(1, failures, "the failure was hit: $failing")
            assertTrue(backend.contains(verses().first()), failing)
        }
    }

    /** Table names are case-insensitive in SQLite, and a view serves as well as a table. */
    @Test
    fun aVerseTableInAnotherCaseOrAViewIsFound() {
        val upper = myBible(file("upper.SQLite3",
            "CREATE TABLE VERSES (book_number INTEGER, chapter INTEGER, verse INTEGER, text TEXT)",
            "INSERT INTO VERSES VALUES (10, 1, 1, 'In the beginning')"))
        assertTrue(upper.contains(verses().first()))
        assertFalse(upper.contains(verses().last()))
        val view = mySword(file("view.mybible",
            "CREATE TABLE t (rowid INTEGER, book INTEGER, chapter INTEGER, verse INTEGER)",
            "INSERT INTO t VALUES (1, 1, 1, 1)",
            "CREATE VIEW bible AS SELECT rowid AS _rowid_, book, chapter, verse FROM t"))
        assertTrue(view.contains(verses().first()))
        assertEquals(emptyList(), problems)
    }

    /** A module file replaced in place (#4293) is reopened by the same state: the old answer must not outlive the connection. */
    @Test
    fun aReplacedModuleFileIsLookedAtAgain() {
        val path = file("replaced.SQLite3", "CREATE TABLE info (name TEXT, value TEXT)")
        val backend = myBible(path)
        assertFalse(backend.contains(verses().first()))
        backend.closeModuleFile()
        file("replaced.SQLite3",
            "CREATE TABLE verses (book_number INTEGER, chapter INTEGER, verse INTEGER, text TEXT)",
            "INSERT INTO verses VALUES (10, 1, 1, 'In the beginning')")
        assertTrue(backend.contains(verses().first()))
    }
}
