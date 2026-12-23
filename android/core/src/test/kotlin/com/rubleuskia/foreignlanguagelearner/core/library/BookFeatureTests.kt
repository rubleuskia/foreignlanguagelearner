package com.rubleuskia.foreignlanguagelearner.core.library

import com.rubleuskia.foreignlanguagelearner.core.TestCases
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSourceResolver
import com.rubleuskia.foreignlanguagelearner.core.audio.TestAudioEnvironment
import com.rubleuskia.foreignlanguagelearner.core.audio.legacyItem
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestException
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestValidator
import com.rubleuskia.foreignlanguagelearner.core.book.BookTextNormalization
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.util.UUID

class BookFeatureTests {
    private companion object {
        const val HEAD = """"title":"Book","sourceLanguage":"pl","""
        val ZEROS = "0".repeat(64)

        fun track(id: String, audio: String, status: String = "untimed", extra: String = ""): String =
            """{"id":"$id","title":"${id.uppercase()}","audio":"$audio","alignmentStatus":"$status"$extra}"""
    }

    @Test
    fun testReadingProgressWeightsCompletedChaptersByDuration() {
        var tracks = listOf(
            LearningTrack(id = "1", title = "Short", mediaFilename = "1.m4a", duration = 10.0, isCompleted = true),
            LearningTrack(id = "2", title = "Long", mediaFilename = "2.m4a", duration = 90.0),
        )
        assertEquals(0.1, ReadingProgress.of(isBookCompleted = false, tracks = tracks, parts = emptyList()), 0.0001)
        tracks = listOf(tracks[0], tracks[1].copy(isCompleted = true))
        assertEquals(1.0, ReadingProgress.of(isBookCompleted = false, tracks = tracks, parts = emptyList()))
        val parts =
            listOf(LearningPart(start = 0.0, end = 25.0, isCompleted = true), LearningPart(start = 25.0, end = 100.0))
        assertEquals(0.25, ReadingProgress.of(isBookCompleted = false, tracks = emptyList(), parts = parts))
        assertEquals(0.0, ReadingProgress.of(isBookCompleted = false, tracks = emptyList(), parts = emptyList()))
        assertEquals(1.0, ReadingProgress.of(isBookCompleted = true, tracks = emptyList(), parts = emptyList()))
    }

    @Test
    fun testTimelineUsesHalfOpenBoundariesAndExactTotal() {
        val timeline = BookTimeline.of(listOf("one" to 60.0, "two" to 90.0, "three" to 30.0))
        assertEquals(BookTimeline.Location(0, "one", 0.0), timeline.location(0.0))
        assertEquals(BookTimeline.Location(0, "one", 59.0), timeline.location(59.0))
        assertEquals(BookTimeline.Location(1, "two", 0.0), timeline.location(60.0))
        assertEquals(BookTimeline.Location(1, "two", 89.0), timeline.location(149.0))
        assertEquals(BookTimeline.Location(2, "three", 0.0), timeline.location(150.0))
        assertEquals(BookTimeline.Location(2, "three", 30.0), timeline.location(180.0))
        assertEquals(0.0, timeline.location(-1.0).localTime)
        assertEquals(30.0, timeline.location(1_000.0).localTime)
        assertThrows(BookTimelineException::class.java) { timeline.location(Double.NaN) }
        assertThrows(BookTimelineException::class.java) { timeline.location(Double.POSITIVE_INFINITY) }
        assertEquals(60.0 + 12.0, timeline.globalTime("two", 12.0))
        assertEquals(150.0, timeline.globalTime("two", 1_000.0))
        assertThrows(BookTimelineException::class.java) { timeline.globalTime("missing", 1.0) }
        assertThrows(BookTimelineException::class.java) { BookTimeline.of(emptyList()) }
        assertThrows(BookTimelineException::class.java) { BookTimeline.of(listOf("a" to 0.0)) }
    }

    @Test
    fun testTimelineKeepsFractionalPrecision() {
        val timeline = BookTimeline.of(listOf("a" to 0.125, "b" to 0.375))
        assertEquals(listOf(0.0, 0.125), timeline.offsets)
        assertEquals(0.5, timeline.total)
        assertEquals("b", timeline.location(0.125).trackID)
    }

