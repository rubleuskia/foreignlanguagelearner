package com.rubleuskia.foreignlanguagelearner.data.youtube

import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParseException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.UUID

/** The cases of `YouTubeImportTests` on iOS that concern the payload itself. */
class YouTubeImportTest {
    private val sample = YouTubeImport(
        videoID = "jNQXAC9IVRw",
        title = "Sample",
        language = "en",
        duration = 19.0,
        cues = listOf(YouTubeImport.Cue(1.2, 3.36, "First"), YouTubeImport.Cue(5.318, 7.974, "Second")),
    )

    @Test fun onlyYouTubeVideoURLsAreAccepted() {
        val accepted = listOf(
            "https://youtu.be/jNQXAC9IVRw?t=2",
            "https://m.youtube.com/watch?v=jNQXAC9IVRw",
            "https://www.youtube.com/shorts/jNQXAC9IVRw",
            "https://www.youtube.com/embed/jNQXAC9IVRw",
            "  https://YouTube.com/watch?feature=share&v=jNQXAC9IVRw\n",
        )
        for (url in accepted) {
            assertEquals(url, "jNQXAC9IVRw", YouTubeImport.videoID(url))
        }
        val rejected = listOf(
            "https://youtube.com.evil.test/watch?v=jNQXAC9IVRw",
            "http://youtube.com/watch?v=jNQXAC9IVRw",
            "https://youtube.com/playlist?list=test",
            "https://youtube.com/watch?v=bad'ID",
            "https://youtube.com/watch?v=jNQXAC9IVRwX",
            "https://youtube.com/clip/jNQXAC9IVRw",
            "not a url at all",
            "https://",
        )
        for (url in rejected) {
            assertNull(url, YouTubeImport.videoID(url))
        }
    }

    @Test fun rejectsBrokenTimingAndPreservesCueGaps() {
        val valid = sample.validated()
        val document = TranscriptDocument(valid.segments)
        assertEquals(0, document.activeSegment(2.0))
        assertNull(document.activeSegment(4.0))
        assertEquals(1, document.activeSegment(6.0))
        assertInvalid(sample.copy(cues = listOf(sample.cues[0], sample.cues[1].copy(end = 40.0))))
        assertInvalid(sample.copy(cues = listOf(sample.cues[0], sample.cues[1].copy(start = -1.0))))
        assertInvalid(sample.copy(duration = Double.NaN))
        // Cues must not go backwards and must have a positive duration.
        assertInvalid(sample.copy(cues = listOf(sample.cues[1], sample.cues[0])))
        assertInvalid(sample.copy(cues = listOf(sample.cues[0].copy(end = 1.2))))
        assertInvalid(sample.copy(cues = listOf(sample.cues[0].copy(text = " \n "))))
    }

    @Test fun rejectsBadIdentityTitleLanguageAndLimits() {
        assertInvalid(sample.copy(videoID = "short"))
        assertInvalid(sample.copy(title = "   "))
        assertInvalid(sample.copy(title = "x".repeat(YouTubeImport.MAXIMUM_TITLE_LENGTH + 1)))
        assertInvalid(sample.copy(language = "e"))
        assertInvalid(sample.copy(language = "en_US"))
        assertInvalid(sample.copy(duration = 0.0))
        assertInvalid(sample.copy(duration = YouTubeImport.MAXIMUM_DURATION + 1))
        assertInvalid(sample.copy(cues = emptyList()))
        sample.copy(language = "pt-BR", title = "x".repeat(YouTubeImport.MAXIMUM_TITLE_LENGTH)).validated()
        assertEquals("pt", sample.copy(language = "pt-BR").primaryLanguage)
        assertEquals("https://www.youtube.com/watch?v=jNQXAC9IVRw", sample.watchURL)
    }

    @Test fun captureResultsAreDecodedOrReportedAsTheScriptMessage() {
        val capture = """{"id":"00000000-0000-4000-8000-000000000001","videoID":"jNQXAC9IVRw","title":"Sample",
            "language":"en","duration":19,"cues":[{"start":1.2,"end":3.36,"text":"First cue"}]}"""
        val value = YouTubeImport.fromCapture(capture)
        assertEquals(UUID.fromString("00000000-0000-4000-8000-000000000001"), value.id)
        assertEquals(19.0, value.duration, 0.0)
        assertEquals("First cue", value.cues.single().text)
        val failure = assertThrows(TranscriptParseException::class.java) {
            YouTubeImport.fromCapture("""{"error":"No timed subtitles were found. Enable subtitles and try again."}""")
        }
        assertEquals("No timed subtitles were found. Enable subtitles and try again.", failure.message)
        assertThrows(YouTubeImportException::class.java) { YouTubeImport.fromCapture("not json") }
        assertThrows(YouTubeImportException::class.java) { YouTubeImport.fromCapture("""{"videoID":"jNQXAC9IVRw"}""") }
        assertThrows(YouTubeImportException::class.java) {
            YouTubeImport.fromCapture("x".repeat(YouTubeImport.MAXIMUM_CAPTURE_LENGTH + 1))
        }
    }

    private fun assertInvalid(value: YouTubeImport) {
        val failure = assertThrows(YouTubeImportException::class.java) { value.validated() }
        assertEquals(YouTubeImport.Failure.INVALID, failure.failure)
    }
}
