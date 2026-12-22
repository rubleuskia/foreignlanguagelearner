package com.rubleuskia.foreignlanguagelearner.core.vocabulary

import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VocabularyIndexTests {
    @Test
    fun testCompactPositionsRoundTripUnicodeAndVisibleRange() {
        val text = "👩🏽‍🚀 KÓT kót kot kota l’amour " + "kot pies ".repeat(50_000)
        val first = VocabularyTokenizer.textIndex(text)
        val warm = VocabularyTextIndex.decode(first.forms, first.encodedPositions(), first.utf16Length)
        assertNotNull(warm)
        checkNotNull(warm)
        assertEquals(first.forms, warm.forms)
        assertEquals(first.positions.size, warm.positions.size)
        assertEquals(first.positions, warm.positions)
        val range = Utf16Range(location = 500, length = 100)
        val expected = VocabularyTokenizer.occurrences(text).filter {
            it.rangeUTF16.intersects(range) && it.normalizedForm != "kot"
        }.map { it.rangeUTF16 }
        assertEquals(expected, warm.unknownRanges(range, known = setOf("kot")))
        assertTrue(warm.forms.size < 10)
        assertTrue(warm.unknownRanges(range, known = emptySet()).size < 30)
    }

    @Test
    fun testCorruptPositionsAreRejectedInsteadOfTrusted() {
        val index = VocabularyTokenizer.textIndex("kot pies kot")
        val bytes = index.encodedPositions()
        assertNull(VocabularyTextIndex.decode(index.forms, bytes.copyOf(bytes.size - 1), index.utf16Length))
        assertNull(VocabularyTextIndex.decode(index.forms, bytes, index.utf16Length - 1))
        assertNull(VocabularyTextIndex.decode(index.forms.take(1), bytes, index.utf16Length))
        val overlapping = bytes.copyOf()
        overlapping[12] = 0
        assertNull(VocabularyTextIndex.decode(index.forms, overlapping, index.utf16Length))
    }

    @Test
    fun testUnknownRangesHonourTheLimitAndEmptyRanges() {
        val index = VocabularyTokenizer.textIndex("a b c d e f")
        assertEquals(emptyList<Utf16Range>(), index.unknownRanges(Utf16Range(0, 0), known = emptySet()))
        assertEquals(2, index.unknownRanges(Utf16Range(0, 11), known = emptySet(), limit = 2).size)
        assertEquals(
            listOf(Utf16Range(4, 1), Utf16Range(6, 1)),
            index.unknownRanges(Utf16Range(3, 4), known = setOf("b")),
        )
        assertEquals(setOf("a", "b", "c", "d", "e", "f"), index.uniqueForms)
    }
}