    @Test
    fun testSynchronizationStateFollowsTrackAlignment() {
        fun track(id: String, status: TrackAlignmentStatus) =
            LearningTrack(id = id, title = id, mediaFilename = "$id.mp3", duration = 1.0, alignmentStatus = status)
        assertEquals(BookSynchronizationState.Untimed, BookSynchronizationState.resolve(emptyList()))
        assertEquals(
            BookSynchronizationState.Untimed,
            BookSynchronizationState.resolve(listOf(track("1", TrackAlignmentStatus.UNTIMED))),
        )
        assertEquals(
            BookSynchronizationState.Synced,
            BookSynchronizationState.resolve(listOf(track("1", TrackAlignmentStatus.ALIGNED))),
        )
        assertEquals(
            BookSynchronizationState.ReviewRequired,
            BookSynchronizationState.resolve(
                listOf(track("1", TrackAlignmentStatus.ALIGNED), track("2", TrackAlignmentStatus.REVIEW_REQUIRED)),
            ),
        )
        assertEquals(
            BookSynchronizationState.PartlySynced(hasReview = true),
            BookSynchronizationState.resolve(
                listOf(track("1", TrackAlignmentStatus.UNTIMED), track("2", TrackAlignmentStatus.REVIEW_REQUIRED)),
            ),
        )
        assertEquals(
            BookSynchronizationState.PartlySynced(hasReview = false),
            BookSynchronizationState.resolve(
                listOf(track("1", TrackAlignmentStatus.UNTIMED), track("2", TrackAlignmentStatus.ALIGNED)),
            ),
        )
    }

    @Test
    fun testManifestOrderStatusAndUnknownFields() {
        val data = """
        {
          "format":"foreign-language-learner.book","schemaVersion":1,
          "title":"Book","sourceLanguage":"pl","transcript":"transcript.txt",
          "tracks":[
            {"id":"10","title":"Ten","audio":"audio/10.mp3","alignmentStatus":"untimed"},
            {"id":"2","title":"Two","audio":"audio/2.mp3","alignmentStatus":"untimed"},
            {"id":"1","title":"One","audio":"audio/1.mp3","alignmentStatus":"untimed"}
          ]
        }
        """.trimIndent()
        val manifest = BookManifestValidator.decode(data.toByteArray())
        assertEquals(listOf("10", "2", "1"), manifest.tracks.map { it.id })
        val tracks = manifest.tracks.map {
            LearningTrack(
                id = it.id,
                title = it.title,
                mediaFilename = it.audio,
                duration = 1.0,
                alignmentStatus = it.alignmentStatus,
            )
        }
        assertEquals(BookSynchronizationState.Untimed, BookSynchronizationState.resolve(tracks))
        val typo = data.replace("\"tracks\":", "\"extra\":true,\"tracks\":")
        assertThrows(BookManifestException::class.java) { BookManifestValidator.decode(typo.toByteArray()) }
        val nestedTypo = data.replace("\"alignmentStatus\":\"untimed\"}", "\"alignmentStatus\":\"untimed\",\"x\":1}")
        assertThrows(BookManifestException::class.java) { BookManifestValidator.decode(nestedTypo.toByteArray()) }
    }

    @Test
    fun testTextNormalizationMatchesBatchContract() {
        val input = "\uFEFFZa\u006C\u0301e\u00A0\r\n  emoji 👩🏽‍🚀\u2009powtórka powtórka"
        val normalized = BookTextNormalization.normalize(input)
        assertEquals("Zaĺe emoji 👩🏽‍🚀 powtórka powtórka", normalized)
        assertEquals(5, BookTextNormalization.words(input).size)
        assertEquals(64, BookTextNormalization.sha256(normalized).length)
        assertThrows(BookManifestException::class.java) { BookTextNormalization.normalize(" \u001C\t") }
    }

