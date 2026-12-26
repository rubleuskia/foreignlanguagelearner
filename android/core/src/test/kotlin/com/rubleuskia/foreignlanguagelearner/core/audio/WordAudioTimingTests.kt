package com.rubleuskia.foreignlanguagelearner.core.audio

import com.rubleuskia.foreignlanguagelearner.core.TestCases
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestException
import com.rubleuskia.foreignlanguagelearner.core.book.BookTextNormalization
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.util.UUID

class WordAudioTimingTests {
    private companion object {
        const val SAMPLE_TEXT = "Przewędrował ulicami ładnych parę kilometrów; owrzodzona noga coraz bardziej"
    }

    private val audioHash = "a".repeat(64)

    private fun document(text: String = SAMPLE_TEXT): TranscriptDocument {
        val document = TranscriptDocument(segments = listOf(TranscriptSegment(start = 22.0, end = 26.56, text = text)))
        val words = SwiftText.splitOnWhitespace(text).mapIndexed { index, word ->
            WordAudioTimingFile.Word(text = word, start = 22 + index * 0.5, end = 22.4 + index * 0.5)
        }
        val file = WordAudioTimingFile(
            schemaVersion = 1,
            trackID = "008",
            audioSHA256 = audioHash,
            textSHA256 = BookTextNormalization.sha256(BookTextNormalization.normalize(text)),
            words = words,
        )
        return file.applying(document, trackID = "008", duration = 30.0)
    }

    private fun range(text: String, substring: String): Utf16Range = checkNotNull(Utf16Range.of(text, substring))

    @Test
    fun testWholeSentenceIncludesSurroundingWordsButNotNextSentence() {
        val doc = document("To jest noga. Potem idziemy dalej.")
        val selected = range(doc.text, "noga")
        assertEquals(23.0..23.4, PhraseAudioTiming.range(selected, doc, duration = 30.0))
        assertEquals(22.0..23.4, PhraseAudioTiming.sentenceRange(selected, doc, duration = 30.0))
    }

    @Test
    fun testAudioModesHaveIndependentOverridesAndLegacyHasNoSentence() {
        val item = legacyItem(mediaFilename = "a.m4a", duration = 20.0)
        val environment = TestAudioEnvironment()
        var entry = entry("word", item, audioStart = 3.0, audioEnd = 4.0)
        assertNull(PhraseAudioSourceResolver.resolve(entry, listOf(item), environment, mode = PhraseAudioMode.SENTENCE))
        entry = entry.copy(
            phraseAudioStart = 1.0,
            phraseAudioEnd = 8.0,
            manualAudioStart = 2.5,
            manualAudioEnd = 4.5,
            manualPhraseAudioStart = 0.5,
            manualPhraseAudioEnd = 9.0,
        )
        assertEquals(2.5..4.5, PhraseAudioSourceResolver.resolve(entry, listOf(item), environment)?.identity?.range)
        assertEquals(
            0.5..9.0,
            PhraseAudioSourceResolver.resolve(
                entry,
                listOf(item),
                environment,
                mode = PhraseAudioMode.SENTENCE,
            )?.identity?.range,
        )
        assertEquals(
            0.5..8.5,
            PhraseAudioSourceResolver.resolve(
                entry,
                listOf(item),
                environment,
                mode = PhraseAudioMode.SENTENCE,
                ignoreManualRange = true,
            )
                ?.identity?.range,
        )
        assertEquals(2.5, entry.manualAudioStart)
    }

    @Test
    fun testAutomaticPaddingClampsToMediaAndManualRangesStayExact() {
        val item = legacyItem(title = "Short", mediaFilename = "a.wav", duration = 2.0)
        val environment = TestAudioEnvironment()
        var entry = entry(
            "word",
            item,
            audioStart = 0.2,
            audioEnd = 1.8,
        ).copy(phraseAudioStart = 0.0, phraseAudioEnd = 2.0)
        for (mode in PhraseAudioMode.entries) {
            assertEquals(
                0.0..2.0,
                PhraseAudioSourceResolver.resolve(entry, listOf(item), environment, mode = mode)?.identity?.range,
            )
        }
        entry = entry.copy(manualAudioStart = 0.3, manualAudioEnd = 1.7)
        assertEquals(0.3..1.7, PhraseAudioSourceResolver.resolve(entry, listOf(item), environment)?.identity?.range)
        assertEquals(0.2, entry.audioStart)
        assertEquals(1.8, entry.audioEnd)
    }

