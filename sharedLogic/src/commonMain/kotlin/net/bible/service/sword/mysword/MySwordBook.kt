/*
 * Copyright (c) 2022-2023 Martin Denham, Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.service.sword.mysword

import androidx.annotation.VisibleForTesting
import net.bible.sharedcore.log.Log
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement
import net.bible.sharedcore.platform.AppDirectories
import net.bible.sharedlogic.sync.withMonitor
import net.bible.sharedlogic.platform.ReadOnlyModuleDbOpener
import net.bible.service.db.queryFirst
import net.bible.service.db.queryRows
import net.bible.service.db.textOrNull
import net.bible.service.sword.ModuleIndexLookup
import net.bible.service.sword.SqliteSwordDriver
import net.bible.service.sword.isRtlLanguage
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.book.BookCategory
import org.crosswire.jsword.book.Books
import org.crosswire.jsword.book.KeyType
import org.crosswire.jsword.book.basic.AbstractBook
import org.crosswire.jsword.book.sword.AbstractKeyBackend
import org.crosswire.jsword.book.sword.Backend
import org.crosswire.jsword.book.sword.BookType
import org.crosswire.jsword.book.sword.SwordBook
import org.crosswire.jsword.book.sword.SwordBookMetaData
import org.crosswire.jsword.book.sword.SwordDictionary
import org.crosswire.jsword.book.sword.state.OpenFileState
import org.crosswire.jsword.index.IndexManagerFactory
import org.crosswire.jsword.index.IndexStatus
import org.crosswire.jsword.passage.DefaultLeafKeyList
import org.crosswire.jsword.passage.Key
import org.crosswire.jsword.passage.KeyUtil
import okio.IOException
import okio.Path.Companion.toPath
import org.crosswire.common.util.NetUtil
import okio.FileSystem
import net.bible.service.sword.epub.child
import okio.Path
import org.crosswire.common.util.KFiles
import org.koin.mp.KoinPlatform

private fun getConfig(data: MySwordModuleInfo): String {
    var conf = """
[${data.initials}]
Description=${data.description}
Abbreviation=${data.abbreviation}
Category=${data.category}
AndBibleMySwordModule=1
AndBibleDbFile=${data.moduleFileName}
Lang=${data.language}
Version=0.0
Encoding=UTF-8
LCSH=Bible
SourceType=OSIS
ModDrv=zText
BlockType=BOOK
Versification=KJVA"""
    if(data.rightToLeft || isRtlLanguage(data.language)) {
        conf += "\nDirection=RtoL"
    }
    if(data.isStrongsDict) {
        conf += "\nFeature=GreekDef"
        conf += "\nFeature=HebrewDef"
    }
    if(data.hasStrongs) {
        conf += "\nGlobalOptionFilter = OSISStrongs"
        conf += "\nGlobalOptionFilter = OSISMorph"
    }
    return conf
}

const val TAG = "MySwordBook"

class MySwordModuleInfo (
    val moduleFileName: String,
    val initials: String,
    val title: String,
    val description: String,
    val abbreviation: String,
    val version: String,
    val rightToLeft: Boolean,
    val isStrongsDict: Boolean,
    val hasStrongs: Boolean,
    val language: String,
    val category: String,
)

class SqliteVerseBackendState(private val sqliteFile: Path): OpenFileState {
    constructor(sqliteFile: Path, metadata: SwordBookMetaData): this(sqliteFile) {
        this.metadata = metadata
    }

    private var _sqlDb: SQLiteConnection? = null

    val sqlDb: SQLiteConnection get() = withMonitor(this) {
        _sqlDb ?: run {
            Log.i(TAG, "initDatabase ${sqliteFile.name}")
            val db = KoinPlatform.getKoin().get<ReadOnlyModuleDbOpener>().open(sqliteFile)
            _sqlDb = db
            net.bible.service.sword.OpenModuleFiles.opened(sqliteFile, this)
            db
        }
    }

    /**
     * Runs [sql] on the shared read-only connection and maps every row. A bundled-driver connection is
     * not safe for concurrent use (the old framework-style database was), so every query goes through the state's lock.
     */
    fun <T> rows(sql: String, vararg args: Any?, row: (SQLiteStatement) -> T): List<T> =
        withMonitor(this) { sqlDb.queryRows(sql, *args, row = row) }

    /** Like [rows], but maps only the first row, or returns null when there is none. */
    fun <T> firstRow(sql: String, vararg args: Any?, row: (SQLiteStatement) -> T): T? =
        withMonitor(this) { sqlDb.queryFirst(sql, *args, row = row) }

    private val indexLookup = ModuleIndexLookup(TAG, sqliteFile.name) {
        rows(ModuleIndexLookup.TABLE_NAMES_SQL) { it.getText(0) }
    }

    /** The row id that [sql] finds in [table], or -1; see [ModuleIndexLookup]. */
    fun indexIn(table: String, sql: String, vararg args: Any?): Int = withMonitor(this) {
        indexLookup.indexOf(table) { firstRow(sql, *args) { it.getInt(0) } }
    }

    override fun close() {
        withMonitor(this) {
            indexLookup.reset()
            Log.i(TAG, "close database ${sqliteFile.name}")
            _sqlDb?.close()
            _sqlDb = null
            net.bible.service.sword.OpenModuleFiles.closed(sqliteFile, this)
        }
    }

    var metadata: SwordBookMetaData? = null

    private val re = Regex("[^a-zA-z0-9]")
    private fun sanitizeModuleName(name: String): String = name.replace(re, "_")

    override fun getBookMetaData(): SwordBookMetaData {
        return metadata?: withMonitor(this) {
            val db = this.sqlDb
            val dbFile = sqliteFile
            val categoryAbbreviation = dbFile.name.substringBeforeLast('.').substringAfterLast('.', "")
            val category = when(categoryAbbreviation) {
                "bbl" -> "Biblical Texts"
                "cmt" -> "Commentaries"
                "dct" -> "Lexicons / Dictionaries"
                else -> "Illegal"
            }
            val initials = "MySword-" + sanitizeModuleName(dbFile.name.substringBeforeLast('.'))

            val data = db.prepare("select * from details").use {
                val hasRow = it.step()
                val names = it.getColumnNames().map { n -> n.lowercase() }
                val titleColumn = names.indexOf("title")
                val descriptionColumn = names.indexOf("description")
                val abbreviationColumn = names.indexOf("abbreviation")
                val versionColumn = names.indexOf("version")
                val rightToLeftColumn = names.indexOf("righttoleft")
                val strongColumn = names.indexOf("strong")
                val languageColumn = names.indexOf("language")

                fun getString(columnNum: Int, default: String = ""): String =
                    when {
                        columnNum == -1 || !hasRow -> default
                        else -> it.textOrNull(columnNum) ?: default
                    }

                fun getBoolean(columnNum: Int): Boolean =
                    when {
                        columnNum == -1 || !hasRow -> false
                        else -> it.getInt(columnNum) == 1
                    }

                MySwordModuleInfo(
                    initials = initials,
                    title = getString(titleColumn),
                    description = getString(descriptionColumn),
                    abbreviation = getString(abbreviationColumn, initials),
                    version = getString(versionColumn),
                    rightToLeft = getBoolean(rightToLeftColumn),
                    hasStrongs = categoryAbbreviation == "bbl" && getBoolean(strongColumn),
                    language = getString(languageColumn, "eng"),
                    category = category,
                    isStrongsDict = categoryAbbreviation == "dct" && getBoolean(strongColumn),
                    moduleFileName = sqliteFile.toString(),
                )
            }

            val conf = getConfig(data)
            Log.i(TAG, "Creating MySwordBook metadata $initials $category")
            val metadata = SwordBookMetaData(conf.encodeToByteArray(), initials)

            metadata.setDriver(SqliteSwordDriver())
            this.metadata = metadata
            return@withMonitor metadata
        }
    }

    override fun releaseResources() {
        close()
    }

    private var _lastAccess: Long  = 0L
    override fun getLastAccess(): Long = _lastAccess
    override fun setLastAccess(lastAccess: Long) {
        _lastAccess = lastAccess
    }
}

