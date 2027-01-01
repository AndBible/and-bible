package net.bible.android.control.backup

import okio.Path
import okio.Path.Companion.toPath

/**
 * This path spelled with the platform's separator. On Windows a path from a `file:` URI reads `C:/x` and one from a
 * directory listing `C:\x`: the same file, but okio treats them as unequal and refuses to relativize one against the
 * other, so paths of different origin must be brought to one spelling before they are compared (#4469). On every
 * other platform the path is returned unchanged. [separator] is a parameter so the Windows form can be tested anywhere.
 */
internal fun Path.withPlatformSeparators(separator: String = Path.DIRECTORY_SEPARATOR): Path =
    if (separator == "\\") toString().replace('/', '\\').toPath() else this

/**
 * Whether this path lies strictly below [dir], comparing the text of two normalized paths. Use [ignoreCase] only where
 * a match protects files: on case-insensitive storage two spellings can name one directory.
 */
internal fun Path.isBelow(dir: Path, separator: String = Path.DIRECTORY_SEPARATOR, ignoreCase: Boolean = false): Boolean =
    withPlatformSeparators(separator).toString()
        .startsWith("${dir.withPlatformSeparators(separator)}$separator", ignoreCase)

/** Whether one of the two normalized paths is the other or lies below it, in any letter case. */
internal fun overlaps(a: Path, b: Path, separator: String = Path.DIRECTORY_SEPARATOR): Boolean =
    a.withPlatformSeparators(separator).toString().equals(b.withPlatformSeparators(separator).toString(), ignoreCase = true) ||
        a.isBelow(b, separator, ignoreCase = true) || b.isBelow(a, separator, ignoreCase = true)

/**
 * The zip entry name of [file] in an archive rooted at [rootDir]: always with `/`, also on Windows. Null when [file] is
 * not below [rootDir]: a name with `..` makes restore refuse the whole archive, so it must never be written (#4319).
 * Only the spelling of the paths counts; symbolic links are not resolved.
 */
internal fun zipEntryName(rootDir: Path, file: Path): String? {
    val root = rootDir.normalized()
    val path = file.normalized()
    if (path.root != root.root || path.segments.size <= root.segments.size) return null
    if (path.segments.take(root.segments.size) != root.segments) return null
    return path.segments.drop(root.segments.size).joinToString("/").takeIf { ".." !in it.split('/') }
}
