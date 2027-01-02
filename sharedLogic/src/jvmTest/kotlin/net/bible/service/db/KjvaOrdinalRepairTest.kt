/*
 * Copyright (c) 2026-2027 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.service.db

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import net.bible.android.common.toV11n
import net.bible.android.database.BookmarkDatabase
import net.bible.android.database.IdType
import net.bible.android.database.LogEntry
import net.bible.service.addons.collections.addonId
import net.bible.android.database.bookmarks.KJVA
import net.bible.service.addons.collections.AddonCollectionImporter
import net.bible.service.addons.collections.accessor
import net.bible.service.addons.collections.count
import net.bible.service.addons.collections.hex
import net.bible.service.addons.collections.newLocalDb
import net.bible.service.addons.collections.openBookmarkDb
import net.bible.service.addons.collections.ref
import net.bible.service.addons.collections.rows
import net.bible.service.addons.collections.sql
import net.bible.service.addons.collections.testEnv
import net.bible.service.cloudsync.SyncableDatabaseAccessor
import net.bible.service.cloudsync.TRIGGERS_DISABLED_KEY
import net.bible.service.cloudsync.applyPatchesForDatabase
import net.bible.service.cloudsync.createPatchForDatabase
import okio.FileSystem
import okio.Path.Companion.toPath
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.passage.VerseRange
import org.crosswire.jsword.passage.VerseRangeFactory
import org.crosswire.jsword.versification.system.Versifications
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** #4471, #4449: [repairKjvaOrdinals] itself, in a sync patch between two devices, and in an add-on collection. */
class KjvaOrdinalRepairTest {
    private val dir = newTestDir()
    private val opened = mutableListOf<BookmarkDatabase>()
    private var nextId = 1

    @AfterTest fun tearDown() {
        opened.forEach { it.close() }
        FileSystem.SYSTEM.deleteRecursively(dir.toPath())
    }

    private suspend fun database(name: String = "device") = newLocalDb(dir, "$name.sqlite3", deviceId = name).also { opened += it }
    private suspend fun repair(db: BookmarkDatabase): Int = db.useWriterConnectionMarked { c -> c.inTransaction<Int> { repairKjvaOrdinals() } }

    private fun range(v11n: String, ref: String): VerseRange = VerseRangeFactory.fromString(Versifications.instance().getVersification(v11n)!!, ref)

    /** A bookmark on [range] with the KJVA ordinals [stored]; by default those an app with the former tables stored. */
    private suspend fun BookmarkDatabase.bookmark(
        range: VerseRange, stored: VerseRange = checkNotNull(KjvaMappingChanges.formerKjvaRange(range)),
    ): IdType {
        val id = IdType("22222222-0000-4000-8000-%012d".format(nextId++))
        sql("INSERT INTO BibleBookmark (id, kjvOrdinalStart, kjvOrdinalEnd, ordinalStart, ordinalEnd, v11n, createdAt, lastUpdatedOn) VALUES " +
            "(${hex(id)}, ${stored.start.ordinal}, ${stored.end.ordinal}, ${range.start.ordinal}, ${range.end.ordinal}, '${range.versification.name}', 1, 2)")
        return id
    }

    private suspend fun BookmarkDatabase.kjva(id: IdType): String {
        val (start, end) = rows("SELECT kjvOrdinalStart, kjvOrdinalEnd FROM BibleBookmark WHERE id = ${hex(id)}").single().map { it!!.toInt() }
        return VerseRange(KJVA, Verse(KJVA, start), Verse(KJVA, end)).getOsisRef()
    }

    private suspend fun BookmarkDatabase.edit(id: IdType, icon: String) {
        delay(5) // stamped later than everything before it
        sql("UPDATE BibleBookmark SET customIcon = '$icon' WHERE id = ${hex(id)}")
        delay(5)
    }
    private suspend fun BookmarkDatabase.icon(id: IdType) = rows("SELECT customIcon FROM BibleBookmark WHERE id = ${hex(id)}").single().single()

    /** Everything of the bookmarks but the two columns that the repair may change. */
    private suspend fun BookmarkDatabase.rest() = rows("SELECT hex(id), ordinalStart, ordinalEnd, v11n, createdAt, lastUpdatedOn, customIcon FROM BibleBookmark ORDER BY id")
    private suspend fun BookmarkDatabase.log(): List<LogEntry> = syncDao().allLogEntries().sortedBy { it.toString() }

