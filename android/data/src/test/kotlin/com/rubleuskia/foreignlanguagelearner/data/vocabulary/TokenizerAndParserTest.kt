package com.rubleuskia.foreignlanguagelearner.data.vocabulary

import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParseException
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParser
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyError
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.VocabularyTokenizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The `core` tokenizer and parser as the import and vocabulary paths of `data` use them. */
class TokenizerAndParserTest {
    @Test fun formsAreLowercasedNfcAndApostropheAware() {
        val forms = VocabularyTokenizer.forms("KÓT kót kot kota l’amour 👩🏽‍🚀 Zal\u0301e")
        assertEquals(setOf("kót", "kot", "kota", "l'amour", "zaĺe"), forms)
    }

    @Test fun languageTagsAreValidated() {
        assertEquals("pl", VocabularyTokenizer.groupLanguage(" PL_pl "))
        val error = runCatching { VocabularyTokenizer.language("not a tag") }.exceptionOrNull()
        assertEquals(ReadingVocabularyError.INVALID_LANGUAGE, (error as? ReadingVocabularyException)?.error)
    }

    @Test fun srtAndVttParseIntoSortedSegments() {
        val srt = "2\n00:00:05,000 --> 00:00:06,500\nSecond\n\n1\n00:00:01,000 --> 00:00:02,000\n<i>First</i> &amp; more\n"
        val document = TranscriptParser.parse(srt, "srt")
        assertEquals(listOf("First & more", "Second"), document.segments.map { it.text })
        assertEquals(1.0, document.segments[0].start!!, 0.0)
        val vtt = "WEBVTT\n\nNOTE comment\n\n00:01.000 --> 00:02.000\nHello\n"
        assertEquals("Hello", TranscriptParser.parse(vtt, "vtt").segments.single().text)
        assertEquals("A\n\nB", TranscriptParser.parse("\uFEFFA\r\n \r\nB\r\n", "txt").text)
        assertTrue(runCatching { TranscriptParser.parse("  ", "txt") }.exceptionOrNull() is TranscriptParseException)
    }
}
