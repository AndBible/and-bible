package net.bible.service.download

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.UserNotifier
import com.nhaarman.mockitokotlin2.doReturn
import com.nhaarman.mockitokotlin2.mock
import com.nhaarman.mockitokotlin2.stub
import com.nhaarman.mockitokotlin2.whenever
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.install.InstallManager
import org.crosswire.jsword.book.install.Installer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.java.KoinJavaComponent.get
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** `failedRepos` was a `TreeSet<String>`: natural (code unit) order, no duplicates. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class DownloadManagerFailedReposTest {
    private fun manager() = DownloadManager(
            get(AppSettings::class.java), get(BookInstallWatcher::class.java),
            GenericFileDownloader(
                settings = get(AppSettings::class.java), notifier = get(UserNotifier::class.java),
                strings = get(CoreStrings::class.java), http = testDownloadHttp(), copyFile = testCopyFile,
            ),
            get(AppEnvironment::class.java),
        )

    @Test fun failedReposReadSortedWithoutDuplicates() = runBlocking {
        val manager = manager()
        DownloadManager::class.java.getDeclaredField("installManager").apply {
            isAccessible = true
            set(manager, InstallManager().apply {
                for (name in listOf("zeta", "alpha", "Beta", "ä-repo")) {
                    val installer = mock<Installer>()
                    whenever(installer.getBooks()).thenThrow(RuntimeException("unreachable repository"))
                    addInstaller(name, installer)
                }
            })
        }
        assertTrue(manager.failedRepos.isEmpty())
        // Reading the book list throws for each: recorded as failed, a repeated name only once
        for (name in listOf("zeta", "alpha", "Beta", "alpha", "ä-repo")) manager.getDownloadableBooks(null, name, false)
        assertEquals(listOf("Beta", "alpha", "zeta", "ä-repo"), manager.failedRepos)
    }

    private fun DownloadManager.install(vararg installers: Pair<String, Installer>) {
        DownloadManager::class.java.getDeclaredField("installManager").apply {
            isAccessible = true
            set(this@install, InstallManager().apply { for ((name, installer) in installers) addInstaller(name, installer) })
        }
    }

    /** #4408: another load can end a repository's failure in the shared set; the failures of this one stay with it. */
    @Test fun aLoadKeepsItsOwnFailures() = runBlocking {
        val manager = manager()
        val installer = mock<Installer>()
        whenever(installer.getBooks()).thenThrow(RuntimeException("unreachable repository"))
        manager.install("zeta" to installer)
        val failures = LoadFailures()
        withContext(failures) { manager.getDownloadableBooks(null, "zeta", true) }
        assertEquals(listOf("zeta"), manager.failedRepos)

        val answering = mock<Installer>()
        whenever(answering.getBooks()).thenReturn(mutableListOf(mock<Book>()))
        whenever(answering.getBooks(null)).thenReturn(mutableListOf(mock<Book>()))
        answering.stub { onBlocking { indexLastUpdated() } doReturn 1L }
        manager.install("zeta" to answering)
        val other = LoadFailures()
        assertEquals(1, withContext(other) { manager.getDownloadableBooks(null, "zeta", true) }.size)
        assertTrue(manager.failedRepos.isEmpty())
        assertTrue(other.repositories.isEmpty())
        assertEquals(listOf("zeta"), failures.repositories)
    }

    /** #4408: the line on the page and "Download errors" must name the same repositories. */
    @Test fun aRepositoryWithoutAnInstallerIsFailedForTheLoadAndForTheErrors() = runBlocking {
        val manager = manager()
        manager.refreshInstallManager()
        val failures = LoadFailures()
        withContext(failures) { manager.getDownloadableBooks(null, "zeta", true) }
        assertEquals(listOf("zeta"), failures.repositories)
        assertEquals(listOf("zeta"), manager.failedRepos)
    }
}