    @Test
    fun testManualBoundariesStayWithinTenSecondsOfTheAutomaticClip() {
        assertEquals(89.5..112.5, PhraseAudioTiming.manualWindow(99.5..102.5, duration = 600.0))
        assertEquals(0.0..600.0, PhraseAudioTiming.manualWindow(3.0..598.0, duration = 600.0))
        val item = legacyItem(mediaFilename = "a.m4a", duration = 600.0)
        val environment = TestAudioEnvironment()
        val automatic = entry("word", item, audioStart = 100.0, audioEnd = 102.0)
            .copy(phraseAudioStart = 95.0, phraseAudioEnd = 110.0)

        fun range(entry: PhraseAudioSourceResolver.EntrySnapshot, mode: PhraseAudioMode = PhraseAudioMode.SELECTION) =
            PhraseAudioSourceResolver.resolve(entry, listOf(item), environment, mode = mode)?.identity?.range

        assertEquals(89.5..112.5, PhraseAudioSourceResolver.manualWindow(automatic, listOf(item), environment))
        assertEquals(
            84.5..120.5,
            PhraseAudioSourceResolver.manualWindow(automatic, listOf(item), environment, PhraseAudioMode.SENTENCE),
        )
        assertEquals(92.0..108.0, range(automatic.copy(manualAudioStart = 92.0, manualAudioEnd = 108.0)))
        // A clip stretched over the track is cut to the window.
        assertEquals(89.5..112.5, range(automatic.copy(manualAudioStart = 0.0, manualAudioEnd = 600.0)))
        // Another part of the track is not this phrase.
        assertNull(range(automatic.copy(manualAudioStart = 300.0, manualAudioEnd = 400.0)))
        val sentence = automatic.copy(manualPhraseAudioStart = 0.0, manualPhraseAudioEnd = 600.0)
        assertEquals(84.5..120.5, range(sentence, PhraseAudioMode.SENTENCE))
    }

    /** A dictionary file may say that a phrase is the whole chapter. */
    @Test
    fun testAStoredClipIsNeverLongerThanTwoMinutes() {
        val item = legacyItem(mediaFilename = "a.m4a", duration = 3600.0)
        val stored = entry("word", item, audioStart = 0.0, audioEnd = 3600.0)
            .copy(phraseAudioStart = 600.0, phraseAudioEnd = 3600.0)

        fun range(entry: PhraseAudioSourceResolver.EntrySnapshot, mode: PhraseAudioMode = PhraseAudioMode.SELECTION) =
            PhraseAudioSourceResolver.resolve(entry, listOf(item), TestAudioEnvironment(), mode = mode)?.identity?.range

        assertEquals(0.0..120.5, range(stored))
        assertEquals(599.5..720.5, range(stored, PhraseAudioMode.SENTENCE))
        assertEquals(0.0..130.5, range(stored.copy(manualAudioStart = 0.0, manualAudioEnd = 3600.0)))
    }

    @Test
    fun testSelectedWordsExcludeFivePrecedingAndTwoFollowingWords() {
        val doc = document()
        val selection = range(doc.text, "owrzodzona noga")
        assertEquals(24.5..25.4, PhraseAudioTiming.range(selection, doc, duration = 30.0))
        assertEquals(
            selection,
            PhraseAudioTiming.savedSelection(
                "owrzodzona noga",
                firstSegment = 0,
                document = doc,
                storedRange = 22.0..26.56,
            ),
        )
    }