    @Test
    fun testTextMappingRequiresCompleteContiguousCoverage() {
        val transcript = "one two three".toByteArray()
        val hash = BookTextNormalization.sha256("one two three")
        val json = """
        {
          "format":"foreign-language-learner.book","schemaVersion":1,"title":"Book",
          "sourceLanguage":"en","transcript":"transcript.txt",
          "textMapping":{"normalization":"aligner-nfc-whitespace-v1","normalizedSHA256":"$hash","wordCount":3},
          "tracks":[
            {"id":"a","title":"A","audio":"a.mp3","alignmentStatus":"untimed","textRange":{"startWord":0,"endWord":1}},
            {"id":"b","title":"B","audio":"b.mp3","alignmentStatus":"untimed","textRange":{"startWord":1,"endWord":3}}
          ]
        }
        """.trimIndent()
        BookManifestValidator.decode(json.toByteArray(), transcriptData = transcript)
        assertThrows(BookManifestException::class.java) {
            BookManifestValidator.decode(
                json.replace("\"startWord\":1", "\"startWord\":2").toByteArray(),
                transcriptData = transcript,
            )
        }
        assertThrows(BookManifestException::class.java) {
            BookManifestValidator.decode(json.toByteArray(), transcriptData = "one two".toByteArray())
        }
        assertThrows(BookManifestException::class.java) {
            BookManifestValidator.decode(
                json.replace("\"wordCount\":3", "\"wordCount\":4").toByteArray(),
                transcriptData = transcript,
            )
        }
    }

    @TestFactory
    fun testArchivePathValidationRejectsTraversalAndCollisions(): List<DynamicTest> {
        val name = "testArchivePathValidationRejectsTraversalAndCollisions"
        val rejected = TestCases.of(
            name,
            listOf(
                "../audio.mp3",
                "/audio.mp3",
                "C:/audio.mp3",
                "audio\\one.mp3",
                "a//b.mp3",
                "./a.mp3",
                "",
                "a\u0007.mp3",
            ),
        ) { path ->
            assertThrows(BookManifestException::class.java, { BookManifestValidator.validatePath(path) }, path)
        }
        return rejected + TestCases.named(
            name,
            "extension allow-list is case-sensitive" to {
                BookManifestValidator.validatePath("audio/one.mp3", setOf("mp3"))
                assertThrows(BookManifestException::class.java) { BookManifestValidator.validatePath("audio/one.MP4", setOf("mp3")) }
            },
            "collision keys fold case, width and diacritics" to {
                assertEquals(
                    BookManifestValidator.normalizedCollisionKey("A/CAFÉ.MP3"),
                    BookManifestValidator.normalizedCollisionKey("a/cafe\u0301.mp3"),
                )
                assertEquals("strasse.mp3", BookManifestValidator.normalizedCollisionKey("Straße.mp3"))
            },
        )
    }

