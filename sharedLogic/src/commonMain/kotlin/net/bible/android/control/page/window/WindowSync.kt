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

package net.bible.android.control.page.window

import net.bible.sharedlogic.util.currentTimeMillis
import androidx.annotation.VisibleForTesting
import net.bible.sharedcore.log.Log
import debounce
import net.bible.android.control.PassageChangeMediator
import net.bible.android.common.toV11n
import net.bible.android.control.page.CurrentPage
import net.bible.android.control.page.DocumentCategory
import net.bible.android.control.page.VersePage
import net.bible.sharedlogic.platform.NightModeState
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import org.koin.mp.KoinPlatform

import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.passage.Key
import org.crosswire.jsword.passage.KeyUtil
import org.crosswire.jsword.passage.Verse

class WindowSync(private val windowRepository: WindowRepository) {
    private val syncLock = reentrantLock()
    private val nightModeState: NightModeState by lazy { KoinPlatform.getKoin().get() }
    private var lastSyncWasInNightMode: Boolean = false
    var lastForceSyncAll: Long = currentTimeMillis()
        private set

    fun setResyncRequired() {
        lastForceSyncAll = currentTimeMillis()
    }

    fun reloadAllWindows(force: Boolean = false) {
        if(force)
            setResyncRequired()

        for (window in windowRepository.visibleWindows) {
            // Not updateOrScroll: a load that started before this call and finishes now makes the window look up to date.
            if (force) window.loadText() else window.updateOrScroll()
        }
        lastSyncWasInNightMode = nightModeState.nightMode
    }

    /** Synchronise the inactive key and inactive screen with the active key and screen if required */
    fun synchronizeWindows(sourceWindow_: Window? = null, noDelay: Boolean = false) {
        Log.i(TAG, "synchronizeWindows ${sourceWindow_}...")

        // if maximized mode and current active window is not in sync, then get previous window that was in sync
        val lastSyncWindow = windowRepository.lastSyncWindow
        val sourceWindow: Window =
            sourceWindow_ ?: if (lastSyncWindow != null && !windowRepository.activeWindow.isSynchronised)
                lastSyncWindow
            else windowRepository.activeWindow

        if(noDelay)
            immediateSynchronizeWindows(sourceWindow)
        else
            delayedSynchronizeWindows(sourceWindow)
    }

    val scope get() = windowRepository.scope
    private val delayedSynchronizeWindows: (sourceWindow: Window) -> Unit
        = debounce(200, scope) { sourceWindow -> immediateSynchronizeWindows(sourceWindow) }

    private fun immediateSynchronizeWindows(sourceWindow: Window) = syncLock.withLock {
        Log.i(TAG, "...delayedSynchronizeWindows $sourceWindow")

        val activePage = sourceWindow.pageManager.currentPage
        var targetActiveWindowKey = activePage.singleKey

        val inactiveWindowList = windowRepository.getWindowsToSynchronise(sourceWindow)

        if (lastSyncWasInNightMode != nightModeState.nightMode) {
            setResyncRequired()
            // Remember it here too: otherwise every sync (each window reload reports a verse, which
            // syncs again) forces another resync until reloadAllWindows runs, i.e. a reload loop.
            lastSyncWasInNightMode = nightModeState.nightMode
        }

        if (isSynchronizableVerseKey(activePage) && sourceWindow.isSynchronised) {
            var anyBibleVerseChanged = false
            for (inactiveWindow in inactiveWindowList.filter { it.syncGroup == sourceWindow.syncGroup }) {
                val inactivePage = inactiveWindow.pageManager.currentPage
                val inactiveWindowKey = inactivePage.singleKey
                var inactiveUpdated = false

                if (inactiveWindow.isSynchronised && !windowLacksBook(inactiveWindow, targetActiveWindowKey)) {
                    // inactive screen may not be displayed (e.g. if viewing a dict) but if switched to the key must be correct
                    // Only Bible and cmtry are synch'd and they share a Verse key
                    if (updateInactiveBibleKey(inactiveWindow, targetActiveWindowKey)) anyBibleVerseChanged = true

                    if (isSynchronizableVerseKey(inactivePage) && inactiveWindow.isVisible) {
                        // re-get as it may have been mapped to the correct v11n
                        // this looks odd but the inactivePage key has already been updated to the activeScreenKey
                        // (a per-window value: the shared target must stay the source's key for the later windows)
                        val windowTargetKey = inactivePage.singleKey

                        // prevent infinite loop as each screen update causes a synchronise by comparing last key
                        // only update pages if empty or synchronised
                        if (inactiveWindow.lastUpdated < lastForceSyncAll
                            || windowTargetKey != inactiveWindowKey
                        ) {
                            updateInactiveWindow(
                                inactiveWindow,
                                inactivePage,
                                windowTargetKey,
                                inactiveWindowKey
                            )
                            inactiveUpdated = true
                        }
                    }
                }

                // force inactive screen to display something otherwise it may be initially blank
                // or if nightMode has changed then force an update. A hidden window loads nothing (Window.loadText),
                // and it never gets a lastUpdated, so without the isVisible check every pass would visit it (#4265).
                if (!inactiveUpdated && inactiveWindow.isVisible && inactiveWindow.lastUpdated < lastForceSyncAll) {
                    // force an update of the inactive page to prevent blank screen
                    updateInactiveWindow(inactiveWindow, inactivePage, inactiveWindowKey, inactiveWindowKey)
                }

            }
            // One notification for the whole pass: each one rebuilds the toolbar and the window rail (#4265).
            if (anyBibleVerseChanged) PassageChangeMediator.onBibleVerseSelected()
        }
    }