    @Test
    fun aBookmarkOnEachChangedVerseGetsItsPlaceAndShowsInItsOwnChapter() = runBlocking {
        val db = database()
        val ids = KjvaMappingChanges.versifications.flatMap { name ->
            val v11n = Versifications.instance().getVersification(name)!!
            KjvaMappingChanges.changedOrdinals(name).map { Verse(v11n, it) }
        }.associateWith { db.bookmark(VerseRange(it.versification, it)) }
        assertEquals(71, ids.size)
        val rest = db.rest()
        val log = db.log()

        assertEquals(71, repair(db))

        for ((verse, id) in ids) {
            val what = "${verse.versification.name} ${verse.getOsisID()}"
            assertEquals(verse.toV11n(KJVA).getOsisID(), db.kjva(id), what)
            val v11n = verse.versification
            val chapter = VerseRange(v11n, Verse(v11n, verse.book, verse.chapter, 1), Verse(v11n, verse.book, verse.chapter, v11n.getLastVerse(verse.book, verse.chapter)))
            assertTrue(db.bookmarkDao().bookmarksForVerseRange(chapter).any { it.id == id }, "$what is not in its chapter")
        }
        // Silent: the verse, the edit time and the sync log stay as they were.
        assertEquals(rest, db.rest())
        assertEquals(log, db.log())
    }

    @Test
    fun theNewPlacesAreTheOnesOfTheIssues() = runBlocking {
        val db = database()
        val expected = mapOf(
            ("Catholic" to "Hos.12.2") to "Hos.12.1", ("Catholic2" to "Hos.12.15") to "Hos.12.14",
            ("Segond" to "Ps.22.1") to "Ps.22.1", ("Segond" to "Isa.64.1") to "Isa.64.2",
            ("German" to "Ps.51.2") to "Ps.51.0", ("Luther" to "2Cor.13.12") to "2Cor.13.12",
            ("Leningrad" to "Neh.7.68") to "Neh.7.69", ("MT" to "Neh.7.68") to "Neh.7.69",
            ("Synodal" to "Ps.12.6") to "Ps.13.5", ("SynodalProt" to "2Cor.13.12") to "2Cor.13.12",
            ("Vulg" to "Ps.3.9") to "Ps.3.8", ("Vulg" to "Ps.98.9") to "Ps.99.9",
            ("Catholic" to "2Cor.13.13") to "2Cor.13.14", ("Catholic2" to "2Cor.13.13") to "2Cor.13.14", ("Vulg" to "2Cor.13.13") to "2Cor.13.14",
            // One end on a changed verse; the former mapping had turned the first one around.
            ("Catholic" to "Hos.12.1-Hos.12.2") to "Hos.11.12-Hos.12.1", ("Catholic" to "Hos.11.5-Hos.12.3") to "Hos.11.5-Hos.12.2",
            ("German" to "Ps.50.3-Ps.51.2") to "Ps.50.3-Ps.51.0", ("Synodal" to "Ps.12.6-Ps.13.2") to "Ps.13.5-Ps.14.2",
        ).mapKeys { (place, _) -> db.bookmark(range(place.first, place.second)) }
        repair(db)
        assertEquals(expected, expected.mapValues { (id, _) -> db.kjva(id) })
    }

    @Test
    fun aRangeFromVerseZeroIsRepairedAsVerseOne() = runBlocking {
        val db = database()
        val segond = Versifications.instance().getVersification("Segond")!!
        val first = range("Segond", "Isa.64.1").start
        val id = db.bookmark(VerseRange(segond, Verse(segond, first.ordinal - 1), Verse(segond, first.ordinal - 1)))
        assertEquals("Isa.64.1", db.kjva(id))
        assertEquals(1, repair(db))
        assertEquals("Isa.64.2", db.kjva(id))
    }

    @Test
    fun theSecondRunWritesNothingAndEditsAreLoggedAgain() = runBlocking {
        val db = database()
        val id = db.bookmark(range("Catholic", "Hos.12.2"))
        db.sql("DELETE FROM LogEntry")
        assertEquals(1, repair(db))
        assertNotEquals(true, db.syncDao().getBoolean(TRIGGERS_DISABLED_KEY))
        val changes = db.useWriterConnectionMarked { it.queryLong("SELECT total_changes()") }
        assertEquals(0, repair(db))
        assertEquals(changes, db.useWriterConnectionMarked { it.queryLong("SELECT total_changes()") })
        assertEquals(emptyList(), db.log())
        db.edit(id, "star")
        assertEquals(1, db.log().size)
    }

