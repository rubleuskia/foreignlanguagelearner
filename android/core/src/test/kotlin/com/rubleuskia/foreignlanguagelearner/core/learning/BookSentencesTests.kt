package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioTiming
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequestBuilder
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisSubject
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

/** LIVE-01: a sentence of a book, in subtitles and in plain text. The cases of `BookSentencesTests.swift`. */
class BookSentencesTests {
    private fun cues(vararg texts: String) = TranscriptDocument(
        texts.mapIndexed { index, text -> TranscriptSegment(index.toDouble(), index + 1.0, text) },
    )

    private fun plain(text: String) = TranscriptDocument(listOf(TranscriptSegment(text = text)))

    private fun sentences(document: TranscriptDocument) = BookSentenceRanges.ranges(document).map {
        it.substring(document.text)
    }

    private fun range(text: String, phrase: String) = checkNotNull(Utf16Range.of(text, phrase)) { phrase }

    private fun around(phrase: String, document: TranscriptDocument) = checkNotNull(
        SelectionPassage.around(range(document.text, phrase), document.text, BookSentenceRanges.ranges(document)),
    )

    /** The passage for the model and the dictionary, and the sentence each screen finds in it again. */
    private fun passage(phrase: String, document: TranscriptDocument): Pair<String, String> {
        val context = around(phrase, document)
        val sentence = checkNotNull(ContextSentenceExtractor.sentence(context.text, context.selection))
        val chosen = BookText.inOneLine(phrase)
        assertEquals(chosen, context.selection.substring(context.text))
        assertEquals(chosen, sentence.selection.substring(sentence.text))
        return context.text to sentence.text
    }

    private val split = "Mam ważny powód: ten\ndorosły to mój najlepszy przyjaciel na"

    @Test
    fun aSentenceGoesOnOverTheLinesOfACueAndOverTheNextCue() {
        val document = cues("Proszę o wybaczenie.", split, "świecie. Mam też inny.")
        val whole = "Mam ważny powód: ten dorosły to mój najlepszy przyjaciel na świecie."
        for (phrase in listOf("ważny", "ten\ndorosły", "na\n\nświecie")) {
            assertEquals("Proszę o wybaczenie. $whole Mam też inny." to whole, passage(phrase, document))
        }
    }

    @Test
    fun aParagraphOfAPlainTextEndsItsSentence() {
        val document = plain("Rozdział pierwszy\n\nKot śpi\nna oknie. Pies\r\nbiega\r\n\r\nKoniec")
        assertEquals(listOf("Rozdział pierwszy", "Kot śpi\nna oknie.", "Pies\r\nbiega", "Koniec"), sentences(document))
        assertEquals(
            "Rozdział pierwszy\n\nKot śpi na oknie. Pies biega" to "Kot śpi na oknie.",
            passage("śpi", document),
        )
        assertEquals("Kot śpi na oknie. Pies biega\n\nKoniec", passage("biega", document).first)
    }

    @Test
    fun aSelectionOverTwoSentencesKeepsBoth() {
        val three = listOf(Utf16Range(0, 4), Utf16Range(5, 4), Utf16Range(10, 4))
        assertEquals(Utf16Range(0, 9), BookSentenceRanges.union(three, Utf16Range(3, 4)))
        assertNull(BookSentenceRanges.union(listOf(Utf16Range(0, 4)), Utf16Range(4, 2)))
        val found = passage("śpi. Pies", plain("Raz. Kot śpi. Pies biega. Dwa."))
        assertEquals("Raz. Kot śpi. Pies biega. Dwa." to "Kot śpi. Pies biega.", found)
        assertNull(ContextSentenceExtractor.sentence("Raz. Dwa.", Utf16Range(0, 0)))
        assertNull(ContextSentenceExtractor.sentence("Raz. Dwa.", Utf16Range(5, 5)))
        assertNull(ContextSentenceExtractor.sentence("Raz. Dwa.", Utf16Range(Utf16Range.NOT_FOUND, 1)))
    }

    @Test
    fun emojiAndAnEqualWordBeforeTheSelectionDoNotMoveIt() {
        val document = cues("😀 Kot i\nkot. Drugi", "kot 😀 śpi.")
        val context = around("kot 😀", document)
        assertEquals("😀 Kot i kot. Drugi kot 😀 śpi.", context.text)
        assertEquals(range(context.text, "kot 😀"), context.selection)
    }

