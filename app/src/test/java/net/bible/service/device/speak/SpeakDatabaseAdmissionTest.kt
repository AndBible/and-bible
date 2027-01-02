package net.bible.service.device.speak

import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.bible.android.control.page.OrdinalRange
import net.bible.android.control.speak.AdvancedSpeakSettings
import net.bible.android.control.speak.SPEAK_KEY
import net.bible.android.database.BookmarkDatabase
import net.bible.android.database.bookmarks.SPEAK_LABEL_ID
import net.bible.android.database.bookmarks.SpeakSettings
import net.bible.android.control.speak.save
import net.bible.android.database.mydocument.MyDocument
import net.bible.android.database.mydocument.MyDocumentContentType
import net.bible.android.database.mydocument.MyDocumentPage
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.HeldSqliteQuery
import net.bible.service.db.assertKeepsDatabasesOpen
import net.bible.service.db.reset
import net.bible.service.sword.BookAndKey
import net.bible.service.sword.SwordContentFacade
import net.bible.service.sword.mydocument.createMyDocumentBook
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.test.testAppSettings
import net.bible.test.testCoreStrings
import net.bible.test.testSwordContentFacade
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordGenBook
import org.crosswire.jsword.passage.DefaultLeafKeyList
import org.crosswire.jsword.passage.RangedPassage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Speech goes on while a restore, a reset or a sync closes the databases: its reads and writes keep them open (#4388, #4460). */
@RunWith(RobolectricTestRunner::class)
class SpeakDatabaseAdmissionTest : SpeakIntegrationTestBase() {
    private var registered: SwordGenBook? = null

    @After fun unregisterDocument() {
        registered?.let { Books.installed().removeBook(it) }
        SwordContentFacade.clearCaches()
    }

    private fun myDocument(): SwordGenBook = runBlocking {
        val dao = DatabaseContainer.instance.myDocumentDb.myDocumentDao()
        val document = MyDocument(name = "Held", initials = "MyDoc_Held")
        dao.insert(document)
        for (i in 0..1) dao.insertPageWithContent(
            MyDocumentPage(documentId = document.id, title = "Page $i", pageKey = "page_$i", contentType = MyDocumentContentType.MARKDOWN, orderNumber = i), "One. Two.",
        )
        createMyDocumentBook(document).also { Books.installed().addBook(it); registered = it }
    }

    private fun start(doc: SwordGenBook) = BookAndKey(DefaultLeafKeyList("page_0", "page_0"), doc, OrdinalRange(0))

    private fun provider(doc: SwordGenBook) = GeneralSpeakTextProvider(
        bookmarkControl, doc, fakePlatform, testAppSettings(), GlobalContext.get().get(), GlobalContext.get().get(),
        GlobalContext.get().get(), swordContentFacade = testSwordContentFacade(), strings = testCoreStrings(), traverser = GlobalContext.get().get(),
    ).apply { setupReading(start(doc)) }

    /** Each read goes to the database: the rendered text and the page list are cached otherwise. */
    private fun keepsTextOpen(sql: String = "FROM MyDocumentPageWithContent", read: suspend (GeneralSpeakTextProvider) -> Unit) {
        myDocument()
        val initials = registered!!.initials
        assertKeepsDatabasesOpen(Regex(sql, RegexOption.IGNORE_CASE)) {
            SwordContentFacade.evictBook(initials)
            read(provider(createMyDocumentBook(DatabaseContainer.instance.myDocumentDb.myDocumentDao().allDocuments().single { it.initials == initials })))
        }
    }

    @Test fun theStatusOfAMyDocumentKeepsTheDatabaseOpen() = keepsTextOpen { it.getStatusTexts() }
    @Test fun theSpokenTextOfAMyDocumentKeepsTheDatabaseOpen() = keepsTextOpen { it.getNextSpeakCommand("held") }
    @Test fun goingForwardInAMyDocumentKeepsTheDatabaseOpen() = keepsTextOpen { it.forward(SpeakSettings.RewindAmount.ONE_VERSE) }
    @Test fun goingBackInAMyDocumentKeepsTheDatabaseOpen() = keepsTextOpen { it.rewind(SpeakSettings.RewindAmount.ONE_VERSE) }
    @Test fun thePageListOfAMyDocumentKeepsTheDatabaseOpen() = keepsTextOpen("FROM MyDocumentPage WHERE documentId = \\? ORDER") { it.rewind(SpeakSettings.RewindAmount.SMART) }

    @Test fun theLanguageOfAMyDocumentPageKeepsTheDatabaseOpen() {
        val key = start(myDocument())
        val manager = GlobalContext.get().get<TextToSpeechServiceManager>()
        val read = TextToSpeechServiceManager::class.java.declaredMethods.single { it.name == "getMyDocumentPageLanguage" }.apply { isAccessible = true }
        assertKeepsDatabasesOpen(Regex("FROM MyDocumentPage WHERE documentId = \\? AND pageKey", RegexOption.IGNORE_CASE)) {
            kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { read.invoke(manager, key, it) }
        }
    }

    /**
     * The look for the bookmark, its save and its label are one use of the database. A file replaced in between took a
     * bookmark without its label with it, and the label was written for a bookmark that the new file does not have.
     */
    @Test fun aReplaceDoesNotComeBetweenTheSpeechBookmarkAndItsLabel() {
        GlobalContext.get().get<AdvancedSpeakSettings>().autoBookmark = true
        SpeakSettings().save()
        val verse = (book.getKey("Gen.1.1") as RangedPassage).getVerseAt(0)
        val launcher = GlobalContext.get().get<OrderedLauncher>()
        val provider = BibleSpeakTextProvider::class.java.let { type ->
            val manager = GlobalContext.get().get<TextToSpeechServiceManager>()
            TextToSpeechServiceManager::class.java.getDeclaredField("bibleSpeakTextProvider").apply { isAccessible = true }.get(manager).let(type::cast)
        }
        val before = File.createTempFile("before-the-replace", ".sqlite3")
        try {
            HeldSqliteQuery(Regex("INTO `?BibleBookmark`? ", RegexOption.IGNORE_CASE)).use { held ->
                DatabaseContainer.reset()
                runBlocking {
                    bookmarkControl.speakLabel()
                    provider.setupReading(book, verse)
                    held.arm()
                    provider.pause() // saves the bookmark
                    assertTrue("the bookmark was not saved", held.awaitHeld())
                    val file = File(DatabaseContainer.host.databasePath(BookmarkDatabase.dbFileName))
                    val replace = async(Dispatchers.IO) {
                        DatabaseContainer.replacingDatabases { token ->
                            DatabaseContainer.instance.closeForReplaceOwned(BookmarkDatabase.dbFileName, token)
                            file.copyTo(before, overwrite = true)
                            DatabaseContainer.resetOwned(token)
                        }
                    }
                    while (!DatabaseContainer.closingForTest && !replace.isCompleted) delay(5)
                    delay(100)
                    held.release()
                    withTimeout(30_000) { replace.await(); launcher.join(SPEAK_KEY) }
                }
            }
            val links = SQLiteDatabase.openDatabase(before.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                fun count(sql: String) = db.rawQuery(sql, null).use { it.moveToFirst(); it.getInt(0) }
                count("SELECT COUNT(*) FROM BibleBookmark") to count("SELECT COUNT(*) FROM BibleBookmarkToLabel")
            }
            assertEquals("the bookmark and its label", 1 to 1, links)
            assertEquals(SPEAK_LABEL_ID, runBlocking { bookmarkControl.speakBookmarkForVerse(verse)!!.labelIds?.singleOrNull() ?: bookmarkControl.labelsForBookmark(bookmarkControl.speakBookmarkForVerse(verse)!!).single().id })
        } finally { before.delete() }
    }
}
