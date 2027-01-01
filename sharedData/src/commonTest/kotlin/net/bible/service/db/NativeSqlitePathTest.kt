package net.bible.service.db

import kotlin.test.Test
import kotlin.test.assertEquals

/** [nativeSqlitePath] only rewrites Windows drive paths that exceed MAX_PATH; every other path passes through. */
class NativeSqlitePathTest {
    private fun longWindowsPath(separator: Char): String =
        "C:${separator}" + List(30) { "folder$it" }.joinToString(separator.toString()) + "${separator}module.SQLite3"

    @Test fun shortWindowsPathIsUnchanged() {
        val path = "C:\\Users\\me\\mybible\\module.SQLite3"
        assertEquals(path, nativeSqlitePath(path))
    }

    @Test fun posixAndAndroidPathsAreUnchanged() {
        val long = "/storage/emulated/0/" + "x".repeat(400) + "/module.SQLite3"
        assertEquals(long, nativeSqlitePath(long))
        assertEquals("relative.SQLite3", nativeSqlitePath("relative.SQLite3"))
    }

    @Test fun longWindowsDrivePathGetsTheExtendedPrefix() {
        val path = longWindowsPath('\\')
        assertEquals("\\\\?\\$path", nativeSqlitePath(path))
    }

    @Test fun longPathIsNormalisedBecauseTheExtendedPrefixDisablesIt() {
        val path = longWindowsPath('/').replace("folder3/", "folder3/./skipped/../")
        assertEquals("\\\\?\\" + longWindowsPath('\\'), nativeSqlitePath(path))
    }

    @Test fun parentReferencesDoNotClimbAboveTheDrive() {
        val path = "C:\\..\\..\\" + List(30) { "folder$it" }.joinToString("\\") + "\\module.SQLite3"
        assertEquals("\\\\?\\" + longWindowsPath('\\'), nativeSqlitePath(path))
    }

    /** SQLite appends up to 12 characters to the name; the longest path left unprefixed must leave room for them. */
    @Test fun thePrefixStartsWhereSqlitesOwnFilesWouldNoLongerFit() {
        fun ofLength(n: Int) = "C:\\" + "a".repeat(n - 3)
        for (length in listOf(245, 247)) assertEquals(ofLength(length), nativeSqlitePath(ofLength(length)), "$length")
        for (length in listOf(248, 251, 252, 255, 256, 259, 260, 300))
            assertEquals("\\\\?\\" + ofLength(length), nativeSqlitePath(ofLength(length)), "$length")
    }

    @Test fun longUncPathGetsTheUncPrefixAndKeepsItsShare() {
        val rest = List(30) { "folder$it" }.joinToString("\\") + "\\module.SQLite3"
        assertEquals("\\\\?\\UNC\\server\\share\\$rest", nativeSqlitePath("\\\\server\\share\\..\\..\\$rest"))
        assertEquals("\\\\server\\share\\x.db", nativeSqlitePath("\\\\server\\share\\x.db"))
        for (prefixed in listOf("\\\\?\\C:\\$rest", "\\\\.\\C:\\$rest", "//srv/$rest")) assertEquals(prefixed, nativeSqlitePath(prefixed))
    }

    @Test fun immutableUriKeepsTheExtendedPrefixOfALongPath() {
        val long = longWindowsPath('\\')
        assertEquals("file:%5C%5C%3F%5C" + long.replace("\\", "%5C") + "?immutable=1", immutableUri(long))
        assertEquals("file:/C:/mods/a%20b.db?immutable=1", immutableUri("C:\\mods\\a b.db"))
        assertEquals("file:%5C%5Cserver%5Cshare%5Cx.db?immutable=1", immutableUri("\\\\server\\share\\x.db"))
        assertEquals("file:/a/b%3Fc.db?immutable=1", immutableUri("/a/b?c.db"))
    }
}
