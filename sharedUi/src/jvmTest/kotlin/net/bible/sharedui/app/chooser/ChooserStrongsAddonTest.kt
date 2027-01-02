package net.bible.sharedui.app.chooser

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import net.bible.android.control.document.DocumentControl
import net.bible.android.control.document.DocumentFileDeleter
import net.bible.android.control.download.DownloadControl
import net.bible.android.control.page.window.WindowControl
import net.bible.android.view.activity.navigation.DocRowMapper
import net.bible.service.download.FakeBookFactory
import net.bible.sharedcore.navigation.DocTypeFilter
import net.bible.sharedcore.navigation.DocumentSelectionController
import net.bible.sharedcore.navigation.DocumentSelectionDialog
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedui.app.HostShell
import net.bible.sharedui.strings.iosStrings
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.basic.AbstractBookDriver
import org.crosswire.jsword.book.sword.NullBackend
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.book.sword.SwordBookMetaData
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Strong's add-ons in Choose Document, and their deletion with the Bible (#3576). */
@OptIn(ExperimentalCoroutinesApi::class)
class ChooserStrongsAddonTest {
    private val installed get() = Books.installed()
    private var previous = emptyList<Book>()
    private val deleted = mutableListOf<String>()
    private val shownAbout = mutableListOf<String>()

