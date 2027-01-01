package net.bible.sharedlogic.util

import okio.Path
import okio.Path.Companion.toOkioPath

internal actual fun realPath(path: Path): Path = path.toNioPath().toRealPath().toOkioPath()
