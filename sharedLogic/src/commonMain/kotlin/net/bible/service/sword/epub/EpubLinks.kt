package net.bible.service.sword.epub

import net.bible.sharedlogic.util.decodeUrl
import okio.Path

/**
 * [file] relative to the folder [root], always with `/`: the form of the manifest's hrefs (the keys of
 * [EpubBackendState.fileToId]) and of `/epub/` resource URLs. `Path.toString()` would give `\` on Windows (#4468).
 */
internal fun epubRelativePath(root: Path, file: Path): String =
    file.normalized().relativeTo(root).segments.joinToString("/")

/** The manifest id of the chapter that [href], a link in a file of [parentFolder], names; null for none or a same-file link. */
internal fun EpubBackendState.linkedOriginalId(href: String, parentFolder: Path): String? {
    val file = decodeUrl(getFileAndId(href)?.first ?: return null)
    if (file.isEmpty()) return null
    return fileToId[epubRelativePath(rootFolder, parentFolder.child(file))]
}

private val optimizedTag = Regex("""<(?:[\w.-]+:)?(?:epubRef|img|image)\b[^<>]*>""")
private val hrefAttribute = Regex("""\shref="([^"]*)"""")
private val toKeyAttribute = Regex("""(\sto-key=")([^"]*)(")""")
private val resourceAttribute = Regex("""="/epub/[^"]*"""")
private val characterReference = Regex("""&(?:#x([0-9A-Fa-f]+)|#([0-9]+)|(amp|lt|gt|quot|apos));""")

private fun unescapeAttribute(value: String): String = characterReference.replace(value) {
    val (hex, decimal, name) = it.destructured
    when {
        hex.isNotEmpty() -> codePoint(hex.toInt(16))
        decimal.isNotEmpty() -> codePoint(decimal.toInt())
        else -> when (name) { "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; else -> "'" }
    }
}

private fun codePoint(code: Int): String =
    if (code < 0x10000) code.toChar().toString()
    else charArrayOf((0xD800 + ((code - 0x10000) shr 10)).toChar(), (0xDC00 + ((code - 0x10000) and 0x3FF)).toChar()).concatToString()

private fun escapeAttribute(value: String): String =
    value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/**
 * Corrects the links of one optimized fragment written by Windows before #4468: `to-key` named the current chapter
 * whenever the target was in a subfolder, and resource URLs contained `\`. The link's original `href` is still there, so
 * [targetId] can look it up again; when it returns null the link is left as it is. Works on the start tags only: a
 * parse and re-serialization could change the text, and with it the ordinals that bookmarks use.
 */
internal fun repairFragmentLinks(fragment: String, targetId: (href: String) -> String?): String =
    optimizedTag.replace(fragment) { match ->
        val tag = resourceAttribute.replace(match.value) { it.value.replace('\\', '/') }
        val target = toKeyAttribute.find(tag)?.let { _ ->
            hrefAttribute.find(tag)?.let { targetId(unescapeAttribute(it.groupValues[1])) }
        }
        if (target == null) tag
        else toKeyAttribute.replace(tag) { it.groupValues[1] + escapeAttribute(target) + it.groupValues[3] }
    }
