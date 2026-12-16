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
}
