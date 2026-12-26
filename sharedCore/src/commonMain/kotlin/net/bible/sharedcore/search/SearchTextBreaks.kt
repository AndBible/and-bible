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
    "br", "ul", "ol", "li", "tr", "td", "th", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6",
)

/** `<milestone type>`s that start a line or a paragraph; the others (quote marks, Strong's markup) may sit anywhere. */
private val breakMilestones = setOf("line", "x-p", "x-extra-p", "x-PN")

private const val NO_SPACE_BEFORE = ",.;:!?)]}、。，．；：！？）」』"
private val boldTags = listOf("<b>", "</b>")

fun isTextBreakElement(name: String, type: String?): Boolean =
    name in blockElements || (name == "milestone" && type in breakMilestones)

/**
 * [marked] (the highlighters' verse string, with its `<b>` tags) with each run of [TEXT_BREAK] replaced by one space,
 * or removed where no space belongs: at the end, before whitespace and before closing punctuation.
 */
fun resolveTextBreaks(marked: String): String {
    val out = StringBuilder(marked.length)
    var pending = false
    var i = 0
    while (i < marked.length) {
        if (marked[i] == TEXT_BREAK) {
            pending = true
            i++
            continue
        }
        val tag = boldTags.firstOrNull { marked.startsWith(it, i) }
        if (tag != null) {
            out.append(tag)
            i += tag.length
            continue
        }
        val c = marked[i]
        if (pending && !c.isWhitespace() && c !in NO_SPACE_BEFORE) out.append(' ')
        pending = false
        out.append(c)
        i++
    }
    return out.toString()
}
