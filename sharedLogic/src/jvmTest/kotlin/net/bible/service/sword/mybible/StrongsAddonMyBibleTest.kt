package net.bible.service.sword.mybible

import androidx.sqlite.execSQL
import fi.sykero.kdom.output.XMLOutputter
import net.bible.service.db.openSqlite
import net.bible.service.sword.SwordContentFacade
import net.bible.sharedcore.platform.AppDirectories
import net.bible.sharedlogic.addons.StrongsAddonProvider
import net.bible.sharedlogic.platform.ReadOnlyModuleDbOpener
import net.bible.sharedlogic.platform.StrongsAddonRef
import net.bible.sharedlogic.platform.host.HostReadOnlyModuleDbOpener
import okio.Path.Companion.toPath
import org.crosswire.common.activate.Activator
import org.crosswire.jsword.book.BookData
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.FeatureType
import org.crosswire.jsword.book.OSISUtil
import org.crosswire.jsword.book.strongs.StrongsOverlays
import org.crosswire.jsword.book.strongs.verseCheck
import org.crosswire.jsword.book.sword.SwordBook
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A Strong's add-on that names a MyBible module. Nobody has to support this, but it must do no harm: a verse gets the
 * numbers made for its wording, its text stays the same, and a module with numbers of its own keeps those alone.
 */
class StrongsAddonMyBibleTest {
    private val words = listOf("Koira", "juoksi", "kotiin")

    @Test fun aModuleWithoutNumbersGetsThoseOfTheAddon() = withBible(ownNumbers = false) { book ->
        assertTrue(book.hasFeature(FeatureType.STRONGS_NUMBERS))
        val tagged = xml(book, "Gen.1.1")
        assertContains(tagged, "<w lemma=\"strong:H03611\">Koira</w>")
        assertFalse("<w" in xml(book, "Gen.1.2"), "another wording")
        val text = text(book)
        StrongsOverlays.provider = null
        assertEquals(text(book), text)
        assertEquals(tagged.replace(Regex("</?w\\b[^>]*>"), ""), xml(book, "Gen.1.1"))
    }

    @Test fun aModuleWithNumbersOfItsOwnIsUntouched() = withBible(ownNumbers = true) { book ->
        val withAddon = xml(book, "Gen.1.1")
        assertFalse("H03611" in withAddon)
        StrongsOverlays.provider = null
        assertEquals(xml(book, "Gen.1.1"), withAddon)
    }

    private fun xml(book: SwordBook, key: String): String =
        XMLOutputter().outputString(BookData(book, book.getKey(key)).getOsisFragment(false))

    private fun text(book: SwordBook): String =
        OSISUtil.getCanonicalText(BookData(book, book.getKey("Gen.1.1")).getOsisFragment(false))

    private fun withBible(ownNumbers: Boolean, check: (SwordBook) -> Unit) {
        val root = Files.createTempDirectory("strongs-mybible").toFile()
        val savedProvider = StrongsOverlays.provider
        var book: SwordBook? = null
        val dirs = object : AppDirectories {
            override val internalFilesDir = root.resolve("internal").path.toPath()
            override val modulesDir = root.path.toPath()
            override val manualInstallDir = modulesDir
            override val manualInstallDir2 = modulesDir
            override val manualReadingPlanDir = modulesDir
        }
        startKoin { modules(module {
            single<AppDirectories> { dirs }
            single<ReadOnlyModuleDbOpener> { HostReadOnlyModuleDbOpener() }
        }) }
        try {
            val file = root.resolve("StrongsFixture.SQLite3")
            openSqlite(file.path).use { db ->
                db.execSQL("CREATE TABLE info (name TEXT, value TEXT)")
                db.execSQL("INSERT INTO info VALUES ('description', 'Fixture'), ('language', 'fi'), ('strong_numbers', '$ownNumbers')")
                db.execSQL("CREATE TABLE verses (book_number INTEGER, chapter INTEGER, verse INTEGER, text TEXT, PRIMARY KEY (book_number, chapter, verse))")
                val first = if (ownNumbers) "Koira<S>3611</S> juoksi kotiin." else "Koira juoksi kotiin."
                db.execSQL("INSERT INTO verses VALUES (10, 1, 1, '$first'), (10, 1, 2, 'Kissa nukkui.')")
            }
            val addon = root.resolve("strongs.sqlite3")
            openSqlite(addon.path).use { db ->
                db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
                db.execSQL("INSERT INTO meta VALUES ('format', '1')")
                db.execSQL("CREATE TABLE verse (osisId TEXT PRIMARY KEY, chk INTEGER NOT NULL, tags TEXT NOT NULL) WITHOUT ROWID")
                for (verse in 1..2) db.execSQL("INSERT INTO verse VALUES ('Gen.1.$verse', ${verseCheck(words)}, '0=H3611')")
            }
            addMyBibleBook(file.path.toPath())
            val initials = "MyBible-StrongsFixture"
            book = Books.installed().getBook(initials) as SwordBook
            StrongsOverlays.provider = StrongsAddonProvider({ listOf(StrongsAddonRef("Addon", initials, "1.0", addon.path.toPath())) })
            check(book)
        } finally {
            StrongsOverlays.provider = savedProvider
            book?.let {
                SwordContentFacade.evictBook(it.initials)
                Books.installed().removeBook(it)
                Activator.deactivate(it)
                (it.backend as SqliteBackend).state.close()
            }
            stopKoin()
            root.deleteRecursively()
        }
    }
}
