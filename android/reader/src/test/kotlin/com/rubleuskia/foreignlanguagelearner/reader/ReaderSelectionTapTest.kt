package com.rubleuskia.foreignlanguagelearner.reader

import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mirrors `Tests/Unit/ReaderSelectionTapTests.swift`. */
class ReaderSelectionTapTest {
    private val text = "Nie zdawał sobie sprawy, że pada.\nNowy akapit tutaj."

    private fun word(value: String): Utf16Range = Utf16Range.of(text, value)!!

    private fun phrase(value: String): Utf16Range = Utf16Range.of(text, value)!!

    @Test
    fun firstTapSelectsTheWord() {
        assertEquals(word("zdawał"), CrossPageSelection.tapped(null, word("zdawał"), text))
    }

    @Test
    fun neighbouringWordsExtendIncludingAcrossPunctuation() {
        val start = word("zdawał")
        val two = CrossPageSelection.tapped(start, word("sobie"), text)
        assertEquals(phrase("zdawał sobie"), two)
        val three = CrossPageSelection.tapped(two, word("sprawy"), text)
        assertEquals(phrase("zdawał sobie sprawy"), three)
        val four = CrossPageSelection.tapped(three, word("że"), text)
        assertEquals("A comma between words keeps them adjacent", phrase("zdawał sobie sprawy, że"), four)
        val back = CrossPageSelection.tapped(start, word("Nie"), text)
        assertEquals(phrase("Nie zdawał"), back)
    }

    @Test
    fun tappingAnEndWordShrinksAndTheOnlyWordClears() {
        val selection = phrase("zdawał sobie sprawy")
        assertEquals(phrase("sobie sprawy"), CrossPageSelection.tapped(selection, word("zdawał"), text))
        assertEquals(phrase("zdawał sobie"), CrossPageSelection.tapped(selection, word("sprawy"), text))
        assertNull(CrossPageSelection.tapped(word("sobie"), word("sobie"), text))
    }

    @Test
    fun middleOrDistantWordStartsOver() {
        val selection = phrase("zdawał sobie sprawy")
        assertEquals(word("sobie"), CrossPageSelection.tapped(selection, word("sobie"), text))
        assertEquals(word("pada"), CrossPageSelection.tapped(word("Nie"), word("pada"), text))
    }

    @Test
    fun paragraphBreakIsNotAdjacent() {
        assertEquals(word("Nowy"), CrossPageSelection.tapped(word("pada"), word("Nowy"), text))
    }

    @Test
    fun whitespaceAndPunctuationAreNotWords() {
        val newline = Utf16Range.of(text, "\n")!!
        assertFalse(CrossPageSelection.isWord(newline, text))
        assertFalse(CrossPageSelection.isWord(Utf16Range.of(text, ","), text))
        assertFalse(CrossPageSelection.isWord(Utf16Range(Utf16Range.NOT_FOUND, 0), text))
        assertTrue(CrossPageSelection.isWord(word("że"), text))
        val blank = CrossPageSelection.word(newline.location, text, "pl")
        assertFalse("A press between paragraphs selects nothing", CrossPageSelection.isWord(blank, text))
    }

    @Test
    fun wordAtOffsetExpandsToTheWholeWordAroundUnicode() {
        val sample = "Żółw 👨‍👩‍👧‍👦 czyta książkę."
        val family = Utf16Range.of(sample, "👨‍👩‍👧‍👦")!!
        assertEquals(Utf16Range.of(sample, "Żółw"), CrossPageSelection.word(2, sample, "pl"))
        assertEquals(Utf16Range.of(sample, "książkę"), CrossPageSelection.word(sample.length - 2, sample, "pl"))
        val emoji = CrossPageSelection.word(family.location + 3, sample, "pl")
        assertFalse("An emoji is not a word", CrossPageSelection.isWord(emoji, sample))
    }
}