    @Test
    fun triggersThatWereOffStayOff() = runBlocking {
        val db = database()
        db.bookmark(range("Catholic", "Hos.12.2"))
        db.syncDao().setConfig(TRIGGERS_DISABLED_KEY, true)
        assertEquals(1, repair(db))
        assertEquals(true, db.syncDao().getBoolean(TRIGGERS_DISABLED_KEY))
    }

    @Test
    fun otherRowsAreLeftAloneWhateverTheyHold() = runBlocking {
        val db = database()
        val elsewhere = range("KJVA", "Gen.5.5")
        val catholic = Versifications.instance().getVersification("Catholic")!!
        db.bookmark(range("Catholic", "Gen.1.1"), stored = elsewhere)
        db.bookmark(range("Catholic", "Hos.11.1-Hos.13.1"), stored = elsewhere)
        db.bookmark(range("KJV", "Hos.12.2"), stored = elsewhere)
        db.bookmark(range("KJVA", "Hos.1.1"), stored = range("KJVA", "Hos.1.1"))
        // Damaged rows: an end outside the versification, and the ends the wrong way round.
        val hosea = range("Catholic", "Hos.12.2").start.ordinal
        for ((start, end) in listOf(hosea to catholic.maximumOrdinal() + 1, hosea to hosea - 5)) {
            db.sql("INSERT INTO BibleBookmark (id, kjvOrdinalStart, kjvOrdinalEnd, ordinalStart, ordinalEnd, v11n, createdAt) VALUES " +
                "(${hex(IdType("44444444-0000-4000-8000-%012d".format(nextId++)))}, 7, 8, $start, $end, 'Catholic', 1)")
        }
        val before = db.rows("SELECT hex(id), kjvOrdinalStart, kjvOrdinalEnd FROM BibleBookmark ORDER BY id")
        assertEquals(0, repair(db))
        assertEquals(before, db.rows("SELECT hex(id), kjvOrdinalStart, kjvOrdinalEnd FROM BibleBookmark ORDER BY id"))
    }

    @Test
    fun aFailedRepairOfAnOpenedDatabaseIsNotFatal() = runBlocking {
        val db = openBookmarkDb("$dir/closed.sqlite3")
        db.sql("SELECT 1")
        db.close()
        repairStoredKjvaOrdinals(db)
    }

    /** The second row cannot be written: the first one goes back too, and edits are still logged for the sync. */
    @Test
    fun aRepairThatFailsHalfwayLeavesTheRowsAndTheTriggers() = runBlocking {
        val db = database()
        val first = db.bookmark(range("Catholic", "Hos.12.2"))
        val second = db.bookmark(range("Catholic", "Hos.12.3"))
        db.sql("CREATE TRIGGER refuse BEFORE UPDATE OF kjvOrdinalStart ON BibleBookmark WHEN OLD.id = ${hex(second)} BEGIN SELECT RAISE(ABORT, 'refused'); END")
        val before = listOf(db.kjva(first), db.kjva(second))
        repairStoredKjvaOrdinals(db)
        assertEquals(before, listOf(db.kjva(first), db.kjva(second)))
        assertNotEquals(true, db.syncDao().getBoolean(TRIGGERS_DISABLED_KEY))
        db.sql("DROP TRIGGER refuse")
        db.sql("DELETE FROM LogEntry")
        db.edit(first, "star")
        assertEquals(1, db.log().size)
        assertEquals(2, repair(db))
    }

    // ---- Two devices: [old] runs an app with the former tables. It never repairs, and here it never has to: nothing but
    // its own rows has former values, and it gets them from nowhere else.

    private class Device(val name: String, val db: BookmarkDatabase, val accessor: SyncableDatabaseAccessor<BookmarkDatabase>)
    private suspend fun device(name: String) = database(name).let { Device(name, it, accessor(it, "$dir/$name.sqlite3", name)) }

    /** Sends [from]'s new changes to [to]; false when it has none. */
    private suspend fun send(from: Device, to: Device): Boolean {
        delay(5)
        val patch = createPatchForDatabase(from.accessor, testEnv(dir)) ?: return false
        applyPatchesForDatabase(to.accessor, testEnv(dir), patch)
        delay(5)
        return true
    }

