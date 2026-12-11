package net.bible.service.sword

import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books

/** Registers a driver book, distinguishing startup discovery from a new installation. */
fun registerBook(book: Book, startupDiscovery: Boolean = false) {
    Books.installed().addBook(book, startupDiscovery)
}

/**
 * Tells the user that the SQLite module at [file] could not be opened, so it does not vanish silently (#4293).
 * Discovery at startup is a background failure (toast plus activity-list row), a fresh install keeps its dialog.
 * Never throws: a missing string provider must not break the module scan.
 */
fun reportModuleLoadFailure(file: okio.Path, cause: Throwable, startupDiscovery: Boolean) {
    runCatching {
        val strings = org.koin.mp.KoinPlatform.getKoin().get<net.bible.sharedcore.platform.CoreStrings>()
        net.bible.android.control.event.UserMessages.errorNotification(
            strings.sqliteInvalidFile.replace("%s", file.name),
            showReportButton = false,
            background = startupDiscovery,
            cause = cause,
        )
    }
}
