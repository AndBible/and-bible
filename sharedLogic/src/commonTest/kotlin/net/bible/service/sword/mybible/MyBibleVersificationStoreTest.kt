package net.bible.service.sword.mybible

import net.bible.service.db.newTestDir
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path.Companion.toPath
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Interrupted-install recovery with Windows-style module paths: okio parses them alike on every host. */
class MyBibleVersificationStoreTest {
    private val fs = FileSystem.SYSTEM
    private val internal = newTestDir().toPath()

    @AfterTest fun tearDown() = fs.deleteRecursively(internal)

    /** The record every platform uses for `mybible/X.SQLite3`. */
    private val portable = internal / "mybible-versifications" / "modules/mybible/X.SQLite3".encodeUtf8().sha256().hex()

    private fun restorePrevious(file: String, modulesDir: String, previous: String?) =
        MyBibleVersificationStore.restorePrevious(file.toPath(), previous, modulesDir.toPath(), internal)

    @Test fun restorePreviousWritesThePortableRecordForWindowsPaths() {
        restorePrevious("C:\\sword\\mybible\\X.SQLite3", "C:\\sword", "German")
        assertEquals("German", fs.read(portable) { readUtf8() })
        assertEquals(listOf(portable), fs.list(portable.parent!!))
    }

    @Test fun restorePreviousReplacesAndRemovesTheSameRecordFromEitherPathStyle() {
        restorePrevious("/data/modules/mybible/X.SQLite3", "/data/modules", "German")
        restorePrevious("C:\\sword\\.\\mybible\\X.SQLite3", "C:\\sword", "KJVA")
        assertEquals("KJVA", fs.read(portable) { readUtf8() })
        restorePrevious("C:\\sword\\mybible\\X.SQLite3", "C:\\sword", null)
        assertFalse(fs.exists(portable))
    }
}
