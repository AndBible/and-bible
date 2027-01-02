/*
 * Copyright (c) 2020-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
package net.bible.service.download

import androidx.annotation.VisibleForTesting
import net.bible.sharedcore.http.InsecureUrlException
import net.bible.sharedcore.log.Log
import net.bible.android.control.download.repoIdentity
import net.bible.android.control.versification.BookInstallWatcher
import net.bible.service.db.DatabaseContainer
import net.bible.sharedlogic.sync.withMonitor
import net.bible.service.sword.mybible.MyBibleInstaller
import org.crosswire.common.progress.Progress
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookException
import org.crosswire.jsword.book.BookFilter
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.install.InstallException
import org.crosswire.jsword.book.install.InstallManager
import org.crosswire.jsword.book.install.Installer
import org.crosswire.jsword.book.install.sword.AbstractSwordInstaller
import org.crosswire.jsword.book.install.sword.HttpsSwordInstaller
import org.crosswire.jsword.book.sword.SwordBookMetaData
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext

/**
 * The repositories whose list could not be updated, by name, until a refresh of them succeeds. The app has one
 * ([net.bible.android.control.download.DownloadControl.repositoryFailures]), so that a failure outlives the page:
 * a later ordinary load names the repository too, and does not wait for its server again.
 */
class RepositoryFailures {
    /** Name to whether the reason was a non-https address. */
    private val insecureByName = HashMap<String, Boolean>()

    /** Sorted by code unit. */
    val names: List<String> get() = withMonitor(insecureByName) { insecureByName.keys.sorted() }
    val insecureNames: List<String> get() = withMonitor(insecureByName) { insecureByName.filterValues { it }.keys.sorted() }

    operator fun contains(repo: String): Boolean = withMonitor(insecureByName) { repo in insecureByName }
    internal fun add(repo: String, insecure: Boolean) { withMonitor(insecureByName) { insecureByName[repo] = insecure } }
    internal fun remove(repo: String) { withMonitor(insecureByName) { insecureByName.remove(repo) } }
}

/**
 * The repositories that are out of date in, or missing from, the list of one catalogue load, when this is in the load's coroutine context.
 * [RepositoryFailures] is shared by all loads, so an overlapping load can change it before this one is shown.
 */
class LoadFailures : AbstractCoroutineContextElement(Key) {
    private val set = HashSet<String>()

    /** Sorted, as [DownloadManager.failedRepos]. */
    val repositories: List<String> get() = withMonitor(set) { set.sorted() }

    internal fun add(repo: String) { withMonitor(set) { set.add(repo) } }

    companion object Key : CoroutineContext.Key<LoadFailures>
}

/**
 * Originally copied from BookInstaller it calls Sword routines related to installation and removal of books and indexes
 *
 * @author DM Smith [dmsmith555 at yahoo dot com]
 * @author Martin Denham [mjdenham at gmail dot com]
 */
