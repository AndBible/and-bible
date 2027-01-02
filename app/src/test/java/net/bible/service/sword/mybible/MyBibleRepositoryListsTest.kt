/*
 * Copyright (c) 2027 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
package net.bible.service.sword.mybible

import kotlinx.coroutines.runBlocking
import net.bible.android.SharedConstants
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.android.database.CustomRepository
import net.bible.service.db.DatabaseContainer
import net.bible.service.download.DownloadManager
import net.bible.service.download.GenericFileDownloader
import net.bible.sharedcore.http.DownloadHttp
import net.bible.sharedcore.http.HttpHeaders
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.UserNotifier
import org.crosswire.common.util.HttpBody
import org.crosswire.common.util.HttpHead
import org.crosswire.common.util.HttpTransport
import org.crosswire.common.util.WebResource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.java.KoinJavaComponent.get
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.net.URI

/** #4428: every MyBible repository keeps its own list of documents on the device. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class MyBibleRepositoryListsTest {
    private val id = "gh4428${System.nanoTime()}"
    private val root get() = File(SharedConstants.modulesDir, "mybible")
    private val settings get() = get<AppSettings>(AppSettings::class.java)
    private val dao get() = DatabaseContainer.instance.repoDb.customRepositoryDao()
    private var previousTransport: HttpTransport? = null
    private val offline = mutableSetOf<String>()
    private val a = Repo("a")
    private val b = Repo("b")

    private inner class Repo(val letter: String) {
        val name = "MyBible $letter $id"
        var url = "https://$id.test/$letter/manifest.json"
        val initials get() = listOf("MyBible-${id}_${letter}_dictionary")
        fun manifest(ownUrl: String = url) =
            """{"url":"$ownUrl","file_name":"$name","description":"test","modules":[{"file_name":"${id}_$letter.dictionary.SQLite3","description":"$letter","download_url":"https://$id.test/module"}]}"""
        fun entity(rowId: Long = 0) = CustomRepository(id = rowId, name = name, type = "mybible-https", manifestUrl = url)
        suspend fun row() = dao.all().single { it.name == name }
    }

    @Before fun setUp(): Unit = runBlocking {
        root.deleteRecursively()
        root.mkdirs()
        ShadowStatFs.registerStats(root.path, 4096, 10000, 10000)
        previousTransport = WebResource.transport
        WebResource.transport = object : HttpTransport {
            override suspend fun head(uri: URI, timeoutMs: Int) = HttpHead(200, null, -1, 0)
            override suspend fun get(uri: URI, timeoutMs: Int): HttpBody {
                val repo = listOf(a, b).single { uri.path.startsWith("/${it.letter}/") }
                if (repo.letter in offline) throw java.io.IOException("offline")
                val bytes = repo.manifest("https://$id.test${uri.path}").toByteArray()
                val input = bytes.inputStream()
                return object : HttpBody {
                    override suspend fun status() = 200
                    override suspend fun contentLength() = bytes.size
                    override suspend fun prepareRead() {}
                    override suspend fun read(buf: ByteArray) = input.read(buf)
                    override fun close() = input.close()
                }
            }
        }
        dao.insert(a.entity())
        dao.insert(b.entity())
    }

    @After fun tearDown(): Unit = runBlocking {
        dao.all().filter { it.name.endsWith(id) }.forEach { dao.delete(it) }
        WebResource.transport = previousTransport
        listOf(a, b).forEach {
            settings.removeLong("last-downloaded-${it.url}")
            settings.removeLong("repo-${it.name}-updated")
        }
        ShadowStatFs.unregisterStats(root.path)
        root.deleteRecursively()
    }

    /** A new manager reads the lists on the device anew, as after a restart of the app. */
    private suspend fun start(): DownloadManager {
        val http = object : DownloadHttp by get<DownloadHttp>(DownloadHttp::class.java) {
            override suspend fun headers(url: String) = HttpHeaders(200, -1, 0)
        }
        val downloader = GenericFileDownloader(settings = settings, notifier = get(UserNotifier::class.java), strings = get(CoreStrings::class.java), http = http, copyFile = net.bible.service.download.testCopyFile)
        return DownloadManager(settings, get(BookInstallWatcher::class.java), downloader, get(AppEnvironment::class.java))
            .apply { refreshInstallManager() }
    }

    private suspend fun DownloadManager.documents(repo: Repo, refresh: Boolean = false) =
        getDownloadableBooks(null, repo.name, refresh).map { it.initials }

    private fun lists() = root.list()!!.filter { it.startsWith("manifest") }.sorted()

    @Test fun twoRepositoriesKeepTheirOwnListsOverARestart() = runBlocking {
        val first = start()
        assertEquals(a.initials, first.documents(a, refresh = true))
        assertEquals(b.initials, first.documents(b, refresh = true))

        offline += listOf("a", "b")
        val second = start()
        assertEquals(a.initials, second.documents(a))
        assertEquals(b.initials, second.documents(b))
        assertTrue(second.failedRepos.isEmpty())
    }

    @Test fun aRepositoryThatFailsToUpdateShowsItsOwnEarlierList() = runBlocking {
        val first = start()
        first.documents(a, refresh = true)
        first.documents(b, refresh = true)

        offline += "a"
        val second = start()
        assertEquals(b.initials, second.documents(b, refresh = true))
        assertEquals(a.initials, second.documents(a, refresh = true))
        assertEquals(listOf(a.name), second.failedRepos)
    }

    /** Before #4428 all repositories saved to manifest.json; the list in it names its own address. */
    @Test fun theOldSharedListBelongsToTheRepositoryItNames() = runBlocking {
        File(root, "manifest.json").writeText(a.manifest())
        offline += listOf("a", "b")
        val manager = start()
        assertEquals(a.initials, manager.documents(a))
        assertEquals(emptyList<String>(), manager.documents(b))
        assertEquals(listOf(b.name), manager.failedRepos)

        // Another repository's update leaves it alone.
        offline -= "b"
        assertEquals(b.initials, manager.documents(b, refresh = true))
        assertEquals(a.initials, start().documents(a))

        // The owner's own update replaces it.
        offline -= "a"
        assertEquals(a.initials, start().documents(a, refresh = true))
        assertTrue("manifest.json" !in lists())
        assertEquals(2, lists().size)
    }

    @Test fun anOldSharedListOfAnUnknownRepositoryIsShownToNobodyAndKept() = runBlocking {
        File(root, "manifest.json").writeText(a.manifest("https://elsewhere.test/manifest.json"))
        offline += "a"
        assertEquals(emptyList<String>(), start().documents(a))
        offline -= "a"
        assertEquals(a.initials, start().documents(a, refresh = true))
        assertTrue("manifest.json" in lists())
    }

    @Test fun removingOrEditingARepositoryRemovesItsListOnly() = runBlocking {
        val first = start()
        first.documents(a, refresh = true)
        val listOfA = lists().single()
        first.documents(b, refresh = true)
        val others = listOf("manifest.json", "manifest-1.tmp", "manifest-notes.json", "Own.SQLite3", "catalogue.json")
        others.forEach { File(root, it).writeText("kept") }
        File(root, "manifest.json").writeText(a.manifest("https://elsewhere.test/manifest.json"))
        File(root, "MyBible-folder").mkdirs()

        dao.delete(b.row())
        start()
        assertEquals((others + listOfA + "MyBible-folder").sorted(), root.list()!!.sorted())

        val rowId = a.row().id
        a.url = "https://$id.test/a/moved/manifest.json"
        dao.update(a.entity(rowId))
        offline += "a"
        assertEquals(emptyList<String>(), start().documents(a))
        assertEquals((others + "MyBible-folder").sorted(), root.list()!!.sorted())
    }
}
