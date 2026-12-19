package net.bible.android.control.page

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
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The FTS5 index analyses Japanese with mmseg, so a Japanese Bible must offer search like any other Bible. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class BibleSearchableTest {
    private lateinit var factory: FakeBookFactory
    private lateinit var manager: CurrentPageManager

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val settings = Proxy.newProxyInstance(AppSettings::class.java.classLoader, arrayOf(AppSettings::class.java)) { _, method, args ->
            if (method.name == "getString") args!![1] else error("Unexpected settings call: ${method.name}")
        } as AppSettings
        val strings = Proxy.newProxyInstance(CoreStrings::class.java.classLoader, arrayOf(CoreStrings::class.java)) { _, m, _ -> m.name } as CoreStrings
        factory = FakeBookFactory(strings)
        stopKoin() // a stale Koin left by another test in this JVM would make startKoin throw
        startKoin { modules(module {
            single<AppSettings> { settings }
            single { factory }
        }) }
        manager = CurrentPageManager(blank<BibleTraverser>(), blank<BookmarkControl>(), blank<WindowControl>())
        manager.window = blank<Window>()
    }

    @AfterTest
    fun tearDown() {
        if (::manager.isInitialized) manager.destroy()
        registered.forEach { Books.installed().removeBook(it) }
        stopKoin()
        Dispatchers.resetMain()
    }

    private val registered = mutableListOf<Book>()

    private fun bible(initials: String, lang: String): Book = factory.createFakeRepoBook(
        initials, "[$initials]\nDescription=$initials\nCategory=Biblical Texts\nVersification=KJV\nLang=$lang", "",
    ).also { Books.installed().addBook(it); registered += it }

    @Test
    fun japaneseBibleIsSearchable() {
        val book = bible("JapKougoTest", "ja")
        assertEquals("ja", book.language.code, "fixture must really be Japanese")
        manager.currentBible.onlySetCurrentDocument(book)
        val cd = manager.currentBible.currentDocument
        assertEquals("JapKougoTest", cd?.initials, "page must hold the fixture, got ${cd?.initials} lang=${cd?.language?.code}")
        assertTrue(manager.currentBible.isSearchable)
    }

    @Test
    fun englishBibleIsSearchable() {
        manager.currentBible.onlySetCurrentDocument(bible("EngTest", "en"))
        assertTrue(manager.currentBible.isSearchable)
    }

    @Test
    fun missingDocumentIsNotSearchable() {
        manager.currentBible.onlySetCurrentDocument(factory.giveDoesNotExist("GoneBible"))
        assertFalse(manager.currentBible.isSearchable)
    }

    private inline fun <reified T : Any> blank(): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(field.get(null), T::class.java) as T
    }
}