    @Test
    fun testRepeatedPhraseUsesSavedPreciseRangeOrStaysAmbiguous() {
        val doc = document("noga noga")
        assertNull(
            PhraseAudioTiming.savedSelection("noga", firstSegment = 0, document = doc, storedRange = 22.0..26.56),
        )
        assertEquals(
            Utf16Range(5, 4),
            PhraseAudioTiming.savedSelection("noga", firstSegment = 0, document = doc, storedRange = 22.5..22.9),
        )
        assertNull(PhraseAudioTiming.savedSelection("oga", firstSegment = 0, document = doc, storedRange = 22.0..26.56))
    }

    @Test
    fun testUnicodeNewlinesAndSelectionAcrossCues() {
        val raw = TranscriptDocument(
            segments = listOf(
                TranscriptSegment(start = 1.0, end = 3.0, text = "Zażółć 👩🏽‍🚀"),
                TranscriptSegment(start = 4.0, end = 7.0, text = "gęślą\njaźń."),
            ),
        )
        val file = WordAudioTimingFile(
            schemaVersion = 1,
            trackID = "a",
            audioSHA256 = audioHash,
            textSHA256 = BookTextNormalization.sha256(BookTextNormalization.normalize(raw.text)),
            words = listOf(
                WordAudioTimingFile.Word("Zażółć", 1.0, 2.0),
                WordAudioTimingFile.Word("👩🏽‍🚀", 2.0, 3.0),
                WordAudioTimingFile.Word("gęślą", 4.0, 5.0),
                WordAudioTimingFile.Word("jaźń.", 5.0, 6.0),
            ),
        )
        val doc = file.applying(raw, trackID = "a", duration = 7.0)
        val selection = range(doc.text, "Zażółć").union(range(doc.text, "gęślą"))
        assertEquals(1.0..5.0, PhraseAudioTiming.range(selection, doc, duration = 7.0))
        assertEquals(5.0..6.0, PhraseAudioTiming.range(range(doc.text, "jaźń"), doc, duration = 7.0))
    }

    @Test
    fun testSavedSelectionSearchStopsNearCueEvenInLongChapter() {
        val first = TranscriptSegment(start = 0.0, end = 1.0, text = "first word")
        val tail = (1..30_000).map { TranscriptSegment(start = it.toDouble(), end = it + 1.0, text = "word word word") }
        val document = TranscriptDocument(segments = listOf(first) + tail)
        assertEquals(
            document.ranges[0],
            PhraseAudioTiming.selectionSearchRange(firstSegment = 0, wordCount = 1, document = document),
        )
        val expected = Utf16Range(6, 4)
        val started = System.nanoTime()
        repeat(100) {
            assertEquals(
                expected,
                PhraseAudioTiming.savedSelection("word", firstSegment = 0, document = document, storedRange = 0.0..1.0),
            )
        }
        val elapsedMilliseconds = (System.nanoTime() - started) / 1_000_000
        assert(elapsedMilliseconds < 5_000) { "Bounded search took $elapsedMilliseconds ms" }
    }

    @Test
    fun testBoundedSearchPreservesWhitespaceAndCrossCueSelections() {
        val document = TranscriptDocument(
            segments = listOf(
                TranscriptSegment(start = 0.0, end = 1.0, text = "Before first"),
                TranscriptSegment(start = 1.0, end = 2.0, text = "  \t"),
                TranscriptSegment(start = 2.0, end = 3.0, text = "second"),
                TranscriptSegment(start = 3.0, end = 4.0, text = "third after"),
                TranscriptSegment(start = 4.0, end = 5.0, text = "first second third"),
            ),
        )
        val expected = Utf16Range(7, document.ranges[3].location + "third".length - 7)
        val selection = PhraseAudioTiming.savedSelection(
            "first second third",
            firstSegment = 0,
            document = document,
            storedRange = 0.0..4.0,
        )
        assertEquals(expected, selection)
        assertEquals(
            0.0..4.0,
            PhraseAudioTiming.removingLegacyPadding(
                0.0..4.5,
                "first second third",
                firstSegment = 0,
                document = document,
            ),
        )
    }

