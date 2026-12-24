package com.rubleuskia.foreignlanguagelearner.data.db

import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

/** `LearningItem.resourceStatus` on iOS: review flags do not change the wording of a synchronized book. */
class LearningItemStatusTest {
    private fun track(id: String, status: TrackAlignmentStatus) = LearningTrack(
        id = id,
        title = id,
        mediaFilename = "$id.m4a",
        subtitleFilename = if (status == TrackAlignmentStatus.UNTIMED) null else "$id.srt",
        duration = 10.0,
        alignmentStatus = status,
    )

    private fun book(vararg statuses: TrackAlignmentStatus) = LearningItemEntity(
        id = UUID.randomUUID(),
        title = "Book",
        mediaKind = "audio",
        mediaFilename = "",
        transcriptFilename = "text.txt",
        duration = 10.0 * statuses.size,
        tracks = statuses.mapIndexed { index, status -> track("t$index", status) },
    )

    @Test
    fun synchronizedBooksReadSynchronizedEvenWhenATrackNeedsReview() {
        assertEquals("Synchronized", book(TrackAlignmentStatus.ALIGNED, TrackAlignmentStatus.ALIGNED).resourceStatus)
        assertEquals(
            "Synchronized",
            book(TrackAlignmentStatus.ALIGNED, TrackAlignmentStatus.REVIEW_REQUIRED).resourceStatus,
        )
    }

    @Test
    fun partlySynchronizedBooksReadPartlySynchronizedWithOrWithoutReview() {
        assertEquals(
            "Partly synchronized",
            book(TrackAlignmentStatus.ALIGNED, TrackAlignmentStatus.UNTIMED).resourceStatus,
        )
        assertEquals(
            "Partly synchronized",
            book(TrackAlignmentStatus.REVIEW_REQUIRED, TrackAlignmentStatus.UNTIMED).resourceStatus,
        )
        assertEquals(
            "Without synchronization",
            book(TrackAlignmentStatus.UNTIMED, TrackAlignmentStatus.UNTIMED).resourceStatus,
        )
    }
}