    @Test
    fun anOldAndANewDeviceExchangeABookmarkWithoutALoop() = runBlocking {
        val old = device("old")
        val new = device("new")
        val id = old.db.bookmark(range("Catholic", "Hos.12.2"))
        assertTrue(send(old, new))
        // 1. The new device repairs in the patch and sends nothing.
        assertEquals("Hos.12.1", new.db.kjva(id))
        assertEquals("Hos.1.1", old.db.kjva(id))
        assertEquals(old.db.log(), new.db.log())
        assertEquals(false, send(new, old))
        // 2. An edit on the old device brings the former value again.
        old.db.edit(id, "star")
        assertTrue(send(old, new))
        assertEquals("star" to "Hos.12.1", new.db.icon(id) to new.db.kjva(id))
        assertEquals(false, send(new, old))
        // 3. An edit on the new device gives the old one the new value, and nothing comes back.
        new.db.edit(id, "heart")
        assertTrue(send(new, old))
        assertEquals("heart" to "Hos.12.1", old.db.icon(id) to old.db.kjva(id))
        assertEquals(false, send(old, new))
        // 4. The old device edits it again.
        old.db.edit(id, "book")
        assertTrue(send(old, new))
        assertEquals("book" to "Hos.12.1", new.db.icon(id) to new.db.kjva(id))
        assertEquals(false, send(new, old))
        assertEquals(old.db.rest(), new.db.rest())
    }

    /** The reason for a silent repair: a logged one would be newer than the edit and win with the whole row. */
    @Test
    fun anOlderUnsentEditOfAnotherDeviceSurvivesTheRepair() = runBlocking {
        val old = device("old")
        val new = device("new")
        val id = old.db.bookmark(range("Synodal", "Ps.12.6"))
        send(old, new)
        // The new device as it was before its app was updated.
        new.db.sql("UPDATE SyncConfiguration SET booleanValue = 1 WHERE keyName = '$TRIGGERS_DISABLED_KEY'")
        val former = range("KJVA", "Ps.12.6").start.ordinal
        new.db.sql("UPDATE BibleBookmark SET kjvOrdinalStart = $former, kjvOrdinalEnd = $former")
        new.db.sql("UPDATE SyncConfiguration SET booleanValue = 0 WHERE keyName = '$TRIGGERS_DISABLED_KEY'")

        old.db.edit(id, "star")
        assertEquals(1, repair(new.db))
        assertTrue(send(old, new))
        assertEquals("star" to "Ps.13.5", new.db.icon(id) to new.db.kjva(id))
    }

    /** What a listener and a reader of the merged rows see is never the former value. */
    @Test
    fun thePatchIsRepairedInItsOwnTransaction() = runBlocking {
        val old = device("old")
        val new = device("new")
        val id = old.db.bookmark(range("Vulg", "Ps.98.1"))
        var seen: String? = null
        val patch = assertNotNull(createPatchForDatabase(old.accessor, testEnv(dir)))
        applyPatchesForDatabase(new.accessor, testEnv(dir), patch, inPatchTransaction = { seen = new.db.kjva(id) })
        assertEquals("Ps.99.1", seen)
        assertNull(createPatchForDatabase(new.accessor, testEnv(dir)))
    }

    @Test
    fun anAddonCollectionMadeWithTheFormerTablesIsRepaired() = runBlocking {
        val file = "$dir/collection.sqlite3".toPath()
        val collection = openBookmarkDb(file.toString())
        val label = IdType("11111111-0000-4000-8000-000000000009")
        val id = collection.bookmark(range("German", "Ps.51.2"))
        collection.sql(
            "INSERT INTO Label (id, name, color) VALUES (${hex(label)}, 'Psalms', 5)",
            "INSERT INTO BibleBookmarkToLabel (bookmarkId, labelId) VALUES (${hex(id)}, ${hex(label)})",
        )
        collection.close()

        val db = database()
        AddonCollectionImporter({ db }, testEnv(dir), openCopy = { openBookmarkDb(it) }).replace(ref("Manna", file), "h")
        assertEquals("Ps.51.0", db.kjva(addonId("Manna", id)))
        assertEquals(0, db.count("SELECT COUNT(*) FROM LogEntry"))
        assertNotEquals(true, db.syncDao().getBoolean(TRIGGERS_DISABLED_KEY))
    }
}
