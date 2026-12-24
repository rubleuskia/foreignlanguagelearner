package com.rubleuskia.foreignlanguagelearner.ui.library

import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** The shelf filters of `BookLibraryShelfContent.filtered`: started, completed, search, title sort. */
class LibraryUiStateTest {
    private val fresh = book("Zebra")
    private val started = book("Mango", lastPosition = 12.0)
    private val completed = book("Apple", completed = true)
    private val trackStarted =
        book("Kiwi", tracks = listOf(LearningTrack("t", "Chapter", "a.mp3", duration = 10.0, lastPosition = 3.0)))
    private val state =
        LibraryUiState(loaded = true, items = listOf(fresh, started, completed, trackStarted), recent = started)

    @Test
    fun allBooksKeepTheRecentOrder() {
        assertEquals(listOf("Zebra", "Mango", "Apple", "Kiwi"), state.filtered.map { it.title })
    }

    @Test
    fun inProgressListsStartedButNotCompletedBooks() {
        assertEquals(listOf("Mango", "Kiwi"), state.copy(filter = LibraryFilter.IN_PROGRESS).filtered.map { it.title })
    }

    @Test
    fun readListsCompletedBooksAndHidesContinueReading() {
        val read = state.copy(filter = LibraryFilter.READ)
        assertEquals(listOf("Apple"), read.filtered.map { it.title })
        assertFalse(read.showsContinueReading)
        assertTrue(state.showsContinueReading)
    }

    @Test
    fun searchIgnoresCaseAndHidesContinueReading() {
        val search = state.copy(search = "ANG")
        assertEquals(listOf("Mango"), search.filtered.map { it.title })
        assertFalse(search.showsContinueReading)
    }

    /** R3-AND1-01, R3-AND1-02: the shelf searches by the rule of `SearchQuery`. */
    @Test
    fun searchNeedsNoPolishLettersAndIgnoresSpacesAroundIt() {
        val polish = state.copy(items = listOf(book("Mały Książę"), book("Lalka")))
        assertEquals(listOf("Mały Książę"), polish.copy(search = "ksiaze ").filtered.map { it.title })
        assertEquals(listOf("Mały Książę"), polish.copy(search = "maly").filtered.map { it.title })
        val blank = state.copy(search = " ")
        assertEquals(state.filtered, blank.filtered)
        assertTrue(blank.showsContinueReading)
    }

    @Test
    fun titleSortUsesTheCollator() {
        assertEquals(
            listOf("Apple", "Kiwi", "Mango", "Zebra"),
            state.copy(sortByTitle = true).filtered.map { it.title },
        )
    }

    private fun book(
        title: String,
        lastPosition: Double = 0.0,
        completed: Boolean = false,
        tracks: List<LearningTrack> = emptyList(),
    ) = LearningItemEntity(
        id = UUID.randomUUID(),
        title = title,
        mediaKind = "text",
        mediaFilename = "",
        transcriptFilename = "text.txt",
        duration = 0.0,
        lastPosition = lastPosition,
        tracks = tracks,
        isBookCompleted = completed,
    )
}