    /** Automatic subtitles have no punctuation: the whole video must not become one sentence. */
    @Test
    fun cuesWithoutPunctuationAreSentencesOfTheirOwn() {
        val line = "a potem jeszcze raz idziemy do tego samego sklepu na rogu"
        val document = cues(*(0 until 60).map { "$line $it" }.toTypedArray())
        assertEquals(document.ranges, BookSentenceRanges.ranges(document))
        assertEquals("$line 7", passage("sklepu na rogu 7", document).second)
        assertEquals(
            7.0..8.0,
            PhraseAudioTiming.sentenceRange(range(document.text, "rogu 7"), document, duration = 60.0),
        )
        // As long as a request takes it, it is one sentence.
        assertEquals(listOf("Kot\n\nśpi"), sentences(cues("Kot", "śpi")))
    }

    /** 1,400 units for the model, and the dictionary file refuses a passage of more than 2,000. */
    @Test
    fun aPassageHasTheLengthARequestTakes() {
        val long = (0 until 400).joinToString(" ") { "słowo$it" } + "."
        for (phrase in listOf("słowo0", "słowo200", "słowo399")) {
            val found = passage(phrase, plain("Kot śpi. $long Pies biega.")).first
            assertTrue(found.length in 1_351..1_400, "${found.length}")
            assertTrue(found.startsWith("słowo"), "whole words")
        }
        // The neighbours go first.
        val sentence = "słowo ".repeat(230) + "koniec."
        assertEquals(sentence, passage("koniec", plain("Kot śpi. $sentence Pies biega.")).first)
    }

    /** The folded passage of a practice card has its phrase in it. */
    @Test
    fun aFoldedPassageShowsTheSentenceOfThePhrase() {
        val before = "Stary listonosz szedł powoli przez cały park i długo patrzył na wysokie drzewa, a potem na niebo."
        fun folded(sentence: String, phrase: String): String {
            val text = "$before $sentence"
            val found = checkNotNull(ContextSentenceExtractor.folded(text, range(text, phrase)))
            assertEquals(phrase, found.selection.substring(found.text))
            return found.text
        }
        val short = "Powiedział dzień dobry sąsiadce i poszedł dalej."
        assertEquals(short, folded(short, "dzień dobry"))
        val long = "Przy bramie spotkał sąsiadkę, zdjął czapkę, powiedział jej dzień dobry i zapytał, czy nie wie, " +
            "gdzie mieszka nowy nauczyciel muzyki, bo ma dla niego list."
        assertEquals(
            "Przy bramie spotkał sąsiadkę, zdjął czapkę, powiedział jej dzień dobry i zapytał, czy nie wie, " +
                "gdzie mieszka nowy nauczyciel muzyki, bo ma…",
            folded(long, "dzień dobry"),
        )
        assertTrue(folded(long, "nauczyciel").startsWith("…sąsiadkę, "))
        assertTrue(folded(long, "Przy bramie").startsWith("Przy bramie "))
        assertNull(ContextSentenceExtractor.folded("Kot śpi.", Utf16Range(0, 3)))
    }

    /** What the model gets for a breakdown. */
    @Test
    fun theRequestOfABreakdownHasTheWholeSentence() {
        val document = cues("Proszę o wybaczenie.", split, "świecie. Mam też inny.")
        val request = ContextAnalysisRequestBuilder.build(
            ContextAnalysisRequestBuilder.Input(
                subject = ContextAnalysisSubject.Preview(UUID.randomUUID()),
                revision = 1,
                expectedSelectedText = "ten dorosły",
                context = around("ten\ndorosły", document),
                sourceLanguage = "pl",
                targetLanguage = "ru",
            ),
        )
        assertEquals("ten dorosły", request.selectedText)
        assertEquals(
            "Proszę o wybaczenie. Mam ważny powód: ten dorosły to mój najlepszy przyjaciel na świecie. Mam też inny.",
            request.contextFragment,
        )
        assertFalse(request.contextWasReduced)
    }

    @Test
    fun theAudioOfASentenceGoesOnOverItsCues() {
        val document = cues("Proszę o wybaczenie.", split, "świecie. Mam też inny.")
        assertEquals(
            1.0..3.0,
            PhraseAudioTiming.sentenceRange(range(document.text, "ważny"), document, duration = 10.0),
        )
    }
}
