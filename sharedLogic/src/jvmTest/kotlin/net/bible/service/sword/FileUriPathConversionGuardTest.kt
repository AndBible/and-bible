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
    /**
     * Paths are relative to the module directory (`sharedLogic`), where Gradle runs the tests. Not scanned on purpose:
     * `sharedUi/src/iosMain` (`IosBibleSchemeHandler.kt` uses `getPath()?.toPath()`; iOS paths are POSIX, so there is
     * no `/C:/` form to mishandle) and the other iOS-only source sets.
     */
    private val roots = listOf(
        "src/commonMain",
        "../sharedUi/src/commonMain",
        "../desktopApp/src",
    )

    /** `getPath()`/`.path`/`File(uri.path)` followed by a path conversion, also across line breaks. */
    private val bad = listOf(
        Regex("""getPath\(\).{0,200}?\btoPath\(\)""", RegexOption.DOT_MATCHES_ALL),
        // Only receivers named like a URI: `.path` of a plain String-path holder (db.path, pack.path) is no URI.
        Regex("""(?i:uri|url|location)\w*\??\.path\b.{0,200}?\.toPath\(\)""", RegexOption.DOT_MATCHES_ALL),
        Regex("""\bFile\(\s*\w+(\.|\?\.)(getPath\(\)|path)\b"""),
    )

    @Test
    fun noRawGetPathToPathInSharedSources() {
        val offenders = roots.map { File(it) }.flatMap { root ->
            assertTrue(root.isDirectory, "scanned root ${root.absolutePath} does not exist")
            root.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
                val text = f.readText()
                bad.flatMap { it.findAll(text).toList() }.map { m ->
                    "${f.path}:${text.substring(0, m.range.first).count { c -> c == '\n' } + 1}"
                }
            }.toList()
        }
        assertTrue(offenders.isEmpty(), "Use NetUtil.toPath(uri) for file: URIs (Windows /C:/ paths): $offenders")
    }

    @Test
    fun theScanSeesAViolation() {
        val sample = "x.getPath()\n    ?.toPath()"
        assertTrue(bad.any { it.containsMatchIn(sample) }, "multi-line form must match")
        assertTrue(bad.any { it.containsMatchIn("uri.path.toPath()") })
        assertTrue(bad.any { it.containsMatchIn("File(uri.path)") })
    }
}
