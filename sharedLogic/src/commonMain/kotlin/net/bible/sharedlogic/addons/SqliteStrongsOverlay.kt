package net.bible.sharedlogic.addons

import androidx.sqlite.SQLiteConnection
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import net.bible.service.db.openSqliteImmutable
import net.bible.sharedcore.log.Log
import net.bible.sharedlogic.platform.StrongsAddonRef
import okio.FileSystem
import okio.Path
import org.crosswire.jsword.book.strongs.StoredTags
import org.crosswire.jsword.book.strongs.StrongsOverlay
import kotlin.concurrent.Volatile

/**
 * The database of a Strong's add-on, format 1. The file is open only while a chapter is read: installing and removing
 * modules replaces and deletes files before anyone is told, which Windows refuses while a file is open.
 */
internal class SqliteStrongsOverlay private constructor(private val ref: StrongsAddonRef) : StrongsOverlay {
    override val id: String get() = ref.initials
    override val version: String get() = ref.version

    /** Whether a read failed. The file is damaged or was replaced; this object must not be used any more. */
    @Volatile var failed = false
        private set

    private val lock = SynchronizedObject()

    /** The chapters read last, the latest at the end. */
    private val chapters = LinkedHashMap<String, Map<String, StoredTags>>()

    override fun tags(osisId: String): StoredTags? {
        val chapter = osisId.substringBeforeLast('.', "")
        if ('.' !in chapter) return null // not a verse
        return synchronized(lock) {
            val verses = chapters.remove(chapter) ?: readChapter(chapter)
            chapters[chapter] = verses
            if (chapters.size > MAX_CHAPTERS) chapters.remove(chapters.keys.first())
            verses[osisId]
        }
    }

    private fun readChapter(chapter: String): Map<String, StoredTags> = try {
        openSqliteImmutable(ref.path.toString()).use { db ->
            // '/' is the character after '.', so this is every id that begins with "<chapter>.".
            db.prepare("SELECT osisId, chk, tags FROM verse WHERE osisId >= ? AND osisId < ?").use { st ->
                st.bindText(1, "$chapter.")
                st.bindText(2, "$chapter/")
                buildMap { while (st.step()) put(st.getText(0), StoredTags(st.getLong(1), st.getText(2))) }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        failed = true
        throw e
    }

    companion object {
        private const val TAG = "SqliteStrongsOverlay"
        private const val FORMAT = 1L
        private const val MAX_CHAPTERS = 8

        /** The add-on [ref], or null when its file is missing, damaged or of another format. */
        fun open(ref: StrongsAddonRef): SqliteStrongsOverlay? {
            val problem = try {
                openSqliteImmutable(ref.path.toString()).use { problemIn(it, ref.path) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
            if (problem == null) return SqliteStrongsOverlay(ref)
            Log.w(TAG, "Strong's add-on ${ref.initials} is not used: $problem")
            return null
        }

        private fun problemIn(db: SQLiteConnection, path: Path): String? {
            // SQLite itself does not notice when only a part of the last page is missing.
            val size = FileSystem.SYSTEM.metadata(path).size
            if (size != db.text("PRAGMA page_count")!!.toLong() * db.text("PRAGMA page_size")!!.toLong()) return "truncated file"
            val format = db.text("SELECT value FROM meta WHERE key = 'format'")
            if (format?.toLongOrNull() != FORMAT) return "format $format"
            db.prepare("SELECT osisId, chk, tags FROM verse").close()
            return null
        }

        /** The first value of the first row, null when there is no row. */
        private fun SQLiteConnection.text(sql: String): String? = prepare(sql).use { if (it.step()) it.getText(0) else null }
    }
}
