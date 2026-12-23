package net.bible.sharedcore.log

// Android logs through logcat, which adds its own threadtime columns; these only satisfy the common contract.
// No java.time: it is API 26+ and the app does not use core library desugaring.
internal actual fun logTimestampNow(): String =
    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.ROOT).format(java.util.Date())

internal actual fun logThreadName(): String = Thread.currentThread().name