    private inline fun <reified T : Any> stub(crossinline answer: (String, Array<out Any?>) -> Any? = { _, _ -> null }): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, args ->
            answer(m.name, args ?: emptyArray()) ?: when (m.returnType) {
                String::class.java -> args?.getOrNull(1) as? String ?: ""
                java.lang.Boolean.TYPE -> args?.getOrNull(1) as? Boolean ?: false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 1000L
                else -> null
            }
        } as T

    private val driver = object : AbstractBookDriver() {
        override fun getDriverName() = "test"
        override fun getBooks(): Array<Book> = emptyArray()
        override fun isDeletable(dead: Book) = true
    }

    private fun book(initials: String, vararg conf: String): Book = SwordBook(
        SwordBookMetaData(
            (listOf("[$initials]", "Description=Name of $initials", "Lang=en", "Version=1.0") + conf).joinToString("\n").encodeToByteArray(),
            initials,
        ).also { it.setDriver(driver) },
        NullBackend(),
    ).also { installed.addBook(it) }

    private fun bible(initials: String) = book(initials, "ModDrv=RawText", "Versification=KJV")
    private fun addon(initials: String, target: String) =
        book(initials, "ModDrv=RawGenBook", "Category=And Bible", "AndBibleStrongsFor=$target")
    private fun font(initials: String) = book(initials, "ModDrv=RawGenBook", "Category=And Bible")

    @BeforeTest fun start() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        org.koin.core.context.startKoin { modules(org.koin.dsl.module {
            single<net.bible.sharedlogic.platform.PlatformLocales> { net.bible.sharedlogic.platform.desktop.DesktopPlatformLocales { "en" } }
        }) }
        previous = installed.getBooks().toList()
        previous.forEach { installed.removeBook(it) }
    }

    @AfterTest fun stop() {
        installed.getBooks().toList().forEach { installed.removeBook(it) }
        previous.forEach { installed.addBook(it) }
        org.koin.core.context.stopKoin()
        Dispatchers.resetMain()
    }

    private val control = DocumentControl(
        FakeBookFactory(stub()), WindowControl(), stub(), stub(), stub(),
        AppCoroutineScope(Job() + Dispatchers.Unconfined),
        deleteFiles = DocumentFileDeleter { deleted += it.initials; installed.removeBook(it) },
        backupDaoProvider = { stub() }, enableManualInstallFolder = {},
    )

    private fun chooser(): DocumentSelectionController {
        val downloads = DownloadControl(stub(), stub(), stub())
        val shell = stub<HostShell> { name, _ -> if (name == "getHostScope") CoroutineScope(Job() + Dispatchers.Unconfined) else null }
        val host = ChooserHost(
            shell, iosStrings("en"), { stub() },
            stub { name, args -> if (name == "showAbout") { shownAbout += args[0] as String; Unit } else null },
            stub { name, args ->
                @Suppress("UNCHECKED_CAST")
                if (name == "docRows") (args[0] as List<Book>).let { books -> DocRowMapper(downloads, books).let { m -> books.map(m::toDocRow) } } else null
            },
            { _, _, _ -> }, { error("unused") }, { control }, { downloads }, { FakeBookFactory(stub()) }, { stub() }, { stub() },
        )
        val controller = ChooserHost::class.java.declaredMethods.single { it.name == "chooseDocumentControllerFor" }
            .apply { isAccessible = true }.invoke(host, DocTypeFilter.ALL, { _: Any -> error("nothing is opened") }) as DocumentSelectionController
        val books = installed.getBooks()
        ChooserHost::class.java.getDeclaredField("chooseDocumentSession").apply { isAccessible = true }.get(host).let { session ->
            session.javaClass.getDeclaredField("booksById").apply { isAccessible = true }.set(session, books.associateBy { it.initials })
        }
        val mapper = DocRowMapper(downloads, books)
        controller.setDocuments(books.map(mapper::toDocRow))
        return controller
    }

    private fun DocumentSelectionController.keys() = displayed.value.map { it.listKey }.toSet()

    @Test fun theAddonIsASubRowOfItsBibleAndOpensItsAbout() {
        bible("Oak"); bible("Elm"); addon("OakStrongs", "oak"); font("Font")
        val c = chooser()
        assertEquals(setOf("Oak", "Oak>OakStrongs", "Elm"), c.keys())
        assertEquals(2, c.resultCount.value)
        c.select("OakStrongs", parentDocId = "Oak")
        assertEquals(listOf("OakStrongs"), shownAbout)
        c.setTypeFilter(DocTypeFilter.ADDON)
        assertEquals(setOf("Font"), c.keys())
    }

    @Test fun anAddonWithoutItsBibleIsAnOrdinaryAddon() {
        bible("Elm"); addon("OakStrongs", "Oak")
        val c = chooser()
        assertEquals(setOf("Elm"), c.keys())
        c.setTypeFilter(DocTypeFilter.ADDON)
        assertEquals(setOf("OakStrongs"), c.keys())
    }

    /** The answer to a question asked just before. */
    private suspend fun delete(documents: List<Book?>) = control.deleteDocuments(documents, control.withStrongsAddons(documents.filterNotNull()))

    private fun DocumentSelectionController.askToDelete(vararg ids: String): String {
        enterSelection()
        ids.forEach { toggle(it) }
        delete()
        return (dialog.value as DocumentSelectionDialog.ConfirmDelete).message
    }

    @Test fun deletingABibleNamesAndDeletesItsAddons() {
        bible("Oak"); bible("Elm"); addon("OakStrongs", "OAK"); addon("OakOther", "Oak"); addon("ElmStrongs", "Elm"); font("Font")
        val c = chooser()
        assertEquals("Delete these documents?\n\nName of Oak\nName of OakOther\nName of OakStrongs", c.askToDelete("Oak").sorted())
        runBlocking { delete(listOf(installed.getBook("Oak"))) }
        assertEquals("Oak", deleted.first(), "the Bible goes first")
        assertEquals(setOf("Oak", "OakOther", "OakStrongs"), deleted.toSet())
        assertEquals(3, deleted.size)
    }

    /** Its download ended, or a sync brought it, after the question had named what goes. */
    @Test fun anAddonInstalledWhileTheQuestionWasOpenIsNotDeleted() {
        bible("Oak"); bible("Elm"); addon("OakStrongs", "Oak")
        val c = chooser()
        assertEquals("Delete these documents?\n\nName of Oak\nName of OakStrongs", c.askToDelete("Oak"))
        addon("OakOther", "Oak")
        c.confirmDialog()
        assertEquals(listOf("Oak", "OakStrongs"), deleted)
    }

    /** The names after the first in alphabetical order: which add-on comes first is not promised. */
    private fun String.sorted() = lines().let { (it.take(3) + it.drop(3).sorted()).joinToString("\n") }

    @Test fun aSelectedAddonAndItsBibleAreNamedAndDeletedOnce() {
        for (order in listOf(listOf("Oak", "OakStrongs"), listOf("OakStrongs", "Oak"))) {
            deleted.clear()
            bible("Oak"); bible("Elm"); addon("OakStrongs", "Oak")
            val message = chooser().askToDelete(*order.toTypedArray())
            assertEquals(listOf("Name of Oak", "Name of OakStrongs"), message.lines().drop(2).sorted(), "$order")
            val result = runBlocking { delete(order.map { installed.getBook(it) }) }
            assertEquals(order, deleted)
            assertEquals(false, result.skipped, "$order")
        }
    }

    @Test fun deletingOnlyTheAddonAsksAsBefore() {
        bible("Oak"); addon("OakStrongs", "Oak")
        assertEquals("Delete Name of OakStrongs?", chooser().askToDelete("OakStrongs"))
        runBlocking { delete(listOf(installed.getBook("OakStrongs"))) }
        assertEquals(listOf("OakStrongs"), deleted)
    }

    @Test fun theAddonOfTheLastBibleStaysUnlessItWasSelectedItself() {
        bible("Oak"); addon("OakStrongs", "Oak")
        assertEquals(true, runBlocking { delete(listOf(installed.getBook("Oak"))) }.skipped)
        assertEquals(emptyList(), deleted)
        runBlocking { delete(listOf(installed.getBook("Oak"), installed.getBook("OakStrongs"))) }
        assertEquals(listOf("OakStrongs"), deleted)
    }

    /** Deleting one of two Bibles makes the other one the last. */
    @Test fun ofTwoSelectedBiblesTheOneThatStaysKeepsItsAddon() {
        bible("Oak"); bible("Elm"); addon("OakStrongs", "Oak"); addon("ElmStrongs", "Elm")
        runBlocking { delete(listOf(installed.getBook("Oak"), installed.getBook("Elm"))) }
        assertEquals(listOf("Oak", "OakStrongs"), deleted)
    }

    @Test fun anotherDocumentWithTheInitialsOfTheTargetDeletesNoAddon() {
        bible("Elm"); book("Oak", "ModDrv=RawCom", "Versification=KJV"); addon("OakStrongs", "Oak")
        assertEquals(BookCategory.COMMENTARY, installed.getBook("Oak")!!.bookCategory)
        runBlocking { delete(listOf(installed.getBook("Oak"))) }
        assertEquals(listOf("Oak"), deleted)
    }
}
