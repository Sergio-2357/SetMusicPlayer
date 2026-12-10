package app.setmusicplayer.core

import java.text.Normalizer
import java.util.Locale

/** Search normalization and matching (SEMANTICS §9). */
object Search {
    /** NFKD → drop non-spacing marks → lowercase → collapse whitespace → trim. */
    fun normalize(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFKD)
        val stripped = StringBuilder(decomposed.length)
        var i = 0
        while (i < decomposed.length) {
            val cp = decomposed.codePointAt(i)
            if (Character.getType(cp) != Character.NON_SPACING_MARK.toInt()) stripped.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        val lower = stripped.toString().lowercase(Locale.ROOT)
        val out = StringBuilder(lower.length)
        var pendingSpace = false
        i = 0
        while (i < lower.length) {
            val cp = lower.codePointAt(i)
            if (isSpace(cp)) {
                pendingSpace = out.isNotEmpty()
            } else {
                if (pendingSpace) out.append(' ')
                pendingSpace = false
                out.appendCodePoint(cp)
            }
            i += Character.charCount(cp)
        }
        return out.toString()
    }

    /** Same set as Python's `str.isspace`. */
    private fun isSpace(cp: Int): Boolean =
        Character.isWhitespace(cp) || Character.isSpaceChar(cp) || cp == 0x85

    fun queryWords(query: String): List<String> {
        val n = normalize(query)
        return if (n.isEmpty()) emptyList() else n.split(' ')
    }

    /** True if every query word is a substring of the (already normalized) text. */
    fun matches(words: List<String>, normalizedText: String): Boolean = words.all { it in normalizedText }

    fun songText(title: String, artist: String, originalName: String): String = normalize("$title $artist $originalName")
}
