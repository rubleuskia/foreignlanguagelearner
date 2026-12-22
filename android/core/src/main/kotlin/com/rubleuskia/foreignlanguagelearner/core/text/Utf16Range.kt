package com.rubleuskia.foreignlanguagelearner.core.text

/**
 * A range of UTF-16 code units, the unit iOS stores in `NSRange` (dictionary context selections,
 * transcript ranges, vocabulary positions). `location` is the index of the first code unit.
 */
data class Utf16Range(val location: Int, val length: Int) {
    val end: Int get() = location + length

    fun intersection(other: Utf16Range): Utf16Range {
        val start = maxOf(location, other.location)
        val finish = minOf(end, other.end)
        return if (finish > start) Utf16Range(start, finish - start) else Utf16Range(start, 0)
    }

    fun intersects(other: Utf16Range): Boolean = intersection(other).length > 0

    fun union(other: Utf16Range): Utf16Range {
        val start = minOf(location, other.location)
        val finish = maxOf(end, other.end)
        return Utf16Range(start, finish - start)
    }

    /**
     * Whether `Range(self, in: text)` would succeed on iOS: inside the string and not splitting a
     * surrogate pair.
     */
    fun isValidIn(text: String): Boolean {
        if (location == NOT_FOUND || location < 0 || length < 0 || end > text.length) return false
        if (location in 1 until text.length && text[location].isLowSurrogate() && text[location - 1].isHighSurrogate()) return false
        if (end in 1 until text.length && text[end].isLowSurrogate() && text[end - 1].isHighSurrogate()) return false
        return true
    }

    fun substring(text: String): String = text.substring(location, end)

    companion object {
        /** `NSNotFound`. */
        const val NOT_FOUND: Int = Int.MAX_VALUE

        /** `(text as NSString).range(of: substring)`: the first occurrence, or `null`. */
        fun of(text: String, substring: String, from: Int = 0): Utf16Range? {
            val index = text.indexOf(substring, from)
            return if (index < 0) null else Utf16Range(index, substring.length)
        }
    }
}
