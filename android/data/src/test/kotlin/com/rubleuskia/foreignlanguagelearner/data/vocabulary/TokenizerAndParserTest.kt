package com.rubleuskia.foreignlanguagelearner.data.vocabulary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenizerAndParserTest {
    @Test fun formsAreLowercasedNfcAndApostropheAware() {
        val forms = BasicVocabularyTokenizer.forms("KÓT kót kot kota l’amour 👩🏽‍🚀 Zal\u0301e")
        assertEquals(setOf("kót", "kot", "kota", "l'amour", "zaĺe"), forms)
    }

    @Test fun languageTagsAreValidated() {
        assertEquals("pl", BasicVocabularyTokenizer.groupLanguage(" PL_pl "))
        assertTrue(
            runCatching {
                BasicVocabularyTokenizer.language(
                    "not a tag",
                )
            }.exceptionOrNull() is ReadingVocabularyException.InvalidLanguage,
        )
    }

    @Test fun srtAndVttParseIntoSortedSegments() {
        val srt = "2\n00:00:05,000 --> 00:00:06,500\nSecond\n\n1\n00:00:01,000 --> 00:00:02,000\n<i>First</i> &amp; more\n"
        val document = BasicTranscriptParser.parse(srt, "srt")
        assertEquals(listOf("First & more", "Second"), document.segments.map { it.text })
        assertEquals(1.0, document.segments[0].start!!, 0.0)
        val vtt = "WEBVTT\n\nNOTE comment\n\n00:01.000 --> 00:02.000\nHello\n"
        assertEquals("Hello", BasicTranscriptParser.parse(vtt, "vtt").segments.single().text)
        assertEquals("A\n\nB", BasicTranscriptParser.parse("\uFEFFA\r\n \r\nB\r\n", "txt").text)
        assertTrue(
            runCatching { BasicTranscriptParser.parse("  ", "txt") }.exceptionOrNull() is TranscriptParseException,
        )
    }
}
