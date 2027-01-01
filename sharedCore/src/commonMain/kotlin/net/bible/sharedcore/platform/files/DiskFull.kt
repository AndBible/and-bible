package net.bible.sharedcore.platform.files

private val ENGLISH_DISK_FULL_MESSAGES = listOf("disk is full", "No space left", "not enough space")

/**
 * The operating system's own text for a full disk, where it can be translated (desktop); empty elsewhere. Android,
 * iOS and SQLite always answer in English.
 */
internal expect fun systemDiskFullMessages(): List<String>

private val systemMessages by lazy { systemDiskFullMessages() }

/** Replaceable, as a test cannot change the language of its system. */
internal var diskFullMessagesOfSystem: () -> List<String> = { systemMessages }

/**
 * Whether the storage was full: there is nothing for the developers to fix then. By the messages of SQLite and the
 * operating systems, anywhere in the cause chain, as neither okio nor Room has a type for it.
 */
fun isDiskFull(e: Throwable): Boolean = isDiskFull(e, ENGLISH_DISK_FULL_MESSAGES + diskFullMessagesOfSystem())

internal fun isDiskFull(e: Throwable, messages: List<String>): Boolean =
    generateSequence(e) { it.cause.takeIf { cause -> cause !== it } }.any { cause ->
        messages.any { cause.message.orEmpty().contains(it, ignoreCase = true) }
    }
