package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.ui.book.bookCoverHeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The layout decisions of the library and the book page by window size. */
class WindowLayoutTest {
    @Test
    fun theLibrarySplitsOnlyWhenTheWindowIsWideAndNotCompactInHeight() {
        assertTrue(splitsLibrary(1280.dp, 800.dp)) // tablet on its side
        assertTrue(splitsLibrary(800.dp, 1280.dp)) // tablet upright
        assertFalse(splitsLibrary(914.dp, 380.dp)) // phone on its side: wide but compact
        assertFalse(splitsLibrary(411.dp, 891.dp)) // phone upright
        assertFalse(splitsLibrary(799.dp, 900.dp))
        assertTrue(splitsLibrary(800.dp, 480.dp))
        assertFalse(splitsLibrary(800.dp, 479.dp))
    }

    @Test
    fun theBookCoverHeaderIsCappedByTheAvailableHeight() {
        assertEquals(260.dp, bookCoverHeight(900.dp))
        assertEquals(260.dp, bookCoverHeight(578.dp))
        assertEquals(112.5.dp, bookCoverHeight(250.dp))
    }
}
