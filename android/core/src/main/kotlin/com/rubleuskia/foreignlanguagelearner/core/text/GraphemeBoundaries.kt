package com.rubleuskia.foreignlanguagelearner.core.text

/**
 * Extended grapheme cluster boundaries (UAX #29) for the text the app handles: combining marks,
 * variation selectors, emoji modifiers, ZWJ sequences, regional-indicator pairs and CR LF.
 * `java.text.BreakIterator` on JDK 17 does not join ZWJ sequences, and Android's ICU-backed one
 * would, so the core keeps one implementation that behaves the same on both.
 */
object GraphemeBoundaries {
    private const val ZWJ = 0x200D
    private const val ZWNJ = 0x200C
    private const val CR = 0x0D
    private const val LF = 0x0A
    private const val REGIONAL_INDICATOR_FIRST = 0x1F1E6
    private const val REGIONAL_INDICATOR_LAST = 0x1F1FF

    /** `text.indices.contains(index) || index == endIndex` for a UTF-16 offset. */
    fun isBoundary(text: String, offset: Int): Boolean {
        if (offset < 0 || offset > text.length) return false
        if (offset == 0 || offset == text.length) return true
        if (Character.isLowSurrogate(text[offset]) && Character.isHighSurrogate(text[offset - 1])) return false
        var start = 0
        while (start < offset) {
            val end = clusterEnd(text, start)
            if (end == offset) return true
            if (end > offset) return false
            start = end
        }
        return start == offset
    }

    /** The UTF-16 offset just past the grapheme cluster that starts at `start`. */
    fun clusterEnd(text: String, start: Int): Int {
        if (start >= text.length) return text.length
        var previous = text.codePointAt(start)
        var index = start + Character.charCount(previous)
        if (previous == CR && index < text.length && text[index].code == LF) return index + 1
        if (isControl(previous)) return index
        var regionalIndicators = if (isRegionalIndicator(previous)) 1 else 0
        while (index < text.length) {
            val next = text.codePointAt(index)
            val joined = when {
                isControl(next) -> false
                isExtend(next) -> true
                previous == ZWJ && isPictographic(next) -> true
                isRegionalIndicator(previous) && isRegionalIndicator(next) && regionalIndicators % 2 == 1 -> true
                isPrepend(previous) -> true
                else -> false
            }
            if (!joined) break
            if (isRegionalIndicator(next)) regionalIndicators += 1
            previous = next
            index += Character.charCount(next)
        }
        return index
    }

    private fun isControl(point: Int): Boolean = when (Character.getType(point)) {
        Character.CONTROL.toInt(), Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt() -> point != ZWJ && point != ZWNJ
        Character.FORMAT.toInt() -> false
        else -> false
    }

    /** Grapheme_Extend, SpacingMark, ZWJ and the emoji modifiers. */
    private fun isExtend(point: Int): Boolean = when (Character.getType(point)) {
        Character.NON_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt() -> true
        else ->
            point == ZWJ || point == ZWNJ || point in 0xFE00..0xFE0F || point in 0xE0100..0xE01EF ||
                point in 0x1F3FB..0x1F3FF || point in 0xE0020..0xE007F || point == 0xFF9E || point == 0xFF9F
    }

    private fun isPrepend(point: Int): Boolean = point in 0x0600..0x0605 || point == 0x06DD || point == 0x070F || point == 0x110BD

    private fun isRegionalIndicator(point: Int): Boolean = point in REGIONAL_INDICATOR_FIRST..REGIONAL_INDICATOR_LAST

    /** Extended_Pictographic, approximated by the emoji blocks and the symbol characters emoji sequences use. */
    private fun isPictographic(
        point: Int,
    ): Boolean = point in 0x1F000..0x1FAFF || point in 0x2600..0x27BF || point in 0x2300..0x23FF ||
        point in 0x2B00..0x2BFF || point in 0x2190..0x21FF || point in 0x2900..0x297F || point == 0xA9 || point == 0xAE ||
        point == 0x203C || point == 0x2049 || point == 0x2122 || point == 0x2139 || point in 0x3297..0x3299 || point == 0x303D ||
        point == 0x3030 || point == 0x24C2 || point in 0x25AA..0x25FE
}
