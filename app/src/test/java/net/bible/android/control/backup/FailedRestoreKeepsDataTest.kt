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

package net.bible.android.control.backup

import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.runBlocking
import net.bible.android.BibleApplication
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.database.BookmarkDatabase
import net.bible.android.database.WorkspaceDatabase
import net.bible.android.database.WorkspaceEntities
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.service.cloudsync.SyncableDatabaseDefinition
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.reset
import net.bible.test.DatabaseResetter
import okio.IOException
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * #4421: a zip restore that fails, wherever it fails, leaves every live database with its old content and nothing of its
 * own on the disk. The backup holds `backup-label` and `backup-ws`; the live data `live-label` and `live-ws` as well.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class FailedRestoreKeepsDataTest {
    private val backup by lazy { net.bible.test.testBackupControl() }
    private val app get() = BibleApplication.application
    private val unzipFolder get() = File(app.cacheDir, "failed-restore-test")
    private val dbDir get() = app.getDatabasePath(BookmarkDatabase.dbFileName).parentFile!!
    private val selection = listOf(BookmarkDatabase.dbFileName, WorkspaceDatabase.dbFileName)
    private var wasReady = false
    private lateinit var filesBefore: Set<String>
    private lateinit var foldersBefore: Set<String>

    private val labelNames get() = runBlocking {
        DatabaseContainer.instance.bookmarkDb.bookmarkDao().allLabelsSortedByName().map { it.name }.toSet()
    }
    private val workspaceNames get() = runBlocking {
        DatabaseContainer.instance.workspaceDb.workspaceDao().allWorkspaces().map { it.name }.toSet()
    }
    private fun source(name: String) = File(unzipFolder, "db/$name")
    private fun databaseFiles() = dbDir.list()!!.filterNot { it.endsWith(".lck") || it.endsWith("-journal") }.toSet()
    private fun folders() = dbDir.parentFile!!.list()!!.toSet()

    @Before fun setUp() {
        DatabaseResetter.resetDatabase()
        wasReady = DatabaseContainer.ready
        DatabaseContainer.ready = true
        runBlocking {
            DatabaseContainer.instance.bookmarkDb.bookmarkDao().insert(BookmarkEntities.Label(name = "backup-label"))
            DatabaseContainer.instance.workspaceDb.workspaceDao().insertWorkspace(WorkspaceEntities.Workspace(name = "backup-ws"))
            DatabaseContainer.sync() // every database file exists
        }
        DatabaseContainer.reset()
        source("x").parentFile!!.mkdirs()
        for (name in selection) app.getDatabasePath(name).copyTo(source(name), overwrite = true)
        runBlocking {
            DatabaseContainer.instance.bookmarkDb.bookmarkDao().insert(BookmarkEntities.Label(name = "live-label"))
            DatabaseContainer.instance.workspaceDb.workspaceDao().insertWorkspace(WorkspaceEntities.Workspace(name = "live-ws"))
        }
        filesBefore = databaseFiles()
        foldersBefore = folders()
    }

    @After fun tearDown() {
        DatabaseResetter.resetDatabase()
        DatabaseContainer.ready = wasReady
        unzipFolder.deleteRecursively()
        // Only what a failing test left behind.
        (folders() - foldersBefore).forEach { File(dbDir.parentFile, it).deleteRecursively() }
    }

    private fun restore(import: SyncableDatabaseDefinition? = null, afterLastAnswer: () -> Unit = {}): Throwable? = runCatching {
        runBlocking {
            backup.restoreSelectedFiles(selection, unzipFolder.toOkioPath(), object : BackupControl.RestorePrompts {
                override suspend fun restoreOrImport(category: SyncableDatabaseDefinition, backupFile: okio.Path): Boolean {
                    if (category == import) afterLastAnswer()
                    return category != import
                }
                override suspend fun confirmOverwrite(category: SyncableDatabaseDefinition): Boolean {
                    if (category == SyncableDatabaseDefinition.WORKSPACES) afterLastAnswer()
                    return true
                }
            })
        }
    }.exceptionOrNull()

    private fun assertFailedWithTheOldData(error: Throwable?) {
        assertNotNull("the restore must fail", error)
        assertTrue("bookmarks lost: $labelNames", "live-label" in labelNames)
        assertTrue("workspaces lost: $workspaceNames", "live-ws" in workspaceNames)
        assertEquals("leftover files", filesBefore, databaseFiles())
        assertEquals("leftover folders", foldersBefore, folders())
    }

    @Test fun theCopyOfTheSecondSectionFails() =
        assertFailedWithTheOldData(restore { assertTrue(source(WorkspaceDatabase.dbFileName).delete()) })

    @Test fun puttingTheSecondSectionInPlaceFails() {
        val real = backup.atomicMove
        var failed = false
        try {
            backup.atomicMove = { from, to ->
                // Once: the put-back of the old file has the same target.
                if (!failed && to == app.getDatabasePath(WorkspaceDatabase.dbFileName).toOkioPath()) {
                    failed = true
                    throw IOException("cannot move")
                }
                real(from, to)
            }
            assertFailedWithTheOldData(restore())
        } finally { backup.atomicMove = real }
    }

    @Test fun theRestoredDatabasesCannotBeOpened() {
        val real = DatabaseContainer.containerFactory
        var opens = 0
        val error = try {
            DatabaseContainer.containerFactory = { if (opens++ == 0) error("open failed") else real() }
            restore()
        } finally { DatabaseContainer.containerFactory = real }
        assertFailedWithTheOldData(error)
    }

    /** Room migrates a database on its first access, after the container has opened. */
    @Test fun theMigrationOfARestoredDatabaseFails() {
        SQLiteDatabase.openDatabase(source(WorkspaceDatabase.dbFileName).path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.version = 1 // the migrations from version 1 cannot run on today's schema
        }
        assertFailedWithTheOldData(restore())
    }

    @Test fun anImportAfterTheRestoreFails() =
        assertFailedWithTheOldData(restore(import = SyncableDatabaseDefinition.WORKSPACES) {
            source(WorkspaceDatabase.dbFileName).writeText("not a database")
        })
}