class SqliteBackend(val state: SqliteVerseBackendState, metadata: SwordBookMetaData): AbstractKeyBackend<SqliteVerseBackendState>(metadata),
    net.bible.service.sword.ModuleFileBackend {
    override fun closeModuleFile() = state.close()

    override fun initState(): SqliteVerseBackendState {
        Log.i(TAG, "initState")
        state.sqlDb
        return state
    }

    override fun getCardinality(): Int {
        val table = when(bookMetaData.bookCategory) {
            BookCategory.DICTIONARY -> "dictionary"
            BookCategory.BIBLE -> "bible"
            BookCategory.COMMENTARY -> "commentary"
            else -> throw RuntimeException("Illegal book category")
        }
        return state.firstRow("select count(*) as count from $table") { it.getInt(0) } ?: 0
    }

    // The Cursor-based iterator held a statement open between next() calls. A bundled-driver statement
    // is tied to its connection (closed with the state, shared by every query), so the words are read
    // up front instead, like EpubBackend.iterator does.
    override fun iterator(): MutableIterator<Key> =
        when(bookMetaData.bookCategory) {
            BookCategory.DICTIONARY ->
                state.rows("select word from dictionary") { DefaultLeafKeyList(it.getText(0)) as Key }
                    .toMutableList().iterator()
            else -> super.iterator()
        }

    override fun get(index: Int): Key {
        when(bookMetaData.bookCategory) {
            BookCategory.DICTIONARY -> {
                try {
                    val topic = state.firstRow("select word from dictionary WHERE _rowid_ = ?", index) { it.getText(0) }
                        ?: throw IndexOutOfBoundsException("Error getting index $index")
                    return DefaultLeafKeyList(topic)
                } catch (e: SQLiteException) {
                    Log.e(TAG, "Error getting index $index", e)
                    throw IndexOutOfBoundsException("Error getting index $index")
                }
            }
            else -> throw RuntimeException("Per-index lookup unsupported")
        }
    }

    private fun indexOfBible(that: Key): Int {
        val verse = KeyUtil.getVerse(that)
        return state.indexIn("bible", "select _rowid_ from bible WHERE book = ? AND chapter = ? AND verse = ?",
            "${bibleBookToMySwordInt[verse.book]}", "${verse.chapter}", "${verse.verse}")
    }

    private fun indexOfDictionary(that: Key): Int {
        if(that !is DefaultLeafKeyList) return -1;
        val keyName = that.getName()
        return state.indexIn("dictionary", "select _rowid_ from dictionary WHERE word = ?", keyName)
    }

    private fun indexOfCommentary(that: Key): Int {
        val verse = KeyUtil.getVerse(that)
        return state.indexIn("commentary",
            """select _rowid_ from commentary WHERE book = ? AND 
                            ((chapter = ? AND fromverse <= ? AND
                            toverse >= ?) OR
                            (chapter = ? AND fromverse = ? AND (toverse IS NULL or toverse = 0)))

                            """,
            "${bibleBookToMySwordInt[verse.book]}", "${verse.chapter}", "${verse.verse}", "${verse.verse}", "${verse.chapter}", "${verse.verse}")
    }

    override fun indexOf(that: Key?): Int =
        when(bookMetaData.bookCategory) {
            BookCategory.BIBLE -> indexOfBible(that!!)
            BookCategory.COMMENTARY -> indexOfCommentary(that!!)
            BookCategory.DICTIONARY -> indexOfDictionary(that!!)
            else -> -1
        }

    private fun readBible(state: SqliteVerseBackendState, key: Key): String {
        val verse = KeyUtil.getVerse(key)
        return state.firstRow(
            "select scripture from bible WHERE book = ? AND chapter = ? AND verse = ?",
            "${bibleBookToMySwordInt[verse.book]}", "${verse.chapter}", "${verse.verse}"
        ) { it.getText(0) } ?: throw IOException("Can't read $key")
    }
    private fun readDictionary(state: SqliteVerseBackendState, key: Key): String {
        if(key !is DefaultLeafKeyList) throw RuntimeException("Invalid key");
        val keyName = key.getName()
        return state.firstRow("select data from dictionary WHERE word = ?", keyName) { it.getText(0) }
            ?: throw IOException("Can't read $key")
    }

    private fun readCommentary(state: SqliteVerseBackendState, key: Key): String {
        val verse = KeyUtil.getVerse(key)
        val fromVerse: Int = if(verse.chapter == 1 && verse.verse == 1) 0 else verse.verse
        val toVerse = verse.verse

        return state.rows(
            """select data from commentary WHERE book = ? AND
                            ((chapter = ? AND fromverse <= ? AND toverse >= ?) OR
                            (chapter = ? AND fromverse = ? AND (toverse IS NULL OR toverse = 0)))
                """,
            "${bibleBookToMySwordInt[verse.book]}", "${verse.chapter}", "$toVerse", "$fromVerse", "${verse.chapter}", "$toVerse"
        ) { it.getText(0) }.joinToString {"<div>$it</div>"}
    }

    private val strongsMorphRe = Regex("""(\w+)<W([GH])(\d+)><WT([a-zA-Z\d\-]+)( l="([^"]+)")?>""")
    private val strongsRe = Regex("""(\w+)<W([GH]\d+)>(<W([GH]\d+)>)?(<W([GH]\d+)>)?""")
    private val morphRe = Regex("""<WT([a-zA-Z\d\-]+)( l="([^"]+)")?>""")
    private val tagEndRe = Regex("""<(Ts|Fi|Fo|q|e|t|x|h|g)>""")
    private val singleTagRe = Regex("""<(CM|CL|PF\d|Pl\d|Cl|D|wh|wg|wt|br)>""")

    // MySword has weird non-xml tags, so we need to do some transformation here.
    // https://www.mysword.info/modules-format
    private fun transformMySwordTags(mySwordText: String): String = mySwordText
        .replace(strongsMorphRe) { m ->
            val word = m.groups[1]!!.value
            val lang = m.groups[2]!!.value
            val strongsNum = m.groups[3]!!.value
            val morphCode = m.groups[4]!!.value
            "<w lemma=\"strong:${lang}${strongsNum}\" morph=\"strongMorph:${morphCode}\">${word}</w>"
        }
        .replace(strongsRe) { m ->
            val word = m.groups[1]!!.value
            val strongs1 = m.groups[2]!!.value
            val strongs2 = m.groups[4]?.value
            val strongs3 = m.groups[6]?.value
            val strongs = listOf(strongs1, strongs2, strongs3).filterNotNull().joinToString(" ") { "strong:$it" }
            "<w lemma=\"$strongs\">${word}</w>"
        }
        .replace(morphRe) { m ->
            val morphCode = m.groups[1]!!.value
            "<w morph=\"strongMorph:${morphCode}\">${morphCode}</w>"
        }
        .replace(tagEndRe) { m ->
            "</${m.groups[1]!!.value.uppercase()}>"
        }
        .replace(singleTagRe) { m ->
            "<${m.groups[1]!!.value}/>"
        }

    override fun readRawContent(state: SqliteVerseBackendState, key: Key?): String = try {
        when (bookMetaData.bookCategory) {
            BookCategory.BIBLE -> transformMySwordTags(readBible(state, key!!))
            BookCategory.COMMENTARY -> transformMySwordTags(readCommentary(state, key!!))
            BookCategory.DICTIONARY -> transformMySwordTags(readDictionary(state, key!!))
            else -> ""
        }
    } catch (e: SQLiteException) {
        throw IOException("Can't read $key", e)
    }
}

