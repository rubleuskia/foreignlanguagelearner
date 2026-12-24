package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import com.rubleuskia.foreignlanguagelearner.data.dictionary.PhraseAudioBoundaryRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The editor opens as `PhraseAudioBoundaryEditor` does: one 0.1 s step, "Earlier", the start handle, zoomed in. */
class PhraseAudioEditorUiStateTest {
    @Test fun opensWithTheIosDefaults() {
        val state = PhraseAudioEditorUiState()
        assertEquals("0.1", state.amountText)
        assertEquals(PhraseAudioBoundaryRules.STEP_SECONDS, PhraseAudioBoundaryRules.amount(state.amountText))
        assertFalse(state.later)
        assertFalse(state.editingEnd)
        assertEquals(true, state.zoomed)
    }

    @Test fun theWindowAroundThePhraseStaysFiveSeconds() {
        assertEquals(5.0, PhraseAudioBoundaryRules.WINDOW_SECONDS, 0.0)
        assertEquals(
            5.0..17.0,
            PhraseAudioBoundaryRules.window(PhraseAudioBoundaryRules.Bounds(10.0, 12.0), trackDuration = 60.0),
        )
    }
}
