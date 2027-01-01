package net.bible.android.control.backup

import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Windows forms are plain okio paths and run on every host. */
class ModulePathsTest {
    private val win = "\\"

    @Test fun zipEntryNamesUseForwardSlashesForWindowsPaths() {
        assertEquals("modules/texts/kjv/ot.bzs",
            zipEntryName("C:\\Users\\me\\sword".toPath(), "C:\\Users\\me\\sword\\modules\\texts\\kjv\\ot.bzs".toPath()))
        assertEquals("mybible/X.SQLite3", zipEntryName("/data/modules".toPath(), "/data/modules/mybible/X.SQLite3".toPath()))
        assertEquals("mods.d/x.conf", zipEntryName("/data/./a/../modules".toPath(), "/data/modules/mods.d/x.conf".toPath()))
    }

    @Test fun aFileOutsideTheRootHasNoZipEntryName() {
        assertNull(zipEntryName("/data/modules".toPath(), "/elsewhere/kjv/ot.bzs".toPath()))
        assertNull(zipEntryName("/data/modules".toPath(), "/data/modules2/ot.bzs".toPath()))
        assertNull(zipEntryName("/data/modules".toPath(), "/data/modules/../secret".toPath()))
        assertNull(zipEntryName("/data/modules".toPath(), "/data/modules".toPath()))
        assertNull(zipEntryName("C:\\sword".toPath(), "D:\\sword\\modules\\ot.bzs".toPath()))
        assertNull(zipEntryName("sword".toPath(), "../sword/x".toPath()))
    }

    @Test fun aUriSpelledWindowsPathIsBelowItsListedFolder() {
        assertTrue("C:/sword/modules/texts/kjv".toPath().isBelow("C:\\sword\\modules".toPath(), win))
        assertEquals("C:\\sword\\modules", "C:/sword/modules".toPath().withPlatformSeparators(win).toString())
        assertFalse("C:/sword/modules".toPath().isBelow("C:\\sword\\modules".toPath(), win), "the folder itself is not below")
        assertFalse("C:\\sword\\modules2\\kjv".toPath().isBelow("C:\\sword\\modules".toPath(), win))
        assertFalse("D:\\sword\\modules\\kjv".toPath().isBelow("C:\\sword\\modules".toPath(), win))
    }

    @Test fun posixPathsAreComparedAsTheyAre() {
        assertTrue("/sword/modules/kjv".toPath().isBelow("/sword/modules".toPath(), "/"))
        assertFalse("/sword/modules2/kjv".toPath().isBelow("/sword/modules".toPath(), "/"))
        assertFalse("/sword/Modules/kjv".toPath().isBelow("/sword/modules".toPath(), "/"))
        assertEquals("/sword/a".toPath(), "/sword/a".toPath().withPlatformSeparators("/"))
    }

    @Test fun overlapIgnoresCaseAndSeparatorsAndWorksBothWays() {
        val kjv = "C:\\sword\\modules\\texts\\kjv".toPath()
        for (other in listOf("C:/sword/modules/texts/KJV", "C:/sword/modules/Texts", "C:\\sword\\modules\\texts\\kjv\\nested")) {
            assertTrue(overlaps(kjv, other.toPath(), win), other)
            assertTrue(overlaps(other.toPath(), kjv, win), other)
        }
        assertFalse(overlaps(kjv, "C:\\sword\\modules\\texts\\kjv2".toPath(), win))
        assertTrue(overlaps("/m/KJV".toPath(), "/m/kjv/nested".toPath(), "/"))
    }
}
