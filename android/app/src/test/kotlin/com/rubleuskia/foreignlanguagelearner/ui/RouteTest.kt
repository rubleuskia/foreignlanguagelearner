package com.rubleuskia.foreignlanguagelearner.ui

import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

/** `ReaderView.swift`: a captured YouTube video opens its own reader, anything else the book reader. */
class RouteTest {
    private val id = UUID.randomUUID()

    private fun item(youtubeVideoID: String? = null) = LearningItemEntity(
        id = id,
        title = "Item",
        mediaKind = if (youtubeVideoID == null) "audio" else "youtube",
        mediaFilename = "",
        transcriptFilename = "",
        duration = 60.0,
        youtubeVideoID = youtubeVideoID,
    )

    @Test
    fun aYouTubeItemOpensTheYouTubeReader() {
        assertEquals(Route.YouTubeReader(id.toString()), Route.reader(item(youtubeVideoID = "jNQXAC9IVRw")))
    }

    @Test
    fun everyOtherItemOpensTheBookReader() {
        assertEquals(Route.Reader(id.toString()), Route.reader(item()))
    }
}
