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
package net.bible.demo

import net.bible.service.common.ANDBIBLE_BACKUP_MANIFEST_FILENAME
import net.bible.service.db.ALL_DB_FILENAMES
import net.bible.sharedcore.platform.desktop.DesktopPaths
import net.bible.sharedcore.platform.desktop.secrets.FileSecretBackend
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.io.path.readBytes
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The snap keeps sync credentials in `<config>/secrets.properties` ([FileSecretBackend]). An AndBible database backup
 * (the same zip that cloud-sync restores and exports use) must never carry it: it zips only the named database files.
 */
class DesktopSecretsNotInBackupTest {
    private val root = Files.createTempDirectory("secrets-backup")

    @BeforeTest fun setUp() {
        startKoin { modules(module { single<net.bible.sharedcore.platform.DateTimeFormats> { FixedDateTimeFormats } }) }
    }

    @AfterTest fun tearDown() {
        stopKoin()
        root.toFile().deleteRecursively()
    }

    @Test fun databaseBackupZipHasOnlyTheDatabasesNeverTheSecretsFile() {
        val common = root.resolve("snap/andbible/common")
        val paths = DesktopPaths(
            mapOf("XDG_DATA_HOME" to "$common/data", "XDG_CONFIG_HOME" to "$common/config", "XDG_CACHE_HOME" to "$common/cache")::get,
            "Linux", root,
        )
        FileSecretBackend(paths.secretsFile).set("AndBible", "nextcloud_password", "hunter2-secret")
        Files.createDirectories(paths.databases)
        for (name in ALL_DB_FILENAMES) paths.databases.resolve(name).writeText("db $name")
        // Worst case: stray copies inside the folders a backup reads must still stay out.
        Files.copy(paths.secretsFile, paths.databases.resolve(FileSecretBackend.FILE_NAME))
        Files.copy(paths.secretsFile, paths.data.resolve(FileSecretBackend.FILE_NAME))

        val zip = checkNotNull(DemoBackupRig(paths.databases.toString()).backup.zipDatabaseFiles())

        ZipFile(zip.toFile()).use { z ->
            val entries = z.entries().toList()
            val names = entries.map { it.name }.toSet()
            assertEquals(setOf(ANDBIBLE_BACKUP_MANIFEST_FILENAME) + ALL_DB_FILENAMES.map { "db/$it" }, names)
            for (entry in entries) {
                val text = z.getInputStream(entry).readBytes().decodeToString()
                assertFalse("hunter2-secret" in text, "secret leaked into ${entry.name}")
            }
        }
        assertTrue("hunter2-secret" in paths.secretsFile.readBytes().decodeToString())
    }
}
