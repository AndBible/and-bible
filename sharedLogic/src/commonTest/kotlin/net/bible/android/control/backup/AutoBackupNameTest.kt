package net.bible.android.control.backup

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * #4415: which automatic backups were made before an update. The version numbers are the real ones of the releases:
 * 5.1 (1117) had bookmarks 12, 6.0 (1300) has 14.
 */
class AutoBackupNameTest {
    private val current = listOf(14, 1, 24, 1, 1, 23, 4, 9)

    private fun updates(vararg names: String, versions: List<Int> = current): List<String> {
        val parsed = names.associateBy { checkNotNull(AutoBackupName.parse(it)) { it } }
        return updateBackups(parsed.keys.shuffled(), versions).map { parsed.getValue(it) }.sorted()
    }

    private val from51 = "dbBackup-1300-12-1-24-1-1-23-4-9-20261220-080000.abdb.zip"

    @Test fun theBackupOfAnUpdateIsFound() = assertEquals(listOf(from51), updates(from51))

    @Test fun anUpdateThatAlsoAddsDatabasesIsFound() {
        val from50 = "dbBackup-1300-9-1-16-1-1-0-0-0-20261220-080000.abdb.zip"
        assertEquals(listOf(from50), updates(from50))
    }

    @Test fun aResetDatabaseIsNotAnUpdate() {
        val reset = "dbBackup-1300-0-1-24-1-1-23-4-9-20261221-080000.abdb.zip"
        assertEquals(emptyList(), updates(reset))
        assertEquals(listOf(from51), updates(from51, reset))
    }

    @Test fun aRestoredOlderBackupIsNotAnUpdate() {
        val restored = "dbBackup-1300-12-1-24-1-1-23-4-9-20261222-080000.abdb.zip"
        assertEquals(listOf(from51), updates(from51, restored))
    }

    @Test fun anOlderBackupRestoredInALaterAppIsNotAnUpdate() {
        val restored = "dbBackup-1301-12-1-24-1-1-23-4-9-20261225-080000.abdb.zip"
        assertEquals(listOf(from51), updates(from51, restored))
    }

    @Test fun everyUpdateOfAChainIsFound() {
        val toBeta = "dbBackup-1117-9-1-16-1-1-0-0-0-20261101-080000.abdb.zip"
        assertEquals(listOf(toBeta, from51), updates(toBeta, from51))
    }

    /** Compared with the current versions alone, bookmarks 12 of the reset in 5.1 would look like an update. */
    @Test fun aResetInAnOlderAppIsJudgedByThatAppsVersions() {
        val resetIn51 = "dbBackup-1117-12-1-0-1-1-23-4-9-20261201-080000.abdb.zip"
        assertEquals(listOf(from51), updates(resetIn51, from51))
    }

    @Test fun aFirstStartAndANameWithoutVersionsAreNotUpdates() = assertEquals(
        emptyList(),
        updates("dbBackup-1300-0-0-0-0-0-0-0-0-20261220-080000.abdb.zip", "dbBackup-1300-20261219-080000.abdb.zip"),
    )

    @Test fun databasesOfANewerAppAreNotAnUpdate() =
        assertEquals(emptyList(), updates("dbBackup-1300-15-1-24-1-1-23-4-9-20261220-080000.abdb.zip"))

    /** The repositories database is created only when needed, and until then every start writes a backup. */
    @Test fun anUpdateAfterBackupsForAMissingDatabaseIsFound() {
        val missing = "dbBackup-1117-12-1-24-0-1-23-4-9-20261201-080000.abdb.zip"
        val update = "dbBackup-1300-12-1-24-0-1-23-4-9-20261220-080000.abdb.zip"
        assertEquals(listOf(update), updates(missing, update))
    }

    /** 5.0 had five databases; a restore of its backup leaves the other three at this app's versions. */
    @Test fun aRestoredBackupOfAnAppWithFewerDatabasesIsNotAnUpdate() {
        val from50 = "dbBackup-1300-9-1-16-1-1-0-0-0-20261220-080000.abdb.zip"
        val restored = "dbBackup-1301-9-1-16-1-1-23-4-9-20261225-080000.abdb.zip"
        assertEquals(listOf(from50), updates(from50, restored))
    }

    @Test fun anUpdateAfterAResetIsFound() {
        val reset = "dbBackup-1117-0-1-24-1-1-23-4-9-20261201-080000.abdb.zip"
        assertEquals(listOf(from51), updates(reset, from51))
    }
}