val mySwordBible = object: BookType("MySwordBible", BookCategory.BIBLE, KeyType.VERSE) {
    override fun getBook(sbmd: SwordBookMetaData, backend: Backend<*>): Book {
        return SwordBook(sbmd, backend)
    }

    override fun getBackend(sbmd: SwordBookMetaData): Backend<*> {
        val file = NetUtil.toPath(sbmd.location!!).child("module.mybible")
        val state = SqliteVerseBackendState(file, sbmd)
        return SqliteBackend(state, sbmd)
    }
}

val mySwordCommentary = object: BookType("MySwordCommentary", BookCategory.COMMENTARY, KeyType.VERSE) {
    override fun getBook(sbmd: SwordBookMetaData, backend: Backend<*>): Book {
        return SwordBook(sbmd, backend)
    }

    override fun getBackend(sbmd: SwordBookMetaData): Backend<*> {
        val file = NetUtil.toPath(sbmd.location!!).child("module.mybible")
        val state = SqliteVerseBackendState(file, sbmd)
        return SqliteBackend(state, sbmd)
    }
}

val mySwordDictionary = object: BookType("MySwordDictionary", BookCategory.DICTIONARY, KeyType.LIST) {
    override fun getBook(sbmd: SwordBookMetaData, backend: Backend<*>): Book {
        return SwordDictionary(sbmd, backend)
    }

    override fun getBackend(sbmd: SwordBookMetaData): Backend<*> {
        val file = NetUtil.toPath(sbmd.location!!).child("module.mybible")
        val state = SqliteVerseBackendState(file, sbmd)
        return SqliteBackend(state, sbmd)
    }
}