    @Test
    fun testZeroDurationSpokenWordFallsBackToCueButPunctuationDoesNot() {
        val raw = TranscriptDocument(
            segments = listOf(TranscriptSegment(start = 1.0, end = 8.0, text = "— owrzodzona noga")),
        )
        fun aligned(end: Double): TranscriptDocument {
            val file = WordAudioTimingFile(
                schemaVersion = 1,
                trackID = "a",
                audioSHA256 = audioHash,
                textSHA256 = BookTextNormalization.sha256("— owrzodzona noga"),
                words = listOf(
                    WordAudioTimingFile.Word("—", 1.0, 1.0),
                    WordAudioTimingFile.Word("owrzodzona", 2.0, end),
                    WordAudioTimingFile.Word("noga", 4.0, 5.0),
                ),
            )
            return file.applying(raw, trackID = "a", duration = 8.0)
        }
        val selection = Utf16Range(0, raw.text.length)
        assertEquals(2.0..5.0, PhraseAudioTiming.range(selection, aligned(3.0), duration = 8.0))
        assertNull(PhraseAudioTiming.wordRange(selection, aligned(2.0), duration = 8.0))
        assertEquals(1.0..8.0, PhraseAudioTiming.range(selection, aligned(2.0), duration = 8.0))
    }

    /** The last word and the last cue can end a hair past the end of the same file as this device measures it. */
    @Test
    fun testTimesMeasuredOnAnotherDecoderAreClampedToTheFileHere() {
        val duration = 4.999_6
        val raw = TranscriptDocument(segments = listOf(TranscriptSegment(start = 0.0, end = 5.0, text = "one two")))
        fun aligned(end: Double) = WordAudioTimingFile(
            schemaVersion = 1,
            trackID = "a",
            audioSHA256 = audioHash,
            textSHA256 = BookTextNormalization.sha256("one two"),
            words = listOf(WordAudioTimingFile.Word("one", 0.0, 1.0), WordAudioTimingFile.Word("two", 1.0, end)),
        ).applying(raw, trackID = "a", duration = duration)
        val selection = Utf16Range(0, raw.text.length)
        assertEquals(0.0..duration, PhraseAudioTiming.range(selection, aligned(5.0), duration))
        assertEquals(0.0..duration, PhraseAudioTiming.range(selection, raw, duration))
        assertThrows(BookManifestException::class.java) { aligned(5.2) }
        assertNull(PhraseAudioTiming.range(selection, raw, duration = 4.8))

        val item = legacyItem(mediaFilename = "a.m4a", duration = duration)
        val saved = entry("word", item, audioStart = 3.0, audioEnd = 4.0)
            .copy(phraseAudioStart = 2.0, phraseAudioEnd = 5.0, manualAudioStart = 3.0, manualAudioEnd = 5.0)
        for ((mode, start) in listOf(PhraseAudioMode.SELECTION to 3.0, PhraseAudioMode.SENTENCE to 1.5)) {
            val source = PhraseAudioSourceResolver.resolve(saved, listOf(item), TestAudioEnvironment(), mode = mode)
            assertEquals(start..duration, source?.identity?.range)
        }
        val foreign = saved.copy(manualAudioEnd = 5.2)
        assertNull(PhraseAudioSourceResolver.resolve(foreign, listOf(item), TestAudioEnvironment()))
    }

    @TestFactory
    fun testRejectsWrongTrackTextInvalidTimesAndMissingTokens(): List<DynamicTest> {
        val raw = TranscriptDocument(segments = listOf(TranscriptSegment(start = 0.0, end = 4.0, text = "one two")))
        fun file(
            track: String = "a",
            hash: String? = null,
            words: List<WordAudioTimingFile.Word>,
        ) = WordAudioTimingFile(
            schemaVersion = 1,
            trackID = track,
            audioSHA256 = audioHash,
            textSHA256 = hash ?: BookTextNormalization.sha256("one two"),
            words = words,
        )
        val valid = listOf(WordAudioTimingFile.Word("one", 0.0, 1.0), WordAudioTimingFile.Word("two", 1.0, 2.0))
        val name = "testRejectsWrongTrackTextInvalidTimesAndMissingTokens"
        fun rejects(timing: WordAudioTimingFile) {
            assertThrows(BookManifestException::class.java) { timing.applying(raw, "a", 4.0) }
        }
        return TestCases.named(
            name,
            "wrong track" to { rejects(file(track = "b", words = valid)) },
            "wrong text hash" to { rejects(file(hash = audioHash, words = valid)) },
            "missing token" to { rejects(file(words = valid.take(1))) },
        ) + TestCases.of(
            name,
            listOf(-1.0 to 1.0, 2.0 to 1.0, 1.0 to 5.0, Double.NaN to 2.0, 0.5 to 2.0),
            label = { "${it.first}..${it.second}" },
        ) { (start, end) ->
            rejects(file(words = listOf(valid[0], WordAudioTimingFile.Word("two", start, end))))
        }
    }