    /**
     * True when the window's current verse page (Bible or synchronised commentary, whose versification is what
     * its shared verse is kept in) has a versification without the target's book, e.g. a deuterocanon verse and
     * a Bible without those books. Such a window keeps its position: a key for a nonexistent book loads an error
     * document (#4274). A KJVA-versified module that merely has no apocrypha texts is not detected.
     */
    private fun windowLacksBook(window: Window, targetKey: Key?): Boolean {
        val v11n = (window.pageManager.currentPage as? VersePage)?.versification
            ?: window.pageManager.currentBible.versification
        val verse = targetKey as? Verse ?: return false
        return !v11n.containsBook(verse.toV11n(v11n).book)
    }

    /** Only call if screens are synchronised.  Update synch'd keys even if inactive page not
     * shown so if it is shown then it is correct. Returns whether the window's verse changed; the caller
     * announces the change once per pass.
     */
    private fun updateInactiveBibleKey(inactiveWindow: Window, activeWindowKey: Key?): Boolean =
        inactiveWindow.pageManager.currentBible.setKeyWithoutNotification(activeWindowKey)

    /** refresh/synch inactive screen if required
     */
    private fun updateInactiveWindow(inactiveWindow: Window, inactivePage: CurrentPage?, targetKey: Key?, inactiveWindowKey: Key?) {
        // standard null checks
        if (targetKey != null && inactivePage != null) {
            // Not just bibles and commentaries get this far so NOT always fine to convert key to verse
            val targetVerse = if (targetKey is Verse) KeyUtil.getVerse(targetKey) else null
            val bookCategory = inactivePage.documentCategory
            val isGeneralBook = DocumentCategory.GENERAL_BOOK == bookCategory
            val isBible = DocumentCategory.BIBLE == bookCategory
            val isMyNotes = DocumentCategory.MYNOTE == bookCategory
            val isCommentary = DocumentCategory.COMMENTARY == bookCategory
            val isUnsynchronizedCommentary = !inactiveWindow.isSynchronised && isCommentary
            val isSynchronizedCommentary = inactiveWindow.isSynchronised && isCommentary
            val currentVerse = if (inactiveWindowKey is Verse) {KeyUtil.getVerse(inactiveWindowKey)} else null

            // update inactive screens as smoothly as possible i.e. just jump/scroll if verse is on current page
            if(lastForceSyncAll > inactiveWindow.lastUpdated) {
                inactiveWindow.loadText()

            } else {
                if ((isBible||isMyNotes) && currentVerse != null && targetVerse != null) {
                    if(targetVerse.book == currentVerse.book && inactiveWindow.hasChapterLoaded(targetVerse.chapter)) {
                        inactiveWindow.bibleView?.let { view -> scrollSecondaryWindow(view.listenEvents, targetVerse, view::scrollOrJumpToVerse) }
                    } else if(targetVerse != currentVerse) {
                        inactiveWindow.loadText()
                    }
                } else if ((isGeneralBook || isUnsynchronizedCommentary) && inactiveWindow.initialized) {
                    //UpdateInactiveScreenTextTask().execute(inactiveWindow)
                    // Do not update! Updating would reset page position.
                } else if ( isSynchronizedCommentary && targetVerse != currentVerse ) {
                    // synchronized commentary
                    inactiveWindow.loadText()
                }
            }
        }
    }

    /** Only Bibles and commentaries have the same sort of key and can be synchronized
     */
    private fun isSynchronizableVerseKey(page: CurrentPage?): Boolean {
        var result = false
        // various null checks then the test
        if (page != null) {
            val document = page.currentDocument
            if (document != null) {
                val bookCategory = document.bookCategory
                // The important part
                result = BookCategory.BIBLE == bookCategory || BookCategory.COMMENTARY == bookCategory
            }
        }
        return result
    }

    companion object {
        const val TAG = "WindowSync"
    }
}

/**
 * The secondary-window scroll that used to travel as `ScrollSecondaryWindowEvent`. A view that is
 * not listening is skipped, as the bus skipped it (its registration lived in `listenEvents`).
 */
@VisibleForTesting
fun scrollSecondaryWindow(listening: Boolean, verse: Verse, scroll: (Verse) -> Unit) {
    if (listening) scroll(verse)
}
