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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import net.bible.android.SharedConstants
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.page.window.WindowRepository
import net.bible.android.view.activity.base.ActivityBase
import net.bible.android.view.activity.base.CurrentActivityHolder
import net.bible.service.common.CommonUtils
import net.bible.sharedcore.log.Log
import net.bible.test.DatabaseResetter
import org.crosswire.common.util.NetUtil
import org.crosswire.common.util.NetUtilJvm
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.sword.SwordBookDriver
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.book.sword.SwordBookMetaDataJvm
import org.crosswire.jsword.book.sword.SwordBookPathJvm
import org.crosswire.jsword.passage.DefaultLeafKeyList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Slice 8 F5 (slice 7 Task 12): switching to a document whose page has no key opens the key chooser on the
 * CURRENT Activity -- and with none in front it must not crash on `currentActivity!!`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class CurrentPageManagerNoActivityTest {

    private lateinit var windowRepository: WindowRepository

    /**
     * `TestDict` is not one of the modules provisioned in `~/.sword` for the unit suite (see
     * `docs`/memory on `.local/testmods.zip`), so -- mirroring
     * `ModuleBackupRoundTripTest.registerMinimalRawLdDictionary` / `AndroidInstallCommitterTest` --
     * this fabricates the smallest real SWORD module (a RawLD dictionary) directly on disk and
     * registers it, rather than depending on any externally-provisioned fixture. The download-dir
     * pin matches `AndroidInstallCommitterTest` / `DocumentInstallServiceTest`: without it, the
     * on-disk location depends on a JVM-wide static left behind by whichever test ran previously.
     */
    @Before
    fun setUp() {
        SwordBookPathJvm.setDownloadDir(SharedConstants.modulesDir)
        registerMinimalRawLdDictionary()
    }

    @After
    fun tearDown() {
        Books.installed().getBook("TestDict")?.let { Books.installed().removeBook(it) }
        File(SharedConstants.modulesDir, "mods.d/testdict.conf").delete()
        File(SharedConstants.modulesDir, "modules/lexdict/rawld/testdict").deleteRecursively()
        DatabaseResetter.resetDatabase(windowRepository.scope)
    }

    private fun registerMinimalRawLdDictionary(): Book {
        val downloadDir = SwordBookPathJvm.getSwordDownloadDir()
        val conf = """
            [TestDict]
            DataPath=./modules/lexdict/rawld/testdict/test
            ModDrv=RawLD
            SourceType=Plaintext
            Encoding=UTF-8
            Lang=en
            Description=Test Dictionary
            DistributionLicense=Public Domain
        """.trimIndent()

        val confFile = File(downloadDir, "mods.d/testdict.conf")
        confFile.parentFile!!.mkdirs()
        confFile.writeText(conf)

        val dataDir = File(downloadDir, "modules/lexdict/rawld/testdict").apply { mkdirs() }
        val datBytes = "strong\nThe test definition body.".toByteArray(Charsets.UTF_8)
        File(dataDir, "test.dat").writeBytes(datBytes)
        val idxBytes = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0).putShort(datBytes.size.toShort()).array()
        File(dataDir, "test.idx").writeBytes(idxBytes)

        val bmd = SwordBookMetaDataJvm.create(confFile, NetUtilJvm.getURI(downloadDir))
        bmd.setDriver(SwordBookDriver.instance())
        SwordBookDriver.registerNewBook(bmd)
        return requireNotNull(Books.installed().getBook("TestDict")) { "TestDict test module must be installed" }
    }

    @Suppress("UNCHECKED_CAST")
    private fun holderActivities(): ArrayList<ActivityBase> =
        CurrentActivityHolder::class.java.getDeclaredField("activities").apply { isAccessible = true }
            .get(CurrentActivityHolder) as ArrayList<ActivityBase>

    @Test
    fun aKeylessSwitchWithNoActivityInFrontDoesNotCrash() {
        windowRepository = net.bible.test.testWindowRepository()
        CommonUtils.windowControl.windowRepository = windowRepository
        windowRepository.initializeAtEdge()
        val dictionary = requireNotNull(Books.installed().getBook("TestDict")) { "TestDict test module must be installed" }
        val pageManager = CommonUtils.windowControl.activeWindowPageManager
        val saved = ArrayList(holderActivities())
        holderActivities().clear()
        try {
            pageManager.setCurrentDocument(dictionary)   // threw NullPointerException on `currentActivity!!`
            assertEquals("TestDict", pageManager.currentPage.currentDocument?.initials)
        } finally {
            holderActivities().addAll(saved)
        }
    }

    /**
     * #3592: switching to a dictionary clears the old key, and when the key chooser is dismissed (or has no
     * Activity) the window kept a null key and rendered the blank ErrorDocument.
     */
    @Test
    fun aDictionaryPageWithNullKeyShowsItsFirstEntryNotAnErrorDocument() = kotlinx.coroutines.runBlocking {
        windowRepository = net.bible.test.testWindowRepository()
        CommonUtils.windowControl.windowRepository = windowRepository
        windowRepository.initializeAtEdge()
        val dictionary = requireNotNull(Books.installed().getBook("TestDict"))
        val page = CommonUtils.windowControl.activeWindowPageManager.currentDictionary
        page.setCurrentDocument(dictionary)
        page.doSetKey(null)

        val content = page.currentPageContent()

        assertFalse("expected dictionary content, got ErrorDocument", content is ErrorDocument)
        assertEquals("strong", page.key?.getName())
    }

    /** Reading the entries of a big dictionary takes time, and its key chooser is open meanwhile. */
    @Test
    fun aKeyChosenWhileTheFirstEntryIsLookedUpIsKept() = kotlinx.coroutines.runBlocking {
        windowRepository = net.bible.test.testWindowRepository()
        CommonUtils.windowControl.windowRepository = windowRepository
        windowRepository.initializeAtEdge()
        val page = CommonUtils.windowControl.activeWindowPageManager.currentDictionary
        page.setCurrentDocument(requireNotNull(Books.installed().getBook("TestDict")))
        page.doSetKey(null)
        var isLookedUp = false
        val sink = Log.sinkOverride
        Log.sinkOverride = { _, _, message, _ ->
            if (message.startsWith("Start to create cached key list")) {
                isLookedUp = true
                page.doSetKey(DefaultLeafKeyList("chosen"))
            }
        }
        try {
            page.currentPageContent()
        } finally {
            Log.sinkOverride = sink
        }

        assertTrue("fixture: the entries were read", isLookedUp)
        assertEquals("chosen", page.key?.getName())
    }

    /** Runs [duringLookup] once, when [message] is logged while a dictionary page without a key gets its content. */
    private fun dictionaryPageAfterLookup(message: String, duringLookup: (CurrentDictionaryPage) -> Unit): CurrentDictionaryPage {
        windowRepository = net.bible.test.testWindowRepository()
        CommonUtils.windowControl.windowRepository = windowRepository
        windowRepository.initializeAtEdge()
        val page = CommonUtils.windowControl.activeWindowPageManager.currentDictionary
        page.setCurrentDocument(requireNotNull(Books.installed().getBook("TestDict")))
        page.doSetKey(null)
        var isReached = false
        val sink = Log.sinkOverride
        Log.sinkOverride = { _, _, logged, _ ->
            if (!isReached && logged.startsWith(message)) {
                isReached = true
                duringLookup(page)
            }
        }
        try {
            kotlinx.coroutines.runBlocking { page.currentPageContent() }
        } finally {
            Log.sinkOverride = sink
        }
        assertTrue("fixture: $message", isReached)
        return page
    }

    private fun assertTheOtherDictionaryHasNoKeyOfTheFirst(message: String, choose: CurrentDictionaryPage.(Book) -> Unit) {
        val other = requireNotNull(Books.installed().getBook("StrongsGreek"))
        val page = dictionaryPageAfterLookup(message) { it.choose(other) }
        assertEquals("StrongsGreek", page.currentDocument?.initials)
        assertNull("the first entry of another dictionary", page.key)
        kotlinx.coroutines.runBlocking { page.currentPageContent() }
        assertEquals(page.cachedGlobalKeyList!!.first(), page.key)
    }

    @Test
    fun aDictionaryChosenWhileTheFirstEntryOfAnotherIsLookedUpDoesNotGetIt() =
        assertTheOtherDictionaryHasNoKeyOfTheFirst("Start to create cached key list") { setCurrentDocument(it) }

    /** A switch that saw no key to clear, and sets its document when the fallback has just been set. */
    @Test
    fun aDictionaryChosenWhenTheFirstEntryOfAnotherIsSetDoesNotKeepIt() =
        assertTheOtherDictionaryHasNoKeyOfTheFirst("Key was null, falling back") { onlySetCurrentDocument(it) }

    @Test
    fun aKeyChosenWhenTheFirstEntryIsSetIsKept() {
        val page = dictionaryPageAfterLookup("Key was null, falling back") { it.doSetKey(DefaultLeafKeyList("chosen")) }
        assertEquals("chosen", page.key?.getName())
    }

    /**
     * #3592 follow-up: the first-entry fallback is for dictionaries only. A general book (StudyPad, EPUB, My
     * Documents...) with a null key must not be silently pointed at an unrelated first entry.
     */
    @Test
    fun aGeneralBookPageWithNullKeyKeepsNoInventedKey() = kotlinx.coroutines.runBlocking {
        windowRepository = net.bible.test.testWindowRepository()
        CommonUtils.windowControl.windowRepository = windowRepository
        windowRepository.initializeAtEdge()
        val book = requireNotNull(Books.installed().getBook("TestDict"))
        val page = CommonUtils.windowControl.activeWindowPageManager.currentGeneralBook
        page.setCurrentDocument(book)
        page.doSetKey(null)

        page.currentPageContent()

        assertNull(page.key)
    }
}
