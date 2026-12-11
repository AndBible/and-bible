package net.bible.service.sword

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * #4226: on Windows `KUri.getPath()` of a `file:` URI is `/C:/...`, which okio's `toPath()` turns into an invalid
 * path. Book locations and backup code must convert through `NetUtil.toPath(uri)` (or `NetUtil.filePathOf`), never
 * `getPath()...toPath()`. A drive-letter URI cannot be exercised on the Linux host, so this scans the sources.
 */
class FileUriPathConversionGuardTest {
    private val roots = listOf("src/commonMain")

    @Test
    fun noRawGetPathToPathInSharedLogic() {
        val bad = Regex("""getPath\(\)[^\n]*?\btoPath\(\)""")
        val offenders = roots.map { File(it) }.filter { it.exists() }.flatMap { root ->
            root.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
                f.readLines().withIndex().filter { bad.containsMatchIn(it.value) }.map { "${f.path}:${it.index + 1}" }
            }.toList()
        }
        assertTrue(offenders.isEmpty(), "Use NetUtil.toPath(uri) for file: URIs (Windows /C:/ paths): $offenders")
    }
}
