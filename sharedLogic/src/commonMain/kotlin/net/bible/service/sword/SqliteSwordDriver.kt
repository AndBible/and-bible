/*
 * Copyright (c) 2023 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */

package net.bible.service.sword

import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.basic.AbstractBookDriver
import org.crosswire.jsword.index.IndexManagerFactory
import androidx.annotation.VisibleForTesting
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import org.crosswire.common.util.KFiles
import org.crosswire.jsword.book.sword.state.OpenFileState
import net.bible.sharedlogic.sync.withMonitor


val Book.dbPath get() = getProperty("AndBibleDbFile")!!.toPath()

/** A backend reading one SQLite module file (MyBible, MySword, e-Sword) that can close its connection to it. */
interface ModuleFileBackend {
    fun closeModuleFile()
}

private fun Book.readsModuleFile(file: Path): Boolean =
    getProperty("AndBibleDbFile")?.toPath()?.normalized() == file.normalized()

private fun Book.closeModuleFile() =
    ((this as? org.crosswire.jsword.book.basic.AbstractBook)?.backend as? ModuleFileBackend)?.closeModuleFile()

/**
 * The SQLite module states (MyBible, MySword, e-Sword) that hold an open connection, by module file. Covers books no
 * longer in the registry too: a window or speech may still hold a book that a reinstall replaced (#4293). A state is
 * held only while its connection is open.
 */
internal object OpenModuleFiles {
    private val lock = Any()
    private val open = mutableMapOf<Path, MutableSet<OpenFileState>>()

    /** Called by a state, under its own lock, once it opened [file]. */
    fun opened(file: Path, state: OpenFileState) = withMonitor(lock) {
        open.getOrPut(file.normalized()) { mutableSetOf() }.add(state)
    }

    /** Called by a state, under its own lock, when it closes its connection to [file]. */
    fun closed(file: Path, state: OpenFileState) = withMonitor(lock) {
        val key = file.normalized()
        open[key]?.let { if (it.remove(state) && it.isEmpty()) open.remove(key) }
    }

    /** Closes every open connection to [file]. A state's lock is never taken under [lock]. */
    fun closeAll(file: Path) {
        val states = withMonitor(lock) { open[file.normalized()]?.toList() ?: emptyList() }
        for (state in states) state.close()
    }
}

/**
 * Closes every connection to [file] (of installed books, and of books a reinstall replaced that a window or speech
 * still holds), so the file can be moved or replaced where an open file cannot be (Windows), and so no connection keeps
 * reading a file renamed aside (#4293). The books stay registered: no `bookRemoved` reaches the listeners, so the
 * document's backup row (repository, cipher key) and running speech are kept, and a book reopens [file] on its next
 * read. Used as `release` of [publishModuleFile].
 */
fun releaseInstalledModuleFile(file: Path) {
    OpenModuleFiles.closeAll(file)
    for (book in Books.installed().getBooks().toList()) if (book.readsModuleFile(file)) book.closeModuleFile()
}

/**
 * Registers the SQLite module book that [makeBook] builds from [file] (MyBible, MySword, e-Sword). A book already
 * registered under [initials] is kept and [closeState] is called, unless [replaceRegistered] and that book reads [file]
 * too: a module file replaced in place ([publishModuleFile]) then takes its place, with its new metadata. JSword reports
 * a replacement only as `bookAdded`, so the document's backup row keeps its repository and cipher key.
 *
 * When a `bookAdded` listener throws, a first registration is undone before rethrowing; a replacement stays for
 * [publishModuleFile] to replace again with the restored module. The caller closes the new book's state.
 */
internal fun registerSqliteModuleBook(
    file: Path,
    initials: String,
    startupDiscovery: Boolean,
    replaceRegistered: Boolean,
    closeState: () -> Unit,
    makeBook: () -> Book,
): Boolean {
    val registered = Books.installed().getBook(initials)
    if (registered != null && !(replaceRegistered && registered.readsModuleFile(file))) {
        closeState()
        return true
    }
    if (registered != null) {
        // The index describes the replaced content; delete it before makeBook() reads the index status. A failed
        // delete must not abort the registration (jsword's SwordBookDriver does the same).
        try {
            IndexManagerFactory.getIndexManager().deleteIndex(registered)
        } catch (e: Exception) {
            net.bible.sharedcore.log.Log.e("SqliteSwordDriver", "Could not delete the search index of replaced book $initials", e)
        }
    }
    val book = makeBook()
    try {
        registerBook(book, startupDiscovery)
    } catch (e: Throwable) {
        if (registered == null) {
            try {
                if (Books.installed().getBook(initials) === book) Books.installed().removeBook(book)
            } catch (e2: Exception) {
                net.bible.sharedcore.log.Log.e("SqliteSwordDriver", "Could not unregister $initials", e2)
            }
        }
        throw e
    }
    // A connection the replaced book still holds may read the file's previous content.
    registered?.closeModuleFile()
    return true
}

/**
 * What `File.canWrite()` answered for a regular file: okio has no permission API, so open the existing file
 * for appending (writes nothing) and see whether the OS allows it.
 */
@VisibleForTesting
fun isWritableFile(path: Path): Boolean {
    if (!KFiles.isFile(path)) return false
    return try {
        FileSystem.SYSTEM.appendingSink(path, mustExist = true).close()
        true
    } catch (e: IOException) {
        false
    }
}

/**
 * Driver for both MySword and MyBible books
 */
class SqliteSwordDriver: AbstractBookDriver() {
    override fun getBooks(): Array<Book> {
        return emptyArray()
    }

    override fun getDriverName(): String {
        return "SqliteSwordDriver"
    }

    override fun isDeletable(book: Book): Boolean {
        return isWritableFile(book.dbPath)
    }

    override fun delete(book: Book) {
        KFiles.delete(book.dbPath)
        if (!KFiles.isFile(book.dbPath) && book.getProperty("AndBibleMyBibleModule") != null) {
            net.bible.service.sword.mybible.MyBibleVersificationStore.remove(book.dbPath)
        }
        Books.installed().removeBook(book)
    }
}