/**
 * Opens and registers one MySword module. A database that was never a module ([net.bible.service.sword.isForeignDatabase])
 * is skipped with a log line only. A module that cannot be opened is reported to the user (#4293) unless
 * [reportFailure] is false (the caller shows the failure itself); [deferReport] collects the report for the scan's
 * single [net.bible.service.sword.flushModuleLoadFailures] summary instead of showing it at once.
 * [replaceRegistered] (a module file replaced in place, see [net.bible.service.sword.publishModuleFile]) registers it in
 * place of a book already registered from the same file.
 * @return whether the module is (now or already) registered.
 */
fun addMySwordBook(
    file: Path,
    startupDiscovery: Boolean = false,
    reportFailure: Boolean = true,
    deferReport: Boolean = startupDiscovery,
    replaceRegistered: Boolean = false,
): Boolean {
    if (!KFiles.isFile(file)) return false
    val state = SqliteVerseBackendState(file)
    // An open connection keeps the file locked on Windows, so it could not be put back or replaced (#4293).
    try {
        val metadata = try { state.getBookMetaData() } catch (err: SQLiteException) {
            if (net.bible.service.sword.isForeignDatabase { state.sqlDb }) {
                Log.i(TAG, "Skipping $file: not a MySword module")
            } else {
                Log.e(TAG, "Failed to load MySword module $file", err)
                if (reportFailure) net.bible.service.sword.reportModuleLoadFailure(file, err, deferReport)
            }
            state.close()
            return false
        }
        return net.bible.service.sword.registerSqliteModuleBook(
            file, metadata.initials, startupDiscovery, replaceRegistered, closeState = state::close,
        ) {
            val backend = SqliteBackend(state, metadata)
            val book =
                if (metadata.bookCategory == BookCategory.DICTIONARY)
                    SwordDictionary(metadata, backend)
                else
                    SwordBook(metadata, backend)
            // Existence only (this can run on Main); revalidateSearchIndexStatuses does the full check in the background.
            metadata.indexStatus =
                if (IndexManagerFactory.getIndexManager().isIndexed(book)) IndexStatus.DONE else IndexStatus.UNDONE
            book
        }
    } catch (e: Throwable) {
        state.close()
        throw e
    }
}

