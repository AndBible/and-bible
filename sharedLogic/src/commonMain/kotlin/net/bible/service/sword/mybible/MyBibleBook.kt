/*
 * Copyright (c) 2022-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

import kotlinx.coroutines.CancellationException
import net.bible.sharedcore.log.Log
import androidx.annotation.VisibleForTesting
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement
import net.bible.sharedcore.platform.AppDirectories
import net.bible.service.db.queryFirst
import net.bible.service.db.queryRows
import net.bible.service.db.textOrNull
import net.bible.service.sword.ModuleIndexLookup
import net.bible.service.sword.SqliteSwordDriver
import org.crosswire.jsword.passage.NoSuchKeyException
import org.crosswire.jsword.passage.PassageKeyFactory
import net.bible.service.sword.isRtlLanguage
import org.crosswire.jsword.book.Book
import org.crosswire.jsword.versification.Versification
import org.crosswire.jsword.versification.system.Versifications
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
import net.bible.sharedlogic.platform.ReadOnlyModuleDbOpener
import net.bible.sharedlogic.sync.withMonitor
import okio.IOException
import net.bible.service.sword.epub.child
import okio.Path
import okio.Path.Companion.toPath
import org.crosswire.common.util.NetUtil
import org.crosswire.common.util.KFiles
import org.crosswire.common.xml.XMLUtil
import okio.FileSystem
import org.koin.mp.KoinPlatform

fun getConfig(
    initials: String,
    abbreviation: String,
    description: String,
    language: String,
    category: String,
    hasStrongsDef: Boolean = false,
    hasStrongs: Boolean = false,
    hasWordsOfChrist: Boolean = false,
    moduleFileName: String,
    downloadUrl: String = "",
    versification: String = "KJVA",
): String {
    var conf = """
[$initials]
Description=$description
Abbreviation=$abbreviation
Category=$category
AndBibleMyBibleModule=1
AndBibleDbFile=$moduleFileName
AndBibleDownloadUrl=$downloadUrl
Lang=$language
Version=0.0
Encoding=UTF-8
LCSH=Bible
SourceType=OSIS
ModDrv=zText
BlockType=BOOK
Versification=$versification"""
    if(isRtlLanguage(language)) {
        conf += "\nDirection=RtoL"
    }
    if(hasStrongsDef) {
        conf += "\nFeature=GreekDef"
        conf += "\nFeature=HebrewDef"
    }
    if(hasStrongs) {
        conf += "\nGlobalOptionFilter = OSISStrongs"
    }
    if(hasWordsOfChrist) {
        conf += "\nFeature=WordsOfChrist"
    }
    return conf
}

const val TAG = "MyBibleBook"

private val re = Regex("[^a-zA-z0-9]")
fun sanitizeModuleName(name: String): String = name.replace(re, "_")
private fun parseMyBibleBoolean(value: String?): Boolean =
    value.equals("true", ignoreCase = true) || value == "1"

class SqliteVerseBackendState(private val sqliteFile: Path, private val allowVersificationDetection: Boolean = true): OpenFileState {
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

    var hasStories: Boolean = false

    private var metadata: SwordBookMetaData? = null

    override fun getBookMetaData(): SwordBookMetaData {
        return metadata?: withMonitor(this) {
            val dbPath = sqliteFile.toString()
            val initials = "MyBible-" + sanitizeModuleName(sqliteFile.name.substringBeforeLast('.'))
            val abbreviation = sqliteFile.name.substringBeforeLast('.').split(".", limit = 2)[0]
            fun info(name: String): String? =
                firstRow("select value from info where name = ?", name) { it.textOrNull(0) }
            val description = info("description") ?: ""
            val language = info("language") ?: "en"
            val hasStrongsDef = info("is_strong") == "true"
            val hasStrongs = info("strong_numbers") == "true"

            val tables = rows("select name from sqlite_master where type = 'table' AND name not like 'sqlite_%'") {
                it.getText(0)
            }
            val isCommentary = tables.contains("commentaries")
            val isBible = tables.contains("verses")
            val isDictionary = tables.contains("dictionary")
            hasStories = tables.contains("stories")
            val hasWordsOfChrist = if (isBible) {
                try {
                    val hasInfoFlag = rows(
                        "select value from info where name in ('is_words_of_christ', 'words_of_christ', 'is_red_letter', 'red_letter')"
                    ) { parseMyBibleBoolean(it.textOrNull(0)) }.any { it }
                    hasInfoFlag || firstRow(
                        "select 1 from verses where instr(lower(text), '<j>') > 0 limit 1"
                    ) { true } ?: false
                } catch (e: SQLiteException) {
                    Log.w(TAG, "Failed to detect WordsOfChrist support for $dbPath", e)
                    false
                }
            } else {
                false
            }

            val category = when {
                isBible -> "Biblical Texts"
                isCommentary -> "Commentaries"
                isDictionary -> "Lexicons / Dictionaries"
                else -> "Illegal"
            }

            val conf = getConfig(
                initials = initials,
                abbreviation = abbreviation,
                description = description,
                language = language,
                category = category,
                hasStrongsDef = hasStrongsDef,
                hasStrongs = hasStrongs,
                hasWordsOfChrist = hasWordsOfChrist,
                moduleFileName = dbPath,
                versification = if (isBible) MyBibleVersificationStore.resolve(sqliteFile, allowVersificationDetection) { detectVersification().name } else "KJVA",
            )
            Log.i(TAG, "Creating MyBibleBook metadata $initials, $description $language $category")
            val metadata = SwordBookMetaData(conf.encodeToByteArray(), initials)

            metadata.setDriver(SqliteSwordDriver())
            this.metadata = metadata
            return@withMonitor metadata
        }
    }

    /** Picks the versification for the module's chapter bounds and numbering flag, see [detectMyBibleVersification]. */
    private fun detectVersification(): Versification = detectMyBibleVersification(
        rows("select book_number, chapter, max(verse) from verses where chapter > 0 and verse > 0 group by book_number, chapter") {
            MyBibleChapterBound(it.getInt(0), it.getInt(1), it.getInt(2))
        },
        russianNumbering = parseMyBibleBoolean(
            firstRow("select value from info where name = 'russian_numbering'") { it.textOrNull(0) }?.trim()
        ),
    )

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
            BookCategory.BIBLE -> "verses"
            BookCategory.COMMENTARY -> "commentaries"
            else -> throw RuntimeException("Illegal book category")
        }
        try {
            return state.firstRow("select count(*) as count from $table") { it.getInt(0) } ?: 0
        } catch (e: SQLiteException) {
            Log.e(TAG, "Error getting cardinality", e)
            return 0
        }
    }

    // The Cursor-based iterator held a statement open between next() calls. A bundled-driver statement
    // is tied to its connection (closed with the state, shared by every query), so the topics are read
    // up front instead, like EpubBackend.iterator does.
    override fun iterator(): MutableIterator<Key> =
        when(bookMetaData.bookCategory) {
            BookCategory.DICTIONARY ->
                state.rows("select topic from dictionary") { DefaultLeafKeyList(it.getText(0)) as Key }
                    .toMutableList().iterator()
            else -> super.iterator()
        }

    override fun get(index: Int): Key {
        when(bookMetaData.bookCategory) {
            BookCategory.DICTIONARY -> {
                try {
                    val topic = state.firstRow("select topic from dictionary WHERE _rowid_ = ?", index) { it.getText(0) }
                        ?: throw IndexOutOfBoundsException()
                    return DefaultLeafKeyList(topic)
                } catch (e: SQLiteException) {
                    Log.e(TAG, "Error getting key", e)
                    throw IndexOutOfBoundsException()
                }
            }
            else -> throw RuntimeException("Per-index lookup unsupported")
        }
    }

    private fun indexOfBible(that: Key): Int {
        val verse = KeyUtil.getVerse(that)
        return state.indexIn("verses", "select _rowid_ from verses WHERE book_number = ? AND chapter = ? AND verse = ?",
            "${bibleBookToMyBibleInt[verse.book]}", "${verse.chapter}", "${verse.verse}")
    }

    private fun indexOfDictionary(that: Key): Int {
        if(that !is DefaultLeafKeyList) return -1;
        val keyName = that.getName()
        return state.indexIn("dictionary", "select _rowid_ from dictionary WHERE topic = ?", keyName)
    }

    private fun indexOfCommentary(that: Key): Int {
        val verse = KeyUtil.getVerse(that)
        return state.indexIn("commentaries",
            """select _rowid_ from commentaries WHERE book_number = ? AND 
                            (
                                (chapter_number_from <= ? AND verse_number_from <= ? AND
                                 chapter_number_to >= ? AND verse_number_to >= ?
                            ) 
                            OR
                            (chapter_number_from = ? AND verse_number_from = ? AND 
                                (chapter_number_to IS NULL OR chapter_number_to = 0) AND 
                                (verse_number_to IS NULL OR verse_number_to = 0
                            )
                            ))
                            """,
            "${bibleBookToMyBibleInt[verse.book]}", "${verse.chapter}", "${verse.verse}", "${verse.chapter}", "${verse.verse}", "${verse.chapter}", "${verse.verse}")
    }

    override fun indexOf(that: Key?): Int =
        when (bookMetaData.bookCategory) {
            BookCategory.BIBLE -> indexOfBible(that!!)
            BookCategory.COMMENTARY -> indexOfCommentary(that!!)
            BookCategory.DICTIONARY -> indexOfDictionary(that!!)
            else -> -1
        }

    private fun readBible(state: SqliteVerseBackendState, key: Key): String {
        val verse = KeyUtil.getVerse(key)
        var text: String? = state.firstRow(
            "select text from verses WHERE book_number = ? AND chapter = ? AND verse = ?",
            "${bibleBookToMyBibleInt[verse.book]}", "${verse.chapter}", "${verse.verse}"
        ) { it.textOrNull(0) ?: "" } ?: throw IOException("Can't read $key")

        val stories = if(state.hasStories) {
            state.rows(
                "select title from stories WHERE book_number = ? AND chapter = ? AND verse = ?",
                "${bibleBookToMyBibleInt[verse.book]}", "${verse.chapter}", "${verse.verse}"
            ) { it.getText(0) }
        } else {
            arrayListOf()
        }

        val (markup, headings) = stories.partition {
            leadingCrossReferencesRe.replace(it, "").trimStart().startsWith("<")
        }
        val titles = headings.joinToString("") {
            "<title canonical=\"false\" subType=\"x-preverse\">$it</title>"
        }
        // SwordBook inserts the verse marker after preverse material. Keep a leading paragraph
        // break there too, otherwise Vue renders the number on the previous paragraph's last line.
        text = leadingParagraphRe.replace(text.orEmpty()) {
            "<div subType=\"x-preverse\">${it.value}</div>"
        }
        // Already-marked-up story rows can contain structural breaks, not just headings.
        // Preserve their historical passthrough position and visibility.
        return transformCrossReferences(titles + text + markup.joinToString(""))
    }
    private fun readDictionary(state: SqliteVerseBackendState, key: Key): String {
        if(key !is DefaultLeafKeyList) throw RuntimeException("Invalid key");
        val keyName = key.getName()
        return state.firstRow("select definition from dictionary WHERE topic = ?", keyName) { it.getText(0) }
            ?: throw IOException("Can't read $key")
    }

    /**
     * (Trying out Github CoPilot, so writing a detailed comment)
     * Read commentary from sqlite database for key (book_number, chapter, verse) that has table commentaries with columns:
     * book_number, chapter_number_from, verse_number_from, chapter_number_to, verse_number_to, text
     * such that all verses in range (chapter_number_from, verse_number_from) - (chapter_number_to, verse_number_to)
     * are returned in order of increasing chapter_number_from, verse_number_from. Results are joined to a string
     * that puts each result within their own <div> tag.
     */
    private fun readCommentary(state: SqliteVerseBackendState, key: Key): String {
        val verse = KeyUtil.getVerse(key)

        val (fromChap: Int, fromVerse: Int) = if(verse.chapter == 1 && verse.verse == 1) {
            Pair(0, 0)
        } else {
            Pair(verse.chapter, verse.verse)
        }

        val toChap = verse.chapter
        val toVerse = verse.verse

        return state.rows(
            """select text from commentaries WHERE book_number = ? AND 
                            (
                                (chapter_number_from <= ? AND verse_number_from <= ? AND
                                 chapter_number_to >= ? AND verse_number_to >= ?
                            ) 
                            OR
                            (chapter_number_from = ? AND verse_number_from = ? AND 
                                (chapter_number_to IS NULL OR chapter_number_to = 0) AND 
                                (verse_number_to IS NULL OR verse_number_to = 0
                            )
                            ))
                            ORDER BY chapter_number_from, verse_number_from
                            """,
            "${bibleBookToMyBibleInt[verse.book]}", "$toChap", "$toVerse", "$fromChap", "$fromVerse", "$toChap", "$toVerse"
        ) { it.getText(0) }.joinToString {"<div>$it</div>"}
    }

    /** MyBible's x tag contains numeric book IDs, not displayable reference labels. */
    private fun transformCrossReferences(text: String): String {
        if (!crossReferenceRe.containsMatchIn(text)) return text
        val v11n = Versifications.instance().getVersification(bookMetaData.getProperty("Versification"))
            ?: return text
        return crossReferenceRe.replace(text) { crossReference ->
            var previousBookNumber: Int? = null
            crossReference.groupValues[1].split(';').joinToString("; ") { part ->
                val location = part.trim()
                val match = crossReferenceLocationRe.matchEntire(location)
                val explicitBook = if (match != null) {
                    match.groupValues[1].takeIf { it.isNotEmpty() }
                } else {
                    crossReferenceBookRe.find(location)?.groupValues?.get(1)
                }
                // Even a malformed passage or unknown ID must replace the preceding book context.
                if (explicitBook != null) previousBookNumber = explicitBook.toIntOrNull()
                val book = previousBookNumber?.let { myBibleBook(it, v11n) }
                if (match == null || book == null) {
                    location
                } else {
                    try {
                        val passage = match.groupValues[2]
                        if (!v11n.containsBook(book)) {
                            v11n.getLongName(book).takeIf { it.isNotBlank() }
                                ?.let { XMLUtil.escape("$it $passage") } ?: location
                        } else {
                            val key = PassageKeyFactory.instance().getKey(v11n, "${book.osis} $passage")
                            if (key.getOsisRef().isEmpty()) location
                            else "<reference osisRef=\"${key.getOsisRef()}\">${XMLUtil.escape(key.getName())}</reference>"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // A bad reference must not prevent the rest of the verse from being read.
                        location
                    }
                }
            }
        }
    }

    /** Normalize at the source so rendering, reference collection and exports see the same Scripture links. */
    private fun transformVerseLinks(text: String): String {
        // Most entries have no links at all; skip the regexes for them.
        if (!text.contains("<a", ignoreCase = true)) return text
        return anchorRe.replace(text) { anchor ->
            try {
                convertAnchor(anchor)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A malformed link must never blank the entry: keep the original anchor.
                Log.w(TAG, "Cannot convert MyBible link ${anchor.value}", e)
                anchor.value
            }
        }
    }

    private fun convertAnchor(anchor: MatchResult): String {
        val href = attributeRe.findAll(anchor.groupValues[1])
            .firstOrNull { it.groupValues[1].equals("href", ignoreCase = true) }
            ?.let { it.groups[2]?.value ?: it.groups[3]?.value ?: it.groups[4]?.value }
            ?: return anchor.value
        val link = bibleLinkRe.matchEntire(href) ?: return anchor.value
        val v11n = Versifications.instance().getVersification(bookMetaData.getProperty("Versification"))
            ?: return anchor.value
        val book = link.groupValues[1].toIntOrNull()?.let { myBibleBook(it, v11n) } ?: return anchor.value
        val osisRef = try {
            PassageKeyFactory.instance().getKey(v11n, "${book.osis} ${link.groupValues[2]}").getOsisRef()
        } catch (_: NoSuchKeyException) {
            return anchor.value
        }
        // A multi-passage href ("B:10 1:1; 2:3") yields a space-separated osisRef; JSword parses that back
        // (space is a passage delimiter), so one <reference> keeps the original anchor text.
        if (osisRef.isEmpty()) return anchor.value
        return "<reference osisRef=\"$osisRef\">${anchor.groupValues[2]}</reference>"
    }

    override fun readRawContent(state: SqliteVerseBackendState, key: Key?): String =
        try {
            transformVerseLinks(when (bookMetaData.bookCategory) {
                BookCategory.BIBLE -> readBible(state, key!!)
                BookCategory.COMMENTARY -> readCommentary(state, key!!)
                BookCategory.DICTIONARY -> readDictionary(state, key!!)
                else -> ""
            })
        } catch (e: SQLiteException) {
            Log.e(TAG, "Error in readRawContent", e)
            throw IOException("Error in readRawContent", e)
        }
}

