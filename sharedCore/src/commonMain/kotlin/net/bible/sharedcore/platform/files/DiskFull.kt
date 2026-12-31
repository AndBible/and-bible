package net.bible.sharedcore.platform.files

private val DISK_FULL_MESSAGES = listOf("disk is full", "No space left", "not enough space")

/**
 * Whether the storage was full: there is nothing for the developers to fix then. By the messages of SQLite and the
 * operating systems, anywhere in the cause chain, as neither okio nor Room has a type for it.
 */
fun isDiskFull(e: Throwable): Boolean =
    generateSequence(e) { it.cause.takeIf { cause -> cause !== it } }.any { cause ->
        DISK_FULL_MESSAGES.any { cause.message.orEmpty().contains(it, ignoreCase = true) }
    }
