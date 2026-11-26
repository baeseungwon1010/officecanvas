package io.github.baeseungwon1010.officecanvas.pdf

import io.github.baeseungwon1010.officecanvas.base.appendCodePoint

import io.github.baeseungwon1010.officecanvas.base.nfkc

import io.github.baeseungwon1010.officecanvas.base.bidiLevels

import io.github.baeseungwon1010.officecanvas.base.bidiClass

import io.github.baeseungwon1010.officecanvas.base.BidiClass

import io.github.baeseungwon1010.officecanvas.base.charCount
import io.github.baeseungwon1010.officecanvas.base.codePointAt


/**
 * Scripts a PDF keeps as it draws them rather than as they're written: Arabic and Hebrew
 * in the order they appear on the page (right to left as left to right) and in their
 * shaped forms, and Thai with the marks some fonts keep in their private-use area.
 */
internal object PdfScripts {

    /**
     * A glyph's text as written: Arabic and Hebrew presentation forms as their letters
     * (a word processor shapes them again), Thai marks from Microsoft's private-use
     * positions as the marks they are.
     */
    fun normalize(text: String): String {
        if (text.isEmpty()) return text
        var changed = false
        for (ch in text) if (ch in 'יִ'..'﷿' || ch in 'ﹰ'..'﻿' || ch in ''..'') { changed = true; break }
        if (!changed) return text
        val sb = StringBuilder()
        for (ch in text) when (ch) {
            in ''..'' -> sb.append(THAI_PUA[ch - ''])
            in 'יִ'..'﷿', in 'ﹰ'..'﻿' -> sb.append(nfkc(ch.toString()))
            else -> sb.append(ch)
        }
        return sb.toString()
    }

    /** Microsoft's Thai private-use glyphs (shifted, lowered and tail-less forms), F700 to F71A, as the characters they draw. */
    private const val THAI_PUA = "ฐิีึื่้๊๋์่้๊๋์ญัํ็่้๊๋์ฺุู"

    fun isRtl(cp: Int): Boolean = bidiClass(cp).let { it == BidiClass.R || it == BidiClass.AL }

    fun isLtr(cp: Int) = bidiClass(cp) == BidiClass.L

    fun hasRtl(s: CharSequence): Boolean {
        var i = 0
        while (i < s.length) { val cp = s.codePointAt(i); if (isRtl(cp)) return true; i += charCount(cp) }
        return false
    }

    /** Whether text is mostly right to left: more Arabic or Hebrew letters than left-to-right ones. */
    fun mostlyRtl(s: CharSequence): Boolean {
        var r = 0; var l = 0; var i = 0
        while (i < s.length) { val cp = s.codePointAt(i); if (isRtl(cp)) r++ else if (isLtr(cp)) l++; i += charCount(cp) }
        return r > l
    }

    private val MIRROR = mapOf('(' to ')', ')' to '(', '[' to ']', ']' to '[', '{' to '}', '}' to '{', '<' to '>', '>' to '<',
        '«' to '»', '»' to '«', '‹' to '›', '›' to '‹')

    /**
     * [pieces] of text in the order they stand on the page, left to right, as the order they're
     * read in, for a paragraph running [rtlBase] right to left or not. The Unicode bidirectional
     * levels are found on the text as drawn and the runs at odd levels turned round (the
     * reordering is its own inverse); brackets drawn in a right-to-left run are their mirror
     * images. Returns, in reading order, each piece of text with the index of the piece it came
     * from and whether it reads right to left.
     */
    fun logical(pieces: List<String>, rtlBase: Boolean): List<Triple<String, Int, Boolean>> {
        val text = pieces.joinToString("")
        if (text.isEmpty() || !hasRtl(text)) return pieces.mapIndexed { i, p -> Triple(p, i, false) }
        val textLevels = bidiLevels(text, rtlBase)
        // Per code point: its piece, its level, the code point.
        val owner = ArrayList<Int>(); val levels = ArrayList<Byte>(); val cps = ArrayList<Int>()
        var off = 0
        for ((pi, p) in pieces.withIndex()) {
            var i = 0
            while (i < p.length) {
                val cp = p.codePointAt(i)
                owner += pi; levels += textLevels[off + i]; cps += cp
                i += charCount(cp)
            }
            off += p.length
        }
        val order = reorderVisually(levels.toByteArray())
        val out = ArrayList<Triple<String, Int, Boolean>>()
        val sb = StringBuilder(); var cur = -1; var curRtl = false
        for (k in order) {
            val odd = levels[k].toInt() and 1 == 1
            if (k >= 0 && (owner[k] != cur || odd != curRtl) && sb.isNotEmpty()) { out += Triple(sb.toString(), cur, curRtl); sb.clear() }
            cur = owner[k]; curRtl = odd
            val cp = cps[k]
            if (odd && cp < 0x10000) sb.append(MIRROR[cp.toChar()] ?: cp.toChar()) else sb.appendCodePoint(cp)
        }
        if (sb.isNotEmpty()) out += Triple(sb.toString(), cur, curRtl)
        return out
    }

    /** Indexes in visual order for [levels] (Unicode bidirectional rule L2: from the highest level down to the lowest odd one, each run at least that high is reversed). */
    private fun reorderVisually(levels: ByteArray): IntArray {
        val order = IntArray(levels.size) { it }
        if (levels.isEmpty()) return order
        val lv = levels.copyOf()
        val max = lv.maxOf { it.toInt() }
        val lowestOdd = lv.filter { it.toInt() and 1 == 1 }.minOfOrNull { it.toInt() } ?: return order
        for (level in max downTo lowestOdd) {
            var i = 0
            while (i < lv.size) {
                if (lv[i] >= level) {
                    var j = i
                    while (j < lv.size && lv[j] >= level) j++
                    order.reverse(i, j); lv.reverse(i, j)
                    i = j
                } else i++
            }
        }
        return order
    }
}
