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

package net.bible.android.control.page

import java.io.File
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.page.window.Window
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.versification.BibleTraverser
import net.bible.service.download.FakeBookFactory
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import okio.Path.Companion.toOkioPath
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBookPath
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.system.Versifications
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

/**
 * #4270: a commentary entry that covers a whole chapter (Calvin's Psalms) is stored as one text linked to every verse
 * of the chapter, without an `annotateRef`. The BibleView then tags the document with the verse it was loaded at
 * (Ps.33.5), and a later sync to another verse of the chapter does not replace it: the reloaded fragment is the same
 * text, so the window keeps the shown document. Each scroll report of the commentary then names Ps.33.5, and the page
 * must recognise it as the entry it is already in, or it moves to 33:5 and drags the synced Bible window back there.
 *
 * The fixture is a real on-disk RawCom commentary: Ps 33 one linked chapter entry; Ps 34:1 and 34:2 separate verse
 * entries; Ps 35:1 and 35:3 the same text with an empty 35:2 between them.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LinkedCommentaryEntryScrollTest {
    private val dir = Files.createTempDirectory("commentary-4270").toFile()
    private var savedPath: Array<okio.Path> = emptyArray()
    private lateinit var manager: CurrentPageManager
    private val kjv = Versifications.instance().getVersification("KJV")!!

    private fun ps(chapter: Int, verse: Int) = Verse(kjv, BibleBook.PS, chapter, verse)

    @BeforeTest fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val settings = Proxy.newProxyInstance(AppSettings::class.java.classLoader, arrayOf(AppSettings::class.java)) { _, method, args ->
            when (method.name) {
                "getString" -> args!![1]
                "getBoolean" -> args!![1]
                else -> error("Unexpected settings call: ${method.name}")
            }
        } as AppSettings
        val strings = Proxy.newProxyInstance(CoreStrings::class.java.classLoader, arrayOf(CoreStrings::class.java)) { _, method, _ ->
            method.name
        } as CoreStrings
        startKoin { modules(module {
            single<AppSettings> { settings }
            single<CoreStrings> { strings }
            single { FakeBookFactory(strings) }
        }) }
        writeCommentary()
        savedPath = SwordBookPath.getAugmentPath()
        SwordBookPath.setAugmentPath(arrayOf(dir.toOkioPath()))
        manager = CurrentPageManager(BibleTraverser(blank()), blank<BookmarkControl>(), blank<WindowControl>())
        manager.window = blank<Window>()
    }

    @AfterTest fun tearDown() {
        manager.destroy()
        Books.installed().getBook(COMMENTARY)?.let { Books.installed().removeBook(it) }
        SwordBookPath.setAugmentPath(savedPath)
        dir.deleteRecursively()
        stopKoin()
        Dispatchers.resetMain()
    }

    private val book: Book get() = checkNotNull(Books.installed().getBook(COMMENTARY)) { "$COMMENTARY not installed" }

    private fun commentaryPageAt(verse: Verse): CurrentCommentaryPage = manager.currentCommentary.apply {
        onlySetCurrentDocument(book)
        doSetKey(verse)
    }

    /**
     * The reported case: the commentary was loaded at Ps 33:5, the Bible window was scrolled to 33:1 and synced the
     * commentary page there; scrolling the commentary reports its document, still tagged Ps.33.5.
     */
    @Test fun scrollingAChapterLevelEntryLoadedAtAnotherVerseIsNotAMove() {
        val page = commentaryPageAt(ps(33, 5))
        page.doSetKey(ps(33, 1))

        assertFalse(page.updateKeyFromScrolledOsisRef("Ps.33.5"))
        assertEquals("Ps.33.1", page.key?.getOsisRef())
    }

    /** Every verse of the chapter entry is the same location, also verses after the one the document was loaded at. */
    @Test fun everyVerseOfTheChapterEntryIsTheSameLocation() {
        val page = commentaryPageAt(ps(33, 5))
        for (verse in listOf(1, 4, 6, 22)) {
            page.doSetKey(ps(33, verse))
            assertFalse(page.updateKeyFromScrolledOsisRef("Ps.33.5"), "page at Ps 33:$verse")
            assertEquals("Ps.33.$verse", page.key?.getOsisRef())
        }
    }

    /** Verse-level commentaries keep syncing: a report of another verse's own entry is a move. */
    @Test fun scrollingToAnotherVerseLevelEntryIsAMove() {
        val page = commentaryPageAt(ps(34, 2))

        assertTrue(page.updateKeyFromScrolledOsisRef("Ps.34.1"))
        assertEquals("Ps.34.1", page.key?.getOsisRef())
    }

    /** Scrolling on from the chapter entry into the next chapter's entry is a move, and back again too. */
    @Test fun scrollingBetweenTheChapterEntryAndAnotherEntryIsAMove() {
        val page = commentaryPageAt(ps(33, 22))

        assertTrue(page.updateKeyFromScrolledOsisRef("Ps.34.1"))
        assertEquals("Ps.34.1", page.key?.getOsisRef())
        assertTrue(page.updateKeyFromScrolledOsisRef("Ps.33.5"))
        assertEquals("Ps.33.5", page.key?.getOsisRef())
    }

    /** The same text on both sides of a verse without an entry is two entries, not one. */
    @Test fun equalTextSeparatedByAnEmptyVerseIsAnotherEntry() {
        val page = commentaryPageAt(ps(35, 3))

        assertTrue(page.updateKeyFromScrolledOsisRef("Ps.35.1"))
        assertEquals("Ps.35.1", page.key?.getOsisRef())
    }

    /** The scroll path compares raw entries: linked verses read equal, other entries, empty verses do not. */
    @Test fun swordWalkerIdentityIsTheRawLinkedEntry() {
        val walker = SwordCommentaryWalker(book as org.crosswire.jsword.book.basic.AbstractPassageBook, BibleTraverser(blank()))
        val first = walker.identity(ps(33, 1))
        assertTrue(first != null && first.contains("whole psalm"))
        assertEquals(first, walker.identity(ps(33, 22)))
        assertTrue(first != walker.identity(ps(34, 1)))
        assertEquals(null, walker.identity(ps(35, 2)))
    }

    /** A RawCom module: `ot` holds the entries, `ot.vss` one (offset, size) pair per OT ordinal; linked = same pair. */
    private fun writeCommentary() {
        File(dir, "mods.d").mkdirs()
        File(dir, "mods.d/${COMMENTARY.lowercase()}.conf").writeText(
            "[$COMMENTARY]\nDataPath=./modules/comments/rawcom/$COMMENTARY/\nModDrv=RawCom\nDescription=Test commentary\n" +
                "SourceType=OSIS\nLang=en\nVersification=KJV\nEncoding=UTF-8\n",
        )
        val data = File(dir, "modules/comments/rawcom/$COMMENTARY").apply { mkdirs() }
        fun otOrdinal(chapter: Int, verse: Int) = kjv.getTestamentOrdinal(kjv.getOrdinal(ps(chapter, verse)))
        val text = java.io.ByteArrayOutputStream()
        val entries = mutableMapOf<Int, Pair<Int, Int>>()
        fun add(content: String, ordinals: List<Int>) {
            val bytes = content.toByteArray()
            val at = text.size()
            text.write(bytes)
            ordinals.forEach { entries[it] = at to bytes.size }
        }
        add("<title>PSALM 33</title><p>Rejoice in the LORD, O ye righteous: the whole psalm at once.</p>",
            (1..kjv.getLastVerse(BibleBook.PS, 33)).map { otOrdinal(33, it) })
        add("<p>I will bless the LORD at all times.</p>", listOf(otOrdinal(34, 1)))
        add("<p>My soul shall make her boast in the LORD.</p>", listOf(otOrdinal(34, 2)))
        val repeated = "<p>Plead my cause, O LORD.</p>"
        add(repeated, listOf(otOrdinal(35, 1)))
        add(repeated, listOf(otOrdinal(35, 3)))
        val count = kjv.getTestamentOrdinal(kjv.getOrdinal(Verse(kjv, BibleBook.MAL, 4, 6))) + 1
        val vss = ByteBuffer.allocate(6 * count).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            val (offset, size) = entries[i] ?: (0 to 0)
            vss.putInt(offset).putShort(size.toShort())
        }
        File(data, "ot").writeBytes(text.toByteArray())
        File(data, "ot.vss").writeBytes(vss.array())
        File(data, "nt").writeBytes(ByteArray(0))
        File(data, "nt.vss").writeBytes(ByteArray(6))
    }

    /** These collaborators are not used by the scroll report handling under test. */
    private inline fun <reified T : Any> blank(): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(field.get(null), T::class.java) as T
    }

    private companion object {
        const val COMMENTARY = "Com4270"
    }
}
