package net.bible.sharedcore.search

/**
 * Word separation at block boundaries in search result text (#4393). The highlighters join the text of a verse's
 * elements, where a paragraph, poetry line or line break may be the only thing between two words.
 *
 * The walk puts [TEXT_BREAK] before and after every element that [isTextBreakElement] names (so the container form
 * `<p>…</p>` and the empty and milestone forms `<lb/>`, `<l sID/>`, `<l eID/>` all count), and [resolveTextBreaks]
 * then turns the marks into spaces. Inline markup (`w`, `hi`, `seg`, `divineName`, `q`…) gets none, so a word split
 * by it stays whole. A control character: it cannot occur in XML text.
 */
const val TEXT_BREAK = '\u0001'

/** OSIS block elements, and the HTML ones of the document formats whose markup is kept. */
private val blockElements = setOf(
    "p", "l", "lg", "lb", "title", "div", "list", "item", "table", "row", "cell",
    "closer", "salute", "speaker",
    "br", "hr", "ul", "ol", "li", "dl", "dt", "dd", "tr", "td", "th", "caption", "blockquote", "pre",
    "section", "article", "aside", "nav", "header", "footer", "figure", "figcaption",
    "h1", "h2", "h3", "h4", "h5", "h6",
)

/** `<milestone type>`s that start a line or a paragraph; the others (quote marks, Strong's markup) may sit anywhere. */
private val breakMilestones = setOf("line", "x-p", "x-extra-p", "x-PN", "paragraph", "x-end-paragraph")

private const val NO_SPACE_BEFORE = ",.;:!?)]}、。，．；：！？）」』،؛؟׃"
/** The last one is the Hebrew maqaf, a hyphen that joins its word to the next one. */
private const val NO_SPACE_AFTER = "([{（「『־"

/** Closing marks that open a quotation in some languages: no space before them only when no word follows. */
private const val CLOSING_OR_OPENING_QUOTES = "”’»"
/** Punctuation that Chinese and Japanese share with scripts that have spaces: the letters around it decide. */
private const val NEUTRAL_PUNCTUATION = "“”‘’—―‥…"
/** What may stand between a leading ellipsis and the word it opens. */
private const val BEFORE_A_WORD = "…“‘\"'”’«»„‚([（「『"
private val boldTags = listOf("<b>", "</b>")

fun isTextBreakElement(name: String, type: String?): Boolean =
    name in blockElements || (name == "milestone" && type in breakMilestones)

/**
 * [marked] (the highlighters' verse string, with its `<b>` tags) with each run of [TEXT_BREAK] replaced by one space,
 * or removed where no space belongs: at either end, next to whitespace or punctuation, and between characters of a
 * script written without spaces (with the [NEUTRAL_PUNCTUATION] of Chinese and Japanese text). The space goes
 * before an opening `<b>`, so it is never bold.
 */
fun resolveTextBreaks(marked: String): String {
    val out = StringBuilder(marked.length)
    var pending = false
    var previous: Char? = null // the last character of the text, tags not counted
    var letter: Char? = null // the last letter of the text
    var spaceAt = 0 // just after [previous] and the `</b>` that closes it
    var i = 0
    while (i < marked.length) {
        if (marked[i] == TEXT_BREAK) {
            pending = true
            i++
            continue
        }
        val tag = marked.boldTagAt(i)
        if (tag != null) {
            out.append(tag)
            i += tag.length
            if (tag == "</b>") spaceAt = out.length
            continue
        }
        val c = marked[i]
        out.append(c)
        if (pending && needsSpace(previous, letter, marked, i)) out.insert(spaceAt, ' ')
        pending = false
        previous = c
        if (c.isLetter()) letter = c
        spaceAt = out.length
        i++
    }
    return out.toString()
}

/**
 * Whether a block boundary between [previous] and the character of [marked] at [at] shows as a space.
 * [letter] is the last letter before the boundary.
 */
private fun needsSpace(previous: Char?, letter: Char?, marked: String, at: Int): Boolean {
    if (previous == null || previous.isWhitespace() || previous in NO_SPACE_AFTER) return false
    val next = marked[at]
    return when {
        next.isWhitespace() -> false
        marked.startsWith("..", at) -> true // a leading ellipsis belongs to the word after it
        next in NO_SPACE_BEFORE -> false
        joinsUnspaced(previous, letter) && joinsUnspaced(next, marked.letterFrom(at) ?: letter) -> false
        // A lone ellipsis, with no word right after it, ends the text before it.
        next == '…' -> marked.opensWord(at + 1)
        next in CLOSING_OR_OPENING_QUOTES -> marked.textCharAt(at + 1)?.isLetterOrDigit() == true
        else -> true
    }
}

/** Whether [c], next to a block boundary, needs no space there; [letter] is the nearest letter on its side. */
private fun joinsUnspaced(c: Char, letter: Char?): Boolean =
    isUnspaced(c) || (c in NEUTRAL_PUNCTUATION && letter != null && isChineseOrJapanese(letter))

/** The bold tag starting at [at], if any. */
private fun String.boldTagAt(at: Int): String? =
    if (this[at] == '<') boldTags.firstOrNull { startsWith(it, at) } else null

/** The first character at or after [from] that is not part of a tag or a break. */
private fun String.textCharAt(from: Int): Char? {
    var i = from
    while (i < length) {
        val tag = boldTagAt(i)
        if (tag == null && this[i] != TEXT_BREAK) return this[i]
        i += tag?.length ?: 1
    }
    return null
}

/** Whether a word starts at [from], before the next space or break, possibly behind [BEFORE_A_WORD] characters. */
private fun String.opensWord(from: Int): Boolean {
    var i = from
    while (i < length) {
        val tag = boldTagAt(i)
        if (tag == null && this[i] !in BEFORE_A_WORD) return this[i].isLetterOrDigit()
        i += tag?.length ?: 1
    }
    return false
}

/** The first letter at or after [from], tags not counted. */
private fun String.letterFrom(from: Int): Char? {
    var i = from
    while (i < length) {
        val tag = boldTagAt(i)
        if (tag == null && this[i].isLetter()) return this[i]
        i += tag?.length ?: 1
    }
    return null
}

/** Kana (also half-width and the extensions) and Han characters, with the iteration mark 々 and 〆. */
private fun isChineseOrJapanese(c: Char): Boolean = c.code.let {
    it in 0x3040..0x30FF || it in 0x3400..0x4DBF || it in 0x4E00..0x9FFF || it in 0xF900..0xFAFF ||
        it in 0x3005..0x3006 || it in 0x31F0..0x31FF || it in 0xFF66..0xFF9F
}

/** An unspaced script, or the CJK and full-width punctuation written with it. */
private fun isUnspaced(c: Char): Boolean = isUnspacedScript(c) || c.code in 0x3000..0x303F || c.code in 0xFF00..0xFF65