    @Test
    fun testOldDictionaryEntryAndPreviewUseWordTimesFromSameTrack() {
        val track = LearningTrack(
            id = "008",
            title = "Eight",
            mediaFilename = "008.mp3",
            subtitleFilename = "008.srt",
            wordTimingsFilename = "008.json",
            duration = 30.0,
            alignmentStatus = TrackAlignmentStatus.ALIGNED,
        )
        val item = legacyItem(title = "Book", mediaFilename = "", duration = 30.0, tracks = listOf(track))
        val doc = document()
        val environment = TestAudioEnvironment(documents = mapOf("008" to doc))
        var entry = entry(
            "owrzodzona noga",
            item,
            segmentIndex = 0,
            audioStart = 22.0,
            audioEnd = 26.56,
            sourceTrackID = "008",
        )
        val source = PhraseAudioSourceResolver.resolve(entry, listOf(item), environment)
        assertEquals(24.0..25.9, source?.identity?.range)
        assertEquals("Play phrase", source?.playLabel)
        assertEquals(
            22.0,
            entry.audioStart,
            "Old backup metadata is retained; the local word range is resolved at playback.",
        )
        val preview = SelectionTranslationPreview(
            selectedText = entry.text,
            sourceLanguageCode = "pl",
            context = null,
            sourceItemID = item.id,
            sourceTitle = item.title,
            audioRange = 24.5..25.4,
            sourceTrackID = "008",
            segmentIndex = 0,
        )
        assertEquals(24.0..25.9, PhraseAudioSourceResolver.resolve(preview, listOf(item), environment)?.identity?.range)
        entry = entry.copy(sourceTrackID = "other")
        assertNull(PhraseAudioSourceResolver.resolve(entry, listOf(item), environment))
    }

    @Test
    fun testLegacyTracksDecodeWithoutWordTimingFilename() {
        val track = SwiftJson.decode(
            LearningTrack.serializer(),
            """{"id":"1","title":"One","mediaFilename":"1.mp3","duration":10,""" +
                """"alignmentStatus":"untimed","lastPosition":0,"isCompleted":false}""",
        )
        assertNull(track.wordTimingsFilename)
        assertNull(track.subtitleFilename)
    }

    @Test
    fun testTimingFileDecodeEnforcesSizeAndShape() {
        assertThrows(BookManifestException::class.java) { WordAudioTimingFile.decode(ByteArray(0)) }
        assertThrows(BookManifestException::class.java) { WordAudioTimingFile.decode("{}".toByteArray()) }
        // `JSONDecoder()` ignores keys it does not know, so a sidecar from a newer aligner still loads.
        assertEquals(
            0,
            WordAudioTimingFile.decode(
                """{"schemaVersion":1,"trackID":"a","audioSHA256":"x","textSHA256":"y","words":[],"extra":1}""".toByteArray(),
            ).words.size,
        )
        val file = WordAudioTimingFile.decode(
            (
                """{"schemaVersion":1,"trackID":"a","audioSHA256":"x","textSHA256":"y",""" +
                    """"words":[{"text":"a","start":0,"end":1.5}]}"""
                ).toByteArray(),
        )
        assertEquals(1.5, file.words.single().end)
        assertNotEquals(UUID.randomUUID(), UUID.randomUUID())
    }
}
