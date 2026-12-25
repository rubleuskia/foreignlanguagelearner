package com.rubleuskia.foreignlanguagelearner.data.db

import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.util.UUID

/** R4-IOS2-05: "Continue reading" offers only a book somebody read, by the rule of `ContinueReadingTests.swift`. */
class ContinueReadingTest {
    private val chapters = listOf(
        LearningTrack("one", "One", "one.m4a", duration = 40.0),
        LearningTrack("two", "Two", "two.m4a", duration = 60.0),
    )

    /** A book as a download and an import leave it: the first chapter is already the last one. */
    private fun downloaded(title: String = "Book") = LearningItemEntity(
        id = UUID.randomUUID(),
        title = title,
        mediaKind = "audio",
        mediaFilename = "",
        transcriptFilename = "book.txt",
        duration = 100.0,
        tracks = chapters,
        lastTrackID = "one",
    )

    private fun offered(vararg books: LearningItemEntity): String? =
        LearningItemEntity.continueReading(books.toList())?.title

    @Test
    fun aDownloadedBookNobodyOpenedIsNotOffered() {
        assertNull(offered(downloaded()))
        assertNull(offered())
    }

    @Test
    fun anyTraceOfReadingIsEnough() {
        val book = downloaded("Read")
        val traces = mapOf(
            "opened" to book.copy(lastPlayedAt = Instant.EPOCH),
            "position in the book" to book.copy(lastPosition = 12.0),
            "position in a chapter" to book.copy(tracks = listOf(chapters[0], chapters[1].copy(lastPosition = 12.0))),
            "place in the text" to book.copy(readingCharacterOffset = 40),
            "read chapter" to book.copy(tracks = listOf(chapters[0].copy(isCompleted = true), chapters[1])),
        )
        for ((name, read) in traces) assertEquals(name, "Read", offered(downloaded("Untouched"), read))
    }

    @Test
    fun aFinishedBookIsNotOffered() {
        val opened = downloaded().copy(lastPlayedAt = Instant.EPOCH)
        assertNull(offered(opened.copy(isBookCompleted = true)))
        assertNull(offered(opened.copy(tracks = chapters.map { it.copy(isCompleted = true) })))
    }

    @Test
    fun theBookOpenedLastComesFirstThenTheNewestWithAPlace() {
        val newest = downloaded("Newest").copy(lastPosition = 5.0)
        val oldest = downloaded("Oldest").copy(lastPosition = 50.0)
        assertEquals("Newest", offered(newest, oldest))
        val earlier = downloaded("Earlier").copy(lastPlayedAt = Instant.ofEpochSecond(100))
        val latest = downloaded("Latest").copy(lastPlayedAt = Instant.ofEpochSecond(200))
        assertEquals("Latest", offered(newest, earlier, latest, oldest))
    }
}