class DownloadManager(
    private val settings: net.bible.sharedcore.platform.AppSettings,
    private val watcher: BookInstallWatcher,
    private val fileDownloader: GenericFileDownloader,
    private val environment: net.bible.sharedcore.platform.AppEnvironment,
    private val failures: RepositoryFailures = RepositoryFailures(),
) {
    val customRepositoryDao get() = DatabaseContainer.instance.repoDb.customRepositoryDao()

    /** Failed repository names in sorted order, as the former `TreeSet<String>` iterated them. */
    val failedRepos: List<String> get() = failures.names

    /** Failed repositories whose failure was a non-https address (a subset of [failedRepos]), sorted. */
    val insecureRepos: List<String> get() = failures.insecureNames

    private lateinit var installManager: InstallManager
    suspend fun refreshInstallManager() {
        // Published only when complete: a cancelled caller must not leave the queue without the custom repositories.
        val repositories = customRepositoryDao.all()
        val manager = InstallManager()
        // The factory of kotlin-sword creates the built-in ones, without the protection of their stored catalog.
        for ((name, installer) in manager.installers.toList()) {
            if (installer is HttpsSwordInstaller) manager.addInstaller(name, ValidatingSwordInstaller.replacing(installer))
        }
        for(r in repositories) {
            val installer = when(r.type) {
                "sword-https" -> {
                    ValidatingSwordInstaller().apply {
                        setHost(r.host)
                        setPackageDirectory(r.packageDirectory)
                        setCatalogDirectory(r.catalogDirectory)
                    }
                }
                "mybible-https" -> {
                    MyBibleInstaller(r.manifestUrl!!, fileDownloader, environment)
                }
                else -> throw RuntimeException("Invalid repository specification")
            }
            manager.addInstaller(r.name, installer)
        }
        installManager = manager
        MyBibleInstaller.deleteListsExcept(repositories.mapNotNull { r -> r.manifestUrl.takeIf { r.type == "mybible-https" } })
    }

    private suspend fun markFailed(repo: String, error: Throwable) {
        // ignore error because some minor repos are unreliable
        Log.e(TAG, "Error downloading books from $repo", error)
        currentCoroutineContext()[LoadFailures]?.add(repo)
        failures.add(repo, insecure = error.hasInsecureUrlCause())
    }

    private fun Throwable.hasInsecureUrlCause(): Boolean =
        generateSequence(this) { it.cause }.take(16).any { it is InsecureUrlException }

    fun getInstallerFor(repo: Repository): Installer?
        = installManager.getInstaller(repo.repoName)

    /**
     * The books of [repo]. When it cannot be updated it counts as failed until a [refresh] of it succeeds, and the
     * books are those of the earlier list on the device, if there is one.
     */
    suspend fun getDownloadableBooks(filter: BookFilter?, repo: String, refresh: Boolean): List<Book> {
        var documents: List<Book> = emptyList()
        var installer: Installer? = null
        try {
            // If we know the name of the installer we can get it directly
            installer = installManager.getInstaller(repo) ?: throw InstallException("No installer found for repo $repo")
            Log.d(TAG, "getting downloadable books")
            if (!refresh && repo in failures) {
                Log.i(TAG, "$repo failed to load, waiting for a refresh")
                currentCoroutineContext()[LoadFailures]?.add(repo)
            } else {
                try {
                    updateBookList(installer, repo, refresh)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    markFailed(repo, e)
                }
            }
            // Get a list of all the available books
            documents = installer.getBooks(filter)
        } catch (e: CancellationException) {
            // the caller gave up: not a repository failure
            throw e
        } catch (e: Exception) {
            markFailed(repo, e)
        } catch (oom: OutOfMemoryError) { // L1-common-ok: OutOfMemoryError compiles in commonMain
            // eBible repo throws OOM errors on smaller devices
            markFailed(repo, oom)
        } finally {
            //free memory
            installer?.close()
        }
        Log.i(TAG, "number of documents available:" + documents.size)
        return documents
    }

    /** Downloads the list of [repo] when there is none on the device, or on a [refresh] when the server has a newer one. */
    private suspend fun updateBookList(installer: Installer, repo: String, refresh: Boolean) {
        // An empty SWORD catalog is valid; only a missing or unreadable cache needs recovery.
        // The timestamp alone cannot prove presence because the cache may have been cleared.
        val cacheMissing = if (installer is AbstractSwordInstaller) !installer.hasCachedBookList()
            else installer.getBooks().isEmpty()
        if (!refresh && !cacheMissing) return
        Log.w(TAG, "Reloading book list")

        val indexLastUpdated = installer.indexLastUpdated()!!
        if(cacheMissing || indexLastUpdated == 0L || indexLastUpdated > settings.getLong("repo-$repo-updated", 0)) {
            installer.reloadBookList()
            if (installer is AbstractSwordInstaller) {
                // It only logs a catalog that it cannot store: forget the earlier list, to see what the device has now.
                installer.close()
                if (!installer.hasCachedBookList()) throw InstallException("Unreadable catalog of $repo")
            }
            settings.setLong("repo-$repo-updated", indexLastUpdated)
        }
        // Only here, where the server answered: an ordinary load must not end the failure of an overlapping refresh.
        failures.remove(repo)
    }

    /**
     * Install a book, overwriting it if the book to be installed is newer.
     *
     * @param repositoryName
     * the name of the repository from which to get the book
     * @param book
     * the book to get
     * @throws BookException
     * @throws InstallException
     */
    suspend fun installBook(repositoryName: String, book: Book) {
        val bookInitials = book.initials

        val installer = installManager.getInstaller(repositoryName)
            // Deleted or renamed by the user while the document waited for its turn.
            ?: throw InstallException("Repository $repositoryName is no longer available")
        val jobId = Progress.INSTALL_BOOK.replace("%s", book.repoIdentity)
        installer.install(book, jobId)
        // Make sure it refreshes existing doc

        // reload metadata to ensure the correct location is set, otherwise maps won't show
        val metadata = book.bookMetaData as SwordBookMetaData
        try { metadata.reload { true } } catch (e: BookException) {
            Log.e(TAG, "Can't reload metadata", e)
        }

        // InstallWatcher does not know about repository, so let's add it here
        book.putProperty(REPOSITORY_KEY, repositoryName)
        Books.installed().getBook(bookInitials)?.putProperty(REPOSITORY_KEY, repositoryName)
        recordRepository(watcher, bookInitials, repositoryName)
    }

    companion object {
        /**
         * Stores [repositoryName] in the backup-db row of [bookInitials]. Queued behind the row insert that
         * `install()`'s bookAdded event queued ([BookInstallWatcher.updateRow]); a direct DAO update would find
         * no row yet, or be overwritten by the delete-and-reinsert of a reinstall.
         */
        @VisibleForTesting suspend fun recordRepository(watcher: BookInstallWatcher, bookInitials: String, repositoryName: String) {
            watcher.updateRow(bookInitials) { row -> row?.apply { repository = repositoryName } }
        }

        const val REPOSITORY_KEY = "SourceRepository"
        const val TAG = "DownloadManager"
    }

}
