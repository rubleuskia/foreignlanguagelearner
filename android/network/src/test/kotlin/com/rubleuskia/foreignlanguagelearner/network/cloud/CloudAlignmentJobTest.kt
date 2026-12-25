package com.rubleuskia.foreignlanguagelearner.network.cloud

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The queue fields of a job: the busy message with the queue place and the time left. */
class CloudAlignmentJobTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun job(body: String): CloudAlignmentJob =
        json.decodeFromString("""{"job_id":"j","title":"T","language":"pl","status":"queued","progress":5$body}""")

    @Test fun busyWorkersNameTheQueuePlace() {
        val busy = job(""","queue_position":3,"workers_busy":true,"remaining_seconds":7261""")
        assertEquals(CloudAlignmentJob.StatusMessage(CloudAlignmentJob.BUSY, 3), busy.statusMessage)
        assertEquals(CloudAlignmentJob.BUSY, busy.statusText)
        assertEquals(122L, busy.remainingMinutes)
    }

    @Test fun aFreeSlotShowsThePlaceOnlyBehindOtherJobs() {
        assertEquals(
            CloudAlignmentJob.StatusMessage(CloudAlignmentJob.POSITION, 2),
            job(""","queue_position":2,"workers_busy":false""").statusMessage,
        )
        assertEquals(
            CloudAlignmentJob.StatusMessage("Waiting in queue", null),
            job(""","queue_position":1,"workers_busy":false""").statusMessage,
        )
        assertEquals(CloudAlignmentJob.StatusMessage("Waiting in queue", null), job("").statusMessage)
    }

    /** The audio length is known only after decoding: a book longer than the Premium hours left fails as a job. */
    @Test fun aBookLongerThanTheHoursLeftFailsWithItsOwnText() {
        val failed = json.decodeFromString<CloudAlignmentJob>(
            """{"job_id":"j","title":"T","language":"pl","status":"failed","progress":15,"error_code":"ALIGNMENT_HOURS_LIMIT"}""",
        )
        assertEquals(CloudAlignmentStatus.FAILED, failed.state)
        assertEquals(
            "This book is longer than the synchronization hours left this month. New hours start on the 1st.",
            CloudAlignmentClient.message(checkNotNull(failed.errorCode)),
        )
        // The request refused with the same code says that the month's hours are used up.
        assertEquals(
            "You have used all synchronization hours for this month. New hours start on the 1st.",
            LibraryLimit.fromCode("ALIGNMENT_HOURS_LIMIT")?.userMessage,
        )
    }

    /** The worker found that the uploaded audio is a prepared catalog book: the job names it and is no plain failure. */
    @Test fun aJobEndedAsACatalogBookNamesTheBook() {
        val recognized = json.decodeFromString<CloudAlignmentJob>(
            """{"job_id":"j","title":"T","language":"pl","status":"failed","progress":15,""" +
                """"error_code":"CATALOG_BOOK","catalog_book_id":"lalka"}""",
        )
        assertTrue(recognized.isCatalogBook)
        assertTrue(recognized.terminal)
        assertEquals("lalka", recognized.catalogBookId)
        assertEquals(
            "This book is already in the catalog, with its audio and text synchronized.",
            recognized.statusText,
        )
        val failed = json.decodeFromString<CloudAlignmentJob>(
            """{"job_id":"j","title":"T","language":"pl","status":"failed","progress":15,"error_code":"INVALID_AUDIO"}""",
        )
        assertFalse(failed.isCatalogBook)
        assertNull(failed.catalogBookId)
        assertEquals("Alignment failed", failed.statusText)
        assertFalse(job("").isCatalogBook)
    }

    @Test fun finishedJobsAndOldServersHaveNoTimeLeft() {
        assertNull(job("").remainingMinutes)
        assertEquals(1L, job(""","remaining_seconds":5""").remainingMinutes)
        val done = json.decodeFromString<CloudAlignmentJob>(
            """{"job_id":"j","title":"T","language":"pl","status":"succeeded","progress":100,"remaining_seconds":60}""",
        )
        assertNull(done.remainingMinutes)
        assertEquals("Alignment complete", done.statusText)
    }
}
