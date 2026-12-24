package net.bible.sharedcore.search

/** EPUB FTS5 query mode. FTS = the user typed a raw FTS5 expression (classic `ftsQuery` radio → null). */
enum class EpubSearchMode { ALL_WORDS, ANY_WORD, PHRASE, FTS }

/**
 * One EPUB search hit. [keyId] is the stable `BookAndKey` id addressing the FRAGMENT
 * (`"<initials>:<fragmentId>"`); [ordinal] is the hit's position WITHIN that fragment, which the
 * FTS5 index stores per `BVA` element. The pair is what identifies a hit: a fragment can contain
 * several hits, so [keyId] alone is not unique — using it as a list key crashed the reading view
 * (F44/B1). [rowId] is that pair, for list keys; navigation uses both parts separately.
 */
data class EpubResultRow(
    val keyId: String,
    val ordinal: Int,
    val keyName: String,
    val text: StyledText,
) {
    val rowId: String get() = "$keyId#$ordinal"
}

/**
 * Mode → FTS5 query syntax. Outside [EpubSearchMode.FTS] the typed text is data, not query syntax: it goes
 * into FTS5 string literals, or FTS5 reads `8:18` as a column filter and `don't` as a syntax error (#4353).
 *
 * In the word modes a trailing `*` still means a prefix search, and words with nothing the tokenizer indexes
 * are dropped: an empty string literal matches nothing, so `god -` would find nothing under `AND`.
 */
fun adjustSearchText(mode: EpubSearchMode, text: String): String = when (mode) {
    EpubSearchMode.PHRASE -> ftsString(text)
    EpubSearchMode.ALL_WORDS -> ftsWords(text, " AND ")
    EpubSearchMode.ANY_WORD -> ftsWords(text, " OR ")
    EpubSearchMode.FTS -> text
}

/** Word separators. The JVM's `\s` is ASCII only, so the Unicode spaces (NBSP, ideographic space) are listed. */
private val WHITESPACE = Regex("[\\s\u00A0\u2000-\u200A\u202F\u205F\u3000]+")

private fun ftsString(text: String) = "\"" + text.replace("\"", "\"\"") + "\""

private fun ftsWords(text: String, operator: String): String {
    val typedWords = text.split(WHITESPACE).map { it to it.trimEnd('*') }
    // Emoji alone: whether one is indexed depends on the tokenizer's Unicode tables, so let it decide.
    val words = typedWords.filter { (_, word) -> hasTokenChar(word) }
        .ifEmpty { typedWords.filter { (_, word) -> hasEmoji(word) } }
    return words.joinToString(operator) { (typed, word) ->
        if (word.length < typed.length) ftsString(word) + "*" else ftsString(word)
    }.ifEmpty { ftsString("") } // MATCH '' is a syntax error; MATCH '""' finds nothing
}

/** High surrogates of the emoji and pictograph blocks (U+1F000..U+1FBFF). */
private val EMOJI_HIGH_SURROGATES = '\uD83C'..'\uD83E'

private fun hasEmoji(word: String) = word.any { it in EMOJI_HIGH_SURROGATES }

/**
 * Whether [word] has anything that is surely indexed. Characters of the emoji and pictograph blocks do not
 * count: `unicode61` indexes some of them (U+1F642) and not others (U+1F600), and one it does not index would
 * empty an all-words search. Other supplementary characters are taken to be letters, such as rare CJK ideographs.
 */
private fun hasTokenChar(word: String): Boolean {
    var i = 0
    while (i < word.length) {
        if (word[i] in EMOJI_HIGH_SURROGATES) i += 2
        else if (isTokenChar(word[i])) return true
        else i++
    }
    return false
}

/** Whether FTS5's default `unicode61` tokenizer indexes [c] (letters, numbers, private use). */
private fun isTokenChar(c: Char): Boolean = c.isLetterOrDigit() || when (c.category) {
    CharCategory.LETTER_NUMBER, CharCategory.OTHER_NUMBER, CharCategory.PRIVATE_USE, CharCategory.SURROGATE -> true
    else -> false
}

/**
 * Parse the FTS5 highlight() output (only `<b>…</b>` bold tags, plus HTML entities) into a portable
 * StyledText. The classic EPUB adapter fed this HTML to htmlToSpan; here it becomes StyledRuns so the
 * shared mapper renders it as an AnnotatedString (iOS-clean — no android.text).
 */
fun parseHighlightHtml(html: String): StyledText {
    val runs = mutableListOf<StyledRun>()
    var i = 0
    var bold = false
    val buf = StringBuilder()
    fun flush() { if (buf.isNotEmpty()) { runs.add(StyledRun(buf.toString(), bold = bold)); buf.clear() } }
    while (i < html.length) {
        when {
            html.startsWith("<b>", i) -> { flush(); bold = true; i += 3 }
            html.startsWith("</b>", i) -> { flush(); bold = false; i += 4 }
            html[i] == '&' -> {
                val semi = html.indexOf(';', i)
                if (semi > i) {
                    when (html.substring(i, semi + 1)) {
                        "&amp;" -> buf.append('&'); "&lt;" -> buf.append('<')
                        "&gt;" -> buf.append('>'); "&quot;" -> buf.append('"')
                        "&#39;", "&apos;" -> buf.append('\'')
                        else -> buf.append(html, i, semi + 1)
                    }
                    i = semi + 1
                } else { buf.append(html[i]); i++ }
            }
            else -> { buf.append(html[i]); i++ }
        }
    }
    flush()
    return normalizeWhitespace(runs)
}

/**
 * HTML whitespace semantics, applied after parsing: any run of ASCII whitespace becomes ONE space,
 * across styled-run boundaries as well as inside a run, and the whole text is trimmed at both ends.
 *
 * The indexed text is the source XHTML's character data (`EpubBackendState.buildSearchIndex` indexes
 * JDOM's `Element.text`), so it carries that file's line breaks and indentation — which a browser
 * collapses and a `Text` composable does not. Doing it here rather than at index time is deliberate:
 * it fixes EXISTING indexes, and the FTS5 tokenizer never cared about the whitespace anyway.
 *
 * Non-breaking space is left alone — it is content. `Char.isWhitespace()` is avoided for exactly
 * that reason: its answer for U+00A0 is platform-dependent, and this module compiles for iOS too.
 */
private fun normalizeWhitespace(runs: List<StyledRun>): StyledText {
    fun isCollapsible(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000B' || c == '\u000C'
    val out = mutableListOf<StyledRun>()
    var lastWasSpace = true // true at the start, so leading whitespace is dropped
    for (run in runs) {
        val sb = StringBuilder()
        for (c in run.text) {
            if (isCollapsible(c)) {
                if (!lastWasSpace) { sb.append(' '); lastWasSpace = true }
            } else {
                sb.append(c); lastWasSpace = false
            }
        }
        if (sb.isNotEmpty()) out.add(StyledRun(sb.toString(), bold = run.bold, highlight = run.highlight))
    }
    // A single trailing space can only be the last run's last character, by construction above.
    val last = out.lastOrNull()
    if (last != null && last.text.endsWith(' ')) {
        val trimmed = last.text.dropLast(1)
        out[out.size - 1] = last.copy(text = trimmed)
        if (trimmed.isEmpty()) out.removeAt(out.size - 1)
    }
    if (out.isEmpty()) out.add(StyledRun(""))
    return StyledText(out)
}
