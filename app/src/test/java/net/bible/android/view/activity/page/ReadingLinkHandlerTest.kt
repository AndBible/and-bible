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

package net.bible.android.view.activity.page

import net.bible.sharedlogic.knowledgegraph.KnowledgeGraphService
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import net.bible.sharedlogic.knowledgegraph.KgAvailability
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.dsl.module
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import com.nhaarman.mockitokotlin2.mock
import com.nhaarman.mockitokotlin2.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.bookmark.BookmarkControl
import net.bible.android.control.link.LinkControl
import net.bible.android.control.link.LinkPlatform
import net.bible.android.control.page.MultiFragmentDocument
import net.bible.android.control.page.window.Window
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.page.window.WindowRepository
import net.bible.android.control.search.SearchControl
import net.bible.android.control.link.WindowMode
import net.bible.service.download.FakeBookFactory
import net.bible.service.sword.BookAndKey
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookManager
import net.bible.service.history.HistoryItem
import net.bible.service.history.HistoryManager
import net.bible.service.history.HistoryPlatform
import net.bible.service.sword.BookAndKeyList
import net.bible.service.sword.BookAndKeySerialized
import net.bible.service.sword.StrongsUncertain
import net.bible.sharedcore.platform.UserNotifier
import net.bible.test.KoinFactorySnapshot
import net.bible.test.testAppSettings
import net.bible.test.testCoreStrings
import net.bible.service.download.doesNotExist
import org.crosswire.jsword.book.FeatureType
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import net.bible.sharedlogic.knowledgegraph.KgAvailability
import net.bible.sharedlogic.knowledgegraph.KgWordResult
import net.bible.sharedlogic.knowledgegraph.KgWordTap
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import net.bible.sharedlogic.knowledgegraph.knowledgeGraphReadLimit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import org.robolectric.Shadows.shadowOf
import org.crosswire.jsword.book.sword.SwordBookDriver
import org.crosswire.jsword.book.sword.SwordBookMetaDataJvm
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.passage.Verse
import org.crosswire.jsword.versification.BibleBook
import org.crosswire.jsword.versification.system.Versifications
import org.koin.core.context.GlobalContext
import org.mockito.Mockito
import net.bible.android.control.page.CurrentPage
import net.bible.android.database.IdType
import net.bible.android.database.bookmarks.BookmarkEntities
import net.bible.sharedcore.bibleview.BibleViewJsChannel
import net.bible.sharedcore.bibleview.JsHost
import net.bible.sharedui.reading.bridge.ReadingNavigator
import net.bible.sharedui.reading.bridge.ReadingWindowSurface
import net.bible.sharedui.reading.session.BibleWindowSession
import net.bible.sharedui.reading.session.ReadingLinkHandler
import net.bible.test.DatabaseResetter
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [ReadingLinkHandler] on a bare [BibleWindowSession] with a mocked [LinkControl] and a recording navigator. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class ReadingLinkHandlerTest {
    private class RecordingNavigator : ReadingNavigator {
        val downloadSearches = mutableListOf<String?>()
        val webLinks = mutableListOf<String>()
        override fun openDownloads(addons: Boolean) = error("unexpected")
        override fun openDownloadSearch(initials: String?) { downloadSearches += initials }
        override fun openReadingProgress(tab: Int) = error("unexpected")
        override fun openReadingProgressSettings() = error("unexpected")
        override fun openHelp() = error("unexpected")
        override fun openWorkspaceSelector() = error("unexpected")
        override fun openChooseDocument(type: String?) = error("unexpected")
        override fun openSearch(document: Book?) = error("unexpected")
        override fun openPromptEditor(promptId: String) = error("unexpected")
        override fun openExternalUrl(url: String) = error("unexpected")
        override fun openWebLink(url: String) { webLinks += url }
        override fun startKeyChooser(page: CurrentPage) = error("unexpected")
        override suspend fun assignLabels(
            bookmark: BookmarkEntities.BaseBookmarkWithNotes,
            labelIds: List<IdType>,
        ): List<IdType>? = error("unexpected")
    }

    private val navigator = RecordingNavigator()
    private val windowControl = WindowControl()
    private lateinit var repo: WindowRepository
    private lateinit var fakeBooks: FakeBookFactory
    private lateinit var linkControl: LinkControl
    private lateinit var linkPlatform: LinkPlatform
    private lateinit var hostScope: CoroutineScope
    private lateinit var handler: ReadingLinkHandler
    private var epubOpened = 0

    private lateinit var knowledgeGraphBinding: KoinFactorySnapshot
    private val readLimit = knowledgeGraphReadLimit

    @Before fun setUp() {
        // The host can be slow.
        knowledgeGraphReadLimit = 1.minutes
        repo = net.bible.test.testWindowRepository()
        windowControl.windowRepository = repo
        repo.initializeAtEdge()
        val kjv = Books.installed().getBook("KJV") as SwordBook
        val verse = Verse(Versifications.instance().getVersification("KJV"), BibleBook.GEN, 1, 1)
        repo.activeWindow.pageManager.currentBible.setCurrentDocumentAndKey(kjv, verse)
        val notifier = object : UserNotifier {
            override fun showInfo(message: String, long: Boolean) {}
            override fun showError(message: String, cause: Throwable?) {}
        }
        fakeBooks = FakeBookFactory(testCoreStrings())
        linkPlatform = Mockito.mock(LinkPlatform::class.java)
        linkControl = LinkControl(fakeBooks, windowControl, GlobalContext.get().get<BookmarkControl>(),
            GlobalContext.get().get<SearchControl>(), testAppSettings(), notifier, testCoreStrings(), linkPlatform)
        // Show links in the active window so the effect is observable on it.
        linkControl.windowMode = WindowMode.WINDOW_MODE_THIS
        // Knowledge graph links open only while there is a graph.
        knowledgeGraphBinding = KoinFactorySnapshot.of<KnowledgeGraph>()
        val graph = GlobalContext.get().get<KnowledgeGraphService>()
        GlobalContext.get().loadModules(listOf(module { single<KnowledgeGraph> {
            object : KnowledgeGraph by graph {
                override val availability = MutableStateFlow<KgAvailability>(KgAvailability.Available(emptySet(), emptySet(), "test"))
            }
        } }))
        hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val session = BibleWindowSession(
            repo.activeWindow, BibleViewJsChannel(mock<JsHost>()) {}, { hostScope },
            mock<ReadingWindowSurface>(), navigator,
            windowControlProvider = { windowControl },
            linkControlProvider = { linkControl },
        )
        // The page shows the window's admitted document (what documentShown after a clear_document reports).
        session.admission.admitCurrentForTest(1, shown = true)
        this.session = session
        handler = ReadingLinkHandler(session) { _, _, _, _ -> epubOpened++ }
    }

    private lateinit var session: BibleWindowSession

    @After fun tearDown() {
        knowledgeGraphReadLimit = readLimit
        hostScope.cancel()
        knowledgeGraphBinding.restore()
        DatabaseResetter.resetDatabase(repo.scope, hostScope)
    }

    private val shownDocument get() = repo.activeWindow.pageManager.currentPage.currentDocument
    private val shownKey get() = repo.activeWindow.pageManager.currentPage.key

    @Test fun referenceWithoutOsisIsNotHandled() {
        val documentBefore = shownDocument
        val keyBefore = shownKey
        assertFalse(handler.handle("osis://?v11n=KJV"))
        assertFalse(handler.handle("osis://"))
        assertEquals(documentBefore, shownDocument)
        assertEquals(keyBefore, shownKey)
    }

    @Test fun malformedKnownLinksAreNotHandledInsteadOfThrowing() {
        assertFalse(handler.handle("multi://"))
        assertFalse(handler.handle("ab-w://"))
        assertFalse(handler.handle("my-notes://?v11n=KJV"))
        assertFalse(handler.handle("my-notes://?ordinal=x&v11n=KJV"))
        assertFalse(handler.handle("epub-ref://?book=X"))
        assertFalse(handler.handle("journal://?entryId=1"))
        assertFalse(handler.handle("ab-find-all://?type=g"))
        assertFalse(handler.handle("ab-find-all://?name=G1"))
    }

    @Test fun unknownSchemeIsNotHandled() {
        assertFalse(handler.handle("mailto:someone@example.org"))
        assertFalse(handler.handle("no scheme at all"))
    }

    @Test fun epubLinkForNonEpubBookIsNotHandled() {
        assertNotNull("test modules must provide KJV", Books.installed().getBook("KJV"))
        assertFalse(handler.handle("epub-ref://?book=KJV&toKey=ch1&toId="))
        assertFalse(handler.handle("epub-ref://?book=NoSuchBook&toKey=ch1&toId="))
        assertEquals(0, epubOpened)
    }

    @Test fun knowledgeGraphLinkOpensItsPage() {
        assertTrue(handler.handle("ab-kg://open?key=entity%2Fperson%3Aalef"))
        assertEquals("entity/person:alef", shownKey?.getOsisRef())
        assertEquals(KnowledgeGraphBookManager.INITIALS, shownDocument?.initials)
    }

    @Test fun malformedOrMissingKnowledgeGraphKeyOpensStart() {
        assertTrue(handler.handle("ab-kg://open?key=nonsense"))
        assertEquals("start", shownKey?.getOsisRef())
        assertTrue(handler.handle("ab-kg://open?key=entity%2Fperson%3Aalef"))
        assertTrue(handler.handle("ab-kg://open"))
        assertEquals("start", shownKey?.getOsisRef())
    }

    /** The text is what `kgLink` of bibleview-js writes for this key (`knowledge-graph.spec.js` has the same pair). */
    @Test fun knowledgeGraphLinkAsThePageWritesItKeepsTheKey() {
        val link = "ab-kg://open?key=entity%2Fperson%3Aa%2Fb%20%26c%2Bd%25e%20%22q%22%20'(x)!*%20%C3%BC%20%CE%91%CE%B2%20%23f"
        assertTrue(handler.handle(link))
        assertEquals("entity/person:a/b &c+d%e \"q\" '(x)!* ü Αβ #f", shownKey?.getOsisRef())
    }

    @Test fun downloadSchemeOpensDownloadSearch() {
        assertTrue(handler.handle("download://?initials=KJV"))
        assertEquals(listOf<String?>("KJV"), navigator.downloadSearches)
    }

    @Test fun multiReferenceOpensTheReferenceOverlay() {
        assertTrue(handler.handle("multi://?osis=John.3.16&osis=Rom.5.8&v11n=KJV"))
        assertEquals(fakeBooks.multiDocument, shownDocument)
        val key = shownKey as BookAndKeyList
        // OSIS refs, not getName(): names follow the process-global BookName flag, which other code flips to short names
        // under bookNameMonitor (e.g. a BookAndKeyList title built on another thread), so an unguarded read races.
        assertEquals(listOf("John.3.16", "Rom.5.8"), key.map { (it as BookAndKey).key.getOsisRef() })
    }

    @Test fun multiReferenceTitleIsAbbreviatedCompleteAndDeduplicated() {
        assertTrue(handler.handle("multi://?osis=Eccl.7.29&osis=Gen.1.26&osis=Gen.1.26&v11n=KJV"))
        val key = shownKey as BookAndKeyList
        assertEquals("Ecc 7:29, Gen 1:26", key.getName())
        assertEquals(listOf("Eccl.7.29", "Gen.1.26", "Gen.1.26"),
            key.map { (it as BookAndKey).key.getOsisRef() })
    }

    private val shownEntries get() = (shownKey as BookAndKeyList).map { it as BookAndKey }

    /** Follows [url] from a page that shows the window's current document, as after a load: a stale page's link is swallowed. */
    private fun follow(url: String): Boolean {
        session.admission.admitCurrentForTest(1, shown = true)
        return handler.handle(url)
    }

    /**
     * Installs a dictionary with the index of OSHM: keys in capitals, so two codes can have the same one, and the exact code
     * in each entry. A test runs [block] with it alone, also where the real OSHM is installed.
     */
    private fun withHebrewMorphology(vararg codes: String, block: () -> Unit) {
        val others = Books.installed().getBooks().filter { it.hasFeature(FeatureType.HEBREW_PARSE) }
        others.forEach { Books.installed().removeBook(it) }
        val root = Files.createTempDirectory("oshm").toFile()
        try {
            if (codes.isNotEmpty()) {
                val dir = File(root, "modules/lexdict/rawld4/testoshm").apply { mkdirs() }
                val index = ByteBuffer.allocate(8 * codes.size).order(ByteOrder.LITTLE_ENDIAN)
                val data = codes.sortedBy { it.uppercase() }.map { "${it.uppercase()}\r\n<entryFree n=\"$it\"> about $it</entryFree>".toByteArray() }
                data.fold(0) { offset, entry -> index.putInt(offset).putInt(entry.size); offset + entry.size }
                File(dir, "dict.idx").writeBytes(index.array())
                File(dir, "dict.dat").writeBytes(data.reduce(ByteArray::plus))
                val conf = File(root, "mods.d/testoshm.conf").apply { parentFile!!.mkdirs() }
                conf.writeText("[TestOSHM]\nDataPath=./modules/lexdict/rawld4/testoshm/dict\nModDrv=RawLD4\nEncoding=UTF-8\n" +
                    "SourceType=TEI\nDescription=Test\nFeature=HebrewParse\n")
                SwordBookDriver.registerNewBook(
                    SwordBookMetaDataJvm.create(conf, root.toURI()).apply { setDriver(SwordBookDriver.instance()) })
            }
            block()
        } finally {
            Books.installed().getBook("TestOSHM")?.let { Books.installed().removeBook(it) }
            others.forEach { Books.installed().addBook(it) }
            root.deleteRecursively()
        }
    }

    private fun texts(entries: List<BookAndKey>) =
        entries.filter { it.document!!.initials == "TestOSHM" }.map { it.document!!.getRawText(it.key).substringAfter("> ").substringBefore("<") }

    /** #835: the code of a whole Hebrew word opens its entry beside the Strong's entry. */
    @Test fun hebrewMorphologyOpensTheEntryOfExactlyThatCode() = withHebrewMorphology("HC/Vqw3ms", "HC/VQw3ms", "HVqp3ms", "HVQp3ms") {
        for (code in listOf("HC/Vqw3ms", "HC/VQw3ms", "HVqp3ms", "HVQp3ms")) {
            assertTrue(follow("ab-w://?strong=H01961&oshm=$code"))
            assertEquals(fakeBooks.multiDocument, shownDocument)
            assertEquals(listOf("about $code"), texts(shownEntries))
            assertTrue("the Strong's entry is there too", shownEntries.any { it.document!!.initials != "TestOSHM" })
            // As a window restores its page.
            val stored = shownEntries.single { it.document!!.initials == "TestOSHM" }
            assertEquals(listOf("about $code"), texts(listOf(BookAndKeySerialized.fromJSON(stored.serialized).resolve(fakeBooks))))
        }
    }

    @Test fun hebrewMorphologyAloneOpensItsEntry() = withHebrewMorphology("HR/Sp3ms") {
        assertTrue(follow("ab-w://?oshm=HR/Sp3ms"))
        assertEquals(listOf("about HR/Sp3ms"), texts(shownEntries))
    }

    @Test fun aHebrewCodeWithoutItsOwnEntryIsNotExplained() = withHebrewMorphology("HVQp3ms") {
        for (code in listOf("HVqp3ms", "HNp")) {
            assertTrue(follow("ab-w://?strong=H01961&oshm=$code"))
            assertTrue(shownEntries.isNotEmpty())
            assertEquals(emptyList<String>(), texts(shownEntries))
            val keyBefore = shownKey
            assertTrue(follow("ab-w://?oshm=$code"))
            assertEquals("nothing opens", keyBefore, shownKey)
        }
    }

    /** As with Robinson: an entry of a stand-in document, which the page leaves out beside others and else offers to download. */
    @Test fun withoutTheHebrewMorphologyDictionaryItsStandInIsAsked() = withHebrewMorphology {
        assertTrue(follow("ab-w://?oshm=HVqp3ms"))
        assertEquals(listOf("OSHM"), shownEntries.map { it.document!!.initials })
        assertTrue(shownEntries.single().document!!.doesNotExist)
    }

    /** #3576: the uncertainty parameters of BibleView's link describe the number; they are not documents to open. */
    @Test fun uncertainStrongsLinkOpensOnlyThePrimaryNumberWithItsAlternatives() {
        assertTrue(follow("ab-w://?strong=H01961"))
        val certain = shownEntries
        assertEquals("one entry per Hebrew dictionary, no uncertainty", listOf(null), certain.map { it.strongsUncertain }.distinct())

        assertTrue(follow("ab-w://?strong=H01961&strong-unsure=H01961&strong-alt=H01961.H0935&strong-alt=H01961.H3068"))
        assertEquals(fakeBooks.multiDocument, shownDocument)
        assertEquals(certain.map { it.getOsisRef() }, shownEntries.map { it.getOsisRef() })
        assertEquals(listOf(StrongsUncertain(listOf("H0935", "H3068"))), shownEntries.map { it.strongsUncertain }.distinct())
    }

    @Test fun onlyTheUncertainNumberOfALinkIsMarked() {
        // H/G case and padding differ between the parameters; an alternative of another number is not this one's.
        assertTrue(follow("ab-w://?robinson=V-PAI-3S&strong=H0853&strong=H01961" +
            "&strong-unsure=h1961&strong-alt=h1961.H0935&strong-alt=H0853.H3068"))
        val (uncertain, certain) = shownEntries.partition { it.key.getOsisRef().trim().trimStart('0') == "1961" }
        assertEquals(listOf(StrongsUncertain(listOf("H0935"))), uncertain.map { it.strongsUncertain }.distinct())
        assertTrue("853 and robinson are shown too", certain.size >= 2)
        assertEquals(listOf(null), certain.map { it.strongsUncertain }.distinct())
    }

    /** The numbering setting BOTH links the Bible's number and its dictionary form, both uncertain. */
    @Test fun ofTwoUncertainNumbersTheOneThatADictionaryHasIsMarked() {
        assertTrue(follow("ab-w://?strong=H01961"))
        val certain = shownEntries
        assertTrue(follow("ab-w://?strong=H99999&strong=H01961" +
            "&strong-unsure=H99999&strong-alt=H99999.H0935&strong-unsure=H01961&strong-alt=H01961.H0935"))
        assertEquals("only the second number has entries", certain.map { it.getOsisRef() }, shownEntries.map { it.getOsisRef() })
        assertEquals(listOf(StrongsUncertain(listOf("H0935"))), shownEntries.map { it.strongsUncertain }.distinct())
    }

    @Test fun uncertainNumberWithoutUsableAlternativesIsStillUncertain() {
        for (alternative in listOf("", "&strong-alt=H01961.", "&strong-alt=H0935", "&strong-alt=H01961.x:y||z")) {
            assertTrue(follow("ab-w://?strong=H01961&strong-unsure=H01961$alternative"))
            assertEquals(alternative, listOf(StrongsUncertain(emptyList())), shownEntries.map { it.strongsUncertain }.distinct())
        }
    }

    @Test fun uncertaintyParametersAloneOpenNothing() {
        val keyBefore = shownKey
        assertFalse(follow("ab-w://?strong-unsure=H01961&strong-alt=H01961.H0935"))
        assertEquals(keyBefore, shownKey)
    }

    @Test fun uncertainNumberThatNoDictionaryHasOpensNothing() {
        val keyBefore = shownKey
        assertTrue(follow("ab-w://?strong=H99999"))
        assertEquals("sanity: a certain number opens nothing either", keyBefore, shownKey)
        assertTrue(follow("ab-w://?strong=H99999&strong-unsure=H99999"))
        assertEquals(keyBefore, shownKey)
    }

    @Test fun uncertaintyReachesTheDictionaryPage() = kotlinx.coroutines.runBlocking {
        val page = repo.activeWindow.pageManager.currentGeneralBook
        suspend fun fragments() = (page.currentPageContent() as MultiFragmentDocument).asHashMap["osisFragments"] as String
        assertTrue(follow("ab-w://?strong=H01961&strong-unsure=H01961&strong-alt=H01961.H0935"))
        val uncertain = fragments()
        assertTrue(uncertain, uncertain.contains("""'strongsUncertain': {"alternatives":["H0935"]}"""))
        assertTrue(follow("ab-w://?strong=H01961"))
        val certain = fragments()
        assertTrue(certain, certain.contains("'strongsUncertain': null"))
    }

    /** The window's stored page: a restart, a workspace switch and a copied window restore it. */
    @Test fun uncertaintySurvivesTheStoredPage() {
        val page = repo.activeWindow.pageManager.currentGeneralBook
        assertTrue(follow("ab-w://?strong=H0853&strong=H01961&strong-unsure=H01961&strong-alt=H01961.H0935&strong-alt=H01961.H3068"))
        val before = shownEntries
        val osisRef = shownKey!!.getOsisRef()
        assertFalse("the reference that others show and compare has no uncertainty", osisRef.contains("unsure"))
        val stored = page.pageEntity
        assertEquals("older versions read the first two parts", osisRef,
            stored.key!!.split("||").joinToString("||") { it.split(":").take(2).joinToString(":") })

        fun restored(key: String): List<BookAndKey> {
            assertTrue(follow("ab-w://?strong=H0853"))
            page.restoreFrom(stored.copy(key = key))
            return (page.key as BookAndKeyList).map { it as BookAndKey }
        }
        assertEquals(before.map { it.getOsisRef() to it.strongsUncertain }, restored(stored.key!!).map { it.getOsisRef() to it.strongsUncertain })
        assertTrue(before.any { it.strongsUncertain != null })
        assertEquals("a key stored by an older version", listOf(null), restored(osisRef).map { it.strongsUncertain }.distinct())

        val single = before.last().getOsisRef()
        assertEquals(StrongsUncertain(listOf("H0935")), restored("$single:unsure=H0935").single().strongsUncertain)
        assertEquals(StrongsUncertain(emptyList()), restored("$single:unsure=").single().strongsUncertain)
        assertEquals("not an uncertainty", null, restored("$single:other").single().strongsUncertain)
    }

    /** The same number certain and then uncertain are two pages with the same reference: Back shows each as it was. */
    @Test fun backTellsACertainNumberFromAnUncertainOne() {
        val history = HistoryManager(windowControl, object : HistoryPlatform {
            override fun screenHistoryItem(window: Window, screenToken: Any?): HistoryItem? = null
            override fun isOnReadingScreen() = true
            override fun leaveCurrentScreen() = Unit
        })
        try {
            assertTrue(follow("ab-w://?strong=H01961"))
            assertTrue(follow("ab-w://?strong=H01961&strong-unsure=H01961&strong-alt=H01961.H0935"))
            assertTrue(follow("osis://?osis=Gen.2.1&v11n=KJV"))

            assertTrue(history.goBack())
            assertEquals(listOf(StrongsUncertain(listOf("H0935"))), shownEntries.map { it.strongsUncertain }.distinct())
            assertTrue(history.goBack())
            assertEquals(listOf(null), shownEntries.map { it.strongsUncertain }.distinct())
        } finally {
            HistoryManager.resetInstanceForTest()
        }
    }

    @Test fun encodedSpacesInOsisAreDecoded() {
        assertTrue(handler.handle("osis://?osis=%20Gen.1.2%20&v11n=KJV"))
        assertEquals("Genesis 1:2", repo.activeWindow.pageManager.currentPage.singleKey?.getName())
        assertTrue(handler.handle("osis://?osis=+Gen.1.3+&v11n=KJV"))
        assertEquals("Genesis 1:3", repo.activeWindow.pageManager.currentPage.singleKey?.getName())
    }

    @Test fun webLinksGoThroughTheNavigator() {
        assertTrue(handler.handle("https://example.org/a?b=c"))
        assertTrue(handler.handle("http://example.org"))
        assertEquals(listOf("https://example.org/a?b=c", "http://example.org"), navigator.webLinks)
    }

    @Test fun errorLinkReportsTheError() {
        assertTrue(handler.handle("ab-error://error"))
        verify(linkPlatform).reportJsError()
    }

    @Test fun multiWithoutOsisIsNotHandled() {
        // The old code called openMulti(emptyList()) here.
        assertFalse(handler.handle("multi://?v11n=KJV"))
    }

    @Test fun findAllWithEmptyTypeIsHandledWhenTheNameIsAStrongsNumber() {
        // The old code only needed `type` to be present; an empty one is fine for g/h names.
        assertTrue(handler.handle("ab-find-all://?type=&name=G1"))
        assertFalse(handler.handle("ab-find-all://?type=&name=word"))
    }

    /**
     * #3975 review A1: a link navigation carries no document generation. A page that still shows a replaced document
     * (the old page of an adopted web view, or a page whose window has requested another document) opens nothing.
     */
    @Test fun aLinkOfAPageThatDoesNotShowTheAdmittedDocumentOpensNothing() {
        val documentBefore = shownDocument
        val keyBefore = shownKey
        session.admission.admitCurrentForTest(2) // the window admitted a document the page has not shown yet
        assertTrue("swallowed, so the web view does not navigate", handler.handle("osis://?osis=Gen.2.1"))
        handler.handle("https://andbible.org")
        session.admission.admitCurrentForTest(2, shown = true)
        repo.activeWindow.pageManager.currentBible.doSetKey(Verse(Versifications.instance().getVersification("KJV"), BibleBook.EXOD, 1, 1))
        session.admission.request() // another document requested
        handler.handle("osis://?osis=Gen.3.1")
        repo.activeWindow.pageManager.setCurrentDocumentAndKey(documentBefore!!, keyBefore!!)
        assertEquals(documentBefore, shownDocument)
        assertEquals(keyBefore, shownKey)
        assertTrue(navigator.webLinks.isEmpty())

        session.admission.admitCurrentForTest(2, shown = true)
        assertTrue(handler.handle("osis://?osis=Gen.2.1"))
        assertTrue("the admitted page's link opens", shownKey?.getOsisRef() != keyBefore?.getOsisRef())
    }

    /**
     * #3975 review C2: a StudyPad link reads its label (suspending) before it opens the StudyPad in the active
     * window. If the page's document is replaced during that read, nothing opens.
     */
    @Test fun aStudyPadLinkOfAPageReplacedDuringTheLabelReadOpensNothing() {
        val label = kotlinx.coroutines.runBlocking {
            GlobalContext.get().get<BookmarkControl>().insertOrUpdateLabel(BookmarkEntities.Label(name = "pad").apply { new = true })
        }
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        val documentBefore = shownDocument
        val keyBefore = shownKey
        // The link's coroutine starts on the main thread and suspends in the label read; the page is replaced while the
        // read is in flight. A read that happens to complete inside the first main-thread task leaves no such window
        // (the StudyPad opens for the page that was still current): reset and try again.
        var raced = false
        for (attempt in 1..20) {
            main.idle()
            session.admission.admitCurrentForTest(1, shown = true)
            assertTrue(handler.handle("journal://?id=${label.id}"))
            main.runOneTask()
            if (shownDocument != documentBefore) {
                repo.activeWindow.pageManager.setCurrentDocumentAndKey(documentBefore!!, keyBefore!!)
                continue
            }
            session.admission.forget()
            raced = true
            break
        }
        assertTrue("the label read was never in flight after the first main-thread task", raced)
        val end = System.currentTimeMillis() + 1_500
        while (System.currentTimeMillis() < end) { main.idle(); Thread.sleep(20) }
        assertEquals("no StudyPad opened for a replaced page", documentBefore, shownDocument)

        session.admission.admitCurrentForTest(1, shown = true)
        assertTrue(handler.handle("journal://?id=${label.id}"))
        val end2 = System.currentTimeMillis() + 10_000
        while (shownDocument == documentBefore && System.currentTimeMillis() < end2) { main.idle(); Thread.sleep(20) }
        assertEquals(fakeBooks.journalDocument, shownDocument)
    }

    // The knowledge graph's word tap. The link's kg-* parameters are those of a word of Gen 22:1.

    private val kgTap = "&kg-verse=Gen.22.1&kg-v11n=KJV&kg-occ=1"

    private fun graph(
        available: Boolean = true,
        lookup: (List<Int>, String, Int?) -> KgWordResult = { _, _, _ -> KgWordResult.NONE },
    ): KnowledgeGraph = Mockito.mock(KnowledgeGraph::class.java) { call ->
        @Suppress("UNCHECKED_CAST")
        when (call.method.name) {
            "getAvailability" -> MutableStateFlow(
                if (available) KgAvailability.Available(emptySet(), emptySet(), "1") else KgAvailability.Absent)
            "lookupWord" -> lookup(call.arguments[0] as List<Int>, call.arguments[1] as String, call.arguments[2] as Int?)
            else -> error("unexpected " + call.method.name)
        }
    }

    private val found = KgWordResult(KgWordResult.Kind.ENTITY, listOf("person:alef"), listOf("person:alef"))

    private fun tapHandler(graph: KnowledgeGraph) = ReadingLinkHandler(session, { graph }) { _, _, _, _ -> }

    /** What the window shows: document and stored key. */
    private fun shown(window: Window = repo.activeWindow) = window.pageManager.currentPage.let {
        "${it.currentDocument?.initials} ${(it.key as? BookAndKeyList)?.storedRef ?: it.key?.getOsisRef()}"
    }

    private val wordTapShown get() = (shownKey as? BookAndKeyList)?.wordTap

    /** Waits until the launched lookups are over. */
    private fun awaitTaps() {
        val deadline = System.currentTimeMillis() + 10_000
        while (session.scope.coroutineContext[Job]!!.children.any()) {
            check(System.currentTimeMillis() < deadline) { "the lookup did not end" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    /** What today's link without the graph's parameters shows. The window goes back to its Bible. */
    private fun todays(link: String): String {
        val bible = shownDocument!!
        val verse = repo.activeWindow.pageManager.currentBible.singleKey
        assertTrue(handler.handle(link))
        val result = shown()
        assertFalse("the link opens something", shownDocument == bible)
        repo.activeWindow.pageManager.setCurrentDocumentAndKey(bible, verse)
        session.admission.admitCurrentForTest(1, shown = true)
        return result
    }

    private fun assertTodaysRoute(handler: ReadingLinkHandler, query: String, tail: String, atOnce: Boolean) {
        val expected = todays("ab-w://?$query")
        session.admission.admitCurrentForTest(1, shown = true)
        val bible = repo.activeWindow.pageManager.currentBible.let { it.currentDocument!! to it.singleKey }
        assertTrue(handler.handle("ab-w://?$query$tail"))
        if (!atOnce) awaitTaps()
        assertEquals(tail, expected, shown())
        repo.activeWindow.pageManager.setCurrentDocumentAndKey(bible.first, bible.second)
    }

    @Test fun kgParametersNeverBecomeLinksAndAnAbsentGraphKeepsTodaysRoute() {
        val handler = tapHandler(graph(available = false) { _, _, _ -> error("no lookup") })
        assertFalse(handler.handle("ab-w://?kg-verse=Gen.22.1&kg-v11n=KJV&kg-occ=1"))
        assertTodaysRoute(handler, "strong=H0430", kgTap, atOnce = true)
    }

    @Test fun aLinkWithoutAUsableVerseKeepsTodaysRoute() {
        val handler = tapHandler(graph { _, _, _ -> found })
        for (tail in listOf("&kg-v11n=KJV", "&kg-verse=Gen.22.1", "&kg-verse=nonsense&kg-v11n=KJV",
            "&kg-verse=Gen.99.1&kg-v11n=KJV", "&kg-verse=Gen.22&kg-v11n=KJV", "&kg-verse=Gen.22.1&kg-v11n=Nope")) {
            assertTodaysRoute(handler, "strong=H0430", tail, atOnce = true)
        }
    }

    @Test fun aTapWithNothingInTheGraphKeepsTodaysRoute() {
        assertTodaysRoute(tapHandler(graph()), "strong=H0430", kgTap, atOnce = false)
    }

    @Test fun aFailingLookupKeepsTodaysRoute() {
        assertTodaysRoute(tapHandler(graph { _, _, _ -> error("broken file") }), "strong=H0430", kgTap, atOnce = false)
    }

    @Test fun theWindowModeOfTheTapHoldsAfterTheLookup() {
        for (result in listOf(found, KgWordResult.NONE)) {
            val windows = repo.windowList.size
            val handler = tapHandler(graph { _, _, _ -> result })
            linkControl.windowMode = WindowMode.WINDOW_MODE_NEW
            assertTrue(handler.handle("ab-w://?strong=H0430$kgTap"))
            // The context menu's mode is reset as soon as the handler returns.
            linkControl.windowMode = WindowMode.WINDOW_MODE_THIS
            awaitTaps()
            assertEquals("$result", windows + 1, repo.windowList.size)
        }
    }

    @Test fun theWordsWithAResultArePassedOnWithTheirPositions() {
        val asked = CopyOnWriteArrayList<String>()
        val handler = tapHandler(graph { verses, strong, occurrence ->
            asked += "$verses $strong $occurrence"
            if (strong == "H9002") KgWordResult.NONE else found
        })
        assertTrue(handler.handle(
            "ab-w://?strong=H00430&strong=H9002&strong=H0433&kg-verse=Gen.22.1&kg-v11n=KJV&kg-occ=2,x"))
        awaitTaps()
        assertEquals(listOf("[1022001] H00430 2", "[1022001] H9002 null", "[1022001] H0433 null"), asked.toList())
        assertEquals(KgWordTap(listOf(KgWordTap.Word(1022001, "H430", 2), KgWordTap.Word(1022001, "H433", null))),
            wordTapShown)
    }

    @Test fun aPageThatWasReplacedDuringTheLookupOpensNothing() {
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val handler = tapHandler(graph { _, _, _ -> asked.countDown(); answer.await(10, TimeUnit.SECONDS); found })
        val before = shown()
        assertTrue(handler.handle("ab-w://?strong=H0430$kgTap"))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        session.admission.admitCurrentForTest(2, shown = true)
        answer.countDown()
        awaitTaps()
        assertEquals(before, shown())
    }

    @Test fun aLinkOpenedDuringTheLookupIsNotReplacedByTheWord() {
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val handler = tapHandler(graph { _, _, _ -> asked.countDown(); answer.await(10, TimeUnit.SECONDS); found })
        // Links open in another window, so the page with the word stays.
        linkControl.windowMode = WindowMode.WINDOW_MODE_NEW
        val windows = repo.windowList.size
        assertTrue(handler.handle("ab-w://?strong=H0430$kgTap"))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        assertTrue(handler.handle("osis://?osis=John.3.16&v11n=KJV"))
        answer.countDown()
        awaitTaps()
        assertEquals("only the reference's window", windows + 1, repo.windowList.size)
    }

    @Test fun onlyTheNewestWordTapOpens() {
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val handler = tapHandler(graph { _, strong, _ ->
            if (strong == "H0430") { asked.countDown(); answer.await(10, TimeUnit.SECONDS) }
            found
        })
        assertTrue(handler.handle("ab-w://?strong=H0430$kgTap"))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        assertTrue(handler.handle("ab-w://?strong=H0433$kgTap"))
        val deadline = System.currentTimeMillis() + 10_000
        while (wordTapShown == null && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        answer.countDown()
        awaitTaps()
        assertEquals(listOf("H433"), wordTapShown?.words?.map { it.strong })
    }

    @Test fun anUnsureNumberIsPassedOnAsUnsure() {
        val handler = tapHandler(graph { _, _, _ -> found })
        assertTrue(handler.handle("ab-w://?strong=H01961&strong-unsure=H01961&strong-alt=H01961.H0935&strong=H0430" +
            "&kg-verse=Gen.22.1&kg-v11n=KJV&kg-occ=1,1"))
        awaitTaps()
        assertEquals(listOf("H1961" to true, "H430" to false), wordTapShown?.words?.map { it.strong to it.isUnsure })
    }

    /** Handles the tap of a word whose lookup lasts until [meanwhile] is over. */
    private fun tapDuring(meanwhile: () -> Unit) {
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val handler = tapHandler(graph { _, _, _ -> asked.countDown(); answer.await(10, TimeUnit.SECONDS); found })
        try {
            assertTrue(handler.handle("ab-w://?strong=H0430$kgTap"))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(asked.await(10, TimeUnit.SECONDS))
            meanwhile()
        } finally {
            answer.countDown()
        }
        awaitTaps()
    }

    @Test fun aWindowThatBecameActiveDuringTheLookupKeepsItsPage() {
        val tapped = repo.activeWindow
        val other = repo.addNewWindow(tapped)
        repo.activeWindow = tapped
        val before = shown(other)
        tapDuring { repo.activeWindow = other }
        assertEquals(before, shown(other))
        assertNull((tapped.pageManager.currentPage.key as? BookAndKeyList)?.wordTap)
    }

    @Test fun theWordOpensWhenItsOwnWindowBecameActiveDuringTheLookup() {
        val tapped = repo.activeWindow
        repo.activeWindow = repo.addNewWindow(tapped)
        tapDuring { repo.activeWindow = tapped }
        assertEquals(listOf("H430"), (tapped.pageManager.currentPage.key as? BookAndKeyList)?.wordTap?.words?.map { it.strong })
    }

    @Test fun aLookupThatDoesNotEndKeepsTodaysRoute() {
        val end = CountDownLatch(1)
        try {
            knowledgeGraphReadLimit = 200.milliseconds
            val started = System.currentTimeMillis()
            val handler = tapHandler(graph { _, _, _ -> end.await(20, TimeUnit.SECONDS); found })
            assertTodaysRoute(handler, "strong=H0430", kgTap, atOnce = false)
            assertTrue("given up in time", System.currentTimeMillis() - started < 15_000)
        } finally {
            end.countDown()
        }
    }
}
