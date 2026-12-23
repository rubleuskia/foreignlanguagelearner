package com.rubleuskia.foreignlanguagelearner.core.audio

import com.rubleuskia.foreignlanguagelearner.core.TestCases
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** The resolver half of the iOS word-timing update tests; the archive update itself is a phase 2 service. */
class WordTimingUpdateTests {
    private val track = LearningTrack(
        id = "001",
        title = "One",
        mediaFilename = "001.wav",
        subtitleFilename = "001.srt",
        duration = 2.0,
        alignmentStatus = TrackAlignmentStatus.ALIGNED,
        lastPosition = 1.5,
        isCompleted = true,
    )
    private val item = legacyItem(title = "Existing", mediaFilename = "", duration = 2.0, tracks = listOf(track))

    private fun environment(): TestAudioEnvironment {
        val raw = TranscriptParser.parse("1\n00:00:00,000 --> 00:00:02,000\none two three\n", extension = "srt")
        val timing = WordAudioTimingFile(
            schemaVersion = 1,
            trackID = "001",
            audioSHA256 = "a".repeat(64),
            textSHA256 = com.rubleuskia.foreignlanguagelearner.core.book.BookTextNormalization.sha256("one two three"),
            words = listOf(
                WordAudioTimingFile.Word("one", 0.1, 0.4),
                WordAudioTimingFile.Word("two", 0.6, 0.9),
                WordAudioTimingFile.Word("three", 1.0, 1.4),
            ),
        )
        return TestAudioEnvironment(documents = mapOf("001" to timing.applying(raw, trackID = "001", duration = 2.0)))
    }

    @Test
    fun testManualRangeSurvivesAlignmentUpdateAndResetUsesUpdatedTiming() {
        val environment = environment()
        var entry = entry("two", item, segmentIndex = 0, audioStart = 0.0, audioEnd = 2.0, sourceTrackID = "001")
            .copy(manualAudioStart = 0.45, manualAudioEnd = 1.1)
        assertEquals(0.45..1.1, PhraseAudioSourceResolver.resolve(entry, listOf(item), environment)?.identity?.range)
        assertEquals(
            (0.6 - 0.5)..1.4,
            PhraseAudioSourceResolver.resolve(
                entry,
                listOf(item),
                environment,
                ignoreManualRange = true,
            )?.identity?.range,
        )
        entry = entry.copy(manualAudioStart = null, manualAudioEnd = null)
        assertEquals(
            (0.6 - 0.5)..1.4,
            PhraseAudioSourceResolver.resolve(entry, listOf(item), environment)?.identity?.range,
        )
    }

    @TestFactory
    fun testInvalidManualRangesNeverFallBackToAutomaticPlayback(): List<DynamicTest> {
        val environment = environment()
        val base = entry("two", item, segmentIndex = 0, audioStart = 0.0, audioEnd = 2.0, sourceTrackID = "001")
        val cases: List<Pair<Double?, Double?>> = listOf(
            null to 1.0,
            0.5 to null,
            -0.1 to 1.0,
            1.0 to 1.0,
            1.0 to 0.5,
            0.0 to 2.1,
            Double.NaN to 1.0,
            0.0 to Double.POSITIVE_INFINITY,
        )
        return TestCases.of(
            "testInvalidManualRangesNeverFallBackToAutomaticPlayback",
            cases,
            label = { "${it.first}..${it.second}" },
        ) { (start, end) ->
            val entry = base.copy(manualAudioStart = start, manualAudioEnd = end)
            assertNull(PhraseAudioSourceResolver.resolve(entry, listOf(item), environment))
        }
    }
}
