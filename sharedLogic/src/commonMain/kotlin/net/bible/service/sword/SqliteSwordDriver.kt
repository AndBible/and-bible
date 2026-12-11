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
import androidx.annotation.VisibleForTesting
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import org.crosswire.common.util.KFiles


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
 * Closes every installed book's connection to [file], so the file can be moved or replaced where an open file cannot
 * be (Windows), and so no connection keeps reading a file renamed aside (#4293). The books stay registered: no
 * `bookRemoved` reaches the listeners, so the document's backup row (repository, cipher key) and running speech are
 * kept, and a book reopens [file] on its next read. Used as `release` of [publishModuleFile].
 */
fun releaseInstalledModuleFile(file: Path) {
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
