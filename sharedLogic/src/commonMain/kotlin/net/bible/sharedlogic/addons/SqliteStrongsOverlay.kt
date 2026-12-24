package net.bible.sharedlogic.addons

import androidx.sqlite.SQLiteConnection
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import net.bible.service.db.openSqliteImmutable
import net.bible.sharedcore.log.Log
import net.bible.sharedlogic.platform.StrongsAddonRef
import okio.FileSystem
import org.crosswire.jsword.book.strongs.StoredTags
import org.crosswire.jsword.book.strongs.StrongsOverlay
import org.crosswire.jsword.book.strongs.StrongsTags

/**
 * The database of a Strong's add-on, format 1. The file is open only while a chapter is read: installing and removing
 * modules replaces and deletes files before anyone is told, which Windows refuses while a file is open.
 *
 * The file comes from anyone. What is wrong in all of it is found by [open]; what is wrong in one place means that the
 * verses there have no numbers, and never that the add-on is absent: the search index is made for the add-on by its
 * name and version, and would be outdated after every start of the app.
 */
internal class SqliteStrongsOverlay private constructor(private val ref: StrongsAddonRef) : StrongsOverlay {
    override val id: String get() = ref.initials
    override val version: String get() = ref.version

    private val lock = SynchronizedObject()

    /** The chapters read last, the latest at the end. */
    private val chapters = LinkedHashMap<String, Map<String, StoredTags>>()
    private var failureReported = false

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

    /** The usable rows of [chapter]; none when it cannot be read. */
    private fun readChapter(chapter: String): Map<String, StoredTags> = try {
        openSqliteImmutable(ref.path.toString()).use { db ->
            // '/' is the character after '.', so this is every id that begins with "<chapter>.".
            db.prepare(
                "SELECT osisId, chk, tags FROM verse WHERE osisId >= ? AND osisId < ? AND typeof(chk) = 'integer' " +
                    "AND typeof(tags) = 'text' AND length(tags) <= ${StrongsTags.MAX_LENGTH} LIMIT $MAX_VERSES"
            ).use { st ->
                st.bindText(1, "$chapter.")
                st.bindText(2, "$chapter/")
                buildMap { while (st.step()) put(st.getText(0), StoredTags(st.getLong(1), st.getText(2))) }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (!failureReported) Log.e(TAG, "Reading $chapter of Strong's add-on $id failed; what cannot be read has no numbers", e)
        failureReported = true
        emptyMap()
    }

    companion object {
        private const val TAG = "SqliteStrongsOverlay"
        private const val FORMAT = 1L
        private const val MAX_CHAPTERS = 8

        /** No chapter has nearly as many verses. */
        private const val MAX_VERSES = 1000

        /** SQLite can read a row of any length into memory. An add-on for a whole Bible has some 5 MB. */
        private const val MAX_FILE_SIZE = 64L * 1024 * 1024

        /** The add-on [ref], or null when its file is missing, damaged or of another format. */
        fun open(ref: StrongsAddonRef): SqliteStrongsOverlay? {
            val problem = try {
                val size = FileSystem.SYSTEM.metadata(ref.path).size ?: 0
                if (size > MAX_FILE_SIZE) "$size bytes" else openSqliteImmutable(ref.path.toString()).use { problemIn(it, size) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
            if (problem == null) return SqliteStrongsOverlay(ref)
            Log.w(TAG, "Strong's add-on ${ref.initials} is not used: $problem")
            return null
        }

        private fun problemIn(db: SQLiteConnection, size: Long): String? {
            // SQLite itself does not notice when only a part of the last page is missing.
            if (size != db.text("PRAGMA page_count")!!.toLong() * db.text("PRAGMA page_size")!!.toLong()) return "truncated file"
            // A view or a generated column would run SQL of the file's author.
            val tables = db.text("SELECT count(*) FROM pragma_table_list WHERE schema = 'main' AND type = 'table' AND name IN ('meta', 'verse')")
            val generated = db.text("SELECT count(*) FROM pragma_table_xinfo('verse') WHERE hidden <> 0")
            val generatedMeta = db.text("SELECT count(*) FROM pragma_table_xinfo('meta') WHERE hidden <> 0")
            if (tables != "2" || generated != "0" || generatedMeta != "0") return "not the plain tables meta and verse"
            val format = db.text("SELECT value FROM meta WHERE key = 'format'")
            if (format?.toLongOrNull() != FORMAT) return "format $format"
            db.prepare("SELECT osisId, chk, tags FROM verse").close()
            return null
        }

        /** The first value of the first row, null when there is no row. */
        private fun SQLiteConnection.text(sql: String): String? = prepare(sql).use { if (it.step()) it.getText(0) else null }
    }
}
