package net.bible.sharedui.app.ports

import java.lang.reflect.Proxy
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBackend
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBook
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraphService
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
import net.bible.sharedui.strings.keyed.StringTable
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookMetaData
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.NullBackend
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.*

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DocumentDialogsCoreTest {
    private val table = StringTable("en", { it }, { key, args -> key + args.joinToString() }, { n, _ -> n }, { emptyList() })
    private val dialogs = AppDialogController()
    private fun core() = DocumentDialogsCore(dialogs, { table })
    private fun book(metadataOverride: BookMetaData? = null, attempt: (String) -> Boolean = { false }): Book {
        val metadata = metadataOverride ?: Proxy.newProxyInstance(BookMetaData::class.java.classLoader, arrayOf(BookMetaData::class.java)) { _, m, args ->
            when (m.name) {
                "getProperty" -> mapOf("About" to "Description\\parSecond", "Version" to "1.2", "ShortPromo" to "Promo", "UnlockInfo" to "Key instructions")[args!![0]]
                "getValues" -> if (args!![0] == "History") listOf("first", "second") else null
                else -> error(m.name)
            }
        } as BookMetaData
        return Proxy.newProxyInstance(Book::class.java.classLoader, arrayOf(Book::class.java)) { _, m, args ->
            when (m.name) {
                "getName" -> "Test Bible"
                "getInitials" -> "TEST"
                "getBookMetaData" -> metadata
                "getUnlockKey" -> ""
                "unlock" -> attempt(args!![0] as String)
                else -> error(m.name)
            }
        } as Book
    }
    @Test fun aboutHtmlContainsMetadata() {
        val html = core().aboutHtml(book(), installed = null)
        assertContains(html, "<b>Test Bible</b>")
        assertContains(html, "Description<br>Second")
        assertContains(html, "second<br>first")
        assertContains(html, "Key instructions")
    }
    @Test fun aboutHtmlOfSwordBookShowsVersificationAndOsisId() {
        // Pins what iOS FeatureUITests.testDownloadAboutDialog asserted: "Versification: KJV" and "OSIS ID: <initials>".
        val swordBook = SwordBook(
            SwordBookMetaData("""
                [engKJV2006eb]
                Description=King James Version
                ModDrv=RawText
                Versification=KJV
                Lang=en
            """.trimIndent().encodeToByteArray(), "engKJV2006eb"),
            NullBackend(),
        )
        val html = core().aboutHtml(swordBook, installed = null)
        // The test table renders a key followed by its comma-joined arguments.
        assertContains(html, "module_about_versificationKJV")
        assertContains(html, "module_about_osisIdengKJV2006eb")
    }
    /** An add-on has no verses, so a versification says nothing about it (#3576). */
    @Test fun aboutHtmlOfAnAddonHasNoVersification() {
        val addon = SwordBook(
            SwordBookMetaData("""
                [TestStrongs]
                Description=Strong's numbers for a test Bible
                Category=And Bible
                ModDrv=RawGenBook
                Lang=en
            """.trimIndent().encodeToByteArray(), "TestStrongs"),
            NullBackend(),
        )
        val html = core().aboutHtml(addon, installed = null)
        assertFalse("module_about_versification" in html, html)
        assertContains(html, "module_about_osisIdTestStrongs")
    }
    /** [KnowledgeGraph.moduleInitials] comes from Koin, as in the app. */
    @Test fun theAboutOfTheKnowledgeGraphIsThatOfItsModuleWithTheLicence() = runTest {
        fun metadata(initials: String, more: String) =
            SwordBookMetaData("[$initials]\nDescription=Graph\nModDrv=RawGenBook\n$more\n".encodeToByteArray(), initials)
        val own = metadata("AndBibleKnowledgeGraph", "Version=1.0")
        val graph = KnowledgeGraphBook(own, KnowledgeGraphBackend(own))
        val addon = SwordBook(metadata("AboutTestGraph", "Version=0.2\nDistributionLicense=Creative Commons: BY-SA 4.0"), NullBackend())
        val core = core()
        val installed = object : KnowledgeGraph by KnowledgeGraphService(addons = { emptyList() }) {
            override val moduleInitials = "AboutTestGraph"
        }
        Books.installed().addBook(addon)
        startKoin { modules(module { single<KnowledgeGraph> { installed } }) }
        try {
            val about = async { core.showAbout(graph) }
            runCurrent()
            val shown = dialogs.pending.value!!
            val html = (shown.request as AppDialogRequest.Message).message
            assertContains(html, "Creative Commons: BY-SA 4.0")
            assertContains(html, "0.2", message = "the installed version")
            assertFalse("Public Domain" in html)
            dialogs.respond(shown.id, AppDialogResult.Ok)
            about.await()
            assertEquals(graph, core.describedBook(graph) { null }, "the module was removed meanwhile")
            assertEquals(addon, core.describedBook(addon) { "Other" }, "another book describes itself")
        } finally {
            stopKoin()
            Books.installed().removeBook(addon)
        }
    }
    @Test fun aboutHtmlSortsSwordHistoryByNumericVersionNewestFirst() {
        val metadata = SwordBookMetaData("""
            [KJVA]
            Description=King James Version with Apocrypha
            ModDrv=RawText
            Lang=en
            History_3.0.1=Latest corrections
            History_1.4=Earlier corrections
            History_2.3=Updated text
            History_1.2=Initial corrections
            History_1.9=Ninth update
            History_1.10=Tenth update
            History_2.3.9=Ninth patch
            History_2.3.10=Tenth patch
        """.trimIndent().encodeToByteArray(), "kjva.conf")

        val html = core().aboutHtml(book(metadata), installed = null)

        assertContains(html, listOf(
            "3.0.1 Latest corrections",
            "2.3.10 Tenth patch",
            "2.3.9 Ninth patch",
            "2.3 Updated text",
            "1.10 Tenth update",
            "1.9 Ninth update",
            "1.4 Earlier corrections",
            "1.2 Initial corrections",
        ).joinToString("<br>"))
    }
    @Test fun aboutHtmlKeepsHistoryWithNonNumericVersions() {
        val metadata = SwordBookMetaData("""
            [TEST]
            Description=Test Bible
            ModDrv=RawText
            Lang=en
            History_beta=Preview release
            History_1.0=First release
            History_1.0a=Letter suffix
            History_999999999999999=Oversized version
        """.trimIndent().encodeToByteArray(), "test.conf")

        val html = core().aboutHtml(book(metadata), installed = null)

        assertContains(html, "about_version_history<br>1.0 First release<br>")
        assertContains(html, "beta Preview release")
        assertContains(html, "1.0a Letter suffix")
        assertContains(html, "999999999999999 Oversized version")
    }
    @Test fun versionHistoryPutsUnparsableEntriesLastInReverseMetadataOrder() {
        // SWORD conf files list History oldest first, so reversing the metadata order shows the newest
        // first; that applies both to unparsable versions and to ties between equal versions.
        assertEquals(
            listOf("2.0 Second", "1.0 Later tie", "1.0 Earlier tie", "gamma Third", "beta Second", "alpha First"),
            sortedVersionHistory(listOf("alpha First", "1.0 Earlier tie", "beta Second", "2.0 Second", "1.0 Later tie", "gamma Third")),
        )
    }
    @Test fun versionHistoryWithOnlyUnparsableEntriesIsReversed() {
        assertEquals(listOf("second", "first"), sortedVersionHistory(listOf("first", "second")))
        assertEquals(emptyList<String>(), sortedVersionHistory(emptyList()))
    }
    @Test fun unlockLoopsUntilCorrectKeyAndStoresIt() = runTest {
        val attempts = mutableListOf<String>()
        var stored: String? = null
        val task = async { core().unlockDocument(book { attempts += it; it == "correct" }) { stored = it } }
        runCurrent()
        fun answer(value: AppDialogResult) = dialogs.respond(dialogs.pending.value!!.id, value)
        answer(AppDialogResult.Text("wrong")); runCurrent()
        assertIs<AppDialogRequest.Confirm>(dialogs.pending.value!!.request)
        answer(AppDialogResult.Ok); runCurrent()
        answer(AppDialogResult.Text("correct")); runCurrent()
        assertTrue(task.await()); assertEquals(listOf("wrong", "correct"), attempts); assertEquals("correct", stored)
    }
    @Test fun cancellingCoroutineWithdrawsUnlockAndNeverPersists() = runTest {
        var stored = false
        val task = async { core().unlockDocument(book()) { stored = true } }
        runCurrent()
        assertIs<AppDialogRequest.TextInput>(dialogs.pending.value!!.request)
        task.cancel(); runCurrent()
        assertTrue(task.isCancelled)
        assertNull(dialogs.pending.value)
        assertFalse(stored)
    }
    @Test fun upgradeRetainsWarningOrderAndButtons() = runTest {
        val task = async { core().confirmUpgrade() }
        runCurrent()
        val shown = dialogs.pending.value!!
        val request = shown.request as AppDialogRequest.Confirm
        assertEquals("update_document_question", request.title)
        assertEquals("bookmark_warning bookmark_warning2<br><br>bookmark_warning4", request.message)
        assertEquals("update_action", request.confirmText)
        assertEquals("cancel", request.dismissText)
        assertFalse(request.cancellable)
        dialogs.respond(shown.id, AppDialogResult.Ok)
        assertTrue(task.await())
    }
    @Test fun helpNoticePreservesBlocksAndLinks() {
        val request = core().helpNotice(listOf(DocumentDialogsCore.HelpItem("Title", "first\nsecond", net.bible.sharedcore.docs.DocsLink.WORKSPACES)), "Version 1")
        assertEquals(4, request.blocks.size)
        val html = (request.blocks[0] as AppDialogRequest.NoticeBlock.Html).html
        assertContains(html, "first<br>second")
        // #4159: one in-app help link replaces the video + manual pair.
        assertContains(html, "<a href=\"andbible-help:WORKSPACES\">help_in_user_guide</a>")
        assertFalse(html.contains("watch_tutorial_video"))
        assertIs<AppDialogRequest.NoticeBlock.IconLine>(request.blocks[2])
        // The sponsor link is the one shared constant, and its value is the shop Android opens.
        assertEquals("https://shop.andbible.org", net.bible.sharedcore.docs.SiteLinks.SHOP_URL)
        assertEquals("SourceRepository", net.bible.service.download.DownloadManager.REPOSITORY_KEY)
        assertEquals("<i>Version 1</i>", (request.blocks[3] as AppDialogRequest.NoticeBlock.Html).html)
    }
    @Test fun aHelpNoticeItemWithoutATopicHasNoLink() {
        val html = (core().helpNotice(listOf(DocumentDialogsCore.HelpItem("T", "x"))).blocks[0] as AppDialogRequest.NoticeBlock.Html).html
        assertFalse(html.contains("<a "))
    }
    @Test fun cancelUnlockLeavesTheBookLocked() = runTest {
        var stored = false
        val task = async { core().unlockDocument(book()) { stored = true } }
        runCurrent()
        dialogs.respond(dialogs.pending.value!!.id, AppDialogResult.Cancel); runCurrent()
        dialogs.respond(dialogs.pending.value!!.id, AppDialogResult.Cancel); runCurrent()
        assertFalse(task.await()); assertFalse(stored)
    }
    @Test fun failedTextRefreshKeepsLastValidUnlockRequest() = runTest {
        var broken = false
        val table = StringTable.of("en", { if (broken) error("Unavailable resource") else it }, { n, _ -> n }, { emptyList() })
        val core = DocumentDialogsCore(dialogs, { table }, live = true)
        val task = async { core.unlockDocument(book()) {} }
        runCurrent()
        val request = dialogs.pending.value!!.request as AppDialogRequest.Localized
        broken = true
        assertEquals("okay", (request.resolve() as AppDialogRequest.TextInput).confirmText)
        task.cancel(); runCurrent()
    }
    @Test fun localizedUnlockChangesLanguageWithoutLosingDraft() = runTest {
        var language = "en"
        val liveTable = { StringTable.of(language, { "$language:$it" }, { n, _ -> n }, { emptyList() }) }
        val core = DocumentDialogsCore(dialogs, liveTable, live = true)
        val task = async { core.unlockDocument(book()) {} }
        runCurrent()
        val shown = dialogs.pending.value!!
        val request = shown.request as AppDialogRequest.Localized
        assertEquals("en:okay", (request.resolve() as AppDialogRequest.TextInput).confirmText)
        dialogs.saveDraft(shown.id, "half typed key")
        language = "fi"
        assertEquals("fi:okay", (request.resolve() as AppDialogRequest.TextInput).confirmText)
        assertEquals("half typed key", dialogs.draft(shown.id))
        task.cancel(); runCurrent()
        assertNull(dialogs.pending.value)
    }
    @Test fun helpDialogLinksTheTopicInTheUserGuide() {
        val request = core().helpDialog("Help", "Blurb", net.bible.sharedcore.docs.DocsLink.AI_GETTING_STARTED)
        assertContains(request.message, "<a href=\"andbible-help:AI_GETTING_STARTED\">help_in_user_guide</a>")
        assertTrue(request.cancellable)
    }
}
