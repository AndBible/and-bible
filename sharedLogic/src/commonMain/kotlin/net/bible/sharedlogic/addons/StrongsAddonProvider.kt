package net.bible.sharedlogic.addons

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import net.bible.sharedcore.log.Log
import net.bible.sharedlogic.platform.StrongsAddonRef
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.strongs.StrongsOverlay
import org.crosswire.jsword.book.strongs.StrongsOverlayProvider
import kotlin.concurrent.Volatile

private const val TAG = "StrongsAddonProvider"

/**
 * Gives an installed Bible the Strong's add-on whose `AndBibleStrongsFor` names it. Of several, the usable one whose
 * initials sort first. What it finds is kept until [clear], which must follow every change of the installed books.
 *
 * [catalog] and [installed] take the lock of [Books]. A thread that holds it can call this class (listeners of [Books]
 * do), so they are never called under a lock of this class.
 */
class StrongsAddonProvider(
    private val catalog: () -> List<StrongsAddonRef>,
    private val installed: () -> List<Book> = { Books.installed().getBooks() },
) : StrongsOverlayProvider {
    @Volatile private var known = Known()

    fun clear() {
        known = Known()
    }

    override fun overlayFor(book: Book): StrongsOverlay? = known.overlayFor(book)

    /** [clear] replaces the whole object, so that an answer found from an older list of books is not kept. */
    private inner class Known {
        /** By target initials in lower case. */
        @Volatile private var addons: Map<String, List<StrongsAddonRef>>? = null
        private val lock = SynchronizedObject()
        private val targets = HashMap<String, Target>()

        fun overlayFor(book: Book): StrongsOverlay? {
            val key = book.initials.lowercase()
            val refs = (addons ?: listAddons().also { addons = it })[key] ?: return null
            val target = synchronized(lock) { targets[key] }
                ?: Target(key, refs).let { found -> synchronized(lock) { targets.getOrPut(key) { found } } }
            return if (target.books.any { it === book }) target.overlay else null
        }

        private fun listAddons(): Map<String, List<StrongsAddonRef>> = try {
            catalog().groupBy { it.target.lowercase() }.mapValues { (_, refs) -> refs.sortedBy { it.initials } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Listing the Strong's add-ons failed", e)
            emptyMap()
        }
    }

    private inner class Target(key: String, refs: List<StrongsAddonRef>) {
        /** The installed Bibles themselves: an entry of a repository's catalogue can have the same initials. */
        val books: List<Book> = installed().filter { it.bookCategory == BookCategory.BIBLE && it.initials.lowercase() == key }

        private val usable: List<SqliteStrongsOverlay> =
            if (books.isEmpty()) emptyList() else refs.mapNotNull(SqliteStrongsOverlay::open)

        val overlay: StrongsOverlay? get() = usable.firstOrNull { !it.failed }

        init {
            if (usable.size > 1) Log.i(TAG, "Strong's add-ons for ${refs.first().target}: ${usable.map { it.id }}, the first is used")
        }
    }
}
