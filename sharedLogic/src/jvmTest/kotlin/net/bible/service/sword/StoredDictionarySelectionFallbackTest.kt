/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

import net.bible.service.download.FakeBookFactory
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBookDriver
import org.crosswire.jsword.book.sword.SwordBookMetaDataJvm
import java.io.File
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * #4253: the stored Strong's Greek/Hebrew and Robinson selection names a dictionary that was deleted. The
 * selection must then fall back to the other installed dictionaries of that kind, as if nothing was stored.
 */
class StoredDictionarySelectionFallbackTest {
    private val root = java.nio.file.Files.createTempDirectory("dict-fallback").toFile()
    private val registered = mutableListOf<String>()

    @AfterTest
    fun cleanUp() {
        registered.forEach { id -> Books.installed().getBooks().filter { it.initials == id }.forEach { Books.installed().removeBook(it) } }
        root.deleteRecursively()
    }

    private fun install(initials: String, feature: String): Book {
        val dir = File(root, "modules/$initials").apply { mkdirs() }
        File(dir, "test.dat").writeText("x")
        File(dir, "test.idx").writeText("x")
        val conf = File(root, "mods.d/$initials.conf").apply {
            parentFile.mkdirs()
            writeText("[$initials]\nDataPath=./modules/$initials/test\nModDrv=RawLD\nEncoding=UTF-8\nDescription=$initials\nFeature=$feature\n")
        }
        SwordBookDriver.registerNewBook(
            SwordBookMetaDataJvm.create(conf, root.toURI()).apply { setDriver(SwordBookDriver.instance()) })
        registered += initials
        return Books.installed().getBook(initials)!!
    }

    private fun settings(key: String, stored: Set<String>) =
        Proxy.newProxyInstance(AppSettings::class.java.classLoader, arrayOf(AppSettings::class.java)) { _, method, args ->
            check(method.name == "getStringSet") { "Unexpected settings call: ${method.name}" }
            if (args!![0] == key) stored else emptySet<String>()
        } as AppSettings

    private val factory = FakeBookFactory(
        Proxy.newProxyInstance(CoreStrings::class.java.classLoader, arrayOf(CoreStrings::class.java)) { _, m, _ -> m.name } as CoreStrings)

    // The machine's ~/.sword may hold real dictionaries of the kind, so fallback is asserted as inclusion.
    private fun ids(books: List<Book>) = books.map { it.initials }.toSet()

    @Test
    fun greekDefinitionsFallBackWhenStoredDictionaryIsGone() {
        install("T4253Alt", "GreekDef")
        val s = settings("strongs_greek_dictionary", setOf("T4253Deleted"))
        assertContains(ids(SwordDocumentFacade.defaultStrongsGreekDictionary(factory, s)), "T4253Alt")
    }

    @Test
    fun hebrewDefinitionsFallBackWhenStoredDictionaryIsGone() {
        install("T4253AltHeb", "HebrewDef")
        val s = settings("strongs_hebrew_dictionary", setOf("T4253Deleted"))
        assertContains(ids(SwordDocumentFacade.defaultStrongsHebrewDictionary(factory, s)), "T4253AltHeb")
    }

    @Test
    fun robinsonFallsBackWhenStoredDictionaryIsGone() {
        install("T4253AltRob", "GreekParse")
        val s = settings("robinson_greek_morphology", setOf("T4253Deleted"))
        assertContains(ids(SwordDocumentFacade.defaultRobinsonGreekMorphology(factory, s)), "T4253AltRob")
    }

    @Test
    fun storedSelectionStillWinsWhenItResolves() {
        install("T4253Chosen", "GreekDef")
        install("T4253Other", "GreekDef")
        val s = settings("strongs_greek_dictionary", setOf("T4253Chosen", "T4253Deleted"))
        assertEquals(setOf("T4253Chosen"), ids(SwordDocumentFacade.defaultStrongsGreekDictionary(factory, s)))
    }

    @Test
    fun emptyStoredSelectionResolvesToAllInstalledDictionaries() {
        install("T4253EmptyA", "GreekDef")
        val s = settings("strongs_greek_dictionary", emptySet())
        assertContains(ids(SwordDocumentFacade.defaultStrongsGreekDictionary(factory, s)), "T4253EmptyA")
    }
}
