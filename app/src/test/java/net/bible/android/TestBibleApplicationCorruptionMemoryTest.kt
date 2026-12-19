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
package net.bible.android

import androidx.test.core.app.ApplicationProvider
import net.bible.service.db.CorruptDatabase
import net.bible.service.db.CorruptDatabasesException
import net.bible.service.db.DatabaseContainer
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The damage [DatabaseContainer] remembers (#4112) is JVM-global, but every test application has its own data
 * directory. A test that left it remembered (a background open racing a reset) made every later test of that fork
 * fail at startup with the stale `Damaged database file(s): bookmarks.sqlite3` (2026-12-11 batch gate, 1427 reds).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class TestBibleApplicationCorruptionMemoryTest {
    @Test fun aNewTestApplicationForgetsDamageRememberedForAnEarlierDataDirectory() {
        val application = ApplicationProvider.getApplicationContext<TestBibleApplication>()
        application.onTerminate()
        val original = DatabaseContainer.containerFactory
        val stale = CorruptDatabasesException(listOf(CorruptDatabase("bookmarks.sqlite3", "/elsewhere/bookmarks.sqlite3")))
        try {
            DatabaseContainer.containerFactory = { throw stale }
            assertThrows(CorruptDatabasesException::class.java) { DatabaseContainer.instance }
        } finally {
            DatabaseContainer.containerFactory = original
        }
        try {
            // What the next test's Robolectric startup does.
            application.onCreate()
            assertNotNull(DatabaseContainer.instance.bookmarkDb)
        } finally {
            DatabaseContainer.forgetCorruption()
        }
    }
}
