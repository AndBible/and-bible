package net.bible.sharedlogic.util

import okio.Path

/**
 * The path of the existing file [path] with every link resolved. `FileSystem.canonicalize` is not enough on Windows:
 * there it neither follows symbolic links nor directory junctions (`File.getCanonicalPath`, JDK-8003887).
 */
internal expect fun realPath(path: Path): Path
