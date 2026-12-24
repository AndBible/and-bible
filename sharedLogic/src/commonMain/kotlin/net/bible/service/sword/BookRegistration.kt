package net.bible.service.sword

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import net.bible.service.db.queryRows
import org.crosswire.jsword.book.Book
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import org.crosswire.jsword.book.Books

/** Registers a driver book, distinguishing startup discovery from a new installation. */
fun registerBook(book: Book, startupDiscovery: Boolean = false) {
    Books.installed().addBook(book, startupDiscovery)
}

/** The tables a MyBible, MySword or e-Sword module is read from, lower case. */
private val moduleTables = setOf("details", "info", "bible", "verses", "commentary", "commentaries", "dictionary")

/**
 * Whether a database that failed to load was never a module: it can be read, it has tables of its own, and none of
 * them is a module table of any SQLite format. A user reported such a `settings.mybible` file, presumably MySword's
 * settings (#4357). Anything that cannot be read, has a module table (also another format's: a renamed module) or
 * has no tables besides those Android and SQLite add themselves (a WAL module copied without its -wal) is a damaged
 * module instead.
 */
internal fun isForeignDatabase(db: () -> SQLiteConnection): Boolean = try {
    val tables = db().queryRows("select lower(name) from sqlite_master where type in ('table', 'view')") { it.getText(0) }
        .filterNot { it == "android_metadata" || it.startsWith("sqlite_") }
    tables.isNotEmpty() && tables.none { it in moduleTables }
} catch (e: SQLiteException) {
    false
}

/**
 * Tells the user that a SQLite module (MyBible, MySword, e-Sword) could not be opened, so it does not vanish silently
 * (#4293). Failures are errors without a report button.
 *
 * - A folder scan ([deferred] true: startup discovery, or a rescan after a restore or a download) only collects the
 *   file name; [flushModuleLoadFailures] then emits ONE background notification for the whole pass (toast plus
 *   activity-list row; on Android a system notification, never a dialog), not one per module.
 * - A single module the user just added ([deferred] false) is reported at once.
 *
 * Never throws: a missing string provider must not break the module scan.
 */
fun reportModuleLoadFailure(file: okio.Path, cause: Throwable, deferred: Boolean) =
    ModuleLoadFailures.report(file.name, cause, deferred)

/**
 * Emits the single summary for the scan failures collected by [reportModuleLoadFailure]. Every caller of an
 * `addManuallyInstalled*Books` scan calls it once after its pass.
 */
fun flushModuleLoadFailures() = ModuleLoadFailures.flush()

internal object ModuleLoadFailures {
    private val lock = SynchronizedObject()
    private val pending = mutableListOf<String>()
    private var firstCause: Throwable? = null

    /** Replaceable in tests. */
    internal var emit: (net.bible.android.control.event.UserMessage.ErrorNotification) -> Unit =
        { net.bible.android.control.event.UserMessages.errorNotification(it) }

    fun report(name: String, cause: Throwable, deferred: Boolean) {
        if (deferred) {
            synchronized(lock) {
                if (name !in pending) pending += name
                if (firstCause == null) firstCause = cause
            }
        } else {
            send(listOf(name), cause, background = false)
        }
    }

    fun flush() {
        val (names, cause) = synchronized(lock) {
            val r = pending.toList() to firstCause
            pending.clear()
            firstCause = null
            r
        }
        if (names.isNotEmpty()) send(names, cause, background = true)
    }

    private fun send(names: List<String>, cause: Throwable?, background: Boolean) {
        runCatching {
            val strings = org.koin.mp.KoinPlatform.getKoin().get<net.bible.sharedcore.platform.CoreStrings>()
            emit(
                net.bible.android.control.event.UserMessage.ErrorNotification(
                    text = strings.moduleOpenFailed(names.joinToString(", ")),
                    textId = null,
                    showReportButton = false,
                    background = background,
                    cause = cause,
                )
            )
        }
    }
}
