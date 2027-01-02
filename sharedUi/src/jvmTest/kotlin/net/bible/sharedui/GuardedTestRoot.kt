package net.bible.sharedui

import net.bible.service.db.TestSqliteDurability
import net.bible.service.db.TestSqliteUseGuard
import java.nio.file.Files
import java.nio.file.Path

/**
 * A temporary directory for a desktop app started by a test. Its databases get the [TestSqliteUseGuard]: one closed
 * under a running query is reported by [requireNoSqliteViolations] instead of crashing the test JVM (#4460).
 */
internal fun guardedTestRoot(prefix: String): Path =
    Files.createTempDirectory(prefix).also { TestSqliteDurability.registerDirectory(it.toString()) }

/** Call after the app's databases are closed. */
internal fun requireNoSqliteViolations() = TestSqliteUseGuard.requireNoViolations()
