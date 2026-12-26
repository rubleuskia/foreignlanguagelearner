package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import com.rubleuskia.foreignlanguagelearner.data.dictionary.PhraseAudioBoundaryRules
import com.rubleuskia.foreignlanguagelearner.data.dictionary.PhraseAudioBoundaryRules.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The editor opens as `PhraseAudioBoundaryEditor` does: one 0.1 s step, "Earlier", the start handle. */
class PhraseAudioEditorUiStateTest {
    @Test fun opensWithTheIosDefaults() {
        val state = PhraseAudioEditorUiState()
        assertEquals("0.1", state.amountText)
        assertEquals(PhraseAudioBoundaryRules.STEP_SECONDS, PhraseAudioBoundaryRules.amount(state.amountText))
        assertFalse(state.later)
        assertFalse(state.editingEnd)
        assertFalse("Nothing can be saved before the limit is known", state.copy(bounds = Bounds(1.0, 2.0)).isValid)
    }

    @Test fun boundariesStayInsideTheLimitAroundTheAutomaticClip() {
        val limit = 89.5..112.5
        val state = PhraseAudioEditorUiState(bounds = Bounds(99.5, 102.5), limit = limit)
        assertTrue(state.isValid)
        assertFalse(state.copy(bounds = Bounds(80.0, 102.5)).isValid)
        assertFalse(state.copy(bounds = Bounds(99.5, 130.0)).isValid)
        assertEquals(
            Bounds(89.5, 102.5),
            PhraseAudioBoundaryRules.changedBoundary(Bounds(99.5, 102.5), 0.0, isEnd = false, limit),
        )
        assertEquals(
            Bounds(99.5, 112.5),
            PhraseAudioBoundaryRules.changedBoundary(Bounds(99.5, 102.5), 600.0, isEnd = true, limit),
        )
        assertEquals(
            Bounds(99.5, 99.6),
            PhraseAudioBoundaryRules.changedBoundary(Bounds(99.5, 102.5), 50.0, isEnd = true, limit),
        )
        val far = PhraseAudioBoundaryRules.shifted(Bounds(99.5, 102.5), amount = 30.0, later = true, editingEnd = true)
        assertFalse(PhraseAudioBoundaryRules.isValid(far, limit))
        val near = PhraseAudioBoundaryRules.shifted(Bounds(99.5, 102.5), amount = 10.0, later = true, editingEnd = true)
        assertTrue(PhraseAudioBoundaryRules.isValid(near, limit))
    }
}