private val leadingParagraphRe = Regex("""^\s*(?:<pb\s*/>\s*)+""", RegexOption.IGNORE_CASE)
private val crossReferenceRe = Regex("""<x\s*>(.*?)</x\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val leadingCrossReferencesRe = Regex("""^\s*(?:<x\s*>.*?</x\s*>\s*)+""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val crossReferenceBookRe = Regex("""^(\d+)\s+""")
private val crossReferenceLocationRe = Regex("""(?:(\d+)\s+)?(\d[\d:,\s-]*)""")

// Match whole anchors and tokenize attributes so quoted text or data-href cannot masquerade as href.
private val anchorRe = Regex("""<a\b((?:[^>"']|"[^"]*"|'[^']*')*)>(.*?)</a\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val attributeRe = Regex("""([^\s=]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s]+))""")
// JSword accepts trailing prose as a book reference; MyBible locations must be numeric.
private val bibleLinkRe = Regex("""B:(\d+)\s+(\d[\d:,;\s-]*)""")

val myBibleBible = object: BookType("MyBibleBible", BookCategory.BIBLE, KeyType.VERSE) {
    override fun getBook(sbmd: SwordBookMetaData, backend: Backend<*>): Book {
        return SwordBook(sbmd, backend)
    }

    override fun getBackend(sbmd: SwordBookMetaData): Backend<*> {
        val file = NetUtil.toPath(sbmd.location!!).child("module.SQLite3")
        val state = SqliteVerseBackendState(file, sbmd)
        return SqliteBackend(state, sbmd)
    }
}

val myBibleCommentary = object: BookType("MyBibleCommentary", BookCategory.COMMENTARY, KeyType.VERSE) {
    override fun getBook(sbmd: SwordBookMetaData, backend: Backend<*>): Book {
        return SwordBook(sbmd, backend)
    }

    override fun getBackend(sbmd: SwordBookMetaData): Backend<*> {
        val file = NetUtil.toPath(sbmd.location!!).child("module.SQLite3")
        val state = SqliteVerseBackendState(file, sbmd)
        return SqliteBackend(state, sbmd)
    }
}

val myBibleDictionary = object: BookType("MyBibleDictionary", BookCategory.DICTIONARY, KeyType.LIST) {
    override fun getBook(sbmd: SwordBookMetaData, backend: Backend<*>): Book {
        return SwordDictionary(sbmd, backend)
    }

    override fun getBackend(sbmd: SwordBookMetaData): Backend<*> {
        val file = NetUtil.toPath(sbmd.location!!).child("module.SQLite3")
        val state = SqliteVerseBackendState(file, sbmd)
        return SqliteBackend(state, sbmd)
    }
}

/**
 * Opens and registers one MyBible module. A database that was never a module ([net.bible.service.sword.isForeignDatabase])
 * is skipped with a log line only. A module that cannot be opened is reported to the user (#4293) unless
 * [reportFailure] is false (the caller shows the failure itself); [deferReport] collects the report for the scan's
 * single [net.bible.service.sword.flushModuleLoadFailures] summary instead of showing it at once.
 * [replaceRegistered] (a module file replaced in place, see [net.bible.service.sword.publishModuleFile]) registers it in
 * place of a book already registered from the same file.
 * @return whether the module is (now or already) registered.
 */
fun addMyBibleBook(
    file: Path,
    startupDiscovery: Boolean = false,
    allowVersificationDetection: Boolean = true,
    reportFailure: Boolean = true,
    deferReport: Boolean = startupDiscovery,
    replaceRegistered: Boolean = false,
): Boolean {
    if(!KFiles.isFile(file)) return false
    val state = SqliteVerseBackendState(file, allowVersificationDetection)
    // An open connection keeps the file locked on Windows, so it could not be put back or replaced (#4293).
    try {
        val metadata = try { state.getBookMetaData() } catch (err: SQLiteException) {
            if (net.bible.service.sword.isForeignDatabase { state.sqlDb }) {
                Log.i(TAG, "Skipping $file: not a MyBible module")
            } else {
                Log.e(TAG, "Failed to load MyBible module $file", err)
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

/** The `mybible` module folder, resolved through the [AppDirectories] port at call time. */
@VisibleForTesting fun myBibleModulesDir(): Path = KoinPlatform.getKoin().get<AppDirectories>().modulesDir / "mybible"

private fun installedMyBibleFiles(): List<Path>? = try {
    val dir = myBibleModulesDir()
    // Do not finish migration on an unreadable folder: retry on the next scan instead.
    if (KFiles.isDirectory(dir) && KFiles.listOrNull(dir) == null) null
    else if (KFiles.isDirectory(dir)) FileSystem.SYSTEM.listRecursively(dir)
        .filter { KFiles.isFile(it) && it.name.endsWith(".sqlite3", ignoreCase = true) }.toList()
    else emptyList()
} catch (e: IOException) {
    Log.e(TAG, "Could not scan MyBible modules; retrying on the next scan", e)
    null
}

/** Imports migrate the old tree before publishing new files, without opening/registering old books. */
internal fun migrateLegacyMyBibleModules(): Boolean =
    installedMyBibleFiles()?.let { MyBibleVersificationStore.migrateLegacyModules(it) } ?: false

/** Scans the folder and registers its modules. Open failures are collected: the caller flushes them once ([net.bible.service.sword.flushModuleLoadFailures]). */
fun addManuallyInstalledMyBibleBooks(startupDiscovery: Boolean = false) {
    // A publish killed half-way (#4293) is repaired before the scan. A direct import may already be running (it can
    // precede cold-start discovery): recovery waits for its publish and leaves its new file alone.
    if (startupDiscovery) net.bible.service.sword.recoverInterruptedModulePublishes(myBibleModulesDir())
    val files = installedMyBibleFiles() ?: return
    val migrated = MyBibleVersificationStore.migrateLegacyModules(files)
    for (file in files) addMyBibleBook(file, startupDiscovery, allowVersificationDetection = migrated, deferReport = true)
}

val Book.isManuallyInstalledMyBibleBook get() = bookMetaData.getProperty("AndBibleMyBibleModule") != null
val Book.myBibleDownloadUrl: String get() = bookMetaData.getProperty("AndBibleDownloadUrl")!!
