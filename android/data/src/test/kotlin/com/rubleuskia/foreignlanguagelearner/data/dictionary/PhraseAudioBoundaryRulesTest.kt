package com.rubleuskia.foreignlanguagelearner.data.dictionary

import com.rubleuskia.foreignlanguagelearner.data.dictionary.PhraseAudioBoundaryRules.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhraseAudioBoundaryRulesTest {
    @Test fun windowKeepsFiveSecondsAroundThePhraseInsideTheTrack() {
        assertEquals(7.0..20.0, PhraseAudioBoundaryRules.window(Bounds(12.0, 15.0), 60.0))
        assertEquals(0.0..9.0, PhraseAudioBoundaryRules.window(Bounds(2.0, 4.0), 9.0))
    }

    @Test fun amountsAcceptCommaAndRejectNonPositive() {
        assertEquals(0.5, PhraseAudioBoundaryRules.amount("0,5"))
        assertEquals(2.0, PhraseAudioBoundaryRules.amount("2"))
        assertNull(PhraseAudioBoundaryRules.amount("0"))
        assertNull(PhraseAudioBoundaryRules.amount("-1"))
        assertNull(PhraseAudioBoundaryRules.amount("abc"))
    }

    @Test fun boundaryChangesRoundToTheGridAndKeepTheGap() {
        assertEquals(
            Bounds(1.9, 2.0),
            PhraseAudioBoundaryRules.changedBoundary(Bounds(1.0, 2.0), 2.6, isEnd = false, trackDuration = 10.0),
        )
        assertEquals(
            Bounds(1.0, 1.1),
            PhraseAudioBoundaryRules.changedBoundary(Bounds(1.0, 2.0), 0.3, isEnd = true, trackDuration = 10.0),
        )
        assertEquals(
            Bounds(1.0, 10.0),
            PhraseAudioBoundaryRules.changedBoundary(Bounds(1.0, 2.0), 12.0, isEnd = true, trackDuration = 10.0),
        )
        assertEquals(
            Bounds(0.0, 2.0),
            PhraseAudioBoundaryRules.changedBoundary(Bounds(1.0, 2.0), -3.0, isEnd = false, trackDuration = 10.0),
        )
    }

    @Test fun shiftAndValidation() {
        assertEquals(
            Bounds(0.5, 2.0),
            PhraseAudioBoundaryRules.shifted(Bounds(1.0, 2.0), 0.5, later = false, editingEnd = false),
        )
        assertEquals(
            Bounds(1.0, 2.5),
            PhraseAudioBoundaryRules.shifted(Bounds(1.0, 2.0), 0.5, later = true, editingEnd = true),
        )
        assertTrue(PhraseAudioBoundaryRules.isValid(Bounds(1.0, 2.0), 10.0))
        assertFalse(PhraseAudioBoundaryRules.isValid(Bounds(-1.0, 2.0), 10.0))
        assertFalse(PhraseAudioBoundaryRules.isValid(Bounds(2.0, 2.0), 10.0))
        assertFalse(PhraseAudioBoundaryRules.isValid(Bounds(1.0, 11.0), 10.0))
    }
}
