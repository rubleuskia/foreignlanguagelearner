package com.rubleuskia.foreignlanguagelearner.ui.importing

import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.library.BookResourceAction
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** The review-step rules of `BookImportView`: when a replacement asks for confirmation. */
class ImportWizardUiStateTest {
    @Test
    fun replacingAsksForConfirmationOnlyWhenTheBookHasTheResource() {
        val textBook = LearningItemEntity(
            id = UUID.randomUUID(),
            title = "Text",
            mediaKind = "text",
            mediaFilename = "",
            transcriptFilename = "text.txt",
            duration = 0.0,
        )
        val audioBook = textBook.copy(
            mediaKind = "audio",
            transcriptFilename = "",
            tracks = listOf(LearningTrack("t", "Chapter", "a.m4a", duration = 10.0)),
        )
        assertFalse(ImportWizardUiState().replacing)
        assertTrue(ImportWizardUiState(update = textBook, action = BookResourceAction.TEXT).replacing)
        assertFalse(ImportWizardUiState(update = textBook, action = BookResourceAction.AUDIO).replacing)
        assertTrue(ImportWizardUiState(update = audioBook, action = BookResourceAction.AUDIO).replacing)
        assertFalse(ImportWizardUiState(update = audioBook, action = BookResourceAction.TEXT).replacing)
        assertFalse(ImportWizardUiState(update = audioBook, action = BookResourceAction.SYNCHRONIZATION).replacing)
        val synchronized = audioBook.copy(tracks = audioBook.tracks.map { it.copy(subtitleFilename = "a.srt") })
        assertTrue(ImportWizardUiState(update = synchronized, action = BookResourceAction.SYNCHRONIZATION).replacing)
        assertFalse(ImportWizardUiState(update = textBook, action = BookResourceAction.AUDIO).warnsAboutBook)
        assertTrue(ImportWizardUiState(update = audioBook, action = BookResourceAction.AUDIO).warnsAboutBook)
        assertTrue(ImportWizardUiState(update = audioBook, action = BookResourceAction.SYNCHRONIZATION).warnsAboutBook)
    }
}
