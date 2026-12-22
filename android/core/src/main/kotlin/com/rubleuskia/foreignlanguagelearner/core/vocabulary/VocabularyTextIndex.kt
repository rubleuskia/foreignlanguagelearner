package com.rubleuskia.foreignlanguagelearner.core.vocabulary

import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range

/**
 * Immutable, compact occurrence index. Repeated words share a single string; range lookup is
 * logarithmic and only visible occurrences are tested against the current knowledge snapshot.
 */
class VocabularyTextIndex(
    val forms: List<String>,
    val positions: List<Position>,
    val utf16Length: Int,
) {
    data class Position(val start: Int, val length: Int, val formID: Int)

    val uniqueForms: Set<String> = forms.toSet()

    fun unknownRanges(range: Utf16Range, known: Set<String>, limit: Int = DEFAULT_LIMIT): List<Utf16Range> {
        if (range.length <= 0) return emptyList()
        var lower = 0
        var upper = positions.size
        while (lower < upper) {
            val mid = (lower + upper) / 2
            if (positions[mid].start + positions[mid].length <= range.location) lower = mid + 1 else upper = mid
        }
        val result = mutableListOf<Utf16Range>()
        var cursor = lower
        while (cursor < positions.size && positions[cursor].start < range.end && result.size < limit) {
            val position = positions[cursor]
            if (!known.contains(forms[position.formID])) result.add(Utf16Range(position.start, position.length))
            cursor += 1
        }
        return result
    }

    /** The positions as the 12-byte little-endian records of the iOS `VocabularyPositions-v1` cache. */
    fun encodedPositions(): ByteArray {
        val bytes = ByteArray(positions.size * RECORD_BYTES)
        var offset = 0
        for (position in positions) {
            for (value in intArrayOf(position.start, position.length, position.formID)) {
                bytes[offset] = value.toByte()
                bytes[offset + 1] = (value ushr Byte.SIZE_BITS).toByte()
                bytes[offset + 2] = (value ushr 2 * Byte.SIZE_BITS).toByte()
                bytes[offset + 3] = (value ushr 3 * Byte.SIZE_BITS).toByte()
                offset += Int.SIZE_BYTES
            }
        }
        return bytes
    }

    companion object {
        const val DEFAULT_LIMIT = 4096
        const val CACHE_KEY_PREFIX = "positions-v1-tokenizer${VocabularyTokenizer.VERSION}:"
        private const val RECORD_BYTES = 12

        /**
         * Rebuilds an index from a cache record; `null` when the record is not a monotonic, in-bounds
         * list of positions for `utf16Length` and `forms`, so the caller re-tokenizes instead.
         */
        fun decode(forms: List<String>, encodedPositions: ByteArray, utf16Length: Int): VocabularyTextIndex? {
            if (encodedPositions.size % RECORD_BYTES != 0) return null
            fun number(offset: Int): Int =
                (encodedPositions[offset].toInt() and MASK) or
                    ((encodedPositions[offset + 1].toInt() and MASK) shl Byte.SIZE_BITS) or
                    ((encodedPositions[offset + 2].toInt() and MASK) shl 2 * Byte.SIZE_BITS) or
                    ((encodedPositions[offset + 3].toInt() and MASK) shl 3 * Byte.SIZE_BITS)
            val positions = ArrayList<Position>(encodedPositions.size / RECORD_BYTES)
            var previousEnd = 0
            var offset = 0
            while (offset < encodedPositions.size) {
                val start = number(offset)
                val length = number(offset + Int.SIZE_BYTES)
                val id = number(offset + 2 * Int.SIZE_BYTES)
                if (start < previousEnd || length <= 0 || start + length > utf16Length || id !in forms.indices) return null
                positions.add(Position(start, length, id))
                previousEnd = start + length
                offset += RECORD_BYTES
            }
            return VocabularyTextIndex(forms, positions, utf16Length)
        }

        private const val MASK = 0xFF
    }
}
