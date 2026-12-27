/*
 * Copyright (c) 2020-2022 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.BookFilter

/**
 * @author Martin Denham [mjdenham at gmail dot com]
 */
open class AcceptableBookTypeFilter : BookFilter {
    /*
     * (non-Javadoc)
     *
     * @see
     * org.crosswire.jsword.book.BookFilter#test(org.crosswire.jsword.book
     * .Book)
     */
    override fun test(book: Book): Boolean {
        val bookCategory = book.bookCategory
        return bookCategory == BookCategory.BIBLE || bookCategory == BookCategory.COMMENTARY || bookCategory == BookCategory.DICTIONARY || bookCategory == BookCategory.GENERAL_BOOK || bookCategory == BookCategory.MAPS || bookCategory == BookCategory.AND_BIBLE
    }
}

private const val MINIMUM_VERSION_KEY = "AndBibleMinimumVersion"

/**
 * Whether the app of build [versionNumber] supports this document: false only for an add-on whose conf asks for a newer
 * app, or whose minimum is not a number. [versionNumber] is read only when there is a minimum to compare with.
 */
fun Book.isSupportedByApp(versionNumber: () -> Long): Boolean {
    if (bookCategory != BookCategory.AND_BIBLE) return true
    val minimum = bookMetaData.getProperty(MINIMUM_VERSION_KEY) ?: return true
    return minimum.toLongOrNull()?.let { it <= versionNumber() } ?: false
}

/** The add-ons that the app of build [versionNumber] supports. */
class AndBibleAddonFilter(private val versionNumber: () -> Long) : BookFilter {
    /*
     * (non-Javadoc)
     *
     * @see
     * org.crosswire.jsword.book.BookFilter#test(org.crosswire.jsword.book
     * .Book)
     */
    override fun test(book: Book): Boolean {
        return book.bookCategory == BookCategory.AND_BIBLE && book.isSupportedByApp(versionNumber)
    }
}
