package com.rubleuskia.foreignlanguagelearner.core.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class BookFeatureTests {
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
}