    @TestFactory
    fun testManifestValidationCoversTitlesLanguagesTracksAndSubtitles(): List<DynamicTest> {
        fun manifest(
            body: String,
        ) = """{"format":"foreign-language-learner.book","schemaVersion":1,$body}""".toByteArray()
        val tracks = """"tracks":[{"id":"a","title":"A","audio":"a.mp3","alignmentStatus":"untimed"}]"""
        val invalid = listOf(
            """"title":" ","sourceLanguage":"pl","transcript":"t.txt",$tracks""",
            """"title":"Book","sourceLanguage":"pl_PL","transcript":"t.txt",$tracks""",
            "$HEAD\"transcript\":\"t.srt\",$tracks",
            HEAD + """"transcript":"t.txt","tracks":[]""",
            HEAD + """"transcript":"t.txt","tracks":[""" + track("a b", "a.mp3") + "]",
            HEAD + """"transcript":"t.txt","tracks":[""" + track("a", "a.mp3") + "," + track("a", "b.mp3") + "]",
            HEAD + """"transcript":"t.txt","tracks":[""" + track("a", "A.mp3") + "," + track("b", "a.MP3") + "]",
            HEAD + """"transcript":"t.txt","tracks":[""" + track("a", "a.mp3", extra = ""","subtitle":"a.srt"""") + "]",
            HEAD + """"transcript":"t.txt","tracks":[""" + track("a", "a.mp3", "aligned") + "]",
            HEAD + """"transcript":"t.txt","tracks":[""" +
                track("a", "a.mp3", "aligned", ""","subtitle":"a.srt","wordTimings":"a.txt"""") + "]",
            HEAD + """"transcript":"t.txt","tracks":[""" +
                track("a", "a.mp3", extra = ""","textRange":{"startWord":0,"endWord":1}""") + "]",
            HEAD + """"transcript":"t.txt","textMapping":{"normalization":"other","normalizedSHA256":"$ZEROS","wordCount":1},""" +
                """"tracks":[""" + track("a", "a.mp3", extra = ""","textRange":{"startWord":0,"endWord":1}""") + "]",
        )
        val name = "testManifestValidationCoversTitlesLanguagesTracksAndSubtitles"
        return TestCases.named(
            name,
            "minimal manifest decodes" to {
                BookManifestValidator.decode(manifest(HEAD + """"transcript":"t.txt",$tracks"""))
            },
            "oversized manifest is rejected" to {
                assertThrows(BookManifestException::class.java) { BookManifestValidator.decode(ByteArray(1_024 * 1_024 + 1)) }
            },
            "review-required track with subtitles and word timings decodes" to {
                BookManifestValidator.decode(
                    manifest(
                        HEAD + """"transcript":"t.txt","tracks":[""" +
                            track("a", "a.mp3", "review-required", ""","subtitle":"a.vtt","wordTimings":"a.json"""") + "]",
                    ),
                )
            },
        ) + TestCases.of(name, invalid, label = { it.take(70) }) { body ->
            assertThrows(BookManifestException::class.java, { BookManifestValidator.decode(manifest(body)) }, body)
        }
    }

    @Test
    fun testDescriptorNeverFallsBackToLegacyFilenameForBook() {
        val descriptor = BookMediaDescriptor.of(
            title = "Book",
            mediaFilename = "",
            transcriptFilename = "transcript.txt",
            duration = 20.0,
            segments = emptyList(),
            tracks = listOf(
                LearningTrack(id = "chapter", title = "Chapter", mediaFilename = "audio/chapter.mp3", duration = 20.0),
            ),
        )
        assertFalse(descriptor.isLegacy)
        assertNull(descriptor.track(null))
        assertEquals("audio/chapter.mp3", descriptor.track("chapter")?.mediaFilename)
        val legacy = BookMediaDescriptor.of("Old", "media.mp4", "text.srt", 10.0, emptyList(), emptyList())
        assertEquals("legacy", legacy.track(null)?.id)
        assertEquals(TrackAlignmentStatus.UNTIMED, legacy.track(null)?.alignmentStatus)
    }

    @Test
    fun testPhraseAudioRequiresExactTrackForMultiTrackBooks() {
        val id = UUID.randomUUID()
        val item = legacyItem(
            id = id,
            title = "Book",
            mediaFilename = "",
            duration = 20.0,
            tracks = listOf(
                LearningTrack(id = "a", title = "A", mediaFilename = "audio/a.mp3", duration = 10.0),
                LearningTrack(id = "b", title = "B", mediaFilename = "audio/b.mp3", duration = 10.0),
            ),
        )
        val environment = TestAudioEnvironment()
        fun resolve(range: ClosedFloatingPointRange<Double>, trackID: String?) = PhraseAudioSourceResolver.resolve(
            localSourceItemID = id,
            sourceItemID = id,
            audioRange = range,
            sourceTrackID = trackID,
            items = listOf(item),
            environment = environment,
        )
        assertNull(resolve(1.0..2.0, null))
        val first = checkNotNull(resolve(1.0..2.0, "a"))
        val second = checkNotNull(resolve(1.0..2.0, "b"))
        assertNotEquals(first.identity.path, second.identity.path)
        assertNotEquals(first.identity.trackID, second.identity.trackID)
        assertNull(resolve(1.0..2.0, "missing"))
        assertNull(resolve(9.0..11.0, "a"))
    }
}
