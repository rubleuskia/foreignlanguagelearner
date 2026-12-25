package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** `testStrictPunctuationSplitsPolishDialogueAndPreservesUTF16Source` of `BookAutoTranslationTests.swift`. */
class BookSentenceRangesTests {
    @Test
    fun strictPunctuationSplitsPolishDialogueAndPreservesUtf16Source() {
        val expected = listOf(
            "😀 A jak on umiał podnosić ducha!...",
            "— Pracuj — mówił nieraz do Stacha — i\nwierz, bo silna wiara może zatrzymać\n\nsłońce w biegu, " +
                "a nie dopiero polepszyć stosunki ludzkie.",
            "— A może mnie wysłać do uniwersytetu?",
            "— zapytał Stach.",
            "— Jestem pewien — odparł Leon — że znalazłbyś się w uniwersytecie...",
            "— Albo u wariatów — mruknął Wokulski.",
            "Co za lód w tych sercach!...",
            "co za chłód!...",
            "co za upodlenie!...",
            "«Tak?!»",
            "Nie…",
            "Koniec bez kropki",
        )
        val text = expected.joinToString(" \r\n ")
        val ranges = BookSentenceRanges.ranges(text, cues = listOf(Utf16Range(0, text.length)))
        assertEquals(expected, ranges.map { it.substring(text) })
        assertTrue(ranges.all { it.isValidIn(text) })
    }

    @Test
    fun blankTextHasNoSentences() {
        assertEquals(emptyList<Any>(), BookSentenceRanges.ranges("  \n "))
        assertEquals(
            listOf("Cats run.", "Cats sleep."),
            BookSentenceRanges.ranges("Cats run. Cats sleep.").map { it.substring("Cats run. Cats sleep.") },
        )
    }
}