/** The `mysword` module folder, resolved through the [AppDirectories] port at call time. */
@VisibleForTesting fun mySwordModulesDir(): Path = KoinPlatform.getKoin().get<AppDirectories>().modulesDir / "mysword"

/** Scans the folder and registers its modules. Open failures are collected: the caller flushes them once ([net.bible.service.sword.flushModuleLoadFailures]). */
fun addManuallyInstalledMySwordBooks(startupDiscovery: Boolean = false) {
    val dir = mySwordModulesDir()
    if(!KFiles.isDirectory(dir)) return
    // A publish killed half-way (#4293) is repaired before the scan. A direct import may already be running: recovery
    // waits for its publish and leaves its new file alone.
    if (startupDiscovery) net.bible.service.sword.recoverInterruptedModulePublishes(dir)
    // An unreadable folder must not crash startup (okio's listRecursively throws on it, File.canRead guarded it before)
    if (KFiles.listOrNull(dir) == null) return

    for(f in FileSystem.SYSTEM.listRecursively(dir)) {
        if(KFiles.isFile(f) && f.toString().lowercase().endsWith(".mybible")) {
            addMySwordBook(f, startupDiscovery, deferReport = true)
        }
    }
}

val Book.isManuallyInstalledMySwordBook get() = bookMetaData.getProperty("AndBibleMySwordModule") != null
