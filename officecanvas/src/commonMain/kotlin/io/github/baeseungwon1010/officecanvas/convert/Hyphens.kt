package io.github.baeseungwon1010.officecanvas.convert

import io.github.baeseungwon1010.officecanvas.pdf.PdfChar
import kotlin.math.abs

/**
 * Whether a hyphen ending a PDF's line splits a word there (to drop, joining the line's last word to
 * the next one's first) or is the word's own ("well-|known"). A word found whole elsewhere in the
 * document was split; one found with its hyphen keeps it; another keeps it where both its halves are
 * words found in the document ("low-|priority", not "ef-|fect" or "trans-|formation"), unless the
 * document splits words (a word processor's doesn't, by default).
 */
internal class Hyphens {
    private val words = HashSet<String>()
    private val splits = ArrayList<Pair<String, String>>()

    /** Reads a page's [chars] (in the order drawn) for its words. A word ending a line in a hyphen and the
     *  next line's first are pieces of one, not words. */
    fun scan(chars: List<PdfChar>) {
        val word = StringBuilder()
        var last: PdfChar? = null
        var piece: String? = null
        fun end(lineEnd: Boolean) {
            val w = word.toString().lowercase()
            word.setLength(0)
            if (w.isEmpty()) return
            val before = piece
            piece = null
            when {
                before != null -> if (splits.size < MAX_WORDS) splits += before to w
                lineEnd && w.length > 2 && w.endsWith('-') -> piece = w.dropLast(1)
                w.length >= 2 && !w.endsWith('-') && words.size < MAX_WORDS -> words += w.trimStart('-')
            }
        }
        for (c in chars) {
            val prev = last
            val newLine = prev != null && (abs(c.y - prev.y) > c.size * 0.5 || c.x < prev.x - c.size)
            if (newLine || prev != null && c.x - (prev.x + prev.width) > c.size * 0.25) end(newLine)
            val t = c.text
            if (t.isNotEmpty() && t.all { it.isLetter() } || t == "-" && word.isNotEmpty()) word.append(t)
            else { end(false); if (t.isNotBlank()) piece = null }
            last = c
        }
        end(false)
    }

    /** Whether the document splits words at its lines' ends: more of its pieces make a word found whole than one found hyphenated. */
    private val splitsWords: Boolean by lazy {
        var whole = 0; var hyphenated = 0
        for ((a, b) in splits) if ((a + b) in words) whole++ else if ("$a-$b" in words) hyphenated++
        whole > hyphenated
    }

    /** Whether the hyphen between [left] (a line's last word) and [right] (the next one's first) goes. */
    fun drops(left: String, right: String): Boolean {
        val a = left.lowercase(); val b = right.lowercase()
        return when {
            (a + b) in words -> true
            "$a-$b" in words -> false
            else -> splitsWords || a.length < 3 || b.length < 3 || a !in words || b !in words
        }
    }

    companion object {
        private const val MAX_WORDS = 200_000
    }
}
