package net.bible.sharedlogic.util

import okio.FileSystem
import okio.Path

internal actual fun realPath(path: Path): Path = FileSystem.SYSTEM.canonicalize(path)
